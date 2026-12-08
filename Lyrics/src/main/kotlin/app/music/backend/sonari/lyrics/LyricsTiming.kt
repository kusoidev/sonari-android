package app.music.backend.sonari.lyrics

/**
 * Reads and rewrites the `[mm:ss.xx]` stamps that head a synced line.
 *
 * Editing those stamps by hand is how a song ends up worse than it started: one typo, one stamp in a
 * shape the reader does not recognise, and every line after it is wrong. So the times are never typed
 * here — a line is shifted by a number of milliseconds and the stamp is written back in one shape.
 */
object LyricsTiming {
  /** How far one line can be moved in the editor: ten seconds either way. */
  const val MaxShiftMs = 10_000

  /** One stamp, as wide as what people type: `[1:23]`, `[01:23.45]`, `[0:01:23.450]`, `[01:23,450]`. */
  private val STAMP_REGEX =
    "\\[(\\d{1,3}):(\\d{1,2})(?::(\\d{1,3})(?:[.,](\\d{1,3}))?|[.,](\\d{1,3}))?\\]".toRegex()

  /** The stamps that head a line, all together, as one match. */
  private val HEAD_STAMPS_REGEX =
    "^(?:\\[\\d{1,3}:\\d{1,2}(?::\\d{1,3}(?:[.,]\\d{1,3})?|[.,]\\d{1,3})?\\] ?)+".toRegex()

  /** Every time in [line], in milliseconds, in the order they are written. */
  fun stampsOf(line: String): List<Long> =
    STAMP_REGEX.findAll(line).mapNotNull { match ->
      val first = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
      val second = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
      val hours = match.groupValues[3]
      // The fraction sits after the seconds in `h:mm:ss.xx`, and after the seconds in `mm:ss.xx`.
      val fraction = match.groupValues[4].ifEmpty { match.groupValues[5] }

      when {
        // [h:mm:ss]: the middle group is minutes and the last is seconds.
        hours.isNotEmpty() ->
          first * 3_600_000L + second * 60_000L + (hours.toLongOrNull() ?: 0L) * 1000L +
            fractionMs(fraction)
        // [mm:ss] or [mm:ss.xx], the shape a provider writes.
        else -> first * 60_000L + second * 1000L + fractionMs(fraction)
      }
    }.toList()

  /** The time a line is sung at, which is the first stamp it carries. */
  fun firstStampOf(line: String): Long? = stampsOf(line).firstOrNull()

  /** [line] without the stamps that head it: the words alone, as the editor shows them. */
  fun textOf(line: String): String = line.trimStart().replace(HEAD_STAMPS_REGEX, "").trim()

  /** The stamps of [line], every one moved by [shiftMs], as they are written back. */
  fun stampsAfter(line: String, shiftMs: Int): String =
    stampsOf(line).joinToString(" ") { format((it + shiftMs).coerceAtLeast(0L)) }

  /**
   * [lyrics] with every stamp on the raw lines named in [shifts] moved by that many milliseconds.
   *
   * [shifts] is keyed by the index of the line in [lyrics], not by the index of a parsed entry, so a
   * line that carries several stamps moves as one and a line with none is left exactly as it is.
   */
  fun shift(lyrics: String, shifts: Map<Int, Int>): String {
    if (shifts.isEmpty()) return lyrics
    return lyrics.lines().mapIndexed { index, line ->
      val shiftMs = shifts[index] ?: 0
      if (shiftMs == 0) {
        line
      } else {
        STAMP_REGEX.replace(line) { match ->
          val time = stampsOf(match.value).firstOrNull() ?: return@replace match.value
          format((time + shiftMs).coerceAtLeast(0L))
        }
      }
    }.joinToString("\n")
  }

  /** A time as the one shape this app writes: `[mm:ss.xx]`, minutes never wrapping at an hour. */
  fun format(timeMs: Long): String {
    val safe = timeMs.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = (safe % 60_000L) / 1000L
    val centis = (safe % 1000L) / 10L
    return "[%02d:%02d.%02d]".format(minutes, seconds, centis)
  }

  /** A shift as it is shown: `+1.2s`, `-0.5s`, `0.0s`. */
  fun describeShift(shiftMs: Int): String =
    when {
      shiftMs == 0 -> "0.0s"
      shiftMs > 0 -> "+%.1fs".format(shiftMs / 1000f)
      else -> "%.1fs".format(shiftMs / 1000f)
    }

  /** Two digits are hundredths, one is tenths, three are milliseconds — the fraction of a second. */
  private fun fractionMs(fraction: String): Long =
    when (fraction.length) {
      0 -> 0L
      1 -> (fraction.toLongOrNull() ?: 0L) * 100L
      2 -> (fraction.toLongOrNull() ?: 0L) * 10L
      else -> fraction.take(3).toLongOrNull() ?: 0L
    }
}
