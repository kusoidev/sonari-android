package app.music.backend.sonari.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import app.music.backend.sonari.utils.InnerTubeXResolver
import app.music.backend.sonari.utils.PlayerClient
import java.io.InterruptedIOException

/**
 * Fetches a stream as a run of bounded ranges instead of one open-ended read.
 *
 * googlevideo paces a continuous response down to roughly playback speed: ask for a whole track in
 * one request and it arrives at about 15kB/s, barely ahead of the rate it is being consumed at. Ask
 * for the same bytes as bounded ranges and each one is served at line rate — measured on the same
 * track, over the same connection, seconds apart:
 * ```
 *   GET (unbounded)               15.5 kB/s
 *   Range: bytes=0-2097151         5.7 MB/s
 * ```
 *
 * That is the difference between a player that can build a buffer and one that can only just keep
 * up, and it is why a stall never recovers into a cushion: there is no spare bandwidth to catch up
 * with.
 *
 * [AudioCache] already fetches this way — it is why read-ahead can put a whole track on disk in the
 * time between songs. This puts the player's own reads on the same footing, which matters for the
 * track being listened to right now: read-ahead deliberately never touches it (Media3 locks a cache
 * entry to one writer), so without this it is the one track that always streams throttled.
 *
 * Transparent to everything above it.
 * [CacheDataSource][androidx.media3.datasource.cache.CacheDataSource] sees one continuous stream of
 * the length it asked for. Bounded requests are split too, so no caller can exceed
 * [PlayerClient.rangeBytesFor].
 *
 * A server that answers a range with less than was asked for — a short `Content-Range`, a 200 that
 * ignores the range, or a track shorter than the `clen` in the URL — is not chased with more ranged
 * requests. The first short answer switches the rest of the track to one plain stream, because the
 * bytes are gone, not throttled, and reading past the real end is what Media3 turns into
 * `POSITION_OUT_OF_RANGE (2008)` / an extractor `EOFException`.
 */
