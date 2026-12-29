package app.music.backend.sonari.viewmodels

import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import app.music.backend.sonari.MainActivity
import app.music.backend.sonari.R
import app.music.backend.sonari.db.InternalDatabase
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.db.entities.ArtistEntity
import app.music.backend.sonari.db.entities.Song
import app.music.backend.sonari.db.entities.SongEntity
import app.music.backend.sonari.extensions.div
import app.music.backend.sonari.extensions.tryOrNull
import app.music.backend.sonari.extensions.zipInputStream
import app.music.backend.sonari.extensions.zipOutputStream
import app.music.backend.sonari.playback.MusicService
import app.music.backend.sonari.playback.MusicService.Companion.PERSISTENT_QUEUE_FILE
import app.music.backend.sonari.utils.reportException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import javax.inject.Inject
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

data class CsvImportState(
  val previewRows: List<List<String>> = emptyList(),
  val artistColumnIndex: Int = 0,
  val titleColumnIndex: Int = 1,
  val urlColumnIndex: Int = -1,
  val hasHeader: Boolean = true,
)

data class ConvertedSongLog(
  val title: String,
  val artists: String,
)

@HiltViewModel
class BackupRestoreViewModel
@Inject
constructor(
  val database: MusicDatabase,
  private val localAudioImporter: app.music.backend.sonari.localmedia.LocalAudioImporter,
) : ViewModel() {

  private suspend fun backupLocalAudio(context: Context, outputStream: java.util.zip.ZipOutputStream) {
    database.localSongIds().forEachIndexed { index, songId ->
      val uri = Uri.parse(songId)
      val name = localAudioName(context, uri, index)
      val entryName = "$LOCAL_AUDIO_PREFIX${Uri.encode(songId)}/$name"
      runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
          outputStream.putNextEntry(ZipEntry(entryName))
          input.copyTo(outputStream)
          outputStream.closeEntry()
        }
      }
    }
  }

  private fun localAudioName(context: Context, uri: Uri, index: Int): String {
    val display = runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
      }
    }.getOrNull()?.takeIf { it.isNotBlank() }
    return (display ?: "local_$index.mp3").replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
  }

  private suspend fun restoreLocalAudio(context: Context, songId: String, input: java.io.InputStream): Uri? {
    val originalUri = runCatching { Uri.parse(Uri.decode(songId)) }.getOrNull() ?: return null
    val name = localAudioName(context, originalUri, 0)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      val folder = java.io.File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "Sonari").apply { mkdirs() }
      val file = java.io.File(folder, name)
      file.outputStream().use { output -> input.copyTo(output) }
      return null
    }
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val relativePath = "${Environment.DIRECTORY_MUSIC}/Sonari"
    runCatching {
      context.contentResolver.delete(
        collection,
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
        arrayOf("$relativePath/", name),
      )
    }
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, name)
      put(MediaStore.MediaColumns.MIME_TYPE, context.contentResolver.getType(originalUri) ?: "audio/mpeg")
      put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Sonari")
      put(MediaStore.Audio.Media.IS_MUSIC, 1)
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val target = runCatching { context.contentResolver.insert(collection, values) }.getOrNull() ?: return null
    return runCatching {
      val output = context.contentResolver.openOutputStream(target, "w") ?: error("Could not write ${name}")
      output.use { stream -> input.copyTo(stream) }
      context.contentResolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
      target
    }.onFailure { context.contentResolver.delete(target, null, null) }.getOrNull()
  }

  /**
   * Brings picked mp3s (or any other audio the player reads) into the library.
   *
   * The files are copied into the device's music library and the library is scanned again, so the
   * songs are here and in any music app on the phone.
   */
  suspend fun importLocalAudio(uris: List<Uri>) = localAudioImporter.importAudioFiles(uris)

  suspend fun backup(context: Context, uri: Uri) =
    withContext(Dispatchers.IO) {
      runCatching {
          context.applicationContext.contentResolver.openOutputStream(uri)?.use {
            it.buffered().zipOutputStream().use { outputStream ->
              (context.filesDir / "datastore" / SETTINGS_FILENAME).inputStream().buffered().use {
                inputStream ->
                outputStream.putNextEntry(ZipEntry(SETTINGS_FILENAME))
                inputStream.copyTo(outputStream)
              }
              database.checkpoint()
              FileInputStream(database.openHelper.writableDatabase.path).use { inputStream ->
                outputStream.putNextEntry(ZipEntry(InternalDatabase.DB_NAME))
                inputStream.copyTo(outputStream)
              }
              backupLocalAudio(context, outputStream)
            }
          }
        }
        .onSuccess {
          withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.backup_create_success, Toast.LENGTH_SHORT).show()
          }
        }
        .onFailure {
          reportException(it)
          withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.backup_create_failed, Toast.LENGTH_SHORT).show()
          }
        }
    }

  suspend fun restore(context: Context, uri: Uri) =
    withContext(Dispatchers.IO) {
      val app = context.applicationContext
      var restoredDatabase = false
      var restoredSettings = false
      val restoredAudio = mutableListOf<Uri>()
      try {
        Timber.tag("RESTORE").i("Starting restore from URI: $uri")
        val raw = app.contentResolver.openInputStream(uri)
          ?: error("Could not open the backup file")
        raw.zipInputStream().use { inputStream ->
          var entry = tryOrNull { inputStream.nextEntry }
          var foundAny = false
          while (entry != null) {
            val entryName = entry.name
            Timber.tag("RESTORE").i("Found zip entry: $entryName")
            when {
              entryName == SETTINGS_FILENAME -> {
                foundAny = true
                restoredSettings = true
                (app.filesDir.resolve("datastore").also { it.mkdirs() } / SETTINGS_FILENAME)
                  .outputStream()
                  .use { outputStream -> inputStream.copyTo(outputStream) }
                java.io.File(app.filesDir, "clear_export_state").createNewFile()
              }
              entryName == InternalDatabase.DB_NAME -> {
                foundAny = true
                val tempFile = java.io.File(app.cacheDir, "temp_restore.db")
                java.io.FileOutputStream(tempFile).use { outputStream -> inputStream.copyTo(outputStream) }
                val backupVersion = runCatching {
                  java.io.RandomAccessFile(tempFile, "r").use { raf ->
                    raf.seek(60)
                    raf.readInt()
                  }
                }.getOrDefault(0)
                val currentVersion = database.openHelper.writableDatabase.version
                if (backupVersion > currentVersion) {
                  tempFile.delete()
                  throw IllegalArgumentException("Backup is from a newer app version.")
                }
                val dbPath = database.openHelper.writableDatabase.path
                val dbFile = java.io.File(dbPath)
                val wal = java.io.File(dbPath + "-wal")
                val shm = java.io.File(dbPath + "-shm")
                val safetyDb = java.io.File(app.cacheDir, "pre_restore.db")
                val safetyWal = java.io.File(app.cacheDir, "pre_restore.db-wal")
                val safetyShm = java.io.File(app.cacheDir, "pre_restore.db-shm")
                try {
                  database.checkpoint()
                  dbFile.copyTo(safetyDb, overwrite = true)
                  if (wal.exists()) wal.copyTo(safetyWal, overwrite = true)
                  if (shm.exists()) shm.copyTo(safetyShm, overwrite = true)
                  // Keep Room's open SQLite handle alive. Replacing the file beneath it
                  // makes that handle stale; the restart below reopens from the new inode.
                  if (wal.exists()) wal.delete()
                  if (shm.exists()) shm.delete()
                  val staged = java.io.File(dbPath + ".restore-new")
                  tempFile.copyTo(staged, overwrite = true)
                  if (!staged.renameTo(dbFile)) {
                    staged.delete()
                    throw IllegalStateException("Could not swap restored database file")
                  }
                  tempFile.delete()
                  restoredDatabase = true
                  Timber.tag("RESTORE").i("DB file swapped")
                } catch (replaceError: Exception) {
                  tempFile.delete()
                  if (safetyDb.exists()) safetyDb.copyTo(dbFile, overwrite = true)
                  if (safetyWal.exists()) safetyWal.copyTo(wal, overwrite = true) else wal.delete()
                  if (safetyShm.exists()) safetyShm.copyTo(shm, overwrite = true) else shm.delete()
                  throw replaceError
                }
              }
              entryName.startsWith(LOCAL_AUDIO_PREFIX) -> {
                restoreLocalAudio(app, entryName.removePrefix(LOCAL_AUDIO_PREFIX), inputStream)?.let(restoredAudio::add)
              }
              else -> Timber.tag("RESTORE").i("Skipping unexpected entry: $entryName")
            }
            entry = tryOrNull { inputStream.nextEntry }
          }
          if (!foundAny) throw IllegalArgumentException("No settings, database, or local audio found in backup")
        }
      } catch (error: Exception) {
        reportException(error)
        Timber.tag("RESTORE").e(error, "Backup restore failed")
        withContext(Dispatchers.Main) {
          Toast.makeText(app, getMessage(app, error), Toast.LENGTH_LONG).show()
        }
      }
      if (restoredDatabase || restoredSettings || restoredAudio.isNotEmpty()) {
        withContext(Dispatchers.Main) {
          Toast.makeText(app, R.string.restore_success, Toast.LENGTH_LONG).show()
          restartForRestore(app)
        }
      }
    }

  private fun getMessage(context: Context, error: Throwable): String =
    if (error.message?.contains("newer app version") == true) {
      context.getString(R.string.restore_failed) + ": Backup is from a newer app version."
    } else context.getString(R.string.restore_failed)

  private fun restartForRestore(context: Context) {
    context.stopService(Intent(context, MusicService::class.java))
    context.filesDir.resolve(PERSISTENT_QUEUE_FILE).delete()
    context.startActivity(
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
      }
    )
    exitProcess(0)
  }

  suspend fun previewCsvFile(context: Context, uri: Uri): CsvImportState =
    withContext(Dispatchers.IO) {
      var csvState = CsvImportState()
      runCatching {
          context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.bufferedReader().useLines { linesSeq ->
              val rowsToPreviewRaw = linesSeq.take(6).toList()
              val previewRows = rowsToPreviewRaw.map { parseCsvLine(it) }
              val hasHeader = rowsToPreviewRaw.isNotEmpty() && rowsToPreviewRaw[0].contains(",")
              csvState =
                CsvImportState(
                  previewRows = previewRows,
                  hasHeader = hasHeader,
                )
            }
          }
        }
        .onFailure {
          reportException(it)
          withContext(Dispatchers.Main) {
            Toast.makeText(context, "Failed to preview CSV file", Toast.LENGTH_SHORT).show()
          }
        }
      csvState
    }

  suspend fun importPlaylistFromCsv(
    context: Context,
    uri: Uri,
    columnMapping: CsvImportState,
    onProgress: (Int) -> Unit = {},
    onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
  ): ArrayList<Song> =
    withContext(Dispatchers.IO) {
      val songs = arrayListOf<Song>()
      val recentLogs = mutableListOf<ConvertedSongLog>()

      runCatching {
          val totalLines =
            context.contentResolver.openInputStream(uri)?.use { stream ->
              stream.bufferedReader().useLines { it.count() }
            } ?: 0

          context.contentResolver.openInputStream(uri)?.use { stream ->
            val startIndex = if (columnMapping.hasHeader) 1 else 0
            val linesToProcess = totalLines - startIndex

            stream.bufferedReader().useLines { linesSeq ->
              linesSeq.drop(startIndex).forEachIndexed { index, line ->
                val parts = parseCsvLine(line)

                if (parts.isNotEmpty()) {
                  if (
                    columnMapping.artistColumnIndex < parts.size &&
                      columnMapping.titleColumnIndex < parts.size
                  ) {
                    val title = parts[columnMapping.titleColumnIndex].trim()
                    val artistStr = parts[columnMapping.artistColumnIndex].trim()
                    val url =
                      if (
                        columnMapping.urlColumnIndex >= 0 &&
                          columnMapping.urlColumnIndex < parts.size
                      ) {
                        parts[columnMapping.urlColumnIndex].trim()
                      } else {
                        ""
                      }

                    if (title.isNotEmpty() && artistStr.isNotEmpty()) {
                      val artists =
                        artistStr
                          .split(";", ",")
                          .map { it.trim() }
                          .filter { it.isNotEmpty() }
                          .map { ArtistEntity(id = "", name = it) }

                      val mockSong =
                        Song(
                          song =
                            SongEntity(
                              id = "",
                              title = title,
                            ),
                          artists = artists,
                        )
                      songs.add(mockSong)

                      val logEntry =
                        ConvertedSongLog(
                          title = title,
                          artists = artists.joinToString(", ") { it.name },
                        )
                      recentLogs.add(0, logEntry)
                      if (recentLogs.size > 3) {
                        recentLogs.removeAt(recentLogs.size - 1)
                      }
                    }
                  }
                }

                if (linesToProcess > 0) {
                  if (index % 50 == 0 || index == linesToProcess - 1) {
                    val progress = ((index + 1) * 100) / linesToProcess
                    val currentLogs = recentLogs.toList()
                    withContext(Dispatchers.Main) {
                      onLogUpdate(currentLogs)
                      onProgress(progress.coerceIn(0, 99))
                    }
                  }
                }
              }
            }
          }
        }
        .onFailure {
          reportException(it)
          Timber.tag("CSV_IMPORT").e(it, "CSV import failed")
          withContext(Dispatchers.Main) {
            Toast.makeText(context, "Failed to import CSV file", Toast.LENGTH_SHORT).show()
          }
        }

      withContext(Dispatchers.Main) {
        if (songs.isEmpty()) {
          Toast.makeText(
              context,
              "No songs found. Invalid file, or perhaps no song matches were found.",
              Toast.LENGTH_SHORT
            )
            .show()
        }
      }

      songs
    }

  suspend fun importPlaylistFromCsv(context: Context, uri: Uri): ArrayList<Song> {
    return importPlaylistFromCsv(context, uri, CsvImportState())
  }

  private fun parseCsvLine(line: String): List<String> {
    val result = mutableListOf<String>()
    var current = StringBuilder()
    var inQuotes = false

    for (char in line) {
      when {
        char == '"' -> inQuotes = !inQuotes
        char == ',' && !inQuotes -> {
          result.add(current.toString())
          current = StringBuilder()
        }
        else -> current.append(char)
      }
    }
    result.add(current.toString())
    return result.map { it.trim().trim('"') }
  }

  suspend fun loadM3UOnline(
    context: Context,
    uri: Uri,
  ): ArrayList<Song> =
    withContext(Dispatchers.IO) {
      val songs = ArrayList<Song>()

      runCatching {
        context.applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
          stream.bufferedReader().useLines { linesSeq ->
            val lines = linesSeq.iterator()
            if (lines.hasNext() && lines.next().startsWith("#EXTM3U")) {
              while (lines.hasNext()) {
                val rawLine = lines.next()
                if (rawLine.startsWith("#EXTINF:")) {
                  val artists =
                    rawLine
                      .substringAfter("#EXTINF:")
                      .substringAfter(',')
                      .substringBefore(" - ")
                      .split(';')
                  val title =
                    rawLine.substringAfter("#EXTINF:").substringAfter(',').substringAfter(" - ")

                  val mockSong =
                    Song(
                      song =
                        SongEntity(
                          id = "",
                          title = title,
                        ),
                      artists = artists.map { ArtistEntity("", it) },
                    )
                  songs.add(mockSong)
                }
              }
            }
          }
        }
      }

      withContext(Dispatchers.Main) {
        if (songs.isEmpty()) {
          Toast.makeText(
              context,
              "No songs found. Invalid file, or perhaps no song matches were found.",
              Toast.LENGTH_SHORT
            )
            .show()
        }
      }

      songs
    }

  companion object {
    const val SETTINGS_FILENAME = "settings.preferences_pb"
    private const val LOCAL_AUDIO_PREFIX = "local_audio/"
  }
}
