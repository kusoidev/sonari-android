package app.music.backend.sonari.youlyplus

import app.music.backend.sonari.youlyplus.models.LyricsItem
import app.music.backend.sonari.youlyplus.models.Syllable
import org.junit.Assert.assertEquals
import org.junit.Test

class TimedLrcTest {
  private fun encode(line: String?, vararg text: String) = listOf(
    LyricsItem(line, 1000, syllabus = text.mapIndexed { i, part -> Syllable(part, 1000L + i * 100) })
  ).convertToLrc()

  @Test fun alignSyllablesToThePlainLine() {
    assertEquals("[00:01.000]<00:01.000>Go <00:01.100>to<00:01.200>geth<00:01.300>er",
      encode("Go together", "Go", "to ", "geth", "er"))
    assertEquals("[00:01.000]<00:01.000>朝<00:01.100>光", encode("朝光", "朝", "光"))
  }

  @Test fun useAvailableSpacingWithoutAMatchingLine() {
    assertEquals("[00:01.000]<00:01.000>Go <00:01.100>out<00:01.200>side",
      encode(null, "Go ", "out", "side"))
    assertEquals("[00:01.000]<00:01.000>Go <00:01.100>now", encode("other", "Go", "now"))
    assertEquals("[00:01.000]Plain text", encode("Plain text"))
  }
}
