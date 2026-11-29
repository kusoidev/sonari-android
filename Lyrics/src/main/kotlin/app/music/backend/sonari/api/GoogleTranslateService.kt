package app.music.backend.sonari.api

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/**
 * Google's public translate endpoint: no account, no key and no model to choose.
 *
 * It answers a wall of translated text for what it is given, so a handful of lines go in one
 * request and are split back apart on the newlines. When a chunk comes back as a single paragraph
 * instead, its lines are asked for one by one, which is the only way to keep every line on its own
 * line for the singer.
 */
object GoogleTranslateService {
  private val client =
    OkHttpClient.Builder()
      .connectTimeout(30, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()

  private const val Endpoint = "https://translate.googleapis.com/translate_a/single"

  /** Lines per request: few enough calls to stay quick, small enough to keep lines in order. */
  private const val LinesPerRequest = 8

  suspend fun translate(
    text: String,
    targetLanguage: String,
    onLog: ((String) -> Unit)? = null,
  ): Result<List<String>> =
    withContext(Dispatchers.IO) {
      val lines = text.lines()
      if (text.isBlank()) {
        return@withContext Result.failure(Exception("Input text is empty"))
      }

      val target = plainLanguage(targetLanguage)
      onLog?.invoke("Translating lyrics...")

      val translated = ArrayList<String>(lines.size)
      var index = 0
      while (index < lines.size) {
        val chunk = lines.subList(index, minOf(index + LinesPerRequest, lines.size))
        index += chunk.size

        val whole = fetch(chunk.joinToString("\n"), target)
        val wholeText = whole.getOrNull()
        if (wholeText == null) {
          return@withContext Result.failure(
            whole.exceptionOrNull() ?: Exception("Google translation failed")
          )
        }

        val parts = wholeText.split("\n")
        if (parts.size == chunk.size) {
          translated.addAll(parts)
          continue
        }

        // It all came back as one paragraph, so each line is asked for on its own instead.
        onLog?.invoke("Translating line by line...")
        for (line in chunk) {
          val single = fetch(line, target)
          val singleText = single.getOrNull()
          if (singleText == null) {
            return@withContext Result.failure(
              single.exceptionOrNull() ?: Exception("Google translation failed")
            )
          }
          translated.add(singleText)
        }
      }

      Result.success(translated)
    }

  suspend fun testConnection(targetLanguage: String = "en"): Result<String> =
    withContext(Dispatchers.IO) {
      fetch("Hello", plainLanguage(targetLanguage))
        .map { "Connected to Google Translate!" }
    }

  /** Google wants a plain language code, not the tag the app stores for a language. */
  private fun plainLanguage(language: String): String =
    language.substringBefore('-').lowercase().ifBlank { "en" }

  private fun fetch(text: String, targetLanguage: String): Result<String> =
    runCatching {
      val url =
        Endpoint.toHttpUrl()
          .newBuilder()
          .addQueryParameter("client", "gtx")
          .addQueryParameter("sl", "auto")
          .addQueryParameter("tl", targetLanguage)
          .addQueryParameter("dt", "t")
          .addQueryParameter("q", text)
          .build()

      val request = Request.Builder().url(url).get().build()
      client.newCall(request).execute().use { response ->
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
          error("Google translate answered ${response.code}")
        }
        val segments = JSONArray(body).optJSONArray(0) ?: error("Unexpected answer from Google")
        val text = buildString {
          for (i in 0 until segments.length()) {
            val segment = segments.optJSONArray(i) ?: continue
            append(segment.optString(0))
          }
        }
        if (text.isBlank()) error("Google translate returned nothing")
        text
      }
    }
}
