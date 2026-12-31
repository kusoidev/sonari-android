package app.music.backend.sonari.viewmodels

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.localmedia.SupportedLocalAudio
import java.io.File
import java.io.InputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

internal data class Candidate(val uri: Uri, val seconds: Long)
internal fun LocalRow.match(files: List<Candidate>): Uri? =
  if (bytes <= 0 || seconds <= 0) null
  else files.singleOrNull { it.seconds > 0 && it.seconds in (seconds - 1)..(seconds + 1) }?.uri

internal class BackupEngine(
  private val context: Context,
  private val database: MusicDatabase,
  private val progress: (String) -> Unit,
  private val committing: () -> Unit,
) {
  private val resolver = context.contentResolver
  private val journal = RestoreJournal(context)
  private val work = journal.work
  private fun input(uri: Uri) = resolver.openInputStream(uri) ?: problem("Cannot open the selected file. Check access and retry.")
  private fun hash() = MessageDigest.getInstance("SHA-256")
  private fun InputStream.digest(job: Job): ByteArray = use {
    val sum = hash()
    it.transfer(null, MAX_ARCHIVE, job, digest = sum)
    sum.digest()
  }

  private fun audioName(uri: Uri, index: Int): String {
    val name = if (uri.scheme == "file") uri.lastPathSegment else
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
      }
    return name?.takeIf { SupportedLocalAudio.isSupported(it, null) }
      ?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_") ?: "track_$index.mp3"
  }

  suspend fun backup(uri: Uri) {
    val job = currentCoroutineContext().job
    journal.prepare()
    try {
      progress("Snapshotting library…")
      val snapshot = work.resolve(DB)
      LibrarySnapshot.capture(database, snapshot, job)
      val rows = LibrarySnapshot.rows(snapshot)
      val settings = context.filesDir.resolve("datastore/$SETTINGS")
      val saved = work.resolve(SETTINGS)
      if (settings.exists()) {
        settings.inputStream().use { src -> saved.outputStream().use { src.transfer(it, MAX_PREFS, job, work) } }
        validateSettings(saved)
      }
      val expected = hash()
      val output = resolver.openOutputStream(uri, "wt") ?: problem("Cannot write the selected backup. Try another folder.")
      var remaining = MAX_ARCHIVE
      ZipOutputStream(DigestOutputStream(output.buffered(), expected)).use { zip ->
        fun add(name: String, stream: InputStream, limit: Long, size: Long) = stream.use {
          if (name.length > 4096) problem("An audio filename is too long to back up.")
          zip.putNextEntry(ZipEntry(name))
          val count = it.transfer(zip, minOf(limit, remaining), job)
          if ((size > 0 && size != count) || (count == 0L && name != SETTINGS)) {
            problem("A file was empty, incomplete or changed. Rescan your music and retry. Discard this backup.")
          }
          remaining -= count
          zip.closeEntry()
        }
        if (saved.exists()) add(SETTINGS, saved.inputStream(), MAX_PREFS, saved.length())
        add(DB, snapshot.inputStream(), MAX_DB, snapshot.length())
        zip.setLevel(0)
        rows.forEachIndexed { i, row ->
          progress("Backing up track ${i + 1} of ${rows.size}…")
          val source = Uri.parse(row.id)
          val name = audioName(source, i)
          val stream = try { input(source) } catch (_: java.io.FileNotFoundException) {
            problem("Track ${i + 1} of ${rows.size} is missing. Rescan music and try again. Discard this backup.")
          }
          add("$LOCAL_AUDIO_PREFIX${Uri.encode(row.id)}/$name", stream, MAX_AUDIO, row.bytes)
        }
      }
      progress("Verifying saved ZIP…")
      if (!expected.digest().contentEquals(input(uri).digest(job))) {
        problem("Saved ZIP is incomplete. Discard it and try a local folder.")
      }
    } finally {
      journal.discard()
    }
  }

  private fun candidates(sizes: Set<Long>): Map<Long, List<Candidate>> {
    val found = mutableMapOf<Long, MutableList<Candidate>>()
    val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf("_id", "_size", "duration")
    resolver.query(base, columns, "_size > 0", null, null)?.use { c ->
      while (c.moveToNext()) {
        val size = c.getLong(1)
        if (size in sizes) found.getOrPut(size) { mutableListOf() }.add(
          Candidate(ContentUris.withAppendedId(base, c.getLong(0)), c.getLong(2) / 1000L))
      }
    }
    return found
  }

  private fun link(rows: List<LocalRow>, archive: BackupArchive, audio: LocalAudioRestore, recover: Boolean, job: Job) {
    val ids = rows.mapTo(hashSetOf()) { it.id }
    if (!ids.containsAll(archive.tracks.keys)) problem("Audio and library do not belong to the same backup.")
    if (rows.isEmpty()) return
    val missing = rows.filter { it.id !in archive.tracks }
    if (!recover && missing.isNotEmpty()) problem("Missing ${missing.size} local tracks. Use Recover damaged backup with the music on this phone.")
    val candidates = candidates(rows.mapTo(hashSetOf()) { archive.tracks[it.id]?.file?.length() ?: it.bytes })
    val used = hashSetOf<Uri>()
    for (row in missing) {
      job.ensureActive()
      val uri = row.match(candidates[row.bytes].orEmpty())
      if (uri == null || !used.add(uri)) problem("Missing or ambiguous music. Allow audio access and copy the original files to Music before recovery.")
      if (input(uri).use { it.transfer(null, MAX_AUDIO, job) } != row.bytes) problem("A matched song changed during recovery.")
      audio.reuse(row.id, uri)
    }
    rows.forEachIndexed { i, row ->
      val part = archive.tracks[row.id] ?: return@forEachIndexed
      progress("Linking track ${i + 1} of ${rows.size}…")
      val size = part.file.length()
      if (row.bytes > 0 && size != row.bytes) problem("A saved song has the wrong length. Choose a complete backup.")
      val name = part.path.substringAfterLast('/')
      if (!SupportedLocalAudio.isSupported(name, null)) problem("Unsupported local audio format.")
      val digest = part.file.inputStream().digest(job)
      val existing = candidates[size].orEmpty().firstOrNull { candidate ->
        candidate.uri !in used && try {
          digest.contentEquals(input(candidate.uri).digest(job))
        } catch (_: java.io.FileNotFoundException) { false }
      }
      if (existing != null) {
        used.add(existing.uri)
        audio.reuse(row.id, existing.uri)
      } else {
        work.needSpace(size)
        val created = part.file.inputStream().use { audio.extract(part.path, it, job) }
        if (!digest.contentEquals(input(created).digest(job))) problem("Android did not save an audio file correctly.")
      }
      part.file.delete()
    }
  }

  suspend fun restore(uri: Uri, recover: Boolean) {
    val job = currentCoroutineContext().job
    journal.prepare()
    var scheduled = false
    val audio = LocalAudioRestore(context)
    try {
      progress("Reading backup…")
      val source = work.resolve("input.zip")
      input(uri).use { src -> source.outputStream().use { src.transfer(it, MAX_ARCHIVE, job, work) } }
      val archive = BackupArchive(work, job)
      archive.read(source, recover, progress)
      source.delete()
      progress("Validating library and settings…")
      validateSettings(archive.preferences)
      val staged = journal.staged
      check(archive.database.renameTo(staged))
      LibrarySnapshot.validate(context, staged, database.openHelper.writableDatabase.version)
      val rows = LibrarySnapshot.rows(staged)
      link(rows, archive, audio, recover, job)
      job.ensureActive()
      audio.relink(staged)
      check(LibrarySnapshot.rows(staged).size == rows.size)
      committing()
      job.ensureActive()
      journal.schedule()
      scheduled = true
    } finally {
      if (!scheduled) {
        audio.rollback()
        journal.discard()
      }
    }
  }
}
