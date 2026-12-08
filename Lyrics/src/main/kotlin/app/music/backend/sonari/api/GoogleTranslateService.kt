package app.music.backend.sonari.api

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import app.music.backend.sonari.lyrics.TranslationCacheStore

/**
 * Google's public translate endpoint: no account, no key and no model to choose.
 *
 * The endpoint translates whatever it is handed as one piece of text, so the way to a good answer is
 * a good question:
 *
 * - **The song, in as few requests as possible.** A line translated on its own is a fragment with no
 *   subject and no tense, and comes back as one; the same line under the verse it belongs to does
 *   not. The lines go out in chunks of [LinesPerRequest].
 * - **The source language decided once for the song, then named in every request.** With auto-detect
 *   on, Google decides afresh per chunk, and a short chorus in Japanese was read as Chinese, a line
 *   of French as English, and the answer came back with the wrong language's meaning. The first
 *   answer carries the language it settled on, and the rest of the song is asked for in that.
 * - **The line breaks kept.** The answer comes back as one run of segments that carry their own
 *   newlines, so every translated line lands on the line it came from.
 * - **The line's punctuation kept.** Google closes a fragment with a full stop, so a line of lyrics
 *   that had none ends up with one; it is taken back off.
 *
 * Lines with nothing to translate in them come back as they went in, a line sung twice is sent once,
 * and a line the phone already has is not sent at all.
 */
