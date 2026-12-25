package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** English fork: single-file HTML books (the layout of AO3's HTML download) become importable EPUBs. */
class HtmlBookConverterTest {
    private val ao3Style = """
<html><head><title>The Late Ferry - sample_author - Original Work</title><style>h1 { color: red }</style></head>
<body><div id="preface"><div class="meta"><dl class="tags"><dt>Rating:</dt><dd>General Audiences</dd></dl>
<h1>The Late Ferry &amp; Other Delays</h1><div class="byline">by <a rel="author" href="#">sample_author</a></div>
<p>Summary</p><blockquote class="userstuff"><p>Nobody on the island trusts the timetable.</p></blockquote></div></div>
<div id="chapters" class="userstuff">
<div class="meta group"><h2 class="heading">Chapter 1: The Pier</h2><p>Chapter Notes</p><blockquote class="userstuff"><p>An author note.</p></blockquote></div>
<!--chapter content-->
<div class="userstuff"><p>The ferry was late again.<br />Anna checked her watch.</p><p>&ldquo;At four,&rdquo; said <em>Anna</em>.</p></div>
<!--/chapter content-->
<div class="meta"><p>Chapter End Notes</p><blockquote class="userstuff"><p>An end note.</p></blockquote></div>
<div class="meta group"><h2 class="heading">Chapter 2: The Other Dock</h2></div>
<!--chapter content-->
<div class="userstuff"><p>Marcus folded the newspaper.</p></div>
<!--/chapter content-->
</div>
<div id="afterword"><p class="message">Please drop by the Archive and comment.</p></div></body></html>
""".trim()

    private fun convert(html: String): Pair<File, HtmlBookConverter.Result> {
        val out = File.createTempFile("htmlbook", ".epub")
        out.deleteOnExit()
        return out to HtmlBookConverter.convertToEpub(html, out, "fallback")
    }

    @Test
    fun multiChapterWorkKeepsTitleAuthorAndChapters() {
        val (epub, result) = convert(ao3Style)
        assertEquals(2, result.chapterCount)
        val index = EpubChapterLoader.index(epub)
        assertEquals("The Late Ferry & Other Delays", index.title)
        assertEquals("sample_author", index.author)
        assertEquals(listOf("Chapter 1: The Pier", "Chapter 2: The Other Dock"), index.chapters.map { it.title })

        val first = EpubChapterLoader.readChapterParagraphs(epub, index.chapters[0].zipEntryPath)
        assertTrue(first.contains("The ferry was late again. Anna checked her watch."))
        assertTrue(first.contains("“At four,” said Anna."))
        // author notes and the tag list are not part of the story text
        assertFalse(first.any { it.contains("author note") || it.contains("end note") || it.contains("Rating") })
        assertEquals(
            listOf("Chapter 2: The Other Dock", "Marcus folded the newspaper."),
            EpubChapterLoader.readChapterParagraphs(epub, index.chapters[1].zipEntryPath)
        )
    }

    @Test
    fun singleChapterWorkBecomesOneChapter() {
        val single = ao3Style.substringBefore("<div class=\"meta group\">") +
            "<div class=\"userstuff\"><p>Only one chapter here.</p></div></div><div id=\"afterword\"></div></body></html>"
        val (epub, result) = convert(single)
        assertEquals(1, result.chapterCount)
        val index = EpubChapterLoader.index(epub)
        assertTrue(EpubChapterLoader.readChapterParagraphs(epub, index.chapters[0].zipEntryPath).contains("Only one chapter here."))
    }

    @Test
    fun ordinaryPagesSplitAtHeadings() {
        val (epub, result) = convert("<html><head><title>My Page</title></head><body><h1>Part One</h1><p>Alpha.</p><h2>Part Two</h2><p>Beta.</p></body></html>")
        assertEquals("My Page", result.title)
        assertEquals(listOf("Part One", "Part Two"), EpubChapterLoader.index(epub).chapters.map { it.title })
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyPagesAreRefused() {
        HtmlBookConverter.convertToEpub("<html><body></body></html>", File.createTempFile("empty", ".epub"), "x")
    }
}
