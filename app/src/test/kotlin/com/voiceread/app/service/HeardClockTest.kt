package com.voiceread.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The highlight against the voice when the speech arrives in bursts with breaks between, as it does
 * when the phone makes it and is slower than the reading. The middle sentence is one word long.
 */
class HeardClockTest {
    private val rate = 24_000
    private fun ms(n: Int) = n.toLong() * rate / 1000
    private fun voice(millis: Int) = FloatArray(ms(millis).toInt()) { 0.2f * sin(2 * PI * 180 * it / rate).toFloat() }

    /**
     * An output the way Android runs one. The mixer takes what has been written at the playing rate;
     * the speaker is [latencyMs] behind the mixer in time. The figure Android gives for "what has
     * been heard" is right while sound flows, but after the output ran dry it stays at what it was
     * for [staleMs] into the next sound.
     *
     * With [refillMs], an output that has been dry for a second does not start again until that much
     * sound is waiting. Android's mixer drops a track that stays dry and treats it as new when sound
     * comes back; a new track starts only once its queue has filled to a mark. This is my reading of
     * Android's sources, not something measured on a phone.
     */
    private inner class Output(val latencyMs: Int, val staleMs: Int, val givesFigures: Boolean = true, val refillMs: Int = 0) {
        var nanos = 0L
        var written = 0L
        var taken = 0L
        private val history = ArrayList<LongArray>()
        private var dry = true
        private var drySince = 0L
        private var waitingForRefill = false
        private var frozen: LongArray? = null
        private var flowingSince = 0L

        private fun takenAt(t: Long): Long = history.lastOrNull { it[0] <= t }?.get(1) ?: 0L
        val heard: Long get() = takenAt(nanos - latencyMs * 1_000_000L)

        fun step() {
            nanos += 5_000_000L
            val before = taken
            if (dry && refillMs > 0 && nanos - drySince > 1_000_000_000L) waitingForRefill = true
            if (waitingForRefill && written - taken >= ms(refillMs)) waitingForRefill = false
            if (!waitingForRefill) taken = minOf(written, taken + ms(5))
            if (taken == before) {
                if (!dry) {
                    if (history.isNotEmpty()) frozen = longArrayOf(heard, nanos)
                    drySince = nanos
                }
                dry = true
            } else if (dry) {
                dry = false
                flowingSince = nanos
            }
            history.add(longArrayOf(nanos, taken))
        }

        /** (frame, time), or null when Android has no figure. */
        fun figure(): LongArray? {
            if (!givesFigures || history.isEmpty()) return null
            frozen?.let { if (dry || nanos - flowingSince < staleMs * 1_000_000L) return it }
            val at = nanos - nanos % 200_000_000L
            return longArrayOf(takenAt(at - latencyMs * 1_000_000L), at)
        }
    }

    private class Result(val early: List<Double>, val shownBeforePreviousHeard: List<Boolean>)

    /**
     * Plays [lines]. The engine is slower than the reading: each line is ready [gapMs] after the one
     * before could have been played out, so there is a break before every line. Gives, per line, by how many ms the highlight came
     * before (negative) or after its voice, and whether it came before the line before was heard.
     */
    private fun play(
        lines: List<FloatArray>, gapMs: Int, out: Output, keepFed: Boolean, old: Boolean
    ): Result {
        val timeline = SpeechTimeline<Int>()
        val clock = HeardClock(rate)
        val voiceFrame = LongArray(lines.size)
        val shownAt = LongArray(lines.size) { -1L }
        val heardAt = LongArray(lines.size) { -1L }
        var marked = 0

        fun look() {
            val f = out.figure()
            val heard = if (old) {
                SpeechTimeline.heardFrame(f?.get(0) ?: -1L, f?.get(1) ?: 0L, out.nanos, rate, 1f, out.taken)
            } else {
                clock.heard(f?.get(0) ?: -1L, f?.get(1) ?: 0L, out.nanos, 1f, out.taken)
            }
            timeline.reached(heard)?.let { shownAt[it] = out.nanos }
            for (i in 0 until marked) if (heardAt[i] < 0 && out.heard > voiceFrame[i]) heardAt[i] = out.nanos
        }

        fun pass(millis: Int) = repeat(millis / 5) { tick ->
            out.step()
            if (keepFed && tick % 2 == 0 && out.written - out.taken <= ms(60)) {
                out.written += ms(20)
                timeline.wroteFiller(ms(20).toInt())
            }
            look()
        }

        var readyAt = 0L
        lines.forEachIndexed { i, pcm ->
            timeline.lineStarted(i)
            readyAt += gapMs * 1_000_000L
            while (out.nanos < readyAt) pass(5)
            voiceFrame[i] = out.written
            marked = i + 1
            var off = 0
            while (off < pcm.size) {
                val n = minOf(rate / 10, pcm.size - off)
                timeline.beforeWrite(pcm, off, n, rate)
                out.written += n
                timeline.wrote(n)
                off += n
            }
            readyAt = out.nanos + pcm.size * 1_000_000_000L / rate
            timeline.lineEnded()
        }
        // the end of a chapter: silence is fed in behind the last line, as the player does
        repeat(40) {
            out.written += ms(50)
            pass(50)
        }
        pass(6000)
        for (i in lines.indices) assertTrue("line $i was shown and heard", shownAt[i] >= 0 && heardAt[i] >= 0)
        return Result(
            lines.indices.map { (shownAt[it] - heardAt[it]) / 1e6 },
            lines.indices.map { it > 0 && shownAt[it] < heardAt[it - 1] }
        )
    }

