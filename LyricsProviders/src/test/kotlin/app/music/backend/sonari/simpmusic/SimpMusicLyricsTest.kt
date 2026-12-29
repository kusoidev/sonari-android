package app.music.backend.sonari.simpmusic

import app.music.backend.sonari.simpmusic.models.LyricsData
import org.junit.Assert.assertEquals
import org.junit.Test

class SimpMusicLyricsTest {
  @Test
  fun richTimingSurvivesCloserLineMatchesAndTheOldPreviewLimit() {
    val tracks =
      List(6) { LyricsData(duration = 180, syncedLyrics = "line", plainLyrics = "plain") } +
        LyricsData(duration = 182, richSyncLyrics = "rich") +
        LyricsData(duration = 203, richSyncLyrics = "wrong version") +
        LyricsData(duration = null, richSyncLyrics = "unknown duration")
    assertEquals(
      listOf("rich", "unknown duration", "line", "plain"),
      SimpMusicLyrics.candidates(tracks, 180),
    )
  }
}
