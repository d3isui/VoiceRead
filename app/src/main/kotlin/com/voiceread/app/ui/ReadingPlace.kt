package com.voiceread.app.ui

/**
 * English fork: where the reader is in a chapter, as a line and as a row of the list on screen.
 *
 * The app used to save the line being read aloud and never go back to it: a book opened at the top
 * of its chapter and Play began there. These are the sums for opening at the saved line and for
 * knowing which line is at the top of the screen.
 */
object ReadingPlace {
    /**
     * Which of a chapter's lines to open at, given the numbers of its lines in order and the number
     * saved. A saved line that is no longer there (the chapter was read for speakers again and
     * split differently) gives the next one after it, and a place past the end gives the last line.
     */
    fun lineToOpen(orders: List<Int>, saved: Int): Int {
        if (orders.isEmpty() || saved <= orders.first()) return 0
        val at = orders.indexOfFirst { it >= saved }
        return if (at >= 0) at else orders.lastIndex
    }

    /** The row to scroll to for a line. The page view has the chapter's title as its first row; the first line shows it. */
    fun rowOf(line: Int, titleAbove: Boolean): Int = if (line <= 0) 0 else line + (if (titleAbove) 1 else 0)

    /** The line in the row at the top of the screen. */
    fun lineAt(row: Int, titleAbove: Boolean, lines: Int): Int =
        (row - (if (titleAbove) 1 else 0)).coerceIn(0, (lines - 1).coerceAtLeast(0))

    /** The row the list is moved to while a line is being read aloud, so that it can be told apart from the reader's own scrolling. */
    fun rowWhileReading(line: Int): Int = (line - 1).coerceAtLeast(0)
}
