package com.voiceread.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineHoldbackTest {
    /** Plays a line made at [pace] after holding [held] seconds of it: does the reading ever run out of sound? */
    private fun playsThrough(lineSeconds: Float, pace: Float, held: Float, speed: Float = 1f): Boolean {
        // sound arrives at 1/pace a second; playing starts once [held] is there and uses [speed] a second
        val startAt = minOf(held, lineSeconds) * pace
        var t = startAt
        while (true) {
            val made = minOf(lineSeconds, t / pace)
            val played = (t - startAt) * speed
            if (played >= lineSeconds) return true
            if (played > made + 0.02f) return false
            t += 0.05f
        }
    }

    @Test
    fun `before anything is known, the given amount is held`() {
        assertEquals(3.5f, LineHoldback().seconds(80, 1f, unknown = 3.5f), 1e-4f)
    }

    @Test
    fun `a fast engine holds nothing back`() {
        val h = LineHoldback()
        repeat(4) { h.learned(letters = 90, speechSeconds = 6f, workSeconds = 3f) }
        assertEquals(0f, h.seconds(90, 1f, 3.5f), 1e-4f)
        assertTrue(h.describe()!!.contains("faster"))
    }

    @Test
    fun `a slow engine's lines play through once started`() {
        for (pace in listOf(1.0f, 1.2f, 1.6f, 2.5f)) {
            val h = LineHoldback()
            repeat(5) { h.learned(letters = 90, speechSeconds = 6f, workSeconds = 6f * pace) }
            assertEquals(pace, h.pace, 0.01f)
            for (letters in listOf(12, 90, 240)) {
                val line = letters * 6f / 90f
                val held = h.seconds(letters, 1f, 3.5f)
                assertTrue("pace $pace, $letters letters: holding $held s of a $line s line", playsThrough(line, pace, held))
                // and no more is held than the line is long, give or take the margin
                assertTrue(held <= line * 1.5f + 0.01f)
            }
        }
    }

    @Test
    fun `an engine that keeps up at 1x falls behind when the reading is sped up`() {
        val h = LineHoldback()
        repeat(5) { h.learned(letters = 90, speechSeconds = 6f, workSeconds = 4.2f) }
        assertEquals(0f, h.seconds(90, 1f, 3.5f), 1e-4f)
        val held = h.seconds(90, 2f, 3.5f)
        assertTrue("held $held", held > 1f && playsThrough(6f, 0.7f, held, speed = 2f))
    }

    @Test
    fun `one odd line does not swing the pace, and nonsense is ignored`() {
        val h = LineHoldback()
        repeat(5) { h.learned(90, 6f, 6f) }
        h.learned(90, 6f, 18f)
        assertTrue("pace ${h.pace}", h.pace in 1.5f..2f)
        h.learned(0, 6f, 6f)
        h.learned(90, 0f, 6f)
        h.learned(90, 6f, 0f)
        assertTrue(h.pace in 1.5f..2f)
        assertTrue(h.describe()!!.contains("slower"))
    }
}
