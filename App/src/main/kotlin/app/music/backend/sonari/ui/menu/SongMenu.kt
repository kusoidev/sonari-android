package app.music.backend.sonari.ui.menu

import android.content.Intent
import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.music.backend.sonari.generate.trackKeyOf
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import app.music.backend.sonari.innertube.YouTube
import app.music.backend.sonari.LocalDatabase
import app.music.backend.sonari.LocalDownloadUtil
import app.music.backend.sonari.LocalListenTogetherManager
import app.music.backend.sonari.LocalPlayerConnection
import app.music.backend.sonari.LocalSyncUtils
import app.music.backend.sonari.R
import app.music.backend.sonari.constants.EnableExportAsMp3Key
import app.music.backend.sonari.constants.ExportDirectoryUriKey
import app.music.backend.sonari.constants.ExportedSongIdsKey
import app.music.backend.sonari.constants.ExportingSongIdsKey
import app.music.backend.sonari.constants.ListItemHeight
import app.music.backend.sonari.constants.ListThumbnailSize
import app.music.backend.sonari.db.entities.ArtistEntity
import app.music.backend.sonari.db.entities.Event
import app.music.backend.sonari.db.entities.PlaylistSong
import app.music.backend.sonari.db.entities.Song
import app.music.backend.sonari.db.entities.SpeedDialItem
import app.music.backend.sonari.extensions.toMediaItem
import app.music.backend.sonari.models.toMediaMetadata
import app.music.backend.sonari.playback.DeletedSongs
import app.music.backend.sonari.playback.ExoDownloadService
import app.music.backend.sonari.playback.MusicService
import app.music.backend.sonari.playback.queues.YouTubeQueue
import app.music.backend.sonari.ui.component.DefaultDialog
import app.music.backend.sonari.ui.component.HeartBurstIcon
import app.music.backend.sonari.ui.component.ListDialog
import app.music.backend.sonari.ui.component.LocalBottomSheetPageState
import app.music.backend.sonari.ui.component.Material3MenuGroup
import app.music.backend.sonari.ui.component.Material3MenuItemData
import app.music.backend.sonari.ui.component.NewAction
import app.music.backend.sonari.ui.component.NewActionGrid
import app.music.backend.sonari.ui.component.SongListItem
import app.music.backend.sonari.ui.component.TextFieldDialog
import app.music.backend.sonari.ui.utils.ShowMediaInfo
import app.music.backend.sonari.utils.rememberPreference
import app.music.backend.sonari.viewmodels.CachePlaylistViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SongMenu(
  originalSong: Song,
  event: Event? = null,
  navController: NavController,
  playlistSong: PlaylistSong? = null,
  playlistBrowseId: String? = null,
  onDismiss: () -> Unit,
  isFromCache: Boolean = false,
) {
  val context = LocalContext.current
  val database = LocalDatabase.current
  val playerConnection = LocalPlayerConnection.current ?: return
  val downloadUtil = LocalDownloadUtil.current
  val songState = database.song(originalSong.id).collectAsState(initial = originalSong)
  val song = songState.value ?: originalSong
  val download by downloadUtil.getDownload(originalSong.id).collectAsState(initial = null)
  val coroutineScope = rememberCoroutineScope()
  val syncUtils = LocalSyncUtils.current
  val listenTogetherManager = LocalListenTogetherManager.current
  val scope = rememberCoroutineScope()

  val (enableExportAsMp3) = rememberPreference(key = EnableExportAsMp3Key, defaultValue = true)
  val (exportDirectoryUri) = rememberPreference(key = ExportDirectoryUriKey, defaultValue = "")
  val (exportingSongIds) = rememberPreference(key = ExportingSongIdsKey, defaultValue = "")
  val (exportedSongIds) = rememberPreference(key = ExportedSongIdsKey, defaultValue = "")
  val (exportProgressRaw) =
    rememberPreference(key = app.music.backend.sonari.constants.ExportProgressKey, defaultValue = "")

  val isExporting =
    remember(exportingSongIds, song.id) { exportingSongIds.split(",").contains(song.id) }
  val isExported =
    remember(exportedSongIds, song.id) { exportedSongIds.split(",").contains(song.id) }

  val isExcludedFromRecommendations by produceState(initialValue = false, song.id) {
    val trackKey = trackKeyOf(song.song.title, song.artists.joinToString(", ") { it.name })
    value = withContext(Dispatchers.IO) {
      database.recommendationExclusionDao.isExcluded(trackKey)
    }
  }

  var showReExportDialog by
    androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  if (showReExportDialog) {
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { showReExportDialog = false },
      title = { androidx.compose.material3.Text("Re-export") },
      text = { androidx.compose.material3.Text("Wanna re-export it again?") },
      confirmButton = {
        androidx.compose.material3.Button(
          onClick = {
            showReExportDialog = false
            onDismiss()
            app.music.backend.sonari.playback.AudioExportService.start(
              context = context,
              songId = song.id,
              songTitle = song.song.title,
              songArtist = song.artists.joinToString(", ") { it.name },
              songAlbum = song.song.albumName ?: "",
              artworkUrl = song.thumbnailUrl ?: "",
              targetDirectoryUri = exportDirectoryUri
            )
          }
        ) {
          androidx.compose.material3.Text("Yes")
        }
      },
      dismissButton = {
        androidx.compose.material3.OutlinedButton(onClick = { showReExportDialog = false }) {
          androidx.compose.material3.Text("No")
        }
      }
    )
  }
  val exportProgress =
    remember(exportProgressRaw, song.id) {
      exportProgressRaw
        .split(",")
        .find { it.startsWith("${song.id}:") }
        ?.substringAfter(":")
        ?.toIntOrNull()
    }

  var refetchIconDegree by remember { mutableFloatStateOf(0f) }

  val cacheViewModel = hiltViewModel<CachePlaylistViewModel>()

  val rotationAnimation by
    animateFloatAsState(
      targetValue = refetchIconDegree,
      animationSpec = tween(durationMillis = 800),
      label = "",
    )

  val isPinned by database.speedDialDao.isPinned(song.id).collectAsState(initial = false)

  val orderedArtists by
    produceState(initialValue = emptyList<ArtistEntity>(), song) {
      withContext(Dispatchers.IO) {
        val artistMaps = database.songArtistMap(song.id).sortedBy { it.position }
        val sorted =
          artistMaps.mapNotNull { map -> song.artists.firstOrNull { it.id == map.artistId } }
        value = sorted
      }
    }

  var showEditDialog by rememberSaveable { mutableStateOf(false) }

  var showDeleteSongDialog by rememberSaveable { mutableStateOf(false) }

  val TextFieldValueSaver: Saver<TextFieldValue, *> =
    Saver(save = { it.text }, restore = { text -> TextFieldValue(text, TextRange(text.length)) })

  var titleField by
    rememberSaveable(stateSaver = TextFieldValueSaver) {
      mutableStateOf(TextFieldValue(song.song.title))
    }

  var artistField by
    rememberSaveable(stateSaver = TextFieldValueSaver) {
      mutableStateOf(TextFieldValue(song.artists.firstOrNull()?.name.orEmpty()))
    }

  if (showEditDialog) {
    TextFieldDialog(
      icon = { Icon(painter = painterResource(R.drawable.edit), contentDescription = null) },
      title = { Text(text = stringResource(R.string.edit_song)) },
      textFields =
        listOf(
          stringResource(R.string.song_title) to titleField,
          stringResource(R.string.artist_name) to artistField
        ),
      onTextFieldsChange = { index, newValue ->
        if (index == 0) titleField = newValue else artistField = newValue
      },
      onDoneMultiple = { values ->
        val newTitle = values[0]
        val newArtist = values[1]

        coroutineScope.launch {
          database.query {
            update(song.song.copy(title = newTitle))
            val artist = song.artists.firstOrNull()
            if (artist != null) {
              update(artist.copy(name = newArtist))
            }
          }

          showEditDialog = false
          onDismiss()
        }
      },
      onDismiss = { showEditDialog = false }
    )
  }

  if (showDeleteSongDialog) {
    DefaultDialog(
      onDismiss = { showDeleteSongDialog = false },
      icon = { Icon(painter = painterResource(R.drawable.delete), contentDescription = null) },
      title = { Text(text = stringResource(R.string.delete)) },
      content = {
        Text(
          text = stringResource(R.string.delete_song_confirm, song.song.title),
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.padding(horizontal = 18.dp),
        )
      },
      buttons = {
        TextButton(onClick = { showDeleteSongDialog = false }) {
          Text(text = stringResource(android.R.string.cancel))
        }
        TextButton(
          onClick = {
            showDeleteSongDialog = false
            onDismiss()
            coroutineScope.launch(Dispatchers.IO) {
              // The song and the mark that keeps it out go in one transaction, before anything
              // re-syncs the library from the download index and could put it back.
              database.query { deleteSongPermanently(song.id) }
              // The download goes with the song: an index entry left behind is what put a
              // deleted song back into the library in the first place.
              downloadUtil.removeDownload(song.id)
              runCatching {
                context.startService(
                  Intent(context, MusicService::class.java).apply {
                    action = "app.music.backend.sonari.ACTION_CLEAR_SONG_CACHE"
                    putExtra("songId", song.id)
                  }
                )
              }
              withContext(Dispatchers.Main) {
                val player = playerConnection.player
                for (index in player.mediaItemCount - 1 downTo 0) {
                  if (player.getMediaItemAt(index).mediaId == song.id) {
                    player.removeMediaItem(index)
                  }
                }
              }
            }
            Toast.makeText(context, R.string.deleted_song, Toast.LENGTH_SHORT).show()
          }
        ) {
          Text(text = stringResource(R.string.delete))
        }
      },
    )
  }

  var showChoosePlaylistDialog by rememberSaveable { mutableStateOf(false) }

  var showErrorPlaylistAddDialog by rememberSaveable { mutableStateOf(false) }

  AddToPlaylistDialog(
    isVisible = showChoosePlaylistDialog,
    onGetSong = { playlist ->
      coroutineScope.launch(Dispatchers.IO) {
        playlist.playlist.browseId?.let { browseId -> YouTube.addToPlaylist(browseId, song.id) }
      }
      listOf(song.id)
    },
    onDismiss = { showChoosePlaylistDialog = false },
  )

  if (showErrorPlaylistAddDialog) {
    ListDialog(
      onDismiss = {
        showErrorPlaylistAddDialog = false
        onDismiss()
      },
    ) {
      item {
        ListItem(
          headlineContent = { Text(text = stringResource(R.string.already_in_playlist)) },
          leadingContent = {
            Image(
              painter = painterResource(R.drawable.close),
              contentDescription = null,
              colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onBackground),
              modifier = Modifier.size(ListThumbnailSize),
            )
          },
          modifier = Modifier.clickable { showErrorPlaylistAddDialog = false },
        )
      }

      items(listOf(song)) { song -> SongListItem(song = song) }
    }
  }

  var showSelectArtistDialog by rememberSaveable { mutableStateOf(false) }

  val ringtoneViewModel = app.music.backend.sonari.LocalRingtoneViewModel.current

  if (showSelectArtistDialog) {
    ListDialog(
      onDismiss = { showSelectArtistDialog = false },
    ) {
      items(
        items = song.artists.distinctBy { it.id },
        key = { it.id },
      ) { artist ->
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier =
            Modifier.height(ListItemHeight)
              .clickable {
                navController.navigate("artist/${artist.id}")
                showSelectArtistDialog = false
                onDismiss()
              }
              .padding(horizontal = 12.dp),
        ) {
          Box(
            modifier = Modifier.padding(8.dp),
            contentAlignment = Alignment.Center,
          ) {
            AsyncImage(
              model = artist.thumbnailUrl,
              contentDescription = null,
              modifier = Modifier.size(ListThumbnailSize).clip(CircleShape),
            )
          }
          Text(
            text = artist.name,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
          )
        }
      }
    }
  }

  SongListItem(
    song = song,
    badges = {},
    shape = MaterialTheme.shapes.large,
    color = androidx.compose.ui.graphics.Color.Transparent,
    trailingContent = {
      IconButton(
        onClick = {
          val s = song.song.toggleLike()
          database.query { update(s) }
          syncUtils.likeSong(s)
        },
      ) {
        HeartBurstIcon(isLiked = song.song.liked, iconSize = 24.dp)
      }
    },
  )

  Spacer(modifier = Modifier.height(12.dp))

  val bottomSheetPageState = LocalBottomSheetPageState.current
  val configuration = LocalConfiguration.current
  val isPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT

  val isGuest = listenTogetherManager?.isGuestPlaybackRestricted == true

  LazyColumn(
    contentPadding =
      PaddingValues(
        start = 0.dp,
        top = 0.dp,
        end = 0.dp,
        bottom = 8.dp + WindowInsets.systemBars.asPaddingValues().calculateBottomPadding(),
      ),
  ) {
    item {
      NewActionGrid(
        actions =
          listOfNotNull(
            if (!isGuest && !song.song.isLocal) {
              NewAction(
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.radio),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                },
                text = stringResource(R.string.start_radio),
                onClick = {
                  onDismiss()
                  playerConnection.playQueue(YouTubeQueue.radio(song.toMediaMetadata()))
                }
              )
            } else null,
            NewAction(
              icon = {
                Icon(
                  painter = painterResource(R.drawable.playlist_add),
                  contentDescription = null,
                  modifier = Modifier.size(28.dp),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
              },
              text = stringResource(R.string.add_to_an_playlist),
              onClick = { showChoosePlaylistDialog = true }
            )
          ),
        columns = 3,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 16.dp)
      )
    }
    item {
      Material3MenuGroup(
        items =
          listOfNotNull(
            if (listenTogetherManager != null && listenTogetherManager.isGuestPlaybackRestricted) {
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.suggest_to_host)) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.queue_music),
                    contentDescription = null,
                  )
                },
                onClick = {
                  val durationMs =
                    if (song.song.duration > 0) song.song.duration.toLong() * 1000 else 180000L
                  val trackInfo =
                    app.music.backend.sonari.listentogether.TrackInfo(
                      id = song.id,
                      title = song.song.title,
                      artist = orderedArtists.joinToString(", ") { it.name },
                      album = song.song.albumName,
                      duration = durationMs,
                      thumbnail = song.thumbnailUrl
                    )
                  listenTogetherManager.suggestTrack(trackInfo)
                  onDismiss()
                }
              )
            } else null,
            if (song.song.isLocal) {
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.tag_edit_entry)) },
                description = { Text(text = stringResource(R.string.tag_edit_entry_desc)) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.edit),
                    contentDescription = null,
                  )
                },
                onClick = {
                  onDismiss()
                  navController.navigate("tag_editor/${android.net.Uri.encode(song.id)}")
                }
              )
            } else null,
            Material3MenuItemData(
              title = { Text(text = stringResource(R.string.edit)) },
              description = { Text(text = stringResource(R.string.edit_song)) },
              icon = {
                Icon(
                  painter = painterResource(R.drawable.edit),
                  contentDescription = null,
                )
              },
              onClick = { showEditDialog = true }
            ),
            if (!isGuest) {
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.play_next)) },
                description = { Text(text = stringResource(R.string.play_next_desc)) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.playlist_play),
                    contentDescription = null,
                  )
                },
                onClick = {
                  onDismiss()
                  playerConnection.playNext(song.toMediaItem())
                }
              )
            } else null,
            if (!isGuest) {
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.add_to_queue)) },
                description = { Text(text = stringResource(R.string.add_to_queue_desc)) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.queue_music),
                    contentDescription = null,
                  )
                },
                onClick = {
                  onDismiss()
                  playerConnection.addToQueue(song.toMediaItem())
                }
              )
            } else null
          )
      )
    }

    item { Spacer(modifier = Modifier.height(12.dp)) }

    item {
      Material3MenuGroup(
        items =
          buildList {
            add(
              Material3MenuItemData(
                title = {
                  Text(text = if (isPinned) "Unpin from Speed dial" else "Pin to Speed dial")
                },
                icon = {
                  Icon(
                    painter = painterResource(if (isPinned) R.drawable.remove else R.drawable.add),
                    contentDescription = null,
                  )
                },
                onClick = {
                  coroutineScope.launch(Dispatchers.IO) {
                    if (isPinned) {
                      database.speedDialDao.delete(song.id)
                    } else {
                      database.speedDialDao.insert(
                        SpeedDialItem(
                          id = song.id,
                          title = song.song.title,
                          subtitle = song.artists.joinToString(", ") { it.name },
                          thumbnailUrl = song.thumbnailUrl,
                          type = "SONG",
                          explicit = song.song.explicit
                        )
                      )
                    }
                  }
                  onDismiss()
                }
              )
            )

            add(
              Material3MenuItemData(
                title = {
                  Text(
                    text =
                      stringResource(
                        if (song.song.inLibrary == null) R.string.add_to_library
                        else R.string.remove_from_library
                      )
                  )
                },
                description = { Text(text = stringResource(R.string.add_to_library_desc)) },
                icon = {
                  Icon(
                    painter =
                      painterResource(
                        if (song.song.inLibrary == null) R.drawable.library_add
                        else R.drawable.library_add_check
                      ),
                    contentDescription = null,
                  )
                },
                onClick = {
                  val currentSong = song.song
                  val isInLibrary = currentSong.inLibrary != null
                  val token =
                    if (isInLibrary) currentSong.libraryRemoveToken else currentSong.libraryAddToken

                  token?.let { coroutineScope.launch { YouTube.feedback(listOf(it)) } }

                  // Adding it back to the library un-deletes it, so playing it can keep its row again.
                  DeletedSongs.clearBlocking(database, song.id)

                  database.query { update(song.song.toggleLibrary()) }
                }
              )
            )

            add(
              Material3MenuItemData(
                title = {
                  Text(
                    text =
                      stringResource(
                        if (song.song.hideFromQuickPicks) R.string.unhide_from_home
                        else R.string.hide_from_home
                      )
                  )
                },
                description = { Text(text = stringResource(R.string.hide_from_home_desc)) },
                icon = {
                  Icon(
                    painter =
                      painterResource(
                        if (song.song.hideFromQuickPicks) R.drawable.visibility
                        else R.drawable.visibility_off
                      ),
                    contentDescription = null,
                  )
                },
                onClick = {
                  database.query { update(song.song.toggleHideFromQuickPicks()) }
                  onDismiss()
                }
              )
            )

            val trackKey = trackKeyOf(song.song.title, song.artists.joinToString(", ") { it.name })
            add(
              Material3MenuItemData(
                title = {
                  Text(
                    text = if (isExcludedFromRecommendations) "Allow in recommendations" else "Never recommend again"
                  )
                },
                description = {
                  Text(
                    text = if (isExcludedFromRecommendations) "Remove exclusion from taste recommendations" else "Exclude track from local taste recommendations"
                  )
                },
                icon = {
                  Icon(
                    painter = painterResource(if (isExcludedFromRecommendations) R.drawable.remove else R.drawable.close),
                    contentDescription = null,
                  )
                },
                onClick = {
                  coroutineScope.launch(Dispatchers.IO) {
                    if (isExcludedFromRecommendations) {
                      database.recommendationExclusionDao.delete(trackKey)
                    } else {
                      database.recommendationExclusionDao.upsert(
                        app.music.backend.sonari.db.entities.RecommendationExclusionEntity(
                          trackKey = trackKey,
                          excludedAtMillis = System.currentTimeMillis(),
                          trackName = song.song.title,
                          artistName = song.artists.joinToString(", ") { it.name },
                        )
                      )
                    }
                  }
                  android.widget.Toast.makeText(
                    context,
                    if (isExcludedFromRecommendations) "Track re-allowed in recommendations" else "Track excluded from recommendations",
                    android.widget.Toast.LENGTH_SHORT
                  ).show()
                  onDismiss()
                }
              )
            )

            if (event != null) {
              add(
                Material3MenuItemData(
                  title = { Text(text = stringResource(R.string.remove_from_history)) },
                  icon = {
                    Icon(
                      painter = painterResource(R.drawable.delete),
                      contentDescription = null,
                    )
                  },
                  onClick = {
                    onDismiss()
                    database.query { delete(event) }
                  }
                )
              )
            }
            if (playlistSong != null) {
              add(
                Material3MenuItemData(
                  title = { Text(text = stringResource(R.string.remove_from_playlist)) },
                  icon = {
                    Icon(
                      painter = painterResource(R.drawable.delete),
                      contentDescription = null,
                    )
                  },
                  onClick = {
                    database.transaction {
                      coroutineScope.launch {
                        playlistBrowseId?.let { playlistId ->
                          if (playlistSong.map.setVideoId != null) {
                            YouTube.removeFromPlaylist(
                              playlistId,
                              playlistSong.map.songId,
                              playlistSong.map.setVideoId!!
                            )
                          }
                        }
                      }
                      removeFromPlaylist(playlistSong.map.playlistId, listOf(playlistSong.map.id))
                    }
                    onDismiss()
                  }
                )
              )
            }
            if (isFromCache) {
              add(
                Material3MenuItemData(
                  title = { Text(text = stringResource(R.string.remove_from_cache)) },
                  icon = {
                    Icon(
                      painter = painterResource(R.drawable.delete),
                      contentDescription = null,
                    )
                  },
                  onClick = {
                    onDismiss()
                    cacheViewModel.removeSongFromCache(song.id)
                  }
                )
              )
            }
          }
      )
    }

    if (!song.song.isLocal) {
      item { Spacer(modifier = Modifier.height(12.dp)) }

      item {
        Material3MenuGroup(
          items =
            listOf(
              when (download?.state) {
                Download.STATE_COMPLETED -> {
                  Material3MenuItemData(
                    title = { Text(text = stringResource(R.string.remove_download)) },
                    icon = {
                      Icon(painter = painterResource(R.drawable.offline), contentDescription = null)
                    },
                    onClick = {
                      // Remove the download here, on the manager this app holds, instead of asking
                      // the download service to: an ask that never ran left the file and the index
                      // entry behind, and the deleted song came back into the library.
                      downloadUtil.removeDownload(song.id)
                      // Don't wait for the download service to report back: clear the flags now so
                      // the song drops out of the Downloaded and "All" lists straight away.
                      database.query { updateDownloadedInfo(song.id, false, null) }
                    }
                  )
                }
                Download.STATE_QUEUED,
                Download.STATE_DOWNLOADING -> {
                  Material3MenuItemData(
                    title = { Text(text = stringResource(R.string.downloading)) },
                    icon = {
                      CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    },
                    onClick = {
                      downloadUtil.removeDownload(song.id)
                      database.query { updateDownloadedInfo(song.id, false, null) }
                    }
                  )
                }
                else -> {
                  Material3MenuItemData(
                    title = { Text(text = stringResource(R.string.action_download)) },
                    description = { Text(text = stringResource(R.string.download_desc)) },
                    icon = {
                      Icon(
                        painter = painterResource(R.drawable.download),
                        contentDescription = null,
                      )
                    },
                    onClick = {
                      DeletedSongs.clearBlocking(database, song.id)
                      database.transaction { insert(song.song) }
                      val downloadRequest =
                        DownloadRequest.Builder(song.id, song.id.toUri())
                          .setCustomCacheKey(song.id)
                          .setData(song.song.title.toByteArray())
                          .build()
                      DownloadService.sendAddDownload(
                        context,
                        ExoDownloadService::class.java,
                        downloadRequest,
                        false,
                      )
                    }
                  )
                }
              }
            )
        )
      }
    }

    if (enableExportAsMp3 && !song.song.isLocal) {
      item { Spacer(modifier = Modifier.height(12.dp)) }
      item {
        Material3MenuGroup(
          items =
            listOf(
              when {
                isExporting ->
                  Material3MenuItemData(
                    title = {
                      val text = stringResource(R.string.exporting)
                      Text(text = if (exportProgress != null) "$text • $exportProgress%" else text)
                    },
                    icon = {
                      CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        progress = { if (exportProgress != null) exportProgress / 100f else 0f }
                      )
                    },
                    onClick = {}
                  )
                isExported ->
                  Material3MenuItemData(
                    title = { Text(text = stringResource(R.string.action_exported)) },
                    icon = {
                      Icon(
                        painter = painterResource(R.drawable.folder_managed),
                        contentDescription = null
                      )
                    },
                    onClick = { showReExportDialog = true }
                  )
                else ->
                  Material3MenuItemData(
                    title = { Text(text = stringResource(R.string.action_export)) },
                    description = { Text(text = stringResource(R.string.export_desc)) },
                    icon = {
                      Icon(
                        painter = painterResource(R.drawable.file_export),
                        contentDescription = null,
                      )
                    },
                    onClick = {
                      onDismiss()
                      app.music.backend.sonari.playback.AudioExportService.start(
                        context = context,
                        songId = song.id,
                        songTitle = song.song.title,
                        songArtist = song.artists.joinToString(", ") { it.name },
                        songAlbum = song.song.albumName ?: "",
                        artworkUrl = song.thumbnailUrl ?: "",
                        targetDirectoryUri = exportDirectoryUri
                      )
                    }
                  )
              }
            )
        )
      }
    }

    item { Spacer(modifier = Modifier.height(12.dp)) }

    item {
      Material3MenuGroup(
        items =
          listOf(
            Material3MenuItemData(
              title = { Text(text = "Set as Ringtone") },
              icon = {
                Icon(
                  painter = painterResource(R.drawable.notification),
                  contentDescription = null,
                  modifier = Modifier.size(24.dp)
                )
              },
              onClick = {
                if (ringtoneViewModel.hasSettingsPermission(context)) {
                  ringtoneViewModel.showTrimmer(
                    song.id,
                    song.song.title,
                    song.artists.joinToString { it.name },
                    song.song.duration
                  )
                } else {
                  ringtoneViewModel.requestSettingsPermission(context)
                }
                onDismiss()
              }
            )
          )
      )
    }

    item { Spacer(modifier = Modifier.height(12.dp)) }

    item {
      Material3MenuGroup(
        items =
          buildList {
            add(
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.view_artist)) },
                description = { Text(text = song.artists.joinToString { it.name }) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.artist),
                    contentDescription = null,
                  )
                },
                onClick = {
                  if (song.artists.size == 1) {
                    navController.navigate("artist/${song.artists[0].id}")
                    onDismiss()
                  } else {
                    showSelectArtistDialog = true
                  }
                }
              )
            )
            if (song.song.albumId != null) {
              add(
                Material3MenuItemData(
                  title = { Text(text = stringResource(R.string.view_album)) },
                  description = { song.song.albumName?.let { Text(text = it) } },
                  icon = {
                    Icon(
                      painter = painterResource(R.drawable.album),
                      contentDescription = null,
                    )
                  },
                  onClick = {
                    onDismiss()
                    navController.navigate("album/${song.song.albumId}")
                  }
                )
              )
            }
            if (!song.song.isLocal) {
              add(
                Material3MenuItemData(
                  title = { Text(text = stringResource(R.string.refetch)) },
                  description = { Text(text = stringResource(R.string.refetch_desc)) },
                  icon = {
                    Icon(
                      painter = painterResource(R.drawable.sync),
                      contentDescription = null,
                      modifier = Modifier.graphicsLayer(rotationZ = rotationAnimation),
                    )
                  },
                  onClick = {
                    refetchIconDegree -= 360
                    cacheViewModel.removeSongFromCache(song.id)
                    androidx.media3.exoplayer.offline.DownloadService.sendRemoveDownload(
                      context,
                      app.music.backend.sonari.playback.ExoDownloadService::class.java,
                      song.id,
                      false
                    )
                    val intent =
                      android.content
                        .Intent(context, app.music.backend.sonari.playback.MusicService::class.java)
                        .apply {
                          action = "app.music.backend.sonari.ACTION_CLEAR_SONG_CACHE"
                          putExtra("songId", song.id)
                        }
                    context.startService(intent)
                    scope.launch(Dispatchers.IO) {
                      database.query { deleteFormat(song.id) }
                      YouTube.queue(listOf(song.id)).onSuccess {
                        val newSong = it.firstOrNull()
                        if (newSong != null) {
                          database.transaction { update(song, newSong.toMediaMetadata()) }
                        }
                      }
                    }
                  }
                )
              )
            }
            add(
              Material3MenuItemData(
                title = { Text(text = stringResource(R.string.details)) },
                description = { Text(text = stringResource(R.string.details_desc)) },
                icon = {
                  Icon(
                    painter = painterResource(R.drawable.info),
                    contentDescription = null,
                  )
                },
                onClick = {
                  onDismiss()
                  bottomSheetPageState.show { ShowMediaInfo(song.id) }
                }
              )
            )
          }
      )
    }

    item { Spacer(modifier = Modifier.height(12.dp)) }

    item {
      Material3MenuGroup(
        items =
          listOf(
            Material3MenuItemData(
              title = { Text(text = stringResource(R.string.delete)) },
              description = { Text(text = stringResource(R.string.delete_desc)) },
              icon = {
                Icon(painter = painterResource(R.drawable.delete), contentDescription = null)
              },
              onClick = { showDeleteSongDialog = true }
            )
          )
      )
    }
  }
}
