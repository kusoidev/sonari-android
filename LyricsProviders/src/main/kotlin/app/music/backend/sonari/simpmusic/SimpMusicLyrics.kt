package app.music.backend.sonari.simpmusic

import app.music.backend.sonari.simpmusic.models.LyricsData
import app.music.backend.sonari.simpmusic.models.SimpMusicApiResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlin.math.abs
import kotlinx.serialization.json.Json

object SimpMusicLyrics {
  private const val BASE_URL = "https://api-lyrics.simpmusic.org/v1/"
  private const val FALLBACK_URL = "https://vivi-yt-music-server.onrender.com/v1/"

  private val client by lazy {
    HttpClient(CIO) {
      install(ContentNegotiation) {
        json(
          Json {
            isLenient = true
            ignoreUnknownKeys = true
            explicitNulls = false
          },
        )
      }

      install(HttpTimeout) {
        requestTimeoutMillis = 15000
        connectTimeoutMillis = 10000
        socketTimeoutMillis = 15000
      }

      defaultRequest {
        url(BASE_URL)
        header(HttpHeaders.Accept, "application/json")
        header(HttpHeaders.UserAgent, "SimpMusicLyrics/1.0")
        header(HttpHeaders.ContentType, "application/json")
      }

      expectSuccess = false
    }
  }

  suspend fun getLyricsByVideoId(videoId: String): List<LyricsData> {
    val primaryAttempt =
      runCatching {
          val response = client.get(BASE_URL + videoId)

          if (response.status == HttpStatusCode.OK) {
            val apiResponse = response.body<SimpMusicApiResponse>()
            if (apiResponse.success) {
              apiResponse.data
            } else {
              emptyList() // Successfully responded, but no lyrics
            }
          } else {
            null // Return null to trigger fallback (e.g. 502, 403, etc.)
          }
        }
        .getOrNull()

    if (primaryAttempt != null) {
      return primaryAttempt
    }

    // Fallback attempt
    return runCatching {
        val response = client.get(FALLBACK_URL + videoId)

        if (response.status == HttpStatusCode.OK) {
          val apiResponse = response.body<SimpMusicApiResponse>()
          if (apiResponse.success) {
            apiResponse.data
          } else {
            emptyList()
          }
        } else {
          emptyList()
        }
      }
      .getOrDefault(emptyList())
  }

  suspend fun getLyrics(
    videoId: String,
    duration: Int = 0,
  ): Result<String> = runCatching {
    candidates(getLyricsByVideoId(videoId), duration).firstOrNull()
      ?: throw IllegalStateException("Lyrics unavailable")
  }

  suspend fun getAllLyrics(
    videoId: String,
    duration: Int = 0,
    callback: (String) -> Unit,
  ) {
    candidates(getLyricsByVideoId(videoId), duration).forEach(callback)
  }

  internal fun candidates(tracks: List<LyricsData>, duration: Int): List<String> {
    val matches =
      tracks
        .filter { duration <= 0 || it.duration == null || it.duration <= 0 || abs(it.duration - duration) <= 10 }
        .sortedBy { track ->
          when {
            duration <= 0 -> 0
            track.duration == null || track.duration <= 0 -> Int.MAX_VALUE
            else -> abs(track.duration - duration)
          }
        }
    // A closer duration is only a tie-breaker within a timing format.
    return buildList {
      matches.mapNotNullTo(this) { it.richSyncLyrics?.takeIf(String::isNotBlank) }
      matches.mapNotNullTo(this) { it.syncedLyrics?.takeIf(String::isNotBlank) }
      matches.firstNotNullOfOrNull { it.plainLyrics?.takeIf(String::isNotBlank) }?.let(::add)
    }.distinct()
  }
}
