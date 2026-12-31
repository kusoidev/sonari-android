package app.music.backend.sonari.viewmodels

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.db.entities.ArtistEntity
import app.music.backend.sonari.db.entities.Song
import app.music.backend.sonari.db.entities.SongEntity
import app.music.backend.sonari.utils.reportException
import javax.inject.Inject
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

  /**
   * Brings picked mp3s (or any other audio the player reads) into the library.
   *
   * The files are copied into the device's music library and the library is scanned again, so the
   * songs are here and in any music app on the phone.
   */
  suspend fun importLocalAudio(uris: List<Uri>) = localAudioImporter.importAudioFiles(uris)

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
}
