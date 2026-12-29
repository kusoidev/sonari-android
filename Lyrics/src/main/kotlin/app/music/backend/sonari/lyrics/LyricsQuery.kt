package app.music.backend.sonari.lyrics

private val TRAILING_LYRICS_TAG =
  Regex(
    "\\s*(?:\\([^()]*\\)|\\[[^\\[\\]]*\\]|【[^【】]*】|「[^「」]*」)\\s*$",
    RegexOption.IGNORE_CASE,
  )

private val LYRICS_TAG_CONTENT =
  Regex(
    "\\b(?:lyrics?|lyric\\s+video|official\\s+(?:audio|video|visualizer)|(?:audio|video|visualizer|mv|pv))\\b",
    RegexOption.IGNORE_CASE,
  )

private val ARTIST_TITLE_SEPARATOR = Regex("\\s+-\\s+")
private val VERSION_ONLY_SUFFIX =
  Regex(
    "^(?:live|remix|edit|acoustic|instrumental|karaoke|demo|version|mix|mono|stereo|radio|extended|slowed|sped\\s+up|nightcore)\\b",
    RegexOption.IGNORE_CASE,
  )

/** Normalizes provider search metadata without changing the song's stored metadata. */
data class LyricsQuery(val title: String, val artist: String)

fun normalizeLyricsQuery(rawTitle: String, rawArtist: String): LyricsQuery {
  val title = removeTrailingLyricsTags(rawTitle)
  val artist = rawArtist.trim()
  val parts = title.split(ARTIST_TITLE_SEPARATOR, limit = 2)

  if (parts.size == 2) {
    val possibleArtist = parts[0].trim()
    val possibleTitle = removeTrailingLyricsTags(parts[1])
    val artistMatches =
      artist.equals(possibleArtist, ignoreCase = true) ||
        artist.contains(possibleArtist, ignoreCase = true) ||
        possibleArtist.contains(artist, ignoreCase = true)

    if (
      possibleArtist.isNotBlank() &&
        possibleTitle.isNotBlank() &&
        !artistMatches &&
        !VERSION_ONLY_SUFFIX.matches(possibleTitle)
    ) {
      return LyricsQuery(possibleTitle, possibleArtist)
    }
  }

  return LyricsQuery(title, artist)
}

private fun removeTrailingLyricsTags(value: String): String {
  var result = value.trim()
  while (true) {
    val match = TRAILING_LYRICS_TAG.find(result) ?: break
    if (!LYRICS_TAG_CONTENT.containsMatchIn(match.value)) break
    result = result.removeRange(match.range).trim()
  }
  return result
}
