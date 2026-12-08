package app.music.backend.sonari.utils

import app.music.backend.sonari.lyrics.LyricsTiming
import app.music.backend.sonari.lyrics.LyricsUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTimingTest {
  @Test
  fun zeroTimestampLyricsRemainReadableWithoutFollowingPlayback() {
    val lyrics = "[00:00.00]First line\n[00:00.00]Second line"

    assertFalse(LyricsUtils.hasSyncedLyrics(lyrics))
    assertEquals(listOf("First line", "Second line"), LyricsUtils.parseLyrics(lyrics).map { it.text })
  }

  @Test
  fun metadataTagsDoNotTurnPlainLyricsIntoSyncedLyrics() {
    assertFalse(LyricsUtils.hasSyncedLyrics("[ar:Artist]\nFirst line\nSecond line"))
  }

  @Test
  fun realTimingIsRecognizedAfterWhitespaceAndMetadata() {
    assertTrue(LyricsUtils.hasSyncedLyrics("\n[ar:Artist]\n[00:00.00]First line\n[00:12.50]Second line"))
  }

  @Test
  fun aStampTypedByHandInAnyShapeIsStillRead() {
    // `[0:00:00]` is what the editor used to produce, and it used to unsync the whole song.
    val lyrics = "[0:00:05]First line\n[0:00:12.50]Second line"

    assertTrue(LyricsUtils.hasSyncedLyrics(lyrics))
    assertEquals(
      listOf("First line", "Second line"),
      LyricsUtils.parseLyrics(lyrics).map { it.text },
    )
  }

  @Test
  fun aLineIsMovedByWritingItsStampBackInOneShape() {
    val lyrics = "[00:12.50]First line\n[00:20.00]Second line"

    assertEquals(
      "[00:14.00]First line\n[00:20.00]Second line",
      LyricsTiming.shift(lyrics, mapOf(0 to 1500)),
    )
  }

  @Test
  fun aLineMovedBeforeTheStartStopsAtZero() {
    assertEquals("[00:00.00]First line", LyricsTiming.shift("[00:01.00]First line", mapOf(0 to -5000)))
  }
}
