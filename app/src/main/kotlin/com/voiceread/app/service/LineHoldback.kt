package com.voiceread.app.service

/**
 * English fork: how much of a line to have ready before it starts to play, so that it plays through.
 *
 * A phone makes speech at its own pace, and for the large models that pace can be slower than
 * speech itself. Played as it is made, such a line breaks up: a few words, a gap, a few more. Held
 * back until enough of it is ready, it plays whole, and the waiting falls between lines, where a
 * reader pauses anyway.
 *
 * The pace is learned from the lines already made: seconds of work for each second of speech.
 */
class LineHoldback {
    /** Seconds the engine works for one second of speech; 0 until a line has been made. */
    var pace = 0f
        @Synchronized get
        private set

    private var secondsPerLetter = 0.065f

    /** A line has been made: [letters] long, [speechSeconds] of sound, in [workSeconds] of the engine's time. */
    @Synchronized
    fun learned(letters: Int, speechSeconds: Float, workSeconds: Float) {
        if (letters <= 0 || speechSeconds < 0.3f || workSeconds <= 0f) return
        val now = workSeconds / speechSeconds
        // the newest lines count most; one odd line does not swing it
        pace = if (pace <= 0f) now else pace * 0.6f + now * 0.4f
        val perLetter = (speechSeconds / letters).coerceIn(0.03f, 0.15f)
        secondsPerLetter = secondsPerLetter * 0.7f + perLetter * 0.3f
    }

    /**
     * Seconds of a line's sound to have in hand before it starts, for a line of [letters] played at
     * [speed]. Nothing for an engine comfortably faster than the reading; the whole line (however
     * long that proves to be) for one much slower. [unknown] is what to hold before anything has
     * been learned.
     */
    @Synchronized
    fun seconds(letters: Int, speed: Float, unknown: Float): Float {
        if (pace <= 0f) return unknown
        // sound is used up at [speed] seconds a second and arrives at 1/pace
        val behind = 1f - 1f / (pace * speed.coerceAtLeast(0.1f))
        if (behind <= -0.15f) return 0f
        val whole = (letters * secondsPerLetter).coerceAtLeast(0.5f)
        // a margin, because both the pace and the line's length are guesses
        return (whole * behind.coerceAtLeast(0f) * 1.15f + 0.4f).coerceAtMost(whole * 1.5f)
    }

    /** For the speed log. */
    @Synchronized
    fun describe(): String? = when {
        pace <= 0f -> null
        pace < 0.87f -> "The engine makes speech faster than it is read (${fmt(pace)} s of work for each second): lines play as they are made."
        else -> "The engine makes speech slower than, or barely as fast as, it is read (${fmt(pace)} s of work for each second): " +
            "each line waits until enough of it is ready to play through, so the waiting falls between lines."
    }

    private fun fmt(v: Float) = String.format(java.util.Locale.US, "%.2f", v)
}
