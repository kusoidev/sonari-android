package app.music.backend.sonari.ui.player

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import app.music.backend.sonari.LocalPlayerAwareWindowInsets
import app.music.backend.sonari.LocalPlayerConnection
import app.music.backend.sonari.ui.component.BottomSheetState
import app.music.backend.sonari.R
import kotlinx.coroutines.flow.collectLatest

/**
 * Holds the video player so it can outlive the fullscreen screen it was opened in.
 *
 * Leaving the video does not stop it: it keeps playing in a small window above the
 * navigation bar, the way the player of YouTube does. The window itself is
 * [VideoMiniPlayerHost]; closing it, or the video ending, is the only way the video stops
 * from here. Playing a song closes it as well, so two things are never heard at once.
 */
object VideoPlayerBus {
  var videoId by mutableStateOf<String?>(null)
    private set
  var title by mutableStateOf("")
    private set
  var author by mutableStateOf("")
    private set
  var minimized by mutableStateOf(false)
    private set

  /** The tracks resolved for the video, kept so the quality menu and the download survive a leave. */
  var tracks by mutableStateOf<List<app.music.backend.sonari.podcast.VideoTrackOption>>(emptyList())
  var selectedTrack by mutableStateOf<app.music.backend.sonari.podcast.VideoTrackOption?>(null)

  /** FIT or FILL: chosen once on the fullscreen screen, kept for every video after it. */
  var resizeZoom by mutableStateOf(false)

  /** Where the user dragged the window to, from where it would sit otherwise. */
  var dragX by mutableStateOf(0.dp)
  var dragY by mutableStateOf(0.dp)

  private var _player: ExoPlayer? = null

  /** The one player a video plays on, made on first use with the app's own context. */
  fun player(context: Context): ExoPlayer =
    _player ?: ExoPlayer.Builder(context.applicationContext).build().also { _player = it }

  /** Whether this video is already the one held here, so the screen does not load it again. */
  fun isPlayingVideo(id: String): Boolean = videoId == id && _player != null

  fun open(context: Context, id: String, videoTitle: String, videoAuthor: String) {
    videoId = id
    title = videoTitle
    author = videoAuthor
    minimized = false
    player(context)
  }

  /** Back on the fullscreen screen after leaving it: the small window is gone. */
  fun restore() {
    minimized = false
  }

  fun minimize() {
    minimized = true
  }

  /** The window's close button, or the video ending: the player is given up entirely. */
  fun close() {
    _player?.let { player ->
      player.stop()
      player.release()
    }
    _player = null
    videoId = null
    title = ""
    author = ""
    tracks = emptyList()
    selectedTrack = null
    minimized = false
  }
}

/**
 * The small window a video keeps playing in after the fullscreen screen is left, above the
 * audio player. A picture with the controls over it, the title beneath. Tapping the picture
 * opens the video again. Its bottom rides the audio player's own position, so it moves with
 * the bar underneath instead of sitting at a fixed height.
 */
@Composable
fun VideoMiniPlayerHost(
  navController: NavController,
  currentRoute: String?,
  playerState: BottomSheetState,
  modifier: Modifier = Modifier,
) {
  val videoId = VideoPlayerBus.videoId
  if (videoId == null || !VideoPlayerBus.minimized) return
  // Fullscreen video is on: the window would only stand behind it.
  if (currentRoute == "podcast_video" || currentRoute?.startsWith("video/") == true) return

  val context = LocalContext.current
  val player = VideoPlayerBus.player(context)
  var isPlaying by remember { mutableStateOf(player.isPlaying) }

  DisposableEffect(player) {
    val listener =
      object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
          isPlaying = playing
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
          // The video finished in its window: it goes away like YouTube's does.
          if (playbackState == Player.STATE_ENDED) VideoPlayerBus.close()
        }
      }
    player.addListener(listener)
    onDispose { player.removeListener(listener) }
  }

  // A song that starts playing takes the sound back: the window closes, the video with it.
  val playerConnection = LocalPlayerConnection.current
  LaunchedEffect(playerConnection) {
    playerConnection?.isPlaying?.collectLatest { playing ->
      if (playing && VideoPlayerBus.minimized) VideoPlayerBus.close()
    }
  }

  val screenW = LocalConfiguration.current.screenWidthDp.dp
  val screenH = LocalConfiguration.current.screenHeightDp.dp
  val windowH = 216.dp * 9f / 16f + 28.dp

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = Color(0xFF101010),
    tonalElevation = 6.dp,
    shadowElevation = 6.dp,
    modifier =
      modifier
        .padding(
          bottom =
            with(LocalDensity.current) {
              androidx.compose.foundation.layout.WindowInsets.systemBars
                .getBottom(this)
                .toDp()
            } + playerState.value + 8.dp
        )
        .offset(x = VideoPlayerBus.dragX, y = VideoPlayerBus.dragY)
        .pointerInput(screenW, screenH) {
          // Drag the window wherever it suits the user; the position is kept for this session.
          detectDragGestures { change, dragAmount ->
            change.consume()
            VideoPlayerBus.dragX =
              (VideoPlayerBus.dragX + dragAmount.x.toDp()).coerceIn(
                -(screenW - 216.dp - 24.dp),
                12.dp,
              )
            VideoPlayerBus.dragY =
              (VideoPlayerBus.dragY + dragAmount.y.toDp()).coerceIn(
                -(screenH - windowH - 120.dp),
                120.dp,
              )
          }
        }
        .width(216.dp),
  ) {
    Column {
      Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
        AndroidView(
          factory = { viewContext ->
            PlayerView(viewContext).apply {
              useController = false
              resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
              setShutterBackgroundColor(android.graphics.Color.BLACK)
              this.player = player
            }
          },
          update = { it.player = player },
          modifier = Modifier.fillMaxSize(),
        )
        // Tapping the picture opens the video again
        Box(
          modifier =
            Modifier.fillMaxSize().clickable(
              indication = null,
              interactionSource = remember { MutableInteractionSource() },
            ) {
              navController.navigate("video/$videoId") { launchSingleTop = true }
            }
        )
        Row(
          modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          MiniControl(
            icon = if (isPlaying) R.drawable.pause else R.drawable.play,
            onClick = { if (player.isPlaying) player.pause() else player.play() },
          )
          MiniControl(icon = R.drawable.close, onClick = { VideoPlayerBus.close() })
        }
      }
      Text(
        text = VideoPlayerBus.title,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
          Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).basicMarquee(),
      )
    }
  }
}

/**
 * One of the two small buttons on the right of the strip.
 *
 * A plain box rather than an [IconButton]: that one keeps a touch target of its own and
 * draws its background at that size, which is far too large for a strip this thin.
 */
@Composable
private fun MiniControl(icon: Int, onClick: () -> Unit) {
  Box(
    modifier =
      Modifier.size(20.dp)
        .clip(CircleShape)
        .background(Color.Black.copy(alpha = 0.5f))
        .clickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = null,
          onClick = onClick,
        ),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      painter = painterResource(icon),
      contentDescription = null,
      tint = Color.White,
      modifier = Modifier.size(10.dp),
    )
  }
}
