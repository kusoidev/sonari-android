package app.music.backend.sonari.lyrics

import android.content.Context
import androidx.datastore.preferences.core.edit
import app.music.backend.sonari.constants.TranslationCacheKey
import app.music.backend.sonari.constants.TranslationLineCacheKey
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

  /** How many translated lines are kept: a few songs' worth, without a store that never ends. */
  private const val MaxLines = 1200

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

  /**
   * The lines of [lines] that are already translated, by line.
   *
   * A translation here is keyed by the line itself rather than by the song it came from, so a chorus
   * that repeats, a hook another song shares, and a song that had one line edited only pay for the
   * lines that are actually new.
   */
  suspend fun getLines(
    context: Context,
    lines: List<String>,
    mode: String,
    language: String,
  ): Map<String, String> {
    if (lines.isEmpty()) return emptyMap()
    val raw =
      runCatching { context.dataStore.data.first()[TranslationLineCacheKey] }.getOrNull()
        ?: return emptyMap()
    val wanted = lines.mapTo(HashSet()) { lineKey(it, mode, language) }
    val found = mutableMapOf<String, String>()
    raw.lineSequence().forEach { stored ->
      val key = stored.substringBefore(FieldSeparator)
      if (key in wanted) {
        found[key] = stored.substringAfter(FieldSeparator)
      }
    }
    return lines.mapNotNull { line ->
      found[lineKey(line, mode, language)]?.let { line to it }
    }.toMap()
  }

  suspend fun putLines(
    context: Context,
    mode: String,
    language: String,
    translations: Map<String, String>,
  ) {
    if (translations.isEmpty()) return
    val records =
      translations.map { (line, translated) ->
        // A translated line never keeps its own newline: it is one field of one stored line.
        "${lineKey(line, mode, language)}$FieldSeparator${translated.replace("\n", " ")}"
      }
    val keys = records.mapTo(HashSet()) { it.substringBefore(FieldSeparator) }

    runCatching {
      context.dataStore.edit { settings ->
        // Newest first, and the oldest fall off, so the store cannot grow without an end.
        val kept =
          (settings[TranslationLineCacheKey] ?: "")
            .lineSequence()
            .filter { it.isNotBlank() && it.substringBefore(FieldSeparator) !in keys }
            .take(MaxLines - records.size)
            .toList()
        settings[TranslationLineCacheKey] = (records + kept).joinToString("\n")
      }
    }
  }

  private fun lineKey(line: String, mode: String, language: String): String =
    "${line.trim().hashCode()}|$mode|$language"
}
