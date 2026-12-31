package com.voiceread.book

/**
 * English fork: how much feeling a voice reads with, as one setting from 0 (calm) to 100 (dramatic).
 *
 * The speech model that clones voices cannot be told "sad" or "angry". What it has is how freely
 * it picks each next sound (its sampling temperature): picked cautiously, a voice is even and
 * steady; picked freely, pitch and pace move more, and at the far end it can stumble over a word.
 * 50 is the model's own setting.
 */
object Expression {
    const val DEFAULT = 50
    const val STEP = 10

    /** The nearest setting the app uses: a whole step between 0 and 100. */
    fun level(raw: Int): Int = ((raw.coerceIn(0, 100) + STEP / 2) / STEP) * STEP

    /** The model's sampling temperature for a setting: 0.5 at calm, its own 0.9 in the middle, 1.2 at dramatic. */
    fun temperature(raw: Int): Float {
        val l = level(raw)
        return if (l <= DEFAULT) 0.5f + l * 0.008f else 0.9f + (l - DEFAULT) * 0.006f
    }

    fun label(raw: Int): String = when (level(raw)) {
        in 0..10 -> "Calm"
        in 20..40 -> "Steady"
        50 -> "Natural"
        in 60..80 -> "Lively"
        else -> "Dramatic"
    }

    /** What marks saved audio as made at a setting other than the usual one; nothing for the usual one. */
    fun tag(raw: Int): String = level(raw).let { if (it == DEFAULT) "" else "$MARK$it" }

    /** The mark carried by a saved line's version name, if any. */
    fun tagIn(version: String): String {
        val at = version.lastIndexOf(MARK)
        if (at < 0) return ""
        val number = version.substring(at + MARK.length)
        return if (number.isNotEmpty() && number.all { it.isDigit() }) MARK + number else ""
    }

    private const val MARK = "_x"
}
