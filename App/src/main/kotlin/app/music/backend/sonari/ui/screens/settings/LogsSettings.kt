package app.music.backend.sonari.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.music.backend.sonari.LocalPlayerAwareWindowInsets
import app.music.backend.sonari.R
import app.music.backend.sonari.ui.component.IconButton
import app.music.backend.sonari.ui.component.Material3SettingsGroup
import app.music.backend.sonari.ui.component.Material3SettingsItem
import app.music.backend.sonari.ui.utils.backToMain
import app.music.backend.sonari.utils.AppLog

/**
 * The logs page: the last few hundred lines this app wrote, handed over in a file.
 *
 * When something goes wrong on a phone that is not plugged into a computer, a description of the
 * trouble is all there is. This is what turns that into a file that can be sent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsSettings(
  navController: NavController,
  scrollBehavior: TopAppBarScrollBehavior,
) {
  val context = LocalContext.current
  val scrollState = rememberScrollState()
  val lines = AppLog.tail(context).size
  val directory = AppLog.exportDirectory(context)

  Column(
    Modifier.windowInsetsPadding(
        LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Horizontal)
      )
      .verticalScroll(scrollState)
      .padding(horizontal = 16.dp)
  ) {
    Spacer(
      Modifier.windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Top))
    )

    Spacer(modifier = Modifier.height(16.dp))

    Material3SettingsGroup(
      scrollState = scrollState,
      title = stringResource(R.string.logs_title),
      items =
        listOf(
          Material3SettingsItem(
            icon = painterResource(R.drawable.file_export),
            title = { Text(stringResource(R.string.logs_export)) },
            description = { Text(stringResource(R.string.logs_export_desc, AppLog.ExportLines)) },
            onClick = {
              val file = AppLog.export(context)
              if (file == null) {
                Toast.makeText(context, R.string.logs_export_failed, Toast.LENGTH_SHORT).show()
              } else {
                // Handed straight to whatever can take it: the file is the point of the export.
                AppLog.share(context, file)
              }
            }
          ),
          Material3SettingsItem(
            icon = painterResource(R.drawable.snippet_folder),
            title = { Text(stringResource(R.string.logs_open_folder)) },
            description = { Text(directory.absolutePath) },
            onClick = {
              if (!AppLog.openFolder(context, directory)) {
                // Not every phone has a file manager that takes a folder, so the path is shown
                // instead of nothing happening at all.
                Toast.makeText(context, directory.absolutePath, Toast.LENGTH_LONG).show()
              }
            }
          )
        )
    )

    Spacer(modifier = Modifier.height(16.dp))

    Material3SettingsGroup(
      scrollState = scrollState,
      items =
        listOf(
          Material3SettingsItem(
            icon = painterResource(R.drawable.delete_history),
            title = { Text(stringResource(R.string.logs_clear)) },
            description = { Text(stringResource(R.string.logs_clear_desc)) },
            onClick = {
              AppLog.clear(context)
              Toast.makeText(context, R.string.logs_cleared, Toast.LENGTH_SHORT).show()
            }
          )
        )
    )

    Spacer(modifier = Modifier.height(16.dp))

    Text(
      text = stringResource(R.string.logs_lines_kept, lines),
      style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
      color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 8.dp)
    )

    Spacer(modifier = Modifier.height(16.dp))

    Spacer(
      Modifier.windowInsetsPadding(
        LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom)
      )
    )
  }

  TopAppBar(
    title = { Text(stringResource(R.string.logs_title)) },
    navigationIcon = {
      IconButton(
        onClick = navController::navigateUp,
        onLongClick = navController::backToMain,
      ) {
        Icon(
          painterResource(R.drawable.arrow_back),
          contentDescription = null,
        )
      }
    }
  )
}
