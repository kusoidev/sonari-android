package app.music.backend.sonari.ui.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.music.backend.sonari.LocalPlayerConnection
import app.music.backend.sonari.playback.PlaybackEffect
import app.music.backend.sonari.playback.PlaybackEffectStore
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * One of the ready-made treatments: the speed, pitch and reverb the song is put at in one tap.
 *
 * The edit-style presets let the pitch follow the speed on purpose: a slowed or sped-up version of a
 * song is the record turned slower or faster, so the pitch travels with it. Only the one that says
 * "in key" leaves the pitch where it is.
 */
private data class PlaybackPreset(
  val label: String,
  val effect: PlaybackEffect,
)

private val PlaybackPresets =
  listOf(
    PlaybackPreset("Normal", PlaybackEffect.Default),
    PlaybackPreset("Slowed", PlaybackEffect(speed = 0.85f)),
    PlaybackPreset(
      "Slowed + reverb",
      PlaybackEffect(speed = 0.8f, reverbMix = 0.4f, reverbRoom = 0.7f, reverbDamping = 0.5f),
    ),
    PlaybackPreset(
      "Lo-fi",
      PlaybackEffect(speed = 0.85f, reverbMix = 0.6f, reverbRoom = 0.85f, reverbDamping = 0.75f),
    ),
    PlaybackPreset(
      "Nightcore",
      PlaybackEffect(speed = 1.25f, reverbMix = 0.1f, reverbRoom = 0.5f, reverbDamping = 0.4f),
    ),
    PlaybackPreset("Sped up", PlaybackEffect(speed = 1.35f)),
    // The other half of the feature: slower and spacious, but still in the singer's own key.
    PlaybackPreset(
      "Slowed, in key",
      PlaybackEffect(
        speed = 0.85f,
        pitchFollowsSpeed = false,
        reverbMix = 0.25f,
        reverbRoom = 0.6f,
        reverbDamping = 0.5f,
      ),
    ),
  )

private const val PresetTolerance = 0.005f

/**
 * Whether the song is set to exactly what this preset sets, so the chip of the treatment that is on
 * is the one highlighted — and anything moved by hand matches nothing and reads as Custom.
 */
private fun PlaybackPreset.matches(song: PlaybackEffect): Boolean =
  effect.pitchFollowsSpeed == song.pitchFollowsSpeed &&
    abs(effect.speed - song.speed) <= PresetTolerance &&
    abs(effect.reverbMix - song.reverbMix) <= PresetTolerance &&
    abs(effect.reverbRoom - song.reverbRoom) <= PresetTolerance &&
    abs(effect.reverbDamping - song.reverbDamping) <= PresetTolerance &&
    // The semitones only matter when the pitch is not following the speed; when it is, the slider is
    // not even shown, so a value left over from before must not stop a preset from matching.
    (effect.pitchFollowsSpeed || abs(song.semitones) < 0.5f)

/** The pitch shift a speed change carries with it, in semitones. */
private fun semitonesFor(speed: Float): Float = (12f * log2(speed))

private fun semitonesLabel(semitones: Float): String {
  val whole = semitones.roundToInt()
  return "${if (whole > 0) "+" else ""}$whole st"
}

/**
 * The "slowed + reverb" panel for the song that is playing: a speed, whether the pitch travels with
 * it (or a shift of its own), and how much of a room is put behind it, each adjustable afterwards.
 *
 * Everything here belongs to that one song. Slowing a track down leaves every other track exactly as
 * it was recorded, and the song comes back to its treatment the next time it plays.
 */