object GoogleTranslateService {
  private val client =
    OkHttpClient.Builder()
      .connectTimeout(30, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()

  private const val Endpoint = "https://translate.googleapis.com/translate_a/single"

  /** Lines per request: enough of the song for context, few enough to stay quick. */
  private const val LinesPerRequest = 32

  private const val MaxAttempts = 3

  /**
   * Translates [text] line for line: the answer holds exactly one entry per line of [text], blank
   * lines included, so a line can never be paired with another line's translation.
   *
   * With a [context], the lines the phone already has translated are not sent off again — neither a
   * line this song already had, nor a line another song shares.
   */
  suspend fun translate(
    text: String,
    targetLanguage: String,
    context: Context? = null,
    forceRefresh: Boolean = false,
    onLog: ((String) -> Unit)? = null,
  ): Result<List<String>> =
    withContext(Dispatchers.IO) {
      if (text.isBlank()) {
        return@withContext Result.failure(Exception("Input text is empty"))
      }

      val lines = text.lines()
      val target = plainLanguage(targetLanguage)
      onLog?.invoke("Translating lyrics...")

      val wanted = lines.filter { hasText(it) }.distinct()
      val kept =
        if (context == null || forceRefresh) {
          emptyMap()
        } else {
          TranslationCacheStore.getLines(context, wanted, "Google", target)
        }
      val missing = wanted.filter { it !in kept }

      val fresh =
        if (missing.isEmpty()) {
          onLog?.invoke("Using the translation already on the phone")
          emptyMap()
        } else {
          if (kept.isNotEmpty()) {
            onLog?.invoke("${missing.size} of ${wanted.size} lines to translate...")
          }
          translateLines(missing, target, onLog)
            .getOrElse { return@withContext Result.failure(it) }
            .let { translated -> missing.zip(translated).toMap() }
        }

      if (context != null && fresh.isNotEmpty()) {
        TranslationCacheStore.putLines(context, "Google", target, fresh)
      }

      val byLine = kept + fresh
      Result.success(
        lines.map { original ->
          // A line with nothing worth translating in it comes back as it went in.
          if (!hasText(original)) {
            original
          } else {
            keepPunctuation(original, byLine[original] ?: original)
          }
        }
      )
    }

  suspend fun testConnection(targetLanguage: String = "en"): Result<String> =
    withContext(Dispatchers.IO) {
      fetch("Hello", plainLanguage(targetLanguage), sourceLanguage = null)
        .map { "Connected to Google Translate!" }
    }

  /**
   * Translates lines that are already distinct, a chunk at a time, and answers exactly one entry per
   * line, in order. The language the first chunk was read as is used for the rest of the song.
   */
  private suspend fun translateLines(
    lines: List<String>,
    targetLanguage: String,
    onLog: ((String) -> Unit)? = null,
  ): Result<List<String>> {
    val translated = ArrayList<String>(lines.size)
    var sourceLanguage: String? = null
    var index = 0
    while (index < lines.size) {
      val chunk = lines.subList(index, minOf(index + LinesPerRequest, lines.size))
      index += chunk.size

      val answer =
        translateChunk(chunk, sourceLanguage, targetLanguage, onLog)
          .getOrElse { return Result.failure(it) }
      sourceLanguage = answer.sourceLanguage ?: sourceLanguage
      translated.addAll(answer.lines)
    }
    return Result.success(translated)
  }

  /**
   * One request for [lines], or, when the answer does not keep their number, one request per half,
   * down to a single line — the only way left to keep every line matched to its own text.
   */
  private suspend fun translateChunk(
    lines: List<String>,
    sourceLanguage: String?,
    targetLanguage: String,
    onLog: ((String) -> Unit)? = null,
  ): Result<Answer> {
    val whole = fetch(lines.joinToString("\n"), targetLanguage, sourceLanguage)
    val answer =
      whole.getOrNull()
        ?: return Result.failure(whole.exceptionOrNull() ?: Exception("Google translation failed"))

    if (answer.lines.size == lines.size) {
      return Result.success(answer)
    }

    if (lines.size == 1) {
      // One line came back as several: nothing can be matched to anything else, so it stays on one.
      return Result.success(answer.copy(text = answer.lines.joinToString(" ").trim()))
    }

    onLog?.invoke("Splitting a chunk Google merged, to keep every line in its place...")
    val half = lines.size / 2
    val first =
      translateChunk(lines.subList(0, half), answer.sourceLanguage, targetLanguage, onLog)
        .getOrElse { return Result.failure(it) }
    val second =
      translateChunk(lines.subList(half, lines.size), answer.sourceLanguage, targetLanguage, onLog)
        .getOrElse { return Result.failure(it) }
    return Result.success(
      Answer(
        text = (first.lines + second.lines).joinToString("\n"),
        sourceLanguage = first.sourceLanguage ?: second.sourceLanguage,
      )
    )
  }

  /** Google wants a plain language code, not the tag the app stores for a language. */
  private fun plainLanguage(language: String): String =
    language.substringBefore('-').lowercase().ifBlank { "en" }

  /**
   * True when a line is worth sending: one of only punctuation or numbers would come back as itself,
   * and Google answers nothing at all for one.
   */
  private fun hasText(line: String): Boolean = line.isNotBlank() && line.any { it.isLetter() }

  /**
   * Puts the line's own punctuation back.
   *
   * Google translates a line of lyrics as a sentence and closes it with a full stop; a line that had
   * none comes back ending in one, and a hundred of those make the lyrics read like prose.
   */
  private fun keepPunctuation(original: String, translated: String): String {
    val trimmed = translated.trimEnd()
    val originalEnd = original.trimEnd().lastOrNull() ?: return trimmed
    val endsSentence = originalEnd in ".!?…。！？:;,、"
    return if (!endsSentence && trimmed.endsWith(".")) trimmed.dropLast(1).trimEnd() else trimmed
  }

  /**
   * Asks for [text] until it answers: a refusal — Google rate-limits the endpoint — and a dropped
   * connection are the two worth another try.
   */
  private suspend fun fetch(
    text: String,
    targetLanguage: String,
    sourceLanguage: String?,
  ): Result<Answer> {
    var lastError: Exception? = null
    for (attempt in 1..MaxAttempts) {
      val result = request(text, targetLanguage, sourceLanguage)
      result.getOrNull()?.let { return Result.success(it) }

      lastError = result.exceptionOrNull() as? Exception ?: Exception("Google translation failed")
      if (attempt < MaxAttempts) {
        delay(attempt * 500L)
      }
    }
    return Result.failure(lastError ?: Exception("Google translation failed"))
  }

  private fun request(
    text: String,
    targetLanguage: String,
    sourceLanguage: String?,
  ): Result<Answer> =
    runCatching {
      val url =
        Endpoint.toHttpUrl()
          .newBuilder()
          .addQueryParameter("client", "gtx")
          // The language the song was read as, once it is known: auto-detect per chunk is what made
          // a line come back translated from the wrong language.
          .addQueryParameter("sl", sourceLanguage?.takeIf { it.isNotBlank() } ?: "auto")
          .addQueryParameter("tl", targetLanguage)
          .addQueryParameter("dt", "t")
          .addQueryParameter("ie", "UTF-8")
          .addQueryParameter("oe", "UTF-8")
          .addQueryParameter("q", text)
          .build()

      val request = Request.Builder().url(url).get().build()
      client.newCall(request).execute().use { response ->
        val body = response.body.string()
        if (!response.isSuccessful) {
          error("Google translate answered ${response.code}")
        }
        // The answer is a run of segments, each carrying the newlines it was asked with, and the
        // language it was read as sits after them.
        val json = JSONArray(body)
        val segments = json.optJSONArray(0) ?: error("Unexpected answer from Google")
        val translated =
          buildString {
            for (i in 0 until segments.length()) {
              val segment = segments.optJSONArray(i) ?: continue
              append(segment.optString(0))
            }
          }.trimEnd('\n')
        if (translated.isBlank()) error("Google translate returned nothing")

        Answer(
          text = translated,
          sourceLanguage =
            json.optString(2).takeIf { it.isNotBlank() && it != "auto" && it != "null" },
        )
      }
    }

  /** One answer: the translated text, and the language Google read the question in. */
  private data class Answer(val text: String, val sourceLanguage: String?) {
    /** The answer as lines. */
    val lines: List<String>
      get() = text.lines().map { it.trim() }
  }
}
