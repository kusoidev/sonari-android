package app.music.backend.sonari.ui.screens.library

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import app.music.backend.sonari.LocalDatabase
import app.music.backend.sonari.LocalPlayerAwareWindowInsets
import app.music.backend.sonari.LocalPlayerConnection
import app.music.backend.sonari.R
import app.music.backend.sonari.innertube.models.WatchEndpoint
import app.music.backend.sonari.models.toMediaMetadata
import app.music.backend.sonari.playback.queues.YouTubeQueue
import app.music.backend.sonari.ui.component.ChipsRow
import app.music.backend.sonari.ui.component.EmptyPlaceholder
import app.music.backend.sonari.ui.component.SongListItem
import app.music.backend.sonari.ui.component.LocalMenuState
import app.music.backend.sonari.ui.menu.SongMenu
import app.music.backend.sonari.utils.listItemShape
import app.music.backend.sonari.utils.rememberPreference
import app.music.backend.sonari.viewmodels.LibraryVideosViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which slice of the videos the list is showing, the way the songs screen has its own filters. */
enum class VideoFilter { ALL, DOWNLOADED }

/**
 * The videos in the library, apart from the songs.
 *
 * A video played in this app is a song with a picture, so it is kept out of the song lists and the
 * playlists that hold songs — it is added to one only when someone puts it there on purpose. The
 * header is the songs screen's own shape: the filter chip that closes back to the library, the
 * sub-filters next to it, and the list starting under the top bar rather than over it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryVideosScreen(
  navController: NavController,
  onBack: () -> Unit,
  viewModel: LibraryVideosViewModel = hiltViewModel(),
) {
  val videos by viewModel.videos.collectAsState(initial = emptyList())
  val playerConnection = LocalPlayerConnection.current ?: return
  val menuState = LocalMenuState.current
  val database = LocalDatabase.current
  val context = LocalContext.current
  val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
  val isPlaying by playerConnection.isPlaying.collectAsState()
  val playVideosAsSongs by
    rememberPreference(app.music.backend.sonari.constants.PlayVideosAsSongsKey, defaultValue = true)

  var filter by remember { mutableStateOf(VideoFilter.ALL) }
  // Opening the chip queries again, so a download finished a moment ago shows up.
  val downloadedFiles = rememberDownloadedVideoFiles(key = filter)

  val lazyListState = rememberLazyListState()
  val listInsets = LocalPlayerAwareWindowInsets.current.asPaddingValues()

  Column(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.padding(top = listInsets.calculateTopPadding())) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(12.dp))
        FilterChip(
          label = { Text(stringResource(R.string.filter_videos)) },
          selected = true,
          colors =
            FilterChipDefaults.filterChipColors(
              containerColor = MaterialTheme.colorScheme.surface
            ),
          onClick = onBack,
          shape = RoundedCornerShape(16.dp),
          leadingIcon = {
            Icon(painter = painterResource(R.drawable.close), contentDescription = "")
          },
          modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
        ChipsRow(
          chips =
            listOf(
              VideoFilter.ALL to stringResource(R.string.videos_all),
              VideoFilter.DOWNLOADED to stringResource(R.string.videos_downloaded),
            ),
          currentValue = filter,
          onValueUpdate = { filter = it },
          modifier = Modifier.weight(1f),
        )
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 16.dp),
      ) {
        Spacer(Modifier.weight(1f))
        Text(
          text =
            if (filter == VideoFilter.DOWNLOADED) {
              stringResource(R.string.videos_count, downloadedFiles.size)
            } else {
              stringResource(R.string.videos_count, videos.size)
            },
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.secondary,
        )
      }
    }

    Box(
      modifier =
        Modifier.fillMaxWidth()
          .weight(1f)
          .clipToBounds(),
    ) {
      when (filter) {
        VideoFilter.DOWNLOADED -> {
          if (downloadedFiles.isEmpty()) {
            EmptyPlaceholder(
              icon = R.drawable.download,
              text = stringResource(R.string.no_downloaded_videos),
            )
          } else {
            LazyColumn(
              state = lazyListState,
              contentPadding =
                androidx.compose.foundation.layout.WindowInsets.systemBars
                  .only(WindowInsetsSides.Bottom)
                  .asPaddingValues(),
              modifier = Modifier.fillMaxSize(),
            ) {
              itemsIndexed(items = downloadedFiles, key = { _, file -> file.uri }) { _, file ->
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  modifier =
                    Modifier.fillMaxWidth()
                      .combinedClickable(
                        onClick = {
                          runCatching {
                              context.startActivity(
                                Intent(Intent.ACTION_VIEW)
                                  .setDataAndType(file.uri, "video/mp4")
                                  .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                              )
                            }
                            .onFailure {
                              android.widget.Toast
                                .makeText(
                                  context,
                                  R.string.cannot_open_video,
                                  android.widget.Toast.LENGTH_SHORT,
                                )
                                .show()
                            }
                        },
                      )
                      .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                  VideoThumbnail(
                    uri = file.uri,
                    modifier =
                      Modifier.padding(end = 12.dp)
                        .size(96.dp, 54.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = file.name.removeSuffix(".mp4"),
                      style = MaterialTheme.typography.bodyLarge,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                      text = "%.1f MB".format(file.bytes / 1_000_000f),
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }
        VideoFilter.ALL -> {
          if (videos.isEmpty()) {
            EmptyPlaceholder(
              icon = R.drawable.ic_smart_display,
              text = stringResource(R.string.no_videos_found),
            )
          } else {
            LazyColumn(
              state = lazyListState,
              contentPadding =
                androidx.compose.foundation.layout.WindowInsets.systemBars
                  .only(WindowInsetsSides.Bottom)
                  .asPaddingValues(),
              modifier = Modifier.fillMaxSize(),
            ) {
              itemsIndexed(items = videos, key = { _, item -> item.song.id }) { index, video ->
                SongListItem(
                  song = video,
                  isActive = video.id == mediaMetadata?.id,
                  isPlaying = isPlaying,
                  showDownloadIcon = false,
                  shape = listItemShape(index, videos.size),
                  trailingContent = {
                    IconButton(
                      onClick = {
                        menuState.show {
                          SongMenu(
                            originalSong = video,
                            navController = navController,
                            onDismiss = menuState::dismiss,
                          )
                        }
                      },
                    ) {
                      Icon(painter = painterResource(R.drawable.more_vert), contentDescription = null)
                    }
                  },
                  modifier =
                    Modifier.fillMaxWidth()
                      .combinedClickable(
                        onClick = {
                          if (video.id == mediaMetadata?.id) {
                            // The video already playing is opened again for its picture; a song
                            // resumes. Off, the video plays as a song alone.
                            if (playVideosAsSongs) {
                              navController.navigate("video/${video.id}")
                            } else {
                              playerConnection.togglePlayPause()
                            }
                          } else {
                            playerConnection.playQueue(
                              YouTubeQueue(
                                WatchEndpoint(videoId = video.id),
                                video.toMediaMetadata(),
                              )
                            )
                            if (playVideosAsSongs) {
                              navController.navigate("video/${video.id}")
                            }
                          }
                        },
                        onLongClick = {
                          menuState.show {
                            SongMenu(
                              originalSong = video,
                              navController = navController,
                              onDismiss = menuState::dismiss,
                            )
                          }
                        },
                      ),
                )
              }
            }
          }
        }
      }
    }
  }
}

/** One file the video download has saved, straight out of `Movies/Sonari`. */
data class DownloadedVideoFile(val name: String, val uri: Uri, val bytes: Long)

