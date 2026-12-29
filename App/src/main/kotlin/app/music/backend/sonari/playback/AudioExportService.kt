package app.music.backend.sonari.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.getSystemService
import androidx.datastore.preferences.core.edit
import androidx.documentfile.provider.DocumentFile
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import app.music.backend.sonari.innertube.YouTube
import app.music.backend.sonari.R
import app.music.backend.sonari.constants.AudioQuality
import app.music.backend.sonari.constants.ExportProgressKey
import app.music.backend.sonari.constants.ExportedSongIdsKey
import app.music.backend.sonari.constants.ExportingSongIdsKey
import app.music.backend.sonari.utils.YTPlayerUtils
import app.music.backend.sonari.utils.YTPlayerUtils.PlaybackData
import app.music.backend.sonari.utils.dataStore
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

class AudioExportService : Service() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val httpClient = OkHttpClient()
  private val exports = ExportTaskQueue(serviceScope, onIdle = ::finishExports)

  /**
   * The notification is posted here, before any of `onStartCommand`'s work.
   *
   * The system only allows a few seconds between `startForegroundService()` and
   * `startForeground()`, and a process that is already busy (ffmpeg, playback, a slow wake-up)
   * can spend that long before `onStartCommand` runs its first line — which is what
   * `ForegroundServiceDidNotStartInTimeException` means. `onStartCommand` only rewrites the text
   * once the song is known.
   */
  override fun onCreate() {
    super.onCreate()
    getSystemService<NotificationManager>()
      ?.createNotificationChannel(
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.export_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        )
      )
    startForeground(NOTIFICATION_ID, exportNotification(getString(R.string.exporting), null, null))
  }

  private fun exportNotification(
    title: String,
    text: String?,
    cancelIntent: PendingIntent?,
  ): android.app.Notification {
    val builder =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.download)
        .setContentTitle(title)
        .setOngoing(true)
    if (text != null) builder.setContentText(text)
    if (cancelIntent != null) {
      builder.addAction(R.drawable.close, getString(R.string.cancel_exports), cancelIntent)
    }
    return builder.build()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_CANCEL_ALL) {
      exports.cancelAll()
      httpClient.dispatcher.cancelAll()
      if (exports.isIdle) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        finishExports()
      }
      return START_NOT_STICKY
    }
    val songId = intent?.getStringExtra(EXTRA_SONG_ID)
    val targetDirectoryUri = intent?.getStringExtra(EXTRA_TARGET_DIRECTORY_URI)
    if (songId.isNullOrBlank() || targetDirectoryUri.isNullOrBlank()) {
      if (exports.isIdle) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
      }
      return START_NOT_STICKY
    }
    val songTitle = intent.getStringExtra(EXTRA_SONG_TITLE).orEmpty()
    val songArtist = intent.getStringExtra(EXTRA_SONG_ARTIST).orEmpty()
    val songAlbum = intent.getStringExtra(EXTRA_SONG_ALBUM).orEmpty()
    val artworkUrl = intent.getStringExtra(EXTRA_ARTWORK_URL).orEmpty()
    val cancelIntent =
      PendingIntent.getService(
        this,
        0,
        Intent(this, AudioExportService::class.java).setAction(ACTION_CANCEL_ALL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    // Same id as the notification already in the foreground: this only updates its text.
    getSystemService<NotificationManager>()
      ?.notify(
        NOTIFICATION_ID,
        exportNotification(getString(R.string.exporting), songTitle, cancelIntent),
      )

    exports.submit(songId) {
      exportSong(
        songId = songId,
        songTitle = songTitle,
        songArtist = songArtist,
        songAlbum = songAlbum,
        artworkUrl = artworkUrl,
        targetDirectoryUri = targetDirectoryUri,
      )
    }
    return START_NOT_STICKY
  }

  private suspend fun exportSong(
    songId: String,
    songTitle: String,
    songArtist: String,
    songAlbum: String,
    artworkUrl: String,
    targetDirectoryUri: String,
  ) {
    val safeTitle = sanitizeTitle(songTitle.ifBlank { songId })

    val tempFiles = mutableListOf<File>()

    try {
      val tempSourceFile =
        File.createTempFile("export_source_", ".m4a", cacheDir).also(tempFiles::add)
      val tempArtworkFile =
        File.createTempFile("export_cover_", ".jpg", cacheDir).also(tempFiles::add)
      val tempMp3File = File.createTempFile("export_result_", ".mp3", cacheDir).also(tempFiles::add)
      addExportingSongId(songId)
      val connectivityManager =
        getSystemService<ConnectivityManager>() ?: error("No connectivity manager")
      val playbackData =
        YTPlayerUtils.playerResponseForPlayback(
            videoId = songId,
            audioQuality = AudioQuality.AUTO,
            connectivityManager = connectivityManager,
          )
          .getOrThrow()

      val year = fetchSongYear(songId)
      currentCoroutineContext().ensureActive()
      downloadStream(playbackData, tempSourceFile) { percent ->
        updateExportProgress(songId, percent)
      }
      val artworkDownloaded = downloadArtwork(artworkUrl, tempArtworkFile)
      currentCoroutineContext().ensureActive()
      convertToMp3(
        sourceFile = tempSourceFile,
        outputFile = tempMp3File,
        songTitle = songTitle,
        songArtist = songArtist,
        songAlbum = songAlbum,
        year = year,
        artworkFile = if (artworkDownloaded) tempArtworkFile else null,
      )
      currentCoroutineContext().ensureActive()
      val savedUri =
        writeOutputFile(
          safeTitle = safeTitle,
          targetDirectoryUri = targetDirectoryUri,
          sourceFile = tempMp3File,
          songTitle = songTitle,
          songArtist = songArtist,
          songAlbum = songAlbum,
          year = year,
        )
      addExportedSongId(songId)
      // Only a song put in the music library needs saying: it is the one that turns up somewhere the
      // user is not looking.
      if (targetDirectoryUri.isBlank()) {
        notifySaved(songTitle.ifBlank { safeTitle }, savedUri)
      }
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      Timber.e(e, "Export failed for songId=$songId")
    } finally {
      tempFiles.forEach(File::delete)
      withContext(NonCancellable) {
        clearExportProgress(songId)
        removeExportingSongId(songId)
      }
    }
  }

  private suspend fun fetchSongYear(songId: String): Int? =
    YouTube.getMediaInfo(songId).getOrNull()?.uploadDate?.let {
      Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull()
    }

  private suspend fun downloadStream(
    playbackData: PlaybackData,
    destFile: File,
    onProgress: suspend (Int) -> Unit = {},
  ) {
    val totalLength = playbackData.format.contentLength ?: 10_000_000L
    val rangedUrl = "${playbackData.streamUrl}&range=0-$totalLength"
    val requestBuilder = Request.Builder().url(rangedUrl)
    ResolvedStream.from(playbackData).headers.forEach { (name, value) ->
      requestBuilder.header(name, value)
    }
    val request = requestBuilder.build()
    var totalBytes = -1L
    var bytesWritten = 0L
    var lastReportedPercent = -1

    httpClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) error("Stream request failed with ${response.code}")
      val body = response.body ?: error("No response body")
      totalBytes = body.contentLength().takeIf { it > 0 } ?: totalLength
      val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
      body.byteStream().use { input ->
        destFile.outputStream().use { output ->
          var read: Int
          while (input.read(buffer).also { read = it } != -1) {
            currentCoroutineContext().ensureActive()
            output.write(buffer, 0, read)
            bytesWritten += read
            val percent = ((bytesWritten * 100) / totalBytes).toInt().coerceIn(0, 99)
            if (percent >= lastReportedPercent + 2) {
              lastReportedPercent = percent
              onProgress(percent)
            }
          }
          output.flush()
        }
      }
    }
    if (totalBytes > 0 && bytesWritten < totalBytes) {
      error("Incomplete export source: wrote $bytesWritten of $totalBytes bytes")
    }
  }

  private fun downloadArtwork(artworkUrl: String, destFile: File): Boolean {
    if (artworkUrl.isBlank()) return false
    return runCatching {
      httpClient.newCall(Request.Builder().url(artworkUrl).build()).execute().use { response ->
        if (!response.isSuccessful) return@use
        response.body?.byteStream()?.use { input ->
          destFile.outputStream().use { output ->
            input.copyTo(output)
            output.flush()
          }
        }
      }
    }
      .isSuccess && destFile.length() > 0L
  }

  private suspend fun convertToMp3(
    sourceFile: File,
    outputFile: File,
    songTitle: String,
    songArtist: String,
    songAlbum: String,
    year: Int?,
    artworkFile: File?,
  ) {
    val args =
      buildFfmpegArguments(
        inputPath = sourceFile.absolutePath,
        outputPath = outputFile.absolutePath,
        title = songTitle,
        artist = songArtist,
        album = songAlbum,
        year = year,
        coverPath = artworkFile?.absolutePath,
      )
    suspendCancellableCoroutine<Unit> { continuation ->
      val session =
        FFmpegKit.executeWithArgumentsAsync(args) { completed ->
          if (!continuation.isActive) return@executeWithArgumentsAsync
          val returnCode = completed.returnCode
          if (returnCode != null && ReturnCode.isSuccess(returnCode) && outputFile.length() > 0L) {
            continuation.resume(Unit)
          } else {
            continuation.resumeWithException(
              IllegalStateException("FFmpeg export failed: ${completed.output}")
            )
          }
        }
      continuation.invokeOnCancellation { FFmpegKit.cancel(session.sessionId) }
    }
  }

  /**
   * Puts the finished file where it can be listened to, and answers where that is.
   *
   * With no folder chosen, the song goes into the phone's own music library — `Music/Sonari` — so it
   * turns up in whatever music app is installed without anyone having to pick a folder first. A
   * folder chosen in Settings is still honoured, for the people who want the file somewhere else.
   */
  private suspend fun writeOutputFile(
    safeTitle: String,
    targetDirectoryUri: String,
    sourceFile: File,
    songTitle: String,
    songArtist: String,
    songAlbum: String,
    year: Int?,
  ): Uri? {
    if (targetDirectoryUri.isBlank()) {
      return writeToMusicLibrary(
        safeTitle = safeTitle,
        sourceFile = sourceFile,
        songTitle = songTitle,
        songArtist = songArtist,
        songAlbum = songAlbum,
        year = year,
      )
    }
    val uri = Uri.parse(targetDirectoryUri)
    return if (uri.scheme == "file") {
      val folder = File(uri.path ?: error("Invalid export directory"))
      if (!folder.exists() && !folder.mkdirs()) error("Unable to create export directory")
      val stagedFile = File.createTempFile("export_", ".mp3", folder)
      try {
        stagedFile.outputStream().use { copyExport(sourceFile, it) }
        currentCoroutineContext().ensureActive()
        Files.move(
          stagedFile.toPath(),
          File(folder, "$safeTitle.mp3").toPath(),
          StandardCopyOption.REPLACE_EXISTING,
        )
      } finally {
        stagedFile.delete()
      }
      Uri.fromFile(File(folder, "$safeTitle.mp3"))
    } else {
      val destinationDir =
        DocumentFile.fromTreeUri(this, uri) ?: error("Export directory unavailable")
      val outputFile =
        destinationDir.createFile("audio/mpeg", "$safeTitle.mp3")
          ?: error("Unable to create output file")
      try {
        val output =
          contentResolver.openOutputStream(outputFile.uri, "w")
            ?: error("Export file is not writable")
        output.use { copyExport(sourceFile, it) }
      } catch (e: Exception) {
        outputFile.delete()
        throw e
      }
      outputFile.uri
    }
  }

  /**
   * Writes the song into the phone's music library, tagged, so it is in the music app's library the
   * moment the export finishes.
   *
   * From Android 10 the library is written through [MediaStore], which needs no permission at all.
   * Below that it would need a storage permission this app does not ask for, so the file goes into
   * the app's own music folder and is handed on instead of quietly failing.
   */
  private suspend fun writeToMusicLibrary(
    safeTitle: String,
    sourceFile: File,
    songTitle: String,
    songArtist: String,
    songAlbum: String,
    year: Int?,
  ): Uri {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      val folder =
        File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, MUSIC_FOLDER).apply {
          mkdirs()
        }
      val output = File(folder, "$safeTitle.mp3")
      output.outputStream().use { copyExport(sourceFile, it) }
      return FileProvider.getUriForFile(this, "$packageName.FileProvider", output)
    }

    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val relativePath = "${Environment.DIRECTORY_MUSIC}/$MUSIC_FOLDER"
    // A second export of the same song replaces the first rather than doubling it in the library.
    runCatching {
      contentResolver.delete(
        collection,
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
        arrayOf("$relativePath/", "$safeTitle.mp3"),
      )
    }

    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$safeTitle.mp3")
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.MediaColumns.TITLE, songTitle.ifBlank { safeTitle })
        put(MediaStore.MediaColumns.ARTIST, songArtist)
        put(MediaStore.MediaColumns.ALBUM, songAlbum)
        put(MediaStore.Audio.Media.IS_MUSIC, 1)
        // Hidden from the library until the bytes are all there, so a half-written file is never
        // indexed as a song.
        put(MediaStore.MediaColumns.IS_PENDING, 1)
        if (year != null) put(MediaStore.MediaColumns.YEAR, year)
      }

    val uri = contentResolver.insert(collection, values) ?: error("The music library refused the file")
    try {
      val output =
        contentResolver.openOutputStream(uri, "w") ?: error("The music library file is not writable")
      output.use { copyExport(sourceFile, it) }
      contentResolver.update(
        uri,
        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
        null,
        null,
      )
    } catch (e: Exception) {
      runCatching { contentResolver.delete(uri, null, null) }
      throw e
    }
    return uri
  }

  /** Says the song is in the library, and opens it in a music app when the notice is tapped. */
  private fun notifySaved(songTitle: String, savedUri: Uri?) {
    if (savedUri == null) return
    val open =
      Intent(Intent.ACTION_VIEW)
        .setDataAndType(savedUri, "audio/mpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    val openIntent =
      PendingIntent.getActivity(
        this,
        savedUri.hashCode(),
        open,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val notification =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.download)
        .setContentTitle(getString(R.string.export_saved_title))
        .setContentText(songTitle)
        .setContentIntent(openIntent)
        .setAutoCancel(true)
        .build()
    // One notice for all of them: exporting a playlist updates it rather than filling the shade.
    runCatching { NotificationManagerCompat.from(this).notify(EXPORT_SAVED_ID, notification) }
  }

  private suspend fun copyExport(sourceFile: File, output: OutputStream) {
    sourceFile.inputStream().use { input ->
      val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
      while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read == -1) break
        output.write(buffer, 0, read)
      }
      output.flush()
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun finishExports() {
    serviceScope.launch(NonCancellable) {
      try {
        dataStore.edit { preferences ->
          if (exports.isIdle) {
            preferences.remove(ExportingSongIdsKey)
            preferences.remove(ExportProgressKey)
          }
        }
      } catch (e: Exception) {
        Timber.e(e, "Unable to clear export state")
      } finally {
        withContext(Dispatchers.Main.immediate) {
          if (exports.isIdle) stopSelf()
        }
      }
    }
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    exports.cancelAll()
    httpClient.dispatcher.cancelAll()
    stopSelf()
  }

  override fun onDestroy() {
    exports.cancelAll()
    httpClient.dispatcher.cancelAll()
    serviceScope.cancel()
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  private suspend fun addExportedSongId(songId: String) {
    dataStore.edit { preferences ->
      val current =
        preferences[ExportedSongIdsKey]
          .orEmpty()
          .split(',')
          .map { it.trim() }
          .filter { it.isNotBlank() }
      val updated = listOf(songId) + current.filterNot { it == songId }
      preferences[ExportedSongIdsKey] = updated.take(1000).joinToString(",")
    }
  }

  private suspend fun addExportingSongId(songId: String) {
    dataStore.edit { preferences ->
      val current =
        preferences[ExportingSongIdsKey]
          .orEmpty()
          .split(',')
          .map { it.trim() }
          .filter { it.isNotBlank() }
      val updated = listOf(songId) + current.filterNot { it == songId }
      preferences[ExportingSongIdsKey] = updated.take(1000).joinToString(",")
    }
  }

  private suspend fun removeExportingSongId(songId: String) {
    dataStore.edit { preferences ->
      val current =
        preferences[ExportingSongIdsKey]
          .orEmpty()
          .split(',')
          .map { it.trim() }
          .filter { it.isNotBlank() }
      preferences[ExportingSongIdsKey] = current.filterNot { it == songId }.joinToString(",")
    }
  }

  private suspend fun updateExportProgress(songId: String, percent: Int) {
    dataStore.edit { preferences ->
      val current =
        preferences[ExportProgressKey]
          .orEmpty()
          .split(',')
          .filter { it.isNotBlank() }
          .associate {
            val parts = it.split(':')
            parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
          }
          .toMutableMap()
      current[songId] = percent
      preferences[ExportProgressKey] = current.map { "${it.key}:${it.value}" }.joinToString(",")
    }
  }

  private suspend fun clearExportProgress(songId: String) {
    dataStore.edit { preferences ->
      val current =
        preferences[ExportProgressKey]
          .orEmpty()
          .split(',')
          .filter { it.isNotBlank() }
          .associate {
            val parts = it.split(':')
            parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
          }
          .toMutableMap()
      current.remove(songId)
      preferences[ExportProgressKey] = current.map { "${it.key}:${it.value}" }.joinToString(",")
    }
  }

  companion object {
    private const val CHANNEL_ID = "music_export"
    private const val NOTIFICATION_ID = 889
    private const val EXPORT_SAVED_ID = 890

    /** The folder inside the phone's music library that exported songs land in. */
    private const val MUSIC_FOLDER = "Sonari"
    private const val ACTION_CANCEL_ALL = "app.music.backend.sonari.CANCEL_EXPORTS"
    private const val EXTRA_SONG_ID = "extra_song_id"
    private const val EXTRA_SONG_TITLE = "extra_song_title"
    private const val EXTRA_SONG_ARTIST = "extra_song_artist"
    private const val EXTRA_SONG_ALBUM = "extra_song_album"
    private const val EXTRA_ARTWORK_URL = "extra_artwork_url"
    private const val EXTRA_TARGET_DIRECTORY_URI = "extra_target_directory_uri"

    fun cancelAll(context: Context) {
      context.startService(
        Intent(context, AudioExportService::class.java).setAction(ACTION_CANCEL_ALL)
      )
    }

    fun start(
      context: Context,
      songId: String,
      songTitle: String,
      songArtist: String,
      songAlbum: String,
      artworkUrl: String,
      targetDirectoryUri: String,
    ) {
      val intent =
        Intent(context, AudioExportService::class.java).apply {
          putExtra(EXTRA_SONG_ID, songId)
          putExtra(EXTRA_SONG_TITLE, songTitle)
          putExtra(EXTRA_SONG_ARTIST, songArtist)
          putExtra(EXTRA_SONG_ALBUM, songAlbum)
          putExtra(EXTRA_ARTWORK_URL, artworkUrl)
          putExtra(EXTRA_TARGET_DIRECTORY_URI, targetDirectoryUri)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    private fun sanitizeTitle(title: String): String =
      title.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim().ifBlank {
        "song_${System.currentTimeMillis()}"
      }

    private fun buildFfmpegArguments(
      inputPath: String,
      outputPath: String,
      title: String,
      artist: String,
      album: String,
      year: Int?,
      coverPath: String?,
    ): Array<String> {
      val args = mutableListOf("-y", "-i", inputPath)
      if (coverPath != null) {
        args.addAll(
          listOf(
            "-i",
            coverPath,
            "-map",
            "0:a",
            "-map",
            "1:v",
            "-c:v",
            "mjpeg",
            "-disposition:v",
            "attached_pic",
          )
        )
      }
      args.addAll(listOf("-c:a", "libmp3lame", "-b:a", "320k", "-id3v2_version", "3"))
      args.addAll(
        listOf(
          "-metadata",
          "title=$title",
          "-metadata",
          "artist=$artist",
          "-metadata",
          "album=$album",
        )
      )
      if (year != null) {
        args.addAll(listOf("-metadata", "date=$year", "-metadata", "year=$year"))
      }
      if (coverPath != null) {
        args.addAll(
          listOf("-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)")
        )
      }
      args.add(outputPath)
      return args.toTypedArray()
    }
  }
}
