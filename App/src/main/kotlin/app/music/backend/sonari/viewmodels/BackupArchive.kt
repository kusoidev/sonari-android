package app.music.backend.sonari.viewmodels

import android.net.Uri
import app.music.backend.sonari.db.InternalDatabase
import app.music.backend.sonari.utils.isLocalMediaId
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

internal const val SETTINGS = "settings.preferences_pb"
internal const val DB = InternalDatabase.DB_NAME
internal const val MAX_DB = 2L shl 30
internal const val MAX_PREFS = 16L shl 20
internal const val MAX_AUDIO = 4L shl 30
internal const val MAX_ARCHIVE = 128L shl 30
internal const val MAX_TRACKS = 50000
internal const val DAMAGED = "Incomplete or damaged ZIP. Try Recover damaged backup with the original music on this phone."
internal class BackupProblem(message: String) : Exception(message)
internal fun problem(message: String): Nothing = throw BackupProblem(message)

internal fun File.needSpace(bytes: Long) {
  val available = usableSpace
  if (available > 0 && available < bytes + (32L shl 20)) {
    problem("Not enough free space. Free some storage and try again.")
  }
}

internal fun InputStream.transfer(
  output: OutputStream?, limit: Long, job: Job, storage: File? = null,
  digest: MessageDigest? = null, crc: CRC32? = null,
): Long {
  val buf = ByteArray(65536)
  var total = 0L
  var checkAt = 0L
  while (true) {
    job.ensureActive()
    val count = read(buf)
    if (count < 0) return total
    if (count == 0) problem("Storage stopped responding. Try a local folder.")
    total += count
    if (total > limit) problem("The backup or a file in it exceeds Sonari’s safety limit.")
    if (total >= checkAt) {
      storage?.needSpace(count.toLong())
      checkAt = total + (4L shl 20)
    }
    output?.write(buf, 0, count)
    digest?.update(buf, 0, count)
    crc?.update(buf, 0, count)
  }
}

internal data class AudioPart(val path: String, val file: File)

internal class BackupArchive(private val folder: File, private val job: Job) {
  val tracks = linkedMapOf<String, AudioPart>()
  val database = folder.resolve(DB)
  val preferences = folder.resolve(SETTINGS)

  fun read(source: File, recover: Boolean, progress: (String) -> Unit) {
    val entries = mutableMapOf<String, Pair<Long, Long>>()
    try {
      ZipInputStream(source.inputStream().buffered()).use { input ->
        var total = 0L
        while (true) {
          job.ensureActive()
          val entry = input.nextEntry ?: break
          val path = entry.name
          if (path in entries || entries.size >= MAX_TRACKS * 2 + 4 || path.length > 4096 ||
            path.startsWith('/') || '\\' in path || ".." in path.split('/')) {
            problem("Duplicate, unsafe or excessive entries in backup.")
          }
          var original: String? = null
          val (file, max) = when {
            entry.isDirectory -> null to 0L
            path == DB -> database to MAX_DB
            path == SETTINGS -> preferences to MAX_PREFS
            path.startsWith(LOCAL_AUDIO_PREFIX) -> {
              val relative = path.removePrefix(LOCAL_AUDIO_PREFIX)
              val id = Uri.decode(relative.substringBefore('/'))
              val name = relative.substringAfter('/', "")
              if (!id.isLocalMediaId() || id in tracks || tracks.size >= MAX_TRACKS ||
                name.isBlank() || name == "." || '/' in name || name.any { it.isISOControl() }) {
                problem("Invalid or duplicate audio entry in backup.")
              }
              original = id
              progress("Checking local track ${tracks.size + 1}…")
              folder.resolve("audio-${tracks.size}") to MAX_AUDIO
            }
            else -> problem("Unexpected entry. Choose a Sonari backup, not a folder of music.")
          }
          val crc = CRC32()
          val size = file?.outputStream().use { out ->
            input.transfer(out, minOf(max, MAX_ARCHIVE - total), job, folder, crc = crc)
          }
          input.closeEntry()
          if (size != entry.size || crc.value != entry.crc) throw ZipException()
          if (size == 0L && (original != null || path == DB)) throw ZipException()
          entries[path] = size to crc.value
          total += size
          if (original != null) tracks[original] = AudioPart(path, requireNotNull(file))
        }
      }
      if (!recover) {
        // ZipInputStream accepts a missing central directory, including a cut just after a track.
        val directory = entries.toMutableMap()
        ZipFile(source).use { zip ->
          if (zip.size() != entries.size) throw ZipException()
          for (member in zip.entries()) {
            if (directory.remove(member.name) != (member.size to member.crc)) throw ZipException()
          }
          if (directory.isNotEmpty()) throw ZipException()
        }
      }
    } catch (error: Exception) {
      if (error !is ZipException && error !is EOFException) throw error
      if (!recover) problem(DAMAGED)
    }
    if (DB !in entries) {
      problem("No complete Sonari library found. Choose a backup containing song.db.")
    }
    if (SETTINGS !in entries && preferences.exists() && !preferences.delete()) problem(DAMAGED)
  }
}
