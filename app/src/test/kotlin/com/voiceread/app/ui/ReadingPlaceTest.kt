package com.voiceread.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingPlaceTest {
    private val orders = listOf(0, 1, 2, 5, 6, 9)

    @Test
    fun `a book opens at the line that was saved`() {
        assertEquals(0, ReadingPlace.lineToOpen(orders, 0))
        assertEquals(2, ReadingPlace.lineToOpen(orders, 2))
        assertEquals(5, ReadingPlace.lineToOpen(orders, 9))
    }

    @Test
    fun `a saved line that is gone gives the next one, and a place past the end gives the last`() {
        assertEquals(3, ReadingPlace.lineToOpen(orders, 4))
        assertEquals(5, ReadingPlace.lineToOpen(orders, 40))
        assertEquals(0, ReadingPlace.lineToOpen(orders, -1))
        assertEquals(0, ReadingPlace.lineToOpen(emptyList(), 7))
    }

    @Test
    fun `rows and lines agree in both views`() {
        for (titleAbove in listOf(true, false)) for (line in 1..40) {
            assertEquals(line, ReadingPlace.lineAt(ReadingPlace.rowOf(line, titleAbove), titleAbove, 41))
        }
        // the first line is shown with the chapter's title above it
        assertEquals(0, ReadingPlace.rowOf(0, titleAbove = true))
        assertEquals(0, ReadingPlace.lineAt(0, titleAbove = true, lines = 41))
        assertEquals(0, ReadingPlace.lineAt(1, titleAbove = true, lines = 41))
        assertEquals(40, ReadingPlace.lineAt(99, titleAbove = false, lines = 41))
        assertEquals(0, ReadingPlace.lineAt(3, titleAbove = false, lines = 0))
    }
}
