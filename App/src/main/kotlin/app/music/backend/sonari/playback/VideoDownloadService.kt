package app.music.backend.sonari.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import app.music.backend.sonari.R
import app.music.backend.sonari.innertube.YouTube
import app.music.backend.sonari.utils.InnerTubeXResolver
import app.music.backend.sonari.utils.PlayerClient
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Saves a video the user asked for to the phone's own movies folder.
 *
 * A video is only ever streamed otherwise: this is the one place a video is written to the device,
 * and only when the download is asked for by hand, at the quality that is playing.
 */
class VideoDownloadService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val httpClient by lazy {
    OkHttpClient.Builder()
      .proxy(YouTube.proxy)
      .addInterceptor { chain ->
        val request = chain.request()
        val host = request.url.host
        val isMediaHost =
          host.endsWith("googlevideo.com") ||
            host.endsWith("googleusercontent.com") ||
            host.endsWith("youtube.com") ||
            host.endsWith("ytimg.com")
        if (!isMediaHost) return@addInterceptor chain.proceed(request)

        val headers =
          InnerTubeXResolver.headersFor(request.url.toString())
            ?: PlayerClient.forStreamUrl(request.url.toString()).mediaHeaders()
        val builder = request.newBuilder()
        headers.forEach { (name, value) -> builder.header(name, value) }
        YouTube.cookie?.let { cookie -> builder.header("Cookie", cookie) }
        chain.proceed(builder.build())
      }
      .build()
  }

  override fun onCreate() {
    super.onCreate()
    getSystemService<NotificationManager>()
      ?.createNotificationChannel(
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.video_download_channel),
          NotificationManager.IMPORTANCE_LOW,
        )
      )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val videoId = intent?.getStringExtra(EXTRA_VIDEO_ID)
    val url = intent?.getStringExtra(EXTRA_URL)
    if (videoId.isNullOrBlank() || url.isNullOrBlank()) {
      Timber.w("Video download refused: videoId=%s url=%s", videoId, url)
      stopSelf(startId)
      return START_NOT_STICKY
    }
    val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { videoId }

    startForeground(NOTIFICATION_ID, progressNotification(title, 0))
    VideoDownloads.running(videoId, 0)

    scope.launch {
      try {
        val file =
          try {
            download(title, url, videoId)
          } catch (e: Exception) {
            // The stream the player resolved a while ago can be refused by the time the download
            // is asked for. One fresh resolution and a second attempt is what a manual retry does.
            val fresh =
              runCatching {
                  app.music.backend.sonari.podcast.PodcastVideoProvider.resolveVideoTracks(videoId)
                    .firstOrNull { it.isMuxed } ?: throw e
                }
                .getOrElse { throw e }
            Timber.w(e, "Video download refused once for %s; retrying with a fresh stream", videoId)
            download(title, fresh.videoUrl, videoId)
          }
        VideoDownloads.done(videoId)
        notifyDone(title, file)
      } catch (e: Exception) {
        Timber.e(e, "Video download failed for %s", videoId)
        val reason = reasonOf(e)
        VideoDownloads.failed(videoId, reason)
        // The reason goes into the notification instead of a bare "failed": a stream that has
        // expired, or a folder that refused, reads very differently.
        runCatching {
          NotificationManagerCompat.from(this@VideoDownloadService)
            .notify(
              NOTIFICATION_ID,
              NotificationCompat.Builder(this@VideoDownloadService, CHANNEL_ID)
                .setSmallIcon(R.drawable.download)
                .setContentTitle(getString(R.string.video_download_failed, reason))
                .setContentText(title)
                .setAutoCancel(true)
                .build(),
            )
        }
      } finally {
        withContext(Dispatchers.Main.immediate) { stopSelf() }
      }
    }
    return START_NOT_STICKY
  }

  /** The one line a user can act on, rather than the whole stack trace. */
  private fun reasonOf(e: Exception): String =
    (e.message ?: e.javaClass.simpleName).take(120)

  /** Writes the stream into `Movies/Sonari`, hidden from the gallery until it is whole. */
  private fun download(title: String, url: String, videoId: String): android.net.Uri {
    val name = safeFileName(title) + ".mp4"
    val request = Request.Builder().url(url).build()

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      val folder =
        File(getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir, FOLDER).apply {
          mkdirs()
        }
      httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("Video request answered ${response.code}")
        val body = response.body ?: error("The video had no body")
        File(folder, name).outputStream().use { output -> body.byteStream().copyTo(output) }
      }
      return android.net.Uri.fromFile(File(folder, name))
    }

    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val relativePath = "${Environment.DIRECTORY_MOVIES}/$FOLDER"
    runCatching {
      contentResolver.delete(
        collection,
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
        arrayOf("$relativePath/", name),
      )
    }
    val uri =
      contentResolver.insert(
        collection,
        ContentValues().apply {
          put(MediaStore.MediaColumns.DISPLAY_NAME, name)
          put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
          put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
          put(MediaStore.MediaColumns.IS_PENDING, 1)
        },
      ) ?: error("The movies folder refused the file")

    try {
      httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("Video request answered ${response.code}")
        val body = response.body ?: error("The video had no body")
        val total = body.contentLength().takeIf { it > 0 } ?: -1L
        var written = 0L
        var lastPercent = -1
        contentResolver.openOutputStream(uri, "w")?.use { output ->
          body.byteStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
              val read = input.read(buffer)
              if (read == -1) break
              output.write(buffer, 0, read)
              written += read
              if (total > 0) {
                val percent = ((written * 100) / total).toInt()
                if (percent >= lastPercent + 5) {
                  lastPercent = percent
                  VideoDownloads.running(videoId, percent)
                  notifyProgress(title, percent)
                }
              }
            }
          }
        } ?: error("The movies folder file is not writable")
      }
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

  private fun progressNotification(title: String, percent: Int): android.app.Notification =
    NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.download)
      .setContentTitle(getString(R.string.video_downloading))
      .setContentText(title)
      .setProgress(100, percent, percent <= 0)
      .setOngoing(true)
      .build()

  private fun notifyProgress(title: String, percent: Int) {
    runCatching {
      NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, progressNotification(title, percent))
    }
  }

  private fun notifyDone(title: String, uri: android.net.Uri) {
    val open =
      Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "video/mp4")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    val openIntent =
      PendingIntent.getActivity(
        this,
        uri.hashCode(),
        open,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    runCatching {
      NotificationManagerCompat.from(this)
        .notify(
          NOTIFICATION_ID,
          NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.download)
            .setContentTitle(getString(R.string.video_downloaded))
            .setContentText(title)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build(),
        )
    }
  }

  private fun safeFileName(title: String): String =
    title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").replace(Regex("\\s+"), " ").trim()
      .ifBlank { "video_${System.currentTimeMillis()}" }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "video_download"
    private const val NOTIFICATION_ID = 891
    private const val FOLDER = "Sonari"
    private const val EXTRA_VIDEO_ID = "extra_video_id"
    private const val EXTRA_TITLE = "extra_title"
    private const val EXTRA_URL = "extra_url"

    fun start(context: Context, videoId: String, title: String, url: String) {
      val intent =
        Intent(context, VideoDownloadService::class.java).apply {
          putExtra(EXTRA_VIDEO_ID, videoId)
          putExtra(EXTRA_TITLE, title)
          putExtra(EXTRA_URL, url)
        }
      ContextCompat.startForegroundService(context, intent)
    }
  }
}
