package app.music.backend.sonari.localmedia

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/** What came of an import: how many songs went in, and the names that did not. */
data class LocalAudioImportResult(
  val imported: Int,
  val failed: List<String> = emptyList(),
)

/**
 * Brings picked audio files into the library.
 *
 * A file picked out of Downloads or a chat app is not part of any music library, so the player has
 * nothing to read it from and no other app finds it either. Each file is copied into the device's
 * music library — `Music/Sonari`, the same folder an export lands in — and the library is scanned
 * again, so the song is in this app and in whatever music app is installed.
 *
 * A file that is already in the device's library is not copied again: it only needs the scan.
 */
@Singleton
class LocalAudioImporter
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val scanner: LocalSongScanner,
) {
  suspend fun importAudioFiles(uris: List<Uri>): LocalAudioImportResult =
    withContext(Dispatchers.IO) {
      var imported = 0
      val failed = mutableListOf<String>()

      uris.forEach { uri ->
        runCatching { copyIntoMusicLibrary(uri) }
          .onSuccess { imported++ }
          .onFailure { error ->
            Timber.w(error, "Could not import audio file %s", uri)
            failed += displayNameOf(uri) ?: uri.lastPathSegment ?: uri.toString()
          }
      }

      if (imported > 0) {
        // The files are in the library now, but nothing has told the app about them.
        runCatching { scanner.scanDevice() }
          .onFailure { Timber.w(it, "Library scan after import failed") }
      }

      LocalAudioImportResult(imported = imported, failed = failed)
    }

  /**
   * Copies one picked file into `Music/Sonari`, tagged as music so the library indexes it.
   *
   * From Android 10 that is a [MediaStore] insert, which needs no permission at all; below it the
   * file goes into the app's own music folder, which is all this app can write to without a
   * storage permission it does not ask for.
   */
  private fun copyIntoMusicLibrary(uri: Uri) {
    // Already a song in the device's library: there is nothing to copy, the scan finds it.
    if (uri.authority == MediaStore.AUTHORITY) return

    val name = safeFileName(displayNameOf(uri) ?: return error("The file has no name"))
    val mimeType = context.contentResolver.getType(uri) ?: mimeTypeFor(name)

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      val folder =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, FOLDER)
          .apply { mkdirs() }
      context.contentResolver.openInputStream(uri)?.use { input ->
        File(folder, name).outputStream().use(input::copyTo)
      } ?: error("The file could not be read")
      return
    }

    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val relativePath = "${Environment.DIRECTORY_MUSIC}/$FOLDER"
    // Picking the same file twice replaces the copy rather than doubling it in the library.
    runCatching {
      context.contentResolver.delete(
        collection,
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
        arrayOf("$relativePath/", name),
      )
    }

    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.Audio.Media.IS_MUSIC, 1)
        // Hidden from the library until the bytes are all there, so a half-written file is never
        // indexed as a song.
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }

    val target =
      context.contentResolver.insert(collection, values) ?: error("The music library refused the file")
    try {
      context.contentResolver.openOutputStream(target, "w")?.use { output ->
        context.contentResolver.openInputStream(uri)?.use { input ->
          input.copyTo(output)
        } ?: error("The file could not be read")
      } ?: error("The music library file is not writable")
      context.contentResolver.update(
        target,
        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
        null,
        null,
      )
    } catch (e: Exception) {
      runCatching { context.contentResolver.delete(target, null, null) }
      throw e
    }
  }

  private fun displayNameOf(uri: Uri): String? =
    runCatching {
        context.contentResolver
          .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
          ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
      }
      .getOrNull()

  /** The file name as the library will show it: no path separators, and an audio extension. */
  private fun safeFileName(name: String): String {
    val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifBlank {
      "imported_${System.currentTimeMillis()}"
    }
    // Nothing outside the formats the player can read is worth putting in the library.
    return if (SupportedLocalAudio.isSupported(cleaned, mimeType = null)) cleaned else "$cleaned.mp3"
  }

  private fun mimeTypeFor(name: String): String =
    when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
      "flac" -> "audio/flac"
      "m4a", "m4b", "mp4" -> "audio/mp4"
      "ogg", "oga" -> "audio/ogg"
      "opus" -> "audio/opus"
      "wav" -> "audio/wav"
      "aac" -> "audio/aac"
      else -> "audio/mpeg"
    }

  private companion object {
    /** The folder inside the phone's music library that imported songs land in. */
    const val FOLDER = "Sonari"
  }
}
