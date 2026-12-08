package app.music.backend.sonari.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.music.backend.sonari.R
import app.music.backend.sonari.lyrics.LyricsTiming

/**
 * Moves one line of a synced song in time, without anyone typing a timestamp.
 *
 * Editing `[00:12.34]` by hand is how a song ends up worse than it started: a stamp in a shape the
 * reader does not know takes every line after it down with it. So a line is picked from the list and
 * shifted by a number of milliseconds, and the stamps are written back by [LyricsTiming] in one shape.
 *
 * Ten seconds either way is the whole range: past that the line is not late, it is on another line.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LyricsTimingDialog(
  lyricsText: String,
  onDismiss: () -> Unit,
  onSave: (String) -> Unit,
) {
  // A line is keyed by where it sits in the raw text: that is what LyricsTiming.shift rewrites.
  val timedLines =
    remember(lyricsText) {
      lyricsText.lines().mapIndexedNotNull { index, line ->
        val stamp = LyricsTiming.firstStampOf(line)
        if (stamp == null) null else TimedLine(index, stamp, LyricsTiming.textOf(line))
      }
    }

  val shifts = remember(lyricsText) { mutableStateMapOf<Int, Int>() }
  var selected by remember(lyricsText) {
    mutableIntStateOf(timedLines.firstOrNull()?.index ?: -1)
  }

  val selectedShift = shifts[selected] ?: 0
  val hasChanges = shifts.values.any { it != 0 }

  androidx.compose.material3.BasicAlertDialog(onDismissRequest = onDismiss) {
    Card(
      shape = RoundedCornerShape(24.dp),
      colors =
        CardDefaults.cardColors(
          containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
        ),
      modifier = Modifier.fillMaxWidth(0.94f)
    ) {
      Column(modifier = Modifier.padding(20.dp)) {
        Text(
          text = stringResource(R.string.lyrics_timing_title),
          fontSize = 20.sp,
          color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = stringResource(R.string.lyrics_timing_hint, (LyricsTiming.MaxShiftMs / 1000)),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
          items(items = timedLines, key = { it.index }) { line ->
            val isSelected = line.index == selected
            val lineShift = shifts[line.index] ?: 0
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier =
                Modifier.fillMaxWidth()
                  .background(
                    color =
                      if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                      else Color.Transparent,
                    shape = RoundedCornerShape(10.dp)
                  )
                  .clickable { selected = line.index }
                  .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
              Text(
                text = LyricsTiming.format(line.stamp + lineShift),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color =
                  if (lineShift == 0) MaterialTheme.colorScheme.onSurfaceVariant
                  else MaterialTheme.colorScheme.primary
              )
              Spacer(modifier = Modifier.size(10.dp))
              Text(
                text = line.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
              )
              if (lineShift != 0) {
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                  text = LyricsTiming.describeShift(lineShift),
                  fontSize = 11.sp,
                  color = MaterialTheme.colorScheme.primary
                )
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
            painter = painterResource(R.drawable.speed),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.size(8.dp))
          Text(
            text = LyricsTiming.describeShift(selectedShift),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
          )
        }

        Slider(
          value = selectedShift / 1000f,
          onValueChange = { seconds ->
            if (selected >= 0) {
              // A tenth of a second is the finest step worth taking, and it keeps the stamps tidy.
              val ms = (Math.round(seconds * 10f) * 100L).toInt()
              shifts[selected] = ms.coerceIn(-LyricsTiming.MaxShiftMs, LyricsTiming.MaxShiftMs)
            }
          },
          valueRange = -(LyricsTiming.MaxShiftMs / 1000f)..(LyricsTiming.MaxShiftMs / 1000f),
          enabled = selected >= 0
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically
        ) {
          TextButton(
            onClick = { shifts.clear() },
            enabled = hasChanges
          ) {
            Text(stringResource(R.string.reset))
          }

          Box(modifier = Modifier.weight(1f))

          TextButton(onClick = onDismiss) {
            Text(stringResource(android.R.string.cancel))
          }

          TextButton(
            onClick = { onSave(LyricsTiming.shift(lyricsText, shifts)) },
            enabled = hasChanges
          ) {
            Text(stringResource(R.string.save))
          }
        }
      }
    }
  }
}

/** One line as the editor shows it: where it sits in the text, its time, and its words. */
private data class TimedLine(val index: Int, val stamp: Long, val text: String)
