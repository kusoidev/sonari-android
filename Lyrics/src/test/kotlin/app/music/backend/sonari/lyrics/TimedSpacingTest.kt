package app.music.backend.sonari.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimedSpacingTest {
  private fun read(raw: String) = LyricsUtils.parseLyrics("[00:01.00]$raw").single()

  @Test fun savedSyllablesKeepEveryClock() {
    val entry = read("<00:03.196>for <00:03.396>ev <00:04.105>er<00:04.454>")
    assertEquals("forever", entry.text)
    val parts = entry.words!!
    assertEquals(listOf("for", "ev", "er"), parts.map { it.text })
    assertEquals(listOf(false, true, true), parts.map { it.joinsPrevious })
    assertEquals(4.105, parts[2].startTime, 0.0001)
    assertEquals(4.454, parts[2].endTime, 0.0001)
  }

  @Test fun legacySeparatedFragments() {
    assertEquals("together", read("<00:04.976>to <00:05.016>geth <00:05.776>er").text)
    assertEquals("ever", read("<00:01.00>ev <00:02.00>er").text)
    assertEquals("special!", read("<00:01.00>spe <00:02.00>cial!").text)
    assertEquals("stressful", read("<00:01.00>stress <00:02.00>ful").text)
    assertEquals("wanted", read("<00:01.00>want <00:02.00>ed").text)
  }

  @Test fun genuineSpacesAndAmbiguousWordsStaySeparate() {
    assertEquals("a way in to", read("<00:01.00>a <00:02.00>way <00:03.00>in <00:04.00>to").text)
    assertEquals("Speak now", read("<00:01.00>Speak<00:02.00> now").text)
    assertEquals("For Ed", read("<00:01.00>For <00:02.00>Ed").text)
  }

  @Test fun explicitSpacingTakesPrecedence() {
    val line = read("{agent:v1}{bg}<00:01.00>Hel<00:01.50>lo<00:02.00>, <00:02.20>moon")
    assertEquals("Hello, moon", line.text)
    assertEquals("v1", line.agent)
    assertEquals(true, line.isBackground)
    assertEquals(listOf(false, true, true, false), line.words!!.map { it.joinsPrevious })
    assertEquals("朝の光", read("<00:01.00>朝<00:01.20>の<00:01.50>光").text)
    assertEquals("Before dawn", read("Before <00:02.00>dawn").text)
  }

  @Test fun normalLineSyncIsUntouched() {
    val entry = read("to geth er")
    assertEquals("to geth er", entry.text)
    assertNull(entry.words)
  }
}