/**
 * The picture of a saved video file, the way YouTube's own download list shows one.
 *
 * The frame is read straight out of the file with the system's own thumbnail loader; the little
 * display icon stands in until it arrives, so the row is never blank.
 */
@Composable
fun VideoThumbnail(uri: Uri, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  var bitmap by remember(uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
  LaunchedEffect(uri) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      bitmap =
        withContext(Dispatchers.IO) {
          runCatching {
              context.contentResolver.loadThumbnail(uri, android.util.Size(320, 180), null)
            }
            .getOrNull()
        }
    }
  }
  Box(modifier = modifier) {
    val frame = bitmap
    if (frame != null) {
      androidx.compose.foundation.Image(
        bitmap = frame.asImageBitmap(),
        contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      Icon(
        painter = painterResource(R.drawable.ic_smart_display),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.align(Alignment.Center).size(24.dp),
      )
    }
  }
}

/**
 * The downloaded video files, read out of MediaStore every time [key] changes.
 *
 * The download writes into `Movies/Sonari`, so that relative path is the whole filter; anything
 * found there is one of these files. Below Android 10 the folder is the app's private one and
 * MediaStore does not index it, so nothing is listed.
 */
@Composable
fun rememberDownloadedVideoFiles(key: Any? = Unit): List<DownloadedVideoFile> {
  val context = LocalContext.current
  var files by remember { mutableStateOf<List<DownloadedVideoFile>>(emptyList()) }
  LaunchedEffect(key) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@LaunchedEffect
    files =
      withContext(Dispatchers.IO) {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val found = mutableListOf<DownloadedVideoFile>()
        runCatching {
          context.contentResolver
            .query(
              collection,
              arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
              ),
              "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING}=0",
              arrayOf("Movies/Sonari%"),
              "${MediaStore.MediaColumns.DISPLAY_NAME} ASC",
            )
            ?.use { cursor ->
              val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
              val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
              val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
              while (cursor.moveToNext()) {
                found +=
                  DownloadedVideoFile(
                    name = cursor.getString(nameCol).orEmpty(),
                    uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol)),
                    bytes = cursor.getLong(sizeCol),
                  )
              }
            }
        }
        found
      }
  }
  return files
}