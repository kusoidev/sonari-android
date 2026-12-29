package app.music.backend.sonari.lyrics

import app.music.backend.sonari.db.entities.LyricsEntity
import app.music.backend.sonari.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import app.music.backend.sonari.utils.reportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal enum class Timing { MISSING, PLAIN, LINE, WORD }

internal fun timing(text: String): Timing {
  if (text.isBlank() || text == LYRICS_NOT_FOUND) return Timing.MISSING
  val lines = LyricsUtils.parseLyrics(text)
  return when {
    lines.any { !it.words.isNullOrEmpty() } -> Timing.WORD
    lines.any { it.time > 0L } -> Timing.LINE
    else -> Timing.PLAIN
  }
}

internal data class LyricsRequest(
  val id: String,
  val query: LyricsQuery,
  val duration: Int,
  val album: String?,
) {
  suspend fun collect(provider: LyricsProvider, emit: (LyricsResult) -> Unit) {
    try {
      provider.getAllLyrics(id, query.title, query.artist, duration, album) { text ->
        if (text.isNotBlank() && text != LYRICS_NOT_FOUND) emit(LyricsResult(provider.name, text))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      reportException(e)
    }
  }

  suspend fun best(providers: List<LyricsProvider>, timeoutMs: Long = 10_000L): LyricsResult? =
    coroutineScope {
      // Keep partial results if a provider stalls after emitting a usable variant.
      providers.map { provider ->
        async {
          var best: LyricsResult? = null
          var quality = Timing.MISSING
          withTimeoutOrNull(timeoutMs) {
            collect(provider) { candidate ->
              if (quality != Timing.WORD) {
                val score = timing(candidate.lyrics)
                if (score > quality) {
                  best = candidate
                  quality = score
                }
              }
            }
          }
          best?.let { it to quality }
        }
      }.awaitAll().filterNotNull().maxByOrNull { it.second }?.first
    }
}

internal fun LyricsEntity?.hasSavedLyrics(): Boolean = this != null && lyrics != LYRICS_NOT_FOUND
