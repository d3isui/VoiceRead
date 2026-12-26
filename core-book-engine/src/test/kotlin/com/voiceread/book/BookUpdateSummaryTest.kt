package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** English fork: updating a work in progress by downloading it again. */
class BookUpdateSummaryTest {
    private fun work(vararg chapters: Pair<String, String>): String {
        val body = chapters.joinToString("\n") { (title, text) ->
            """<div class="meta group"><h2 class="heading">$title</h2></div>
<!--chapter content-->
<div class="userstuff"><p>$text</p></div>
<!--/chapter content-->"""
        }
        return """<html><head><title>WIP</title></head><body><div id="preface"><h1>The Long Road</h1>
<div class="byline">by <a rel="author" href="#">someone</a></div></div>
<div id="chapters" class="userstuff">
$body
</div><div id="afterword"></div></body></html>"""
    }

    private fun epub(html: String): File {
        val out = File.createTempFile("wip", ".epub")
        out.deleteOnExit()
        HtmlBookConverter.convertToEpub(html, out, "fallback")
        return out
    }

    private fun compare(old: File, new: File): BookUpdateSummary {
        val a = EpubChapterLoader.index(old)
        val b = EpubChapterLoader.index(new)
        return BookUpdateSummary.compare(
            a.chapters.size, { EpubChapterLoader.readChapterParagraphs(old, a.chapters[it].zipEntryPath).joinToString("\n") },
            b.chapters.size, { EpubChapterLoader.readChapterParagraphs(new, b.chapters[it].zipEntryPath).joinToString("\n") }
        )
    }

    private val one = "Chapter 1: Leaving" to "Mara shut the gate behind her."
    private val two = "Chapter 2: The Bridge" to "The river was higher than she remembered."
    private val three = "Chapter 3: Rain" to "It rained for two days."

    @Test
    fun newChaptersAreCountedAndEarlierOnesKeepTheirPlace() {
        val before = epub(work(one, two))
        val after = epub(work(one, two, three))
        val summary = compare(before, after)
        assertEquals(BookUpdateSummary(2, 3, 0), summary)
        assertEquals(1, summary.added)
        assertTrue(summary.changed)
        assertEquals("Updated “The Long Road”: 1 new chapter. Your place and saved audio are kept.", summary.describe("The Long Road"))

        // what the saved audio and reading position depend on: the same chapters at the same positions,
        // stored under the same names inside the file
        val a = EpubChapterLoader.index(before)
        val b = EpubChapterLoader.index(after)
        assertEquals(a.chapters.map { it.zipEntryPath }, b.chapters.take(2).map { it.zipEntryPath })
        assertEquals(a.chapters.map { it.title }, b.chapters.take(2).map { it.title })
        for (i in 0..1) {
            assertEquals(
                EpubChapterLoader.readChapterParagraphs(before, a.chapters[i].zipEntryPath),
                EpubChapterLoader.readChapterParagraphs(after, b.chapters[i].zipEntryPath)
            )
        }
    }

    @Test
    fun nothingNewIsReportedAsUpToDate() {
        val summary = compare(epub(work(one, two)), epub(work(one, two)))
        assertFalse(summary.changed)
        assertEquals("“The Long Road” is up to date (2 chapters).", summary.describe("The Long Road"))
    }

    @Test
    fun editsAndRemovalsAreReported() {
        val edited = "Chapter 1: Leaving" to "Mara locked the gate behind her."
        val summary = compare(epub(work(one, two, three)), epub(work(edited, two)))
        assertEquals(BookUpdateSummary(3, 2, 1), summary)
        assertEquals(
            "Updated “W”: 1 chapter fewer, 1 earlier chapter edited by the author. Your place and saved audio are kept.",
            summary.describe("W")
        )
        assertEquals("Updated “W”: 3 new chapters, 2 earlier chapters edited by the author. Your place and saved audio are kept.", BookUpdateSummary(2, 5, 2).describe("W"))
    }

    @Test
    fun spacingAloneIsNotAnEdit() {
        val summary = BookUpdateSummary.compare(1, { "One  line.\n\nTwo." }, 1, { " One line.\nTwo. " })
        assertFalse(summary.changed)
    }
}