@Composable
fun PlaybackEffectsDialog(onDismiss: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val playerConnection = LocalPlayerConnection.current ?: return
  val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
  val songId = mediaMetadata?.id

  var effect by remember { mutableStateOf(PlaybackEffect.Default) }

  // Read back whenever the song changes, so the panel shows the treatment of the song that is playing
  // rather than the one that was playing before.
  LaunchedEffect(songId) { effect = PlaybackEffectStore.effectOf(context, songId) }

  val update: (PlaybackEffect) -> Unit = { newEffect ->
    effect = newEffect
    songId?.let { id -> scope.launch { PlaybackEffectStore.set(context, id, newEffect) } }
  }

  // Which chip is highlighted is read back from the song's treatment rather than remembered here: a
  // value moved by hand matches no preset, and the row says Custom until a preset is picked again.
  val activePreset =
    remember(effect) { PlaybackPresets.firstOrNull { it.matches(effect) }?.label ?: "Custom" }

  Dialog(
    properties = DialogProperties(usePlatformDefaultWidth = false),
    onDismissRequest = onDismiss,
  ) {
    Card(
      modifier = Modifier.fillMaxWidth().padding(24.dp),
      shape = RoundedCornerShape(28.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
    ) {
      Column(
        modifier =
          Modifier.padding(horizontal = 24.dp, vertical = 20.dp)
            .verticalScroll(rememberScrollState()),
      ) {
        Text(
          text = "Speed & reverb",
          style = MaterialTheme.typography.headlineSmall,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "Only this song. Every other song plays as it was recorded.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )

        Row(
          modifier =
            Modifier.fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(bottom = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PlaybackPresets.forEach { preset ->
            FilterChip(
              selected = activePreset == preset.label,
              onClick = { update(preset.effect) },
              label = { Text(preset.label) },
            )
          }
          // Not a treatment of its own: it is what the row says once a slider has been moved.
          FilterChip(
            selected = activePreset == "Custom",
            onClick = {},
            label = { Text("Custom") },
          )
        }

        Spacer(Modifier.height(12.dp))

        LabelledSlider(
          label = "Speed",
          valueText = "${(effect.speed * 100).roundToInt() / 100f}×",
          value = effect.speed,
          valueRange = PlaybackEffect.MinSpeed..PlaybackEffect.MaxSpeed,
          steps = 29,
          onValueChange = { update(effect.copy(speed = it)) },
        )

        Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(text = "Pitch follows the speed", style = MaterialTheme.typography.bodyLarge)
            Text(
              text =
                if (effect.pitchFollowsSpeed) {
                  "Like a record turned slower: ${semitonesLabel(semitonesFor(effect.speed))}."
                } else {
                  "The pitch stays where you set it below."
                },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(
            checked = effect.pitchFollowsSpeed,
            onCheckedChange = { update(effect.copy(pitchFollowsSpeed = it)) },
          )
        }

        if (!effect.pitchFollowsSpeed) {
          LabelledSlider(
            label = "Pitch",
            valueText = semitonesLabel(effect.semitones),
            value = effect.semitones,
            valueRange = PlaybackEffect.MinSemitones..PlaybackEffect.MaxSemitones,
            steps = 23,
            onValueChange = { update(effect.copy(semitones = it.roundToInt().toFloat())) },
          )
        }

        Spacer(Modifier.height(16.dp))

        Text(
          text = "Reverb",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
        )

        LabelledSlider(
          label = "Amount",
          valueText =
            if (effect.reverbMix <= 0f) "Off" else "${(effect.reverbMix * 100).roundToInt()}%",
          value = effect.reverbMix,
          valueRange = 0f..1f,
          steps = 19,
          onValueChange = { update(effect.copy(reverbMix = it)) },
        )

        LabelledSlider(
          label = "Room size",
          valueText = "${(effect.reverbRoom * 100).roundToInt()}%",
          value = effect.reverbRoom,
          valueRange = 0f..1f,
          steps = 19,
          onValueChange = { update(effect.copy(reverbRoom = it)) },
        )

        LabelledSlider(
          label = "Damping",
          valueText = "${(effect.reverbDamping * 100).roundToInt()}%",
          value = effect.reverbDamping,
          valueRange = 0f..1f,
          steps = 19,
          onValueChange = { update(effect.copy(reverbDamping = it)) },
        )

        Spacer(Modifier.height(12.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(
            onClick = { update(PlaybackEffect.Default) },
          ) {
            Text("Reset")
          }
          TextButton(onClick = onDismiss) {
            Text("Done")
          }
        }
      }
    }
  }
}

@Composable
private fun LabelledSlider(
  label: String,
  valueText: String,
  value: Float,
  valueRange: ClosedFloatingPointRange<Float>,
  steps: Int,
  onValueChange: (Float) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = valueText,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
      )
    }
    Slider(
      value = value,
      onValueChange = onValueChange,
      valueRange = valueRange,
      steps = steps,
    )
  }
}
