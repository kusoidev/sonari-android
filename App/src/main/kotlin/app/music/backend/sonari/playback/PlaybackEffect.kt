package app.music.backend.sonari.playback

import android.content.Context
import androidx.datastore.preferences.core.edit
import app.music.backend.sonari.constants.PlaybackEffectsKey
import app.music.backend.sonari.utils.dataStore
import kotlin.math.pow
import kotlinx.coroutines.flow.first

/**
 * The speed and the reverb of one song: the treatment the slowed and sped-up edits are made of.
 *
 * It belongs to the song it was set on, not to the app: slowing one track down leaves every other
 * track alone, and the song comes back the way it was left the next time it plays.
 */
data class PlaybackEffect(
  val speed: Float = DefaultSpeed,
  val pitchFollowsSpeed: Boolean = true,
  val semitones: Float = 0f,
  val reverbMix: Float = 0f,
  val reverbRoom: Float = DefaultReverbRoom,
  val reverbDamping: Float = DefaultReverbDamping,
) {
  /**
   * The pitch the song is played at. A slowed edit is the record turned slower, so the pitch comes
   * down with it unless the pitch was set on its own.
   */
  val pitch: Float
    get() =
      if (pitchFollowsSpeed) speed
      else 2f.pow(semitones.coerceIn(MinSemitones, MaxSemitones) / 12f)

  /** Untouched: the song as it was recorded. */
  val isDefault: Boolean
    get() =
      speed == DefaultSpeed &&
        pitchFollowsSpeed &&
        semitones == 0f &&
        reverbMix == 0f &&
        reverbRoom == DefaultReverbRoom &&
        reverbDamping == DefaultReverbDamping

  fun encode(): String =
    "$speed|$pitchFollowsSpeed|$semitones|$reverbMix|$reverbRoom|$reverbDamping"

  companion object {
    const val DefaultSpeed = 1f
    const val MinSpeed = 0.5f
    const val MaxSpeed = 2f
    const val MinSemitones = -12f
    const val MaxSemitones = 12f
    const val DefaultReverbRoom = 0.55f
    const val DefaultReverbDamping = 0.45f

    val Default = PlaybackEffect()

    /** The whole stored map: one line per song, `id|speed|follows|semitones|mix|room|damping`. */
    fun all(raw: String?): Map<String, PlaybackEffect> {
      if (raw.isNullOrBlank()) return emptyMap()
      return raw
        .lineSequence()
        .mapNotNull { line ->
          val parts = line.split('|')
          val id = parts.firstOrNull()
          if (parts.size != 7 || id.isNullOrBlank()) return@mapNotNull null
          runCatching {
              id to
                PlaybackEffect(
                  speed = parts[1].toFloat(),
                  pitchFollowsSpeed = parts[2].toBoolean(),
                  semitones = parts[3].toFloat(),
                  reverbMix = parts[4].toFloat(),
                  reverbRoom = parts[5].toFloat(),
                  reverbDamping = parts[6].toFloat(),
                )
            }
            .getOrNull()
        }
        .toMap()
    }

    fun encodeAll(effects: Map<String, PlaybackEffect>): String =
      effects.entries
        .filterNot { it.value.isDefault }
        .joinToString("\n") { (songId, effect) -> "$songId|${effect.encode()}" }
  }
}

/**
 * Reads and writes the per-song treatments. A song with nothing stored plays as it was recorded, and
 * an effect set back to the default is dropped rather than kept, so the map only holds what was
 * actually edited.
 */
object PlaybackEffectStore {
  suspend fun effectOf(context: Context, songId: String?): PlaybackEffect {
    if (songId == null) return PlaybackEffect.Default
    val raw =
      runCatching { context.dataStore.data.first()[PlaybackEffectsKey] }.getOrNull() ?: return PlaybackEffect.Default
    return PlaybackEffect.all(raw)[songId] ?: PlaybackEffect.Default
  }

  suspend fun set(context: Context, songId: String, effect: PlaybackEffect) {
    runCatching {
      context.dataStore.edit { settings ->
        val effects = PlaybackEffect.all(settings[PlaybackEffectsKey]).toMutableMap()
        if (effect.isDefault) effects.remove(songId) else effects[songId] = effect
        settings[PlaybackEffectsKey] = PlaybackEffect.encodeAll(effects)
      }
    }
  }
}
