package app.music.backend.sonari.ui.component

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import app.music.backend.sonari.lyrics.WordTimestamp

/** Keep adjacent syllables on one FlowRow line without combining their animation clocks. */
@Composable
internal fun TimedWordFlow(
  count: Int,
  timing: List<WordTimestamp>?,
  content: @Composable (index: Int, spaceAfter: Boolean) -> Unit
) {
  val parts = timing?.takeIf { it.size == count }
  var first = 0
  while (first < count) {
    var last = first
    while (parts != null && last + 1 < count && parts[last + 1].joinsPrevious &&
      parts[last].text.lastOrNull()?.isLatinLetter() == true &&
      parts[last + 1].text.firstOrNull()?.isLatinLetter() == true) last++
    val range = first..last
    val space = last + 1 < count && parts?.get(last + 1)?.joinsPrevious != true
    if (first == last) content(first, space)
    else Row { for (index in range) content(index, index == range.last && space) }
    first = last + 1
  }
}

private fun Char.isLatinLetter() = Character.UnicodeScript.of(code) == Character.UnicodeScript.LATIN