@UnstableApi
class ChunkedDataSource(
  private val upstream: DataSource,
  private val chunkBytes: Long,
) : DataSource {

  private var baseSpec: DataSpec? = null
  private var position = 0L
  private var chunkBytesLeft = 0L
  private var chunkOpen = false
  private var rangeBytes = chunkBytes

  /** Bytes the caller asked for, or [C.LENGTH_UNSET] when it left the end open. */
  private var requestedBytes = C.LENGTH_UNSET.toLong()
  private var delivered = 0L

  /** Set when the request can't be improved on, and is simply forwarded. */
  private var passthrough = false

  /** Set once a range came back short and the rest of the track is being streamed directly. */
  private var directStream = false

  private var reported = false

  override fun addTransferListener(transferListener: TransferListener) {
    upstream.addTransferListener(transferListener)
  }

  /**
   * The total size has to be known up front, or there is no way to say where the last range ends.
   * Every progressive googlevideo URL carries it as `clen`, which costs nothing to read; anything
   * else is forwarded as-is.
   */
  override fun open(dataSpec: DataSpec): Long {
    baseSpec = dataSpec
    position = dataSpec.position
    directStream = false
    reported = false
    delivered = 0L
    requestedBytes = dataSpec.length
    rangeBytes = minOf(chunkBytes, PlayerClient.rangeBytesFor(dataSpec.uri.toString()))

    val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
    if (total == null) {
      passthrough = true
      chunkOpen = true
      chunkBytesLeft = 0L
      // Reported, not just thrown. Nothing but googlevideo carries `clen`,
      // so every module stream comes through this branch — and this was
      // the one open in the app whose refusal was neither logged nor
      // handed anywhere. A dead Tidal URL surfaced as a bare
      // ExoPlaybackException with not one line naming the server that
      // produced it or the status it produced.
      try {
        return upstream.open(dataSpec)
      } catch (e: Exception) {
        if (e !is InterruptedIOException) {
          // `host` is null exactly when the URL was too broken to
          // parse, which is the case most in need of naming — so fall
          // back to the string itself rather than logging "null".
          val who = dataSpec.uri.host ?: dataSpec.uri.toString().take(120)
          timber.log.Timber.w(TAG, "$who refused the stream: ${e.message}")
          report(dataSpec, e)
        }
        throw e
      }
    }

    passthrough = false
    val length =
      if (dataSpec.length == C.LENGTH_UNSET.toLong()) total - position
      else dataSpec.length
    val available = (total - position).coerceAtLeast(0L)
    val answer = if (length == C.LENGTH_UNSET.toLong()) available else minOf(length, available)
    if (answer <= 0L) {
      chunkBytesLeft = 0L
      return 0L
    }

    val first = minOf(rangeBytes, answer)
    val opened = openChunk(first)
    if (isShort(opened)) {
      // The URL's `clen` promised more than the server will send. Open the rest as one plain
      // request so the player reads until the server stops instead of walking into the short
      // end of a range and getting a 416.
      timber.log.Timber.w(
        TAG,
        "range $position answered short (${opened ?: first} of $first bytes); streaming directly",
      )
      openDirectStream()
    }
    return answer
  }

  /**
   * Opens the range at [position] for up to [length] bytes.
   *
   * @return how many bytes the server said it would send, when its headers narrow the range
   *   (a 206 `Content-Range`); null when the answer left it at the requested length.
   */
  private fun openChunk(length: Long): Long? {
    val spec = requireNotNull(baseSpec).buildUpon().setPosition(position).setLength(length).build()
    try {
      upstream.open(spec)
    } catch (e: Exception) {
      // Which client minted the URL is the first thing worth knowing when
      // a range is refused, and it isn't recoverable from anywhere else by
      // the time this surfaces as a playback error. A cancelled read-ahead
      // arrives here too and means nothing — see [AudioCache.prefetchQueue].
      if (e !is InterruptedIOException) {
        timber.log.Timber.w(
          TAG,
          "range $position-${position + length - 1} refused for " +
            "${spec.uri.getQueryParameter("c")}: ${e.message}",
        )
        // This is the only place a refusal of the *real* fetch is seen.
        // Left here it is just a failed track; handed back, it is the
        // one piece of evidence that retiring the client rests on.
        report(spec, e)
      }
      throw e
    }
    chunkBytesLeft = length
    chunkOpen = true
    return requestedSpanFromHeaders()
  }

  /** True when a server's range answer covers fewer bytes than were asked for. */
  private fun isShort(span: Long?): Boolean = span != null && span < chunkBytesLeft

  /**
   * The number of bytes the last answer actually carries at [position], when its headers narrow
   * the range the URL asked for. Null means the server gave no reason to doubt the request — an
   * ordinary 206 carries `Content-Length` equal to the range, which is not worth parsing twice.
   */
  private fun requestedSpanFromHeaders(): Long? {
    val headers = upstream.getResponseHeaders() ?: return null
    val contentRange =
      headers.entries
        .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
        ?.value
        ?.lastOrNull()
        ?.let(::parseContentRange)
    if (contentRange != null && contentRange < chunkBytesLeft) return contentRange
    val status =
      headers.entries
        .firstOrNull { it.key.equals(":status", ignoreCase = true) }
        ?.value
        ?.lastOrNull()
        ?.trim()
    // A 200 to a ranged request is the server ignoring the range and sending from byte 0.
    if (status != null && status != "206") return 0L
    return null
  }

  /**
   * Bytes this range has left, given a `Content-Range` like `bytes 1000-1999/5000`,
   * `bytes 1000-1999/*`, or `bytes */0` (416). Null when the header says nothing about a span.
   */
  private fun parseContentRange(header: String): Long? {
    val body = header.trim().substringAfter(" ", "").trim()
    if (body.isEmpty()) return null
    if (body.startsWith("*/")) return 0L
    val span = body.substringBefore("/")
    val start = span.substringBefore("-").toLongOrNull() ?: return null
    val end = span.substringAfter("-", "").toLongOrNull() ?: return null
    if (end < start) return 0L
    if (start > position) return 0L
    return (end - start + 1) - (position - start)
  }

  /** Replaces the current request with one plain response from [position], to the end. */
  private fun openDirectStream() {
    closeChunk()
    val spec =
      requireNotNull(baseSpec)
        .buildUpon()
        .setPosition(position)
        .setLength(C.LENGTH_UNSET.toLong())
        .build()
    try {
      upstream.open(spec)
    } catch (e: Exception) {
      if (e !is InterruptedIOException) {
        timber.log.Timber.w(TAG, "direct stream refused for ${spec.uri}: ${e.message}")
        report(spec, e)
      }
      throw e
    }
    directStream = true
    chunkOpen = true
    chunkBytesLeft = 0L
  }

  /**
   * Hands a refusal back to whoever minted the URL that was refused.
   *
   * [StreamResolver] sorts out whether the URL was one of its own — see
   * [InnerTubeXResolver.onRefused]. Anything that isn't a refusal, or isn't from a client it
   * models, costs nothing here.
   */
  private fun report(spec: DataSpec, e: Exception) {
    if (!reported && e is HttpDataSource.InvalidResponseCodeException) {
      reported = true
      InnerTubeXResolver.onRefused(spec.uri.toString())
    }
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (passthrough) return upstream.read(buffer, offset, length)
    if (directStream) {
      val read = upstream.read(buffer, offset, length)
      if (read != C.RESULT_END_OF_INPUT) delivered += read
      return read
    }
    if (requestedBytes != C.LENGTH_UNSET.toLong() && delivered >= requestedBytes) {
      return C.RESULT_END_OF_INPUT
    }

    // A range that ends early is re-opened for the part that didn't
    // arrive, which is also how the step to the next range happens. The
    // attempt limit is what stops a server that has decided to send
    // nothing from spinning here forever.
    repeat(MAX_EMPTY_RANGES) {
      if (chunkBytesLeft == 0L) {
        closeChunk()
        val wanted =
          if (requestedBytes == C.LENGTH_UNSET.toLong()) rangeBytes
          else minOf(rangeBytes, (requestedBytes - delivered).coerceAtLeast(0L))
        if (wanted <= 0L) return C.RESULT_END_OF_INPUT
        val span = openChunk(wanted)
        if (isShort(span)) {
          timber.log.Timber.w(
            TAG,
            "range $position answered short (${span ?: wanted} of $wanted bytes); streaming directly",
          )
          openDirectStream()
          val read = upstream.read(buffer, offset, length)
          if (read != C.RESULT_END_OF_INPUT) delivered += read
          return read
        }
      }
      val read = upstream.read(buffer, offset, minOf(length.toLong(), chunkBytesLeft).toInt())
      if (read != C.RESULT_END_OF_INPUT) {
        position += read
        chunkBytesLeft -= read
        delivered += read
        return read
      }
      // EOF before the range was filled: re-open where we actually stopped.
      chunkBytesLeft = 0L
    }
    return C.RESULT_END_OF_INPUT
  }

  private fun closeChunk() {
    if (chunkOpen) {
      try {
        upstream.close()
      } catch (_: Exception) {}
      chunkOpen = false
    }
  }

  override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

  override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

  override fun close() {
    closeChunk()
    baseSpec = null
    chunkBytesLeft = 0L
    requestedBytes = C.LENGTH_UNSET.toLong()
    delivered = 0L
    passthrough = false
    directStream = false
    reported = false
  }

  private companion object {
    const val TAG = "Sonari"

    /** Enough to ride out a truncated range, not enough to hang on a dead one. */
    const val MAX_EMPTY_RANGES = 3
  }

  /** Wraps [upstream]'s sources so everything opened through it is ranged. */
  class Factory(
    private val upstream: DataSource.Factory,
    private val chunkBytes: Long,
  ) : DataSource.Factory {
    override fun createDataSource(): DataSource =
      ChunkedDataSource(upstream.createDataSource(), chunkBytes)
  }
}
