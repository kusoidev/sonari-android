package app.music.backend.sonari.lyrics

import android.content.Context
import app.music.backend.sonari.constants.LyricsProviderOrderKey
import app.music.backend.sonari.db.MusicDatabase
import app.music.backend.sonari.db.entities.LyricsEntity
import app.music.backend.sonari.models.MediaMetadata
import app.music.backend.sonari.utils.NetworkConnectivityObserver
import app.music.backend.sonari.utils.dataStore
import app.music.backend.sonari.utils.get
import app.music.backend.sonari.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class LyricsHelper
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val networkConnectivity: NetworkConnectivityObserver,
  private val database: MusicDatabase,
) {
  private val inFlight = ConcurrentHashMap<String, Deferred<LyricsResult?>>()
  private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private fun resolveLyricsProviders(): List<LyricsProvider> {
    val saved = LyricsProviderRegistry.deserializeProviderOrder(context.dataStore[LyricsProviderOrderKey].orEmpty())
    return (saved + LyricsProviderRegistry.getDefaultProviderOrder()).distinct()
      .mapNotNull { LyricsProviderRegistry.getProviderByName(it) }
      .filter { provider ->
        try {
          provider.isEnabled(context)
        } catch (e: Exception) {
          reportException(e)
          false
        }
      }
  }

  private suspend fun fetch(request: LyricsRequest): LyricsResult? {
    val created = fetchScope.async(start = CoroutineStart.LAZY) { request.best(resolveLyricsProviders()) }
    val existing = inFlight.putIfAbsent(request.id, created)
    if (existing != null) {
      created.cancel()
      return existing.await()
    }
    created.invokeOnCompletion { inFlight.remove(request.id, created) }
    created.start()
    return created.await()
  }

  suspend fun ensureLyrics(metadata: MediaMetadata) =
    ensureLyrics(
      metadata.id,
      metadata.title,
      metadata.artists.joinToString { it.name },
      metadata.duration,
      metadata.album?.title,
    )

  suspend fun ensureLyrics(
    mediaId: String,
    title: String,
    artist: String,
    duration: Int,
    album: String?,
  ): Unit = withContext(Dispatchers.IO) {
    val existing = database.lyricsOnce(mediaId)
    if (existing.hasSavedLyrics()) return@withContext
    val request = LyricsRequest(mediaId, normalizeLyricsQuery(title, artist), duration, album)
    val best = if (networkConnectivity.isCurrentlyConnected()) fetch(request) else null
    if (best == null && existing != null) return@withContext
    val selected = LyricsEntity(
      mediaId,
      best?.lyrics ?: LyricsEntity.LYRICS_NOT_FOUND,
      best?.providerName ?: "Unknown",
    )
    database.withTransaction {
      // Recheck under the write lock: the user may have edited the lyrics during the search.
      if (!lyricsOnce(mediaId).hasSavedLyrics()) upsert(selected)
    }
  }

  suspend fun getAllLyrics(
    mediaId: String,
    songTitle: String,
    songArtists: String,
    duration: Int,
    album: String? = null,
    callback: (LyricsResult) -> Unit,
  ) = coroutineScope {
    if (!networkConnectivity.isCurrentlyConnected()) return@coroutineScope
    val request = LyricsRequest(mediaId, normalizeLyricsQuery(songTitle, songArtists), duration, album)
    resolveLyricsProviders().forEach { provider -> launch { request.collect(provider, callback) } }
  }
}

data class LyricsResult(
  val providerName: String,
  val lyrics: String,
)
