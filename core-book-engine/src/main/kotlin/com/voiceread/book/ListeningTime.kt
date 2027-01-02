package com.voiceread.book

import java.util.Locale
import kotlin.math.roundToLong

/**
 * English fork: how long a book takes to listen to, and how much of that is left.
 *
 * Nothing is measured from audio that does not exist yet. The estimate is the number of characters
 * divided by how many characters the voices get through in a second, divided by the listening
 * speed. The rate starts at [DEFAULT_CHARS_PER_SECOND] (ordinary narration in English) and is
 * corrected by [SpeechRateMeter] from the lines this phone has actually heard made, so it follows
 * the voices in use. Pauses between lines are not counted, so a real listen runs a little longer.
 */
object ListeningTime {
    const val DEFAULT_CHARS_PER_SECOND = 14f

    class Estimate(val totalSeconds: Long, val leftSeconds: Long)

    fun seconds(chars: Long, charsPerSecond: Float, speed: Float): Long {
        val rate = (if (charsPerSecond > 0f) charsPerSecond else DEFAULT_CHARS_PER_SECOND) * (if (speed > 0f) speed else 1f)
        return (chars.coerceAtLeast(0L) / rate.toDouble()).roundToLong()
    }

    /**
     * [chapterChars] is the length of every chapter; the listener is [charsIntoChapter] characters
     * into chapter [chapterIndex]. Null while the lengths are not known.
     */
    fun estimate(chapterChars: List<Int>, chapterIndex: Int, charsIntoChapter: Int, charsPerSecond: Float, speed: Float): Estimate? {
        if (chapterChars.isEmpty()) return null
        val total = chapterChars.sumOf { it.toLong() }
        if (total <= 0L) return null
        val at = chapterIndex.coerceIn(0, chapterChars.size - 1)
        val before = chapterChars.take(at).sumOf { it.toLong() } + charsIntoChapter.coerceIn(0, chapterChars[at]).toLong()
        return Estimate(seconds(total, charsPerSecond, speed), seconds(total - before, charsPerSecond, speed))
    }

    /** "9h 45m", "45m", "under 1m": for a narrow place. */
    fun short(seconds: Long): String {
        val minutes = (seconds + 30) / 60
        return when {
            minutes < 1 -> "under 1m"
            minutes < 60 -> "${minutes}m"
            minutes % 60 == 0L -> "${minutes / 60}h"
            else -> "${minutes / 60}h ${minutes % 60}m"
        }
    }

    /** "9 h 45 min", "45 min", "under a minute". */
    fun long(seconds: Long): String {
        val minutes = (seconds + 30) / 60
        return when {
            minutes < 1 -> "under a minute"
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }

    /** "1.25×" for a speed that is not 1, nothing for 1. */
    fun speedLabel(speed: Float): String =
        if (kotlin.math.abs(speed - 1f) < 0.005f) "" else String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

    // ---- the saved lengths of a book's chapters ----

    /** [signature] says which state of the book the lengths belong to; a changed book gets new ones. */
    fun encodeLengths(signature: String, lengths: List<Int>): String = signature + "\n" + lengths.joinToString(",")

    fun decodeLengths(text: String, signature: String): List<Int>? {
        val lines = text.split('\n')
        if (lines.size < 2 || lines[0] != signature) return null
        if (lines[1].isBlank()) return emptyList()
        return lines[1].split(',').map { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
    }
}

/**
 * English fork: learns how many characters a second the voices speak, from lines as they are made.
 * Recent lines count for more than old ones, so a change of voice or engine shows within a chapter
 * or two. Until about a page has been heard the default is used.
 */
class SpeechRateMeter(val chars: Double = 0.0, val seconds: Double = 0.0) {
    val rate: Float
        get() = if (chars < MIN_CHARS || seconds <= 0.0) ListeningTime.DEFAULT_CHARS_PER_SECOND
        else (chars / seconds).toFloat().coerceIn(MIN_RATE, MAX_RATE)

    fun learn(lineChars: Int, lineSeconds: Double): SpeechRateMeter {
        // a very short line is mostly its edges, and a line far off any speaking rate was cut short or ran on
        if (lineChars < 12 || lineSeconds < 0.5) return this
        val lineRate = lineChars / lineSeconds
        if (lineRate < MIN_RATE / 2 || lineRate > MAX_RATE * 2) return this
        return SpeechRateMeter(chars * KEEP + lineChars, seconds * KEEP + lineSeconds)
    }

    companion object {
        private const val KEEP = 0.995
        private const val MIN_CHARS = 600.0
        const val MIN_RATE = 7f
        const val MAX_RATE = 28f
    }
}
