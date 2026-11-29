package app.music.backend.sonari.lyrics

import android.content.Context
import androidx.datastore.preferences.core.edit
import app.music.backend.sonari.constants.TranslationCacheKey
import app.music.backend.sonari.utils.dataStore
import kotlinx.coroutines.flow.first

/**
 * The translations kept on the phone, so a song that was translated once is never sent off again:
 * not when it plays again, not when a translation was lost with a re-downloaded lyrics row, and not
 * when a second copy of the same words turns up on another track.
 *
 * A translation is stored against the words, the mode and the target language — what decides the
 * answer — rather than against the song alone, which is what makes it outlive the song's row.
 */
object TranslationCacheStore {
  private const val MaxEntries = 60

  /** Inside a stored line: the key first, then one field per translated line. */
  private const val FieldSeparator = "\u0001"

  private fun key(lyricsText: String, mode: String, language: String): String =
    "${lyricsText.hashCode()}|$mode|$language"

  suspend fun get(
    context: Context,
    lyricsText: String,
    mode: String,
    language: String,
  ): List<String>? {
    val raw =
      runCatching { context.dataStore.data.first()[TranslationCacheKey] }.getOrNull() ?: return null
    val wanted = key(lyricsText, mode, language)
    val stored =
      raw.lineSequence().firstOrNull { it.substringBefore(FieldSeparator) == wanted } ?: return null
    return stored.split(FieldSeparator).drop(1).takeIf { it.isNotEmpty() }
  }

  suspend fun put(
    context: Context,
    lyricsText: String,
    mode: String,
    language: String,
    translations: List<String>,
  ) {
    if (translations.isEmpty()) return
    val wanted = key(lyricsText, mode, language)
    val record =
      buildString {
        append(wanted)
        // A translated line never keeps its own newline: it is one field of one stored line.
        translations.forEach { append(FieldSeparator).append(it.replace("\n", " ")) }
      }

    runCatching {
      context.dataStore.edit { settings ->
        // Newest first, and the oldest fall off, so the store cannot grow without an end.
        val kept =
          (settings[TranslationCacheKey] ?: "")
            .lineSequence()
            .filter { it.isNotBlank() && it.substringBefore(FieldSeparator) != wanted }
            .take(MaxEntries - 1)
            .toList()
        settings[TranslationCacheKey] = (listOf(record) + kept).joinToString("\n")
      }
    }
  }
}
