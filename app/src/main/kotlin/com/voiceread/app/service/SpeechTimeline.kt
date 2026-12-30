package com.voiceread.app.service

import kotlin.math.abs

/**
 * English fork: which sentence is being HEARD, as opposed to queued.
 *
 * Android's audio track holds up to two seconds of sound, and writing to it returns as soon as the
 * sound is queued. Moving the highlight at that moment puts it ahead of the voice by whatever is in
 * the queue. This keeps, for every sentence, the frame of the track where its voice starts, and
 * hands a sentence over once the track has played that frame.
 *
 * The starting frame is where the voice starts, not where the sentence's audio starts: generated
 * speech often begins with a moment of silence, and the highlight should not run ahead through it.
 *
 * Written to by the thread that feeds the track, read by the one that moves the highlight.
 */
class SpeechTimeline<T : Any>(private val onsetLevel: Float = 0.012f) {
    private class Mark<T>(val frame: Long, val item: T)

    private val marks = ArrayDeque<Mark<T>>()
    private var waiting: T? = null
    private var waitingFrom = 0L

    /** Frames handed to the track so far. */
    @get:Synchronized
    var written = 0L
        private set

    /** A sentence begins with the next audio. */
    @Synchronized
    fun lineStarted(item: T) {
        settle()
        waiting = item
        waitingFrom = written
    }

    /** Call before the audio is written to the track, so the mark is there before it can be heard. */
    @Synchronized
    fun beforeWrite(pcm: FloatArray, offset: Int, count: Int, sampleRate: Int) {
        val item = waiting ?: return
        val latest = waitingFrom + sampleRate * MAX_SILENCE_MS / 1000
        val onset = firstSound(pcm, offset, count, sampleRate)
        val frame = when {
            onset >= 0 -> minOf(written + onset, latest)
            written + count >= latest -> latest
            else -> return
        }
        marks.addLast(Mark(frame, item))
        waiting = null
    }

    @Synchronized
    fun wrote(count: Int) {
        if (count > 0) written += count
    }

    /**
     * Silence put into the track only to keep the output running while the next sentence is being
     * made. It is not part of that sentence, so it does not count as its opening silence.
     */
    @Synchronized
    fun wroteFiller(count: Int) {
        if (count <= 0) return
        written += count
        if (waiting != null) waitingFrom += count
    }

    /** A sentence that never got loud enough is marked at its beginning. */
    @Synchronized
    fun lineEnded() = settle()

    /** The newest sentence whose voice has started by [heardFrame], once; null when nothing changed. */
    @Synchronized
    fun reached(heardFrame: Long): T? {
        var latest: T? = null
        while (true) {
            val next = marks.firstOrNull() ?: break
            // frame N is heard once more than N frames have been played
            if (heardFrame <= next.frame) break
            latest = marks.removeFirst().item
        }
        return latest
    }

    /** The audio track was replaced: its frames count from zero again. */
    @Synchronized
    fun trackReplaced() {
        marks.clear()
        written = 0L
        waitingFrom = 0L
    }

    private fun settle() {
        waiting?.let { marks.addLast(Mark(waitingFrom, it)) }
        waiting = null
    }

    /** The first of a few loud samples close together, so that a single click does not count. */
    private fun firstSound(pcm: FloatArray, offset: Int, count: Int, sampleRate: Int): Int {
        val window = (sampleRate / 100).coerceAtLeast(1)
        var at = 0
        while (at < count) {
            val end = minOf(at + window, count)
            var sum = 0f
            for (i in at until end) sum += abs(pcm[offset + i])
            if (sum / (end - at) >= onsetLevel) return at
            at = end
        }
        return -1
    }

    companion object {
        /** Longest silence at the start of a sentence that the highlight waits for. */
        const val MAX_SILENCE_MS = 1200L

        /**
         * The frame coming out of the speaker now.
         *
         * [stampFrame] left the speaker at [stampNanos] (Android's figure includes the output's delay,
         * Bluetooth too where the phone reports it). It is carried forward to [nowNanos] at the playing speed, but never past
         * [taken], the frames the mixer has taken from the queue: after the queue ran dry the old
         * figure would otherwise race ahead. A negative [stampFrame] means there is no figure yet.
         */
        fun heardFrame(
            stampFrame: Long, stampNanos: Long, nowNanos: Long, sampleRate: Int, speed: Float, taken: Long
        ): Long {
            if (stampFrame < 0L) return taken
            val since = (nowNanos - stampNanos).coerceAtLeast(0L) / 1_000_000_000.0 * sampleRate * speed
            return minOf(stampFrame + since.toLong(), taken)
        }
    }
}

