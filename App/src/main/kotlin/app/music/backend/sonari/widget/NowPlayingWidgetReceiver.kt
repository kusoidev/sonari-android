package app.music.backend.sonari.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.music.backend.sonari.R
import app.music.backend.sonari.playback.MusicService
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.ExecutionException

class NowPlayingWidgetReceiver : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context, manager)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        update(context, manager)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(ACTION_PREVIOUS, ACTION_PLAY_PAUSE, ACTION_NEXT)) {
            val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, MusicService::class.java))).buildAsync()
            future.addListener({
                try {
                    val controller = future.get()
                    when (intent.action) {
                        ACTION_PREVIOUS -> controller.seekToPreviousMediaItem()
                        ACTION_PLAY_PAUSE -> if (controller.isPlaying) controller.pause() else controller.play()
                        ACTION_NEXT -> controller.seekToNextMediaItem()
                    }
                } catch (_: Exception) { }
                MediaController.releaseFuture(future)
                update(context, AppWidgetManager.getInstance(context))
            }, MoreExecutors.directExecutor())
        } else {
            super.onReceive(context, intent)
        }
    }

    private fun update(context: Context, manager: AppWidgetManager) {
        val ids = manager.getAppWidgetIds(ComponentName(context, NowPlayingWidgetReceiver::class.java))
        if (ids.isEmpty()) return
        val controllerFuture = MediaController.Builder(context, SessionToken(context, ComponentName(context, MusicService::class.java))).buildAsync()
        controllerFuture.addListener({
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing)
            try {
                val controller = controllerFuture.get()
                val metadata = controller.mediaMetadata
                views.setTextViewText(R.id.now_playing_title, metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.widget_now_playing_empty))
                views.setTextViewText(R.id.now_playing_artist, metadata.artist?.toString()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.widget_now_playing_artist_empty))
                metadata.artworkData?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { views.setImageViewBitmap(R.id.now_playing_art, it) } }
                metadata.artworkUri?.let { artwork ->
                    try { context.contentResolver.openInputStream(artwork)?.use { input -> BitmapFactory.decodeStream(input)?.let { views.setImageViewBitmap(R.id.now_playing_art, it) } } } catch (_: Exception) { }
                }
                views.setImageViewResource(R.id.now_playing_play_pause, if (controller.isPlaying) R.drawable.pause else R.drawable.ic_widget_play_low)
                views.setContentDescription(R.id.now_playing_play_pause, context.getString(if (controller.isPlaying) R.string.widget_now_playing_pause else R.string.widget_now_playing_play))
            } catch (_: ExecutionException) {
                views.setTextViewText(R.id.now_playing_title, context.getString(R.string.widget_now_playing_empty))
                views.setTextViewText(R.id.now_playing_artist, context.getString(R.string.widget_now_playing_artist_empty))
                views.setViewVisibility(R.id.now_playing_play_pause, View.VISIBLE)
            } catch (_: Exception) { }
              views.setOnClickPendingIntent(R.id.now_playing_play_pause, action(context, ACTION_PLAY_PAUSE, 2))
            ids.forEach { manager.updateAppWidget(it, views) }
            MediaController.releaseFuture(controllerFuture)
        }, MoreExecutors.directExecutor())
    }

    private fun action(context: Context, action: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode, Intent(context, NowPlayingWidgetReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        const val ACTION_PREFIX = "app.music.backend.sonari.widget.nowplaying."
        const val ACTION_PREVIOUS = ACTION_PREFIX + "PREVIOUS"
        const val ACTION_PLAY_PAUSE = ACTION_PREFIX + "PLAY_PAUSE"
        const val ACTION_NEXT = ACTION_PREFIX + "NEXT"
    }
}
