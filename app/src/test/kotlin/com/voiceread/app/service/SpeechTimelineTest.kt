package com.voiceread.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechTimelineTest {
    private val rate = 24_000

    private fun ms(n: Int) = n * rate / 1000

    /** [quiet] ms of near silence, then [loud] ms of a tone. */
    private fun speech(quiet: Int, loud: Int) = FloatArray(ms(quiet + loud)) { i ->
        if (i < ms(quiet)) 0.001f else 0.2f * sin(2 * PI * 180 * i / rate).toFloat()
    }

    /**
     * An audio track the way Android runs one: writing returns once the sound is queued, the queue
     * holds [capacityMs], and the speaker is [outputDelayMs] behind the mixer. The clock only moves
     * when the writer has to wait, which is when the queue is full.
     */
    private inner class FakeTrack(capacityMs: Int, outputDelayMs: Int, val speed: Float) {
        val capacity = ms(capacityMs).toLong()
        val delayFrames = (outputDelayMs * rate / 1000 * speed).toLong()
        var written = 0L
        var taken = 0L
        var nanos = 0L
        val heard get() = (taken - delayFrames).coerceAtLeast(0L)

        fun step(millis: Int, onStep: () -> Unit) {
            repeat(millis / 5) {
                nanos += 5_000_000L
                taken = minOf(written, taken + (5 * rate / 1000 * speed).toLong())
                onStep()
            }
        }
    }

    /** For each line after the first: how far the shown line is from its voice, in ms of real time. */
    private fun play(lines: List<FloatArray>, speed: Float, followVoice: Boolean, outputDelayMs: Int): List<Double> {
        val track = FakeTrack(capacityMs = 2000, outputDelayMs = outputDelayMs, speed = speed)
        val timeline = SpeechTimeline<Int>()
        val voiceFrame = LongArray(lines.size)
        val shownAtFrame = LongArray(lines.size) { -1L }

        fun look() {
            // Android's figure is up to 200 ms old, and has to be carried forward
            val age = track.nanos % 200_000_000L
            val stampFrame = track.heard - (age / 1e9 * rate * speed).toLong()
            val heard = SpeechTimeline.heardFrame(
                if (track.taken == 0L) -1L else stampFrame.coerceAtLeast(0L), track.nanos - age, track.nanos, rate, speed, track.taken
            )
            timeline.reached(heard)?.let { if (followVoice) shownAtFrame[it] = track.heard }
        }

        lines.forEachIndexed { i, pcm ->
            timeline.lineStarted(i)
            if (!followVoice) shownAtFrame[i] = track.heard
            voiceFrame[i] = track.written + pcm.indexOfFirst { it > 0.02f }
            var off = 0
            while (off < pcm.size) {
                val n = minOf(rate / 10, pcm.size - off)
                while (track.written + n - track.taken > track.capacity) track.step(5, ::look)
                timeline.beforeWrite(pcm, off, n, rate)
                track.written += n
                timeline.wrote(n)
                off += n
            }
            timeline.lineEnded()
        }
        track.step(6000, ::look)
        return (1 until lines.size).map { (shownAtFrame[it] - voiceFrame[it]) * 1000.0 / rate / speed }
    }

    private val chapter = listOf(speech(80, 2600), speech(240, 1900), speech(0, 700), speech(500, 3100), speech(120, 2200))

    @Test
    fun `the old way was ahead of the voice by what was queued`() {
        val errors = play(chapter, speed = 1f, followVoice = false, outputDelayMs = 60)
        assertTrue("$errors", errors.all { it < -1500 })
    }

    @Test
    fun `the highlight moves when the voice does`() {
        for (speed in listOf(0.8f, 1f, 1.25f, 1.5f)) {
            for (delay in listOf(20, 60, 250)) {
                val errors = play(chapter, speed, followVoice = true, outputDelayMs = delay)
                assertTrue("speed $speed, output delay $delay ms: $errors", errors.all { it in -15.0..25.0 })
            }
        }
    }

    @Test
    fun `a line is handed over once, and only after its voice starts`() {
        val timeline = SpeechTimeline<String>()
        val pcm = speech(300, 500)
        timeline.lineStarted("a")
        timeline.beforeWrite(pcm, 0, pcm.size, rate)
        timeline.wrote(pcm.size)
        assertNull(timeline.reached(ms(299).toLong()))
        assertEquals("a", timeline.reached(ms(311).toLong()))
        assertNull(timeline.reached(ms(400).toLong()))
    }

    @Test
    fun `nothing is shown for a line whose sound has not been made yet`() {
        val timeline = SpeechTimeline<String>()
        timeline.lineStarted("a")
        assertNull(timeline.reached(0L))
        assertNull(timeline.reached(500L))
    }

    @Test
    fun `a silent line still gets its turn`() {
        val timeline = SpeechTimeline<String>()
        val silent = FloatArray(ms(400))
        timeline.lineStarted("a")
        timeline.beforeWrite(silent, 0, silent.size, rate)
        timeline.wrote(silent.size)
        assertNull(timeline.reached(ms(100).toLong()))
        timeline.lineEnded()
        assertEquals("a", timeline.reached(ms(100).toLong()))
    }

    @Test
    fun `a very long silence is not waited out`() {
        val timeline = SpeechTimeline<String>()
        val pcm = speech(3000, 500)
        timeline.lineStarted("a")
        timeline.beforeWrite(pcm, 0, pcm.size, rate)
        timeline.wrote(pcm.size)
        assertEquals("a", timeline.reached(ms(SpeechTimeline.MAX_SILENCE_MS.toInt() + 1).toLong()))
    }

    @Test
    fun `an old figure never runs past what the mixer has taken`() {
        assertEquals(1000L, SpeechTimeline.heardFrame(900L, 0L, 10_000_000_000L, rate, 1f, taken = 1000L))
        assertEquals(700L, SpeechTimeline.heardFrame(-1L, 0L, 5L, rate, 1f, taken = 700L))
    }

    @Test
    fun `a new track starts from zero`() {
        val timeline = SpeechTimeline<String>()
        timeline.lineStarted("a")
        timeline.beforeWrite(speech(0, 100), 0, ms(100), rate)
        timeline.wrote(ms(100))
        timeline.trackReplaced()
        assertEquals(0L, timeline.written)
        assertNull(timeline.reached(Long.MAX_VALUE))
    }
}
