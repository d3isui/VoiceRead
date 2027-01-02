package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningTimeTest {
    @Test
    fun `total and what is left, from where the listener is`() {
        // three chapters of 42,000 characters at 14 a second: 50 minutes each
        val chapters = listOf(42_000, 42_000, 42_000)
        val start = ListeningTime.estimate(chapters, 0, 0, 14f, 1f)!!
        assertEquals(150 * 60L, start.totalSeconds)
        assertEquals(150 * 60L, start.leftSeconds)
        val middle = ListeningTime.estimate(chapters, 1, 21_000, 14f, 1f)!!
        assertEquals(75 * 60L, middle.leftSeconds)
        val end = ListeningTime.estimate(chapters, 2, 42_000, 14f, 1f)!!
        assertEquals(0L, end.leftSeconds)
        // a place past the end of a chapter, or a chapter past the end of the book, stays inside the book
        assertEquals(0L, ListeningTime.estimate(chapters, 9, 999_999, 14f, 1f)!!.leftSeconds)
        assertEquals(150 * 60L, ListeningTime.estimate(chapters, -3, -5, 14f, 1f)!!.leftSeconds)
    }

    @Test
    fun `a faster listening speed shortens both`() {
        val chapters = listOf(42_000, 42_000)
        val fast = ListeningTime.estimate(chapters, 1, 0, 14f, 1.25f)!!
        assertEquals(80 * 60L, fast.totalSeconds)
        assertEquals(40 * 60L, fast.leftSeconds)
        // no rate or speed yet: the usual ones
        assertEquals(100 * 60L, ListeningTime.estimate(chapters, 0, 0, 0f, 0f)!!.totalSeconds)
    }

    @Test
    fun `nothing is claimed for a book whose lengths are not known`() {
        assertNull(ListeningTime.estimate(emptyList(), 0, 0, 14f, 1f))
        assertNull(ListeningTime.estimate(listOf(0, 0), 0, 0, 14f, 1f))
    }

    @Test
    fun `times in words`() {
        assertEquals("under 1m", ListeningTime.short(20))
        assertEquals("45m", ListeningTime.short(45 * 60))
        assertEquals("9h 45m", ListeningTime.short(9 * 3600 + 45 * 60 + 10))
        assertEquals("2h", ListeningTime.short(2 * 3600 - 20))
        assertEquals("under a minute", ListeningTime.long(0))
        assertEquals("1 min", ListeningTime.long(61))
        assertEquals("9 h 45 min", ListeningTime.long(9 * 3600 + 45 * 60))
        assertEquals("", ListeningTime.speedLabel(1.0f))
        assertEquals("1.25×", ListeningTime.speedLabel(1.25f))
        assertEquals("2×", ListeningTime.speedLabel(2.0f))
    }

    @Test
    fun `saved chapter lengths are only used for the book state they were made for`() {
        val saved = ListeningTime.encodeLengths("12|34567|999", listOf(100, 0, 2500))
        assertEquals(listOf(100, 0, 2500), ListeningTime.decodeLengths(saved, "12|34567|999"))
        assertNull(ListeningTime.decodeLengths(saved, "13|34567|999"))
        assertNull(ListeningTime.decodeLengths("12|34567|999\n100,x,3", "12|34567|999"))
        assertNull(ListeningTime.decodeLengths("", "12|34567|999"))
    }

    @Test
    fun `the speaking rate is learned from lines heard, after about a page`() {
        var meter = SpeechRateMeter()
        assertEquals(14f, meter.rate, 0.001f)
        // a slow voice: 10 characters a second
        repeat(5) { meter = meter.learn(100, 10.0) }
        assertEquals("not enough heard yet", 14f, meter.rate, 0.001f)
        repeat(5) { meter = meter.learn(100, 10.0) }
        assertEquals(10f, meter.rate, 0.05f)
        // one-word lines and lines cut short teach nothing
        val before = meter.rate
        meter = meter.learn(4, 0.6).learn(200, 0.6).learn(80, 300.0)
        assertEquals(before, meter.rate, 0.001f)
        // a change of voice shows after a few hundred lines
        repeat(400) { meter = meter.learn(90, 5.0) }
        assertTrue("now ${meter.rate}", meter.rate > 16.5f)
        // what is saved and read back carries on
        assertEquals(meter.rate, SpeechRateMeter(meter.chars, meter.seconds).rate, 0.001f)
    }
}
