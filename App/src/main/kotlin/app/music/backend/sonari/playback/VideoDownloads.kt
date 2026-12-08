package app.music.backend.sonari.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the one video download is doing, watched by the video's own screen.
 *
 * A download used to be invisible unless the notification shade was open: the icon dimmed and that
 * was all. This is read straight off the screen, so progress, done and failed all show where the
 * button is.
 */
sealed interface VideoDownloadStatus {
  val videoId: String

  /** Asked for, before the service has reported anything: the ring has something to show. */
  data class Waiting(override val videoId: String) : VideoDownloadStatus

  data class Running(override val videoId: String, val percent: Int) : VideoDownloadStatus

  data class Done(override val videoId: String) : VideoDownloadStatus

  data class Failed(override val videoId: String, val reason: String) : VideoDownloadStatus
}

object VideoDownloads {
  var status by mutableStateOf<VideoDownloadStatus?>(null)
    private set

  fun waiting(videoId: String) {
    status = VideoDownloadStatus.Waiting(videoId)
  }

  fun running(videoId: String, percent: Int) {
    status = VideoDownloadStatus.Running(videoId, percent)
  }

  fun done(videoId: String) {
    status = VideoDownloadStatus.Done(videoId)
  }

  fun failed(videoId: String, reason: String) {
    status = VideoDownloadStatus.Failed(videoId, reason)
  }

  /** The screen clears it once it has shown the toast, so the state does not stick around. */
  fun clear() {
    status = null
  }
}