/**
 * English fork: which frame is coming out of the speaker now, for one audio track.
 *
 * Android says when a given frame left the speaker, and while sound flows without a break that
 * figure can be carried forward. After a break it cannot: the figure is from before the break, and
 * carried forward it runs past everything that has been played. That happens between every two
 * sentences when the phone makes the speech itself and is slower than the reading. All that is then
 * known is how many frames the mixer has taken, which is ahead of the speaker by the output's delay
 * (a tenth of a second on the phone's speaker, several on Bluetooth): enough to show the sentence
 * after a one-word sentence before the word has been heard.
 *
 * So the delay is measured whenever Android's figure can be believed, and used when it cannot.
 */
class HeardClock(private val sampleRate: Int) {
    private var lagNanos = DEFAULT_LAG_NANOS
    private var lastTaken = -1L
    private var takenAtNanos = 0L
    private var lastCallNanos = 0L
    private var flowingSinceNanos = -1L
    private var last = 0L

    /** The output's delay as last measured, in milliseconds. */
    val lagMs: Long @Synchronized get() = lagNanos / 1_000_000L

    /** Whether [lagMs] was measured on this track, or is still the starting guess. */
    var measured = false
        @Synchronized get
        private set

    /**
     * [stampFrame] left the speaker at [stampNanos]; negative when Android has no figure. [taken] is
     * how many frames the mixer has taken from the track. The answer never goes backwards.
     */
    @Synchronized
    fun heard(stampFrame: Long, stampNanos: Long, nowNanos: Long, speed: Float, taken: Long): Long {
        val perNano = sampleRate * speed / 1e9
        // is sound flowing, that is, has the mixer taken about as much as time has passed?
        val expected = (nowNanos - lastCallNanos) * perNano
        val flowing = lastTaken >= 0L && expected > 0 && taken - lastTaken >= expected * 0.8
        if (!flowing) flowingSinceNanos = -1L else if (flowingSinceNanos < 0L) flowingSinceNanos = nowNanos
        lastCallNanos = nowNanos
        if (taken != lastTaken) {
            lastTaken = taken
            takenAtNanos = nowNanos
        }
        val age = (nowNanos - stampNanos).coerceAtLeast(0L)
        val carried = if (stampFrame < 0L) Long.MAX_VALUE else stampFrame + (age * perNano).toLong()
        val behind = taken - carried
        val value = if (stampFrame >= 0L && behind > 0L && behind <= (MAX_LAG_NANOS * perNano).toLong()) {
            // believable: behind the mixer, by no more than an output can be. The gap between the two
            // is the output's delay only once sound has flowed for longer than that delay: at the
            // start of a burst the speaker has not begun, and at its end the mixer has stopped.
            if (age < FRESH_NANOS && flowingSinceNanos >= 0L && nowNanos - flowingSinceNanos >= SETTLED_NANOS) {
                lagNanos = (behind / perNano).toLong().coerceIn(0L, MAX_LAG_NANOS)
                measured = true
            }
            carried
        } else {
            // not believable. What the mixer has taken is heard one delay later; once it has taken
            // nothing new for that long, all of it has been heard.
            val idle = nowNanos - takenAtNanos
            taken - ((lagNanos - idle).coerceAtLeast(0L) * perNano).toLong()
        }
        last = maxOf(last, minOf(value, taken))
        return last
    }

    companion object {
        /** Used until the delay has been measured: about what a phone's own speaker has. */
        const val DEFAULT_LAG_NANOS = 120_000_000L
        const val MAX_LAG_NANOS = 1_500_000_000L
        private const val FRESH_NANOS = 400_000_000L
        private const val SETTLED_NANOS = 1_000_000_000L
    }
}
