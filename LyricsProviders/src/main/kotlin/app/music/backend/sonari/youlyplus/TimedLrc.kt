package app.music.backend.sonari.youlyplus

import app.music.backend.sonari.youlyplus.models.LyricsItem
import java.util.Locale

internal fun List<LyricsItem>.convertToLrc(): String? =
  if (isEmpty()) null else joinToString("\n") { item ->
    val parts = item.syllabus.orEmpty().filterNot { it.text.isNullOrBlank() }
    val line = item.text.orEmpty().trim()
    val gaps = line.gapsBefore(parts.map { it.text.orEmpty().trim() })
    val hasSpaces = item.syllabus.orEmpty().any { it.text.orEmpty().any(Char::isWhitespace) }
    buildString {
      append(stamp(item.time ?: 0L, false))
      if (item.syllabus.orEmpty().any { it.isBackground == true }) append("{bg}")
      if (parts.isEmpty()) append(line)
      var spacePending = false
      var i = 0
      for (part in item.syllabus.orEmpty()) {
        val raw = part.text.orEmpty()
        if (raw.isBlank()) {
          if (raw.isNotEmpty()) spacePending = true
          continue
        }
        val space = gaps?.get(i) ?: (!hasSpaces || spacePending || raw.first().isWhitespace())
        if (i > 0 && space) append(' ')
        append(stamp(part.time ?: 0L, true))
        append(raw.trim())
        spacePending = raw.last().isWhitespace()
        i++
      }
    }
  }

// Only trust the plain line when every syllable matches in order, including punctuation.
private fun String.gapsBefore(parts: List<String>): BooleanArray? {
  var cursor = 0
  val gaps = BooleanArray(parts.size)
  for ((i, part) in parts.withIndex()) {
    val before = cursor
    while (cursor < length && this[cursor].isWhitespace()) cursor++
    gaps[i] = cursor != before
    if (!startsWith(part, cursor)) return null
    cursor += part.length
  }
  return gaps.takeIf { cursor == length }
}

private fun stamp(ms: Long, syllable: Boolean): String {
  val time = String.format(Locale.ROOT, "%02d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
  return if (syllable) "<$time>" else "[$time]"
}
