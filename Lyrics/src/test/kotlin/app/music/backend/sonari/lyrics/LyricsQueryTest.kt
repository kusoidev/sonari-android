package app.music.backend.sonari.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsQueryTest {
  @Test
  fun removesTrailingLyricsTag() {
    assertEquals(
      LyricsQuery("Love Me Not", "Ravyn Lenae"),
      normalizeLyricsQuery("Ravyn Lenae - Love Me Not (Lyrics)", "R&BHype, R"),
    )
  }

  @Test
  fun keepsArtistWhenTitleIsNotArtistPrefixed() {
    assertEquals(
      LyricsQuery("Love Me Not", "Ravyn Lenae"),
      normalizeLyricsQuery("Love Me Not [Official Audio]", "Ravyn Lenae"),
    )
  }

  @Test
  fun wordTimedLyricsWinOverLineTimedLyrics() {
    assertTrue(LyricsUtils.hasWordSyncedLyrics("[00:01.00]<00:01.00>word"))
    assertFalse(LyricsUtils.hasWordSyncedLyrics("[00:01.00]word"))
  }
}
