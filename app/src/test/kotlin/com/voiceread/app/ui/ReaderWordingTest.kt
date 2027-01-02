package com.voiceread.app.ui

import com.voiceread.app.service.PcJobUi
import com.voiceread.app.ui.screens.pcJobSummary
import com.voiceread.app.ui.screens.playerBarLine
import com.voiceread.book.ListeningTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderWordingTest {
    private val time = ListeningTime.Estimate(9 * 3600L + 45 * 60, 3 * 3600L + 20 * 60)

    @Test
    fun `the player bar says what is left, without hiding a message`() {
        assertEquals("Engine · PC", playerBarLine("", null, "Engine · PC"))
        assertEquals("3h 20m left of 9h 45m", playerBarLine("", time, "Engine · PC"))
        assertEquals("3h 20m left · Anna (Soft alto)", playerBarLine("Reading · Anna (Soft alto)", time, "Engine · PC"))
        assertEquals("Reading · Anna (Soft alto)", playerBarLine("Reading · Anna (Soft alto)", null, "Engine · PC"))
        assertEquals("Can't reach the PC companion", playerBarLine("Can't reach the PC companion", time, "Engine · PC"))
    }

    @Test
    fun `a book handed to the PC, in words`() {
        assertTrue(pcJobSummary(null).startsWith("Or hand the book to the PC"))
        assertEquals("Every line of this book is already on this phone.", pcJobSummary(PcJobUi(note = "Every line of this book is already on this phone.")))
        assertEquals("Reading the book…", pcJobSummary(PcJobUi(busy = "sending", note = "Reading the book…")))
        assertEquals(
            "Desk has made 1,240 of 5,280 lines. 800 are on this phone.",
            pcJobSummary(PcJobUi(exists = true, pcName = "Desk", total = 5280, made = 1240, collected = 800, state = "working"))
        )
        assertEquals(
            "Desk has made all 5,280 lines.",
            pcJobSummary(PcJobUi(exists = true, pcName = "Desk", total = 5280, made = 5280, state = "finished"))
        )
        assertEquals(
            "Desk holds this book's job (5,280 lines). The PC could not be reached.",
            pcJobSummary(PcJobUi(exists = true, pcName = "Desk", total = 5280, note = "The PC could not be reached."))
        )
    }
}
