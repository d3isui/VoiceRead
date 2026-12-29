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
