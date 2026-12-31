package app.music.backend.sonari.lyrics

internal fun List<WordTimestamp>.displayText(): String = buildString {
  for (part in this@displayText) {
    if (isNotEmpty() && !part.joinsPrevious) append(' ')
    append(part.text)
  }
}

private object EnglishWords {
  private val entries by lazy {
    javaClass.getResourceAsStream("/sonari/english.txt")?.bufferedReader()?.use { it.readLines() }
      .orEmpty()
  }

  operator fun contains(word: String) = entries.binarySearch(word) >= 0
}

// Older YouLyPlus exports inserted a space at every tag. Only join a dictionary word
// containing a non-word fragment; real phrases such as "a way" remain ambiguous.
internal fun repairLegacySpacing(parts: MutableList<WordTimestamp>) {
  if (parts.size < 2) return
  val tokens = parts.map { it.text.trim { c -> c in "\"“”.,!?;:()" }.lowercase() }
  var first = 0
  while (first < parts.lastIndex) {
    var joined = ""
    var fragment = false
    var best = first
    for (last in first..minOf(first + 4, parts.lastIndex)) {
      val token = tokens[last]
      val raw = parts[last].text
      if (token.isEmpty() || token.any { it !in 'a'..'z' } || joined.length + token.length > 18) break
      if (last > first && raw.first() !in 'a'..'z') break
      if (last > first && parts[last - 1].text.last().isLetter().not()) break
      joined += token
      if (token !in EnglishWords || (last > first && token == "ed")) fragment = true
      if (last > first && fragment && joined.length >= 4 && joined in EnglishWords) best = last
    }
    for (i in first + 1..best) parts[i] = parts[i].copy(joinsPrevious = true)
    first = best + 1
  }
}
