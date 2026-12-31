package app.music.backend.sonari.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.music.backend.sonari.LocalPlayerAwareWindowInsets
import app.music.backend.sonari.R
import app.music.backend.sonari.db.entities.Song
import app.music.backend.sonari.ui.component.IconButton
import app.music.backend.sonari.ui.component.Material3SettingsGroup
import app.music.backend.sonari.ui.component.Material3SettingsItem
import app.music.backend.sonari.ui.menu.AddToPlaylistDialogOnline
import app.music.backend.sonari.ui.menu.CsvColumnMappingDialog
import app.music.backend.sonari.ui.menu.CsvImportProgressDialog
import app.music.backend.sonari.ui.menu.LoadingScreen
import app.music.backend.sonari.ui.utils.backToMain
import app.music.backend.sonari.utils.launchSafely
import app.music.backend.sonari.viewmodels.BackupRestoreViewModel
import app.music.backend.sonari.viewmodels.BackupService
import app.music.backend.sonari.viewmodels.ConvertedSongLog
import app.music.backend.sonari.viewmodels.CsvImportState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class OpenLocalBackup : ActivityResultContracts.OpenDocument() {
  override fun createIntent(context: Context, input: Array<String>): Intent =
    super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

enum class BackupSubScreen {
  MAIN,
  IMPORT
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupAndRestore(
  navController: NavController,
  scrollBehavior: TopAppBarScrollBehavior,
  viewModel: BackupRestoreViewModel = hiltViewModel(),
  highlightKey: String? = null,
) {
  var importedTitle by remember { mutableStateOf("") }
  val importedSongs = remember { mutableStateListOf<Song>() }
  var showChoosePlaylistDialogOnline by rememberSaveable { mutableStateOf(false) }

  var isProgressStarted by rememberSaveable { mutableStateOf(false) }

  var progressPercentage by rememberSaveable { mutableIntStateOf(0) }

  var csvImportState by remember { mutableStateOf<CsvImportState?>(null) }
  var showCsvColumnMapping by rememberSaveable { mutableStateOf(false) }
  var showCsvImportProgress by rememberSaveable { mutableStateOf(false) }
  var csvImportProgress by rememberSaveable { mutableIntStateOf(0) }
  val csvRecentLogs = remember { mutableStateListOf<ConvertedSongLog>() }
  var pendingCsvUri by remember { mutableStateOf<Uri?>(null) }

  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()

  val backupState by BackupService.state.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { BackupService.loadLastResult(context) }
  var pendingRestore by rememberSaveable { mutableStateOf<Uri?>(null) }
  var recover by rememberSaveable { mutableStateOf(false) }

  val backupLauncher =
    rememberLauncherForActivityResult(
      ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
      if (uri != null) BackupService.start(context, uri, BackupService.Operation.BACKUP)
    }
  val restoreLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      recover = false
      pendingRestore = uri
    }
  val recoveryLauncher =
    rememberLauncherForActivityResult(OpenLocalBackup()) { uri ->
      recover = true
      pendingRestore = uri
    }

  pendingRestore?.let { uri ->
    AlertDialog(
      onDismissRequest = { pendingRestore = null },
      title = { Text(if (recover) "Recover damaged backup?" else "Restore local backup?") },
      text = {
        Text(
          if (recover) {
            "Use recovery only if normal restore failed. Sonari uses only complete entries from " +
              "the damaged backup. Missing audio must match exactly one local file by size and " +
              "duration. If any song cannot be matched, recovery stops.\n\n" +
              "Recovery replaces your current library and settings with the recovered data, " +
              "which may be incomplete. Sonari will restart. This cannot be undone."
          } else {
            "The selected backup will replace your current library and settings. Changes made " +
              "since the backup will be lost. Sonari will restart. This cannot be undone."
          }
        )
      },
      confirmButton = {
        TextButton(
          enabled = !backupState.running,
          onClick = {
            pendingRestore = null
            val operation =
              if (recover) BackupService.Operation.RECOVER else BackupService.Operation.RESTORE
            BackupService.start(context, uri, operation)
          },
        ) { Text(if (recover) "Recover and replace" else "Restore and replace") }
      },
      dismissButton = {
        TextButton(onClick = { pendingRestore = null }) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }

  val importPlaylistFromCsv =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri == null) return@rememberLauncherForActivityResult
      pendingCsvUri = uri
      coroutineScope.launch {
        val previewState = viewModel.previewCsvFile(context, uri)
        csvImportState = previewState
        showCsvColumnMapping = true
      }
    }
  var isImportingAudio by remember { mutableStateOf(false) }
  val importAudioLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
      coroutineScope.launch {
        isImportingAudio = true
        val result = runCatching { viewModel.importLocalAudio(uris) }
        isImportingAudio = false
        val message =
          result.fold(
            onSuccess = { outcome ->
              if (outcome.imported == 0) {
                context.getString(R.string.import_audio_none)
              } else {
                context.getString(R.string.import_audio_done, outcome.imported)
              }
            },
            onFailure = { error ->
              context.getString(R.string.import_audio_failed, error.message ?: "")
            },
          )
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
      }
    }
  val importM3uLauncherOnline =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri == null) return@rememberLauncherForActivityResult
      coroutineScope.launch {
        val result = viewModel.loadM3UOnline(context, uri)
        importedSongs.clear()
        importedSongs.addAll(result)

        if (importedSongs.isNotEmpty()) {
          showChoosePlaylistDialogOnline = true
        }
      }
    }

  var currentScreen by rememberSaveable { mutableStateOf(BackupSubScreen.MAIN) }

  BackHandler(enabled = currentScreen != BackupSubScreen.MAIN) {
    currentScreen = BackupSubScreen.MAIN
  }

  Crossfade(targetState = currentScreen, label = "BackupSubScreen") { screen ->
    Column(
      Modifier.windowInsetsPadding(
          LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Horizontal)
        )
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp)
    ) {
      Spacer(
        Modifier.windowInsetsPadding(
          LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Top)
        )
      )

      when (screen) {
        BackupSubScreen.MAIN -> {

          Spacer(modifier = Modifier.height(16.dp))

          if (backupState.running) {
            Text(backupState.progress, style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (backupState.canCancel) {
              TextButton(onClick = { BackupService.cancel() }) {
                Text(stringResource(android.R.string.cancel))
              }
            }
          }
          backupState.lastResult?.let { result ->
            Text(
              "Last result: $result",
              style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.padding(bottom = 16.dp),
            )
          }

          Material3SettingsGroup(
            items =
              listOf(
                Material3SettingsItem(
                  title = { Text("Local Backup") },
                  description = { Text("Create a manual zip backup of your data") },
                  icon = painterResource(R.drawable.backup),
                  enabled = !backupState.running,
                  onClick = {
                    val formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                    backupLauncher.launchSafely(
                      "${context.getString(R.string.app_name)}_${
                                            LocalDateTime.now().format(formatter)
                                        }.backup",
                      context
                    )
                  }
                ),
                Material3SettingsItem(
                  title = { Text("Local Restore") },
                  description = { Text("Replace your library and settings from a local backup") },
                  icon = painterResource(R.drawable.restore),
                  enabled = !backupState.running,
                  onClick = {
                    restoreLauncher.launchSafely(
                      arrayOf(
                        "application/octet-stream",
                        "application/zip",
                        "*/*"
                      ),
                      context
                    )
                  }
                ),
                Material3SettingsItem(
                  title = { Text("Recover damaged backup") },
                  description = {
                    Text("Use complete entries from a damaged local backup only if restore fails")
                  },
                  icon = painterResource(R.drawable.restore),
                  enabled = !backupState.running,
                  onClick = { recoveryLauncher.launchSafely(arrayOf("*/*"), context) },
                ),
                Material3SettingsItem(
                  title = { Text("Import") },
                  enabled = !backupState.running,
                  description = { Text("Import mp3s, m3u or csv playlists") },
                  icon = painterResource(R.drawable.restore),
                  onClick = { currentScreen = BackupSubScreen.IMPORT }
                )
              )
          )
        }
        BackupSubScreen.IMPORT -> {

          Spacer(modifier = Modifier.height(16.dp))

          Material3SettingsGroup(
            title = "Import Data",
            items =
              listOf(
                Material3SettingsItem(
                  title = { Text("Import 'm3u' Playlist") },
                  icon = painterResource(R.drawable.playlist_add),
                  onClick = { importM3uLauncherOnline.launchSafely(arrayOf("audio/*"), context) }
                ),
                Material3SettingsItem(
                  title = { Text(stringResource(R.string.import_audio_title)) },
                  description = {
                    Text(
                      if (isImportingAudio) {
                        stringResource(R.string.import_audio_working)
                      } else {
                        stringResource(R.string.import_audio_desc)
                      }
                    )
                  },
                  icon = painterResource(R.drawable.music_note),
                  onClick = {
                    if (!isImportingAudio) {
                      importAudioLauncher.launchSafely(arrayOf("audio/*"), context)
                    }
                  }
                ),
                Material3SettingsItem(
                  title = { Text("Import 'csv' Playlist") },
                  icon = painterResource(R.drawable.playlist_add),
                  onClick = {
                    importPlaylistFromCsv.launchSafely(
                      arrayOf(
                        "text/csv",
                        "text/comma-separated-values",
                        "application/csv",
                        "text/plain"
                      ),
                      context
                    )
                  }
                )
              )
          )
        }
      }

      Spacer(
        Modifier.windowInsetsPadding(
          LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom)
        )
      )
    }
  }
  val titleRes =
    when (currentScreen) {
      BackupSubScreen.MAIN -> stringResource(R.string.backup_restore)
      BackupSubScreen.IMPORT -> "Import"
    }

  TopAppBar(
    title = { Text(titleRes) },
    navigationIcon = {
      IconButton(
        onClick = {
          if (currentScreen != BackupSubScreen.MAIN) {
            currentScreen = BackupSubScreen.MAIN
          } else {
            navController.navigateUp()
          }
        },
        onLongClick = navController::backToMain,
      ) {
        Icon(
          painterResource(R.drawable.arrow_back),
          contentDescription = null,
        )
      }
    }
  )

  AddToPlaylistDialogOnline(
    isVisible = showChoosePlaylistDialogOnline,
    allowSyncing = false,
    initialTextFieldValue = importedTitle,
    songs = importedSongs,
    onDismiss = { showChoosePlaylistDialogOnline = false },
    onProgressStart = { newVal -> isProgressStarted = newVal },
    onPercentageChange = { newPercentage -> progressPercentage = newPercentage }
  )

  LaunchedEffect(progressPercentage, isProgressStarted) {
    if (isProgressStarted && progressPercentage == 99) {
      delay(10000)
      if (progressPercentage == 99) {
        isProgressStarted = false
        progressPercentage = 0
      }
    }
  }

  LoadingScreen(
    isVisible = isProgressStarted,
    value = progressPercentage,
  )

  csvImportState?.let { state ->
    CsvColumnMappingDialog(
      isVisible = showCsvColumnMapping,
      csvState = state,
      onDismiss = {
        showCsvColumnMapping = false
        csvImportState = null
      },
      onConfirm = { mappingState ->
        showCsvColumnMapping = false
        csvImportState = mappingState
        pendingCsvUri?.let { uri ->
          showCsvImportProgress = true
          coroutineScope.launch(Dispatchers.Default) {
            val result =
              viewModel.importPlaylistFromCsv(
                context,
                uri,
                mappingState,
                onProgress = { progress -> csvImportProgress = progress },
                onLogUpdate = { logs ->
                  csvRecentLogs.clear()
                  csvRecentLogs.addAll(logs)
                },
              )
            importedSongs.clear()
            importedSongs.addAll(result)
            if (result.isNotEmpty()) {
              showCsvImportProgress = false
              csvImportProgress = 0
              csvRecentLogs.clear()
              showChoosePlaylistDialogOnline = true
            }
          }
        }
      },
    )
  }

  CsvImportProgressDialog(
    isVisible = showCsvImportProgress,
    progress = csvImportProgress,
    recentLogs = csvRecentLogs.toList(),
    onDismiss = {},
  )
}
