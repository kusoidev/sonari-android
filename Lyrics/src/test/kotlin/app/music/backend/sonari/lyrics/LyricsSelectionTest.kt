package app.music.backend.sonari.lyrics

import android.content.Context
import app.music.backend.sonari.db.entities.LyricsEntity
import app.music.backend.sonari.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsSelectionTest {
  private val request = LyricsRequest("id", LyricsQuery("title", "artist"), 180, null)
  private val line = "[00:24.36]朝の光"
  private val rich = "[00:24.36] <00:24.36>朝の <00:25.21>光"

  private class Fake(
    override val name: String,
    val respond: suspend ((String) -> Unit) -> Unit,
  ) : LyricsProvider {
    override fun isEnabled(context: Context) = true
    override suspend fun getLyrics(
      id: String, title: String, artist: String, duration: Int, album: String?,
    ) = Result.success("[00:10.00]single result")

    override suspend fun getAllLyrics(
      id: String, title: String, artist: String, duration: Int, album: String?,
      callback: (String) -> Unit,
    ) = respond(callback)
  }

  @Test fun picksWordTimingEvenWhenItArrivesLaterWithinAnotherProvider() = runBlocking {
    val fast = Fake("fast") { it(line) }
    val slow = Fake("slow") { it(line); delay(5); it(rich); it("plain") }
    assertEquals(LyricsResult("slow", rich), request.best(listOf(fast, slow)))
  }

  @Test fun keepsTimingEmittedBeforeTimeoutAndUsesProviderOrderForTies() = runBlocking {
    val preferred = Fake("preferred") { it(rich); awaitCancellation() }
    val second = Fake("second") { it("[00:01.00]text\n<text:1.0:1.5>") }
    assertEquals(LyricsResult("preferred", rich), request.best(listOf(preferred, second), 250))
  }

  @Test fun fallsBackToLineThenPlainThenNothing() = runBlocking {
    val plain = Fake("plain") { it("plain") }
    val lines = Fake("lines") { it(line) }
    val empty = Fake("empty") { it("  "); it(LYRICS_NOT_FOUND) }
    assertEquals(line, request.best(listOf(plain, lines, empty))?.lyrics)
    assertEquals("plain", request.best(listOf(plain, empty))?.lyrics)
    assertNull(request.best(listOf(empty)))
  }

  @Test fun protectsEverySavedRowRegardlessOfProviderOrTiming() {
    assertFalse(null.hasSavedLyrics())
    assertFalse(LyricsEntity("id", LYRICS_NOT_FOUND).hasSavedLyrics())
    for (value in listOf("", "manual edit", line, rich)) {
      for (provider in listOf("Manual", "Unknown", "SimpMusic")) {
        assertTrue(LyricsEntity("id", value, provider).hasSavedLyrics())
      }
    }
  }
}