    // a sentence, a one-word sentence, a sentence, another word, a sentence
    private val lines = listOf(voice(2400), voice(350), voice(1900), voice(300), voice(2200))

    @Test
    fun `the old way was ahead of the voice by the output's delay after every break`() {
        val r = play(lines, gapMs = 1500, out = Output(latencyMs = 380, staleMs = 600), keepFed = false, old = true)
        assertTrue("${r.early}", r.early.all { it < -300 })
    }

    @Test
    fun `the old way could show the next sentence before a one-word sentence was heard`() {
        // the word waits, unheard, until enough of the next sentence is there for the output to start again
        val r = play(lines, gapMs = 1500, out = Output(latencyMs = 380, staleMs = 600, refillMs = 500), keepFed = false, old = true)
        assertTrue("${r.shownBeforePreviousHeard}", r.shownBeforePreviousHeard[2] && r.shownBeforePreviousHeard[4])
    }

    @Test
    fun `with the output kept fed, no sentence is shown before the one before it was heard`() {
        for (latency in listOf(60, 150, 380)) {
            val r = play(lines, gapMs = 1500, out = Output(latency, staleMs = 600, refillMs = 500), keepFed = true, old = false)
            assertTrue("output delay $latency ms: ${r.shownBeforePreviousHeard}", r.shownBeforePreviousHeard.none { it })
            assertTrue("output delay $latency ms: ${r.early}", r.early.drop(1).all { it in -30.0..40.0 })
        }
    }

    @Test
    fun `remembering the output's delay keeps the highlight with the voice across breaks`() {
        for (latency in listOf(60, 150, 380)) {
            val r = play(lines, gapMs = 1500, out = Output(latency, staleMs = 600), keepFed = false, old = false)
            // The first sentence is shown before the delay has ever been measured. A burst shorter than
            // the delay can still be a little early: Android's figure from the moment the burst ended is
            // carried forward as if the speaker had been sounding all along. Keeping the output fed,
            // which is what the player does, has no such case (next test).
            assertTrue("output delay $latency ms: ${r.early}", r.early.drop(1).all { it in -90.0..40.0 })
            assertTrue("output delay $latency ms", r.shownBeforePreviousHeard.none { it })
        }
    }

    @Test
    fun `keeping the output fed keeps its clock true`() {
        for (latency in listOf(60, 380)) {
            val r = play(lines, gapMs = 1500, out = Output(latency, staleMs = 600), keepFed = true, old = false)
            assertTrue("output delay $latency ms: ${r.early}", r.early.drop(1).all { it in -30.0..40.0 })
            assertTrue(r.shownBeforePreviousHeard.none { it })
        }
    }

    @Test
    fun `speech that flows without breaks is followed as before`() {
        val r = play(lines, gapMs = 0, out = Output(latencyMs = 150, staleMs = 600), keepFed = false, old = false)
        assertTrue("${r.early}", r.early.drop(1).all { it in -30.0..40.0 })
    }

    @Test
    fun `an output that gives no figures is taken to be a phone speaker`() {
        val r = play(lines, gapMs = 1500, out = Output(latencyMs = 120, staleMs = 0, givesFigures = false), keepFed = true, old = false)
        assertTrue("${r.early}", r.early.all { it in -30.0..40.0 })
    }

    @Test
    fun `silence fed in while waiting is not taken for the sentence's own opening silence`() {
        val timeline = SpeechTimeline<String>()
        timeline.lineStarted("a")
        repeat(150) { timeline.wroteFiller(ms(20).toInt()) } // three seconds of waiting for the engine
        val pcm = voice(400)
        val start = timeline.written
        timeline.beforeWrite(pcm, 0, pcm.size, rate)
        timeline.wrote(pcm.size)
        assertEquals(null, timeline.reached(start))
        assertEquals("a", timeline.reached(start + 1))
    }

    @Test
    fun `the heard position never goes back, and catches up once nothing more is played`() {
        val clock = HeardClock(rate)
        var now = 0L
        var last = 0L
        // no figure from Android: the mixer has taken 12000 frames and then nothing more
        repeat(100) {
            now += 5_000_000L
            val h = clock.heard(-1L, 0L, now, 1f, taken = 12_000L)
            assertTrue(h >= last)
            last = h
        }
        assertEquals(12_000L, last)
        // a figure from before a long break, carried forward, would be far past what was played
        assertTrue(clock.heard(11_000L, 0L, now + 5_000_000_000L, 1f, taken = 12_000L) <= 12_000L)
    }
}
