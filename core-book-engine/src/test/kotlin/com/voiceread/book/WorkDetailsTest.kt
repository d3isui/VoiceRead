package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * English fork: reading a work's details from an AO3 download. The sample pages below are written
 * out by hand from AO3's open-source download template (otwarchive, app/views/downloads and the
 * English wording in config/locales/views/en.yml), not copied from a real work.
 */
class WorkDetailsTest {
    private val head = """<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd">
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">
<head>
  <meta charset="utf-8" />
  <title>The Long Road - someone - Example Fandom</title>
  <style type="text/css">
    .meta dl.tags { border: 1px solid; padding: 1em; }
    .toc-heading { display: none; }
  </style>
</head>
<body>
"""

    private fun preface(stats: String, series: String = "", extraTags: String = "") = """
<div id="preface">
  <h2 class="toc-heading">Preface</h2>

  <p class="message">
    <b>The Long Road</b><br />
    Posted originally on the <a href="https://archiveofourown.org/">Archive of Our Own</a> at <a href="https://archiveofourown.org/works/4815162342">https://archiveofourown.org/works/4815162342</a>.
  </p>

  <div class="meta">
    <dl class="tags">
          <dt>Rating:</dt>
          <dd><a href="https://archiveofourown.org/tags/Teen%20And%20Up%20Audiences">Teen And Up Audiences</a></dd>
          <dt>Archive Warning:</dt>
          <dd><a href="https://archiveofourown.org/tags/No%20Archive%20Warnings%20Apply">No Archive Warnings Apply</a></dd>
          <dt>Categories:</dt>
          <dd><a href="https://archiveofourown.org/tags/F*s*M">F/M</a>, <a href="https://archiveofourown.org/tags/Gen">Gen</a></dd>
          <dt>Fandoms:</dt>
          <dd><a href="https://archiveofourown.org/tags/Example%20Fandom">Example Fandom</a>, <a href="https://archiveofourown.org/tags/Other">Other Fandom &amp; Friends (TV)</a></dd>
          <dt>Relationship:</dt>
          <dd><a href="https://archiveofourown.org/tags/x">Mara Vale/Tobias Reed</a></dd>
          <dt>Characters:</dt>
          <dd><a href="https://archiveofourown.org/tags/a">Mara Vale</a>, <a href="https://archiveofourown.org/tags/b">Tobias Reed</a>, <a href="https://archiveofourown.org/tags/c">Original Characters</a></dd>
          <dt>Additional Tags:</dt>
          <dd><a href="https://archiveofourown.org/tags/d">Slow Burn</a>, <a href="https://archiveofourown.org/tags/e">Road Trips</a>, <a href="https://archiveofourown.org/tags/f">Hurt/Comfort</a></dd>$extraTags
        <dt>Language:</dt>
        <dd>English</dd>
$series
        <dt>Collections:</dt>
        <dd><a href="https://archiveofourown.org/collections/example">Example Exchange 2025</a></dd>
      <dt>Stats:</dt>
      <dd>
        $stats
      </dd>
    </dl>
    <h1>The Long Road</h1>
    <div class="byline">by <a rel="author" href="https://archiveofourown.org/users/someone/pseuds/someone">someone</a></div>
      <p>Summary</p>
      <blockquote class="userstuff"><p>Mara leaves town. It goes about as well as expected.</p></blockquote>

      <p>Notes</p>
        <blockquote class="userstuff"><p>Thanks to my beta!</p></blockquote>
      <ul>
          <li>
            Inspired by <a href="https://archiveofourown.org/works/999">Another Work Entirely</a> by <a href="https://archiveofourown.org/users/else">else</a>
          </li>
      </ul>

  </div>
</div>
"""

    private val seriesTwo = """        <dt>Series:</dt>
        <dd>Part 2 of <a href="https://archiveofourown.org/series/31415">Roads &amp; Rivers</a>, Part 14 of <a href="https://archiveofourown.org/series/27182">Fics I wrote on trains</a></dd>"""

    private fun chapter(n: Int, title: String?, text: String, endNote: Boolean = false) = """
<div class="meta group">
  <h2 class="heading">
      ${if (title != null) "Chapter $n: $title" else "Chapter $n"}
  </h2>

    <p>Chapter Notes</p>
      <blockquote class="userstuff"><p>A note before chapter $n.</p></blockquote>
</div>

<!--chapter content-->
<div class="userstuff">
  $text
</div>
<!--/chapter content-->
${if (endNote) """
  <div class="meta" id="endnotes$n">
    <p>Chapter End Notes</p>
    <blockquote class="userstuff"><p>An end note for chapter $n.</p></blockquote>
  </div>
""" else ""}"""

    private val afterword = """
<div id="afterword">
  <h2 class="toc-heading">Afterword</h2>

    <div class="meta">
        <div id="endnotes">
          <p>End Notes</p>
          <blockquote class="userstuff"><p>That's all.</p></blockquote>
        </div>
    </div>

  <p class="message">Please <a href="https://archiveofourown.org/works/4815162342/comments/new">drop by the Archive and comment</a> to let the creator know if you enjoyed their work!</p>
</div>
</body>
</html>
"""

    private val wip = head +
        preface("Published: 2025-03-01\n          Updated: 2026-11-20\n        Words: 53,221\n        Chapters: 3/?", seriesTwo) +
        """<div id="chapters" class="userstuff">""" +
        chapter(1, "Leaving", "<p>Mara shut the gate behind her.</p>") +
        chapter(2, null, "<p>The river was higher than she remembered.</p><h2>Later that night</h2><p>She slept badly.</p>", endNote = true) +
        chapter(3, "Rain &amp; More Rain", "<p>It rained for two days.</p>") +
        "</div>\n" + afterword

    private val oneShot = head +
        preface("Published: 2024-07-04\n        Words: 1,204\n        Chapters: 1/1") +
        """<div id="chapters" class="userstuff">
    <h2 class="toc-heading">The Long Road</h2>
    <div class="userstuff">
      <p>Only one chapter here.</p><h2>An author's own heading</h2><p>Still the same chapter.</p>
    </div>
</div>
""" + afterword

    @Test
    fun readsEveryKindOfDetail() {
        val d = WorkDetails.parse(wip)!!
        assertEquals("4815162342", d.workId)
        assertEquals("The Long Road", d.title)
        assertEquals("Teen And Up Audiences", d.rating)
        assertEquals("Teen", d.shortRating)
        assertEquals(listOf("No Archive Warnings Apply"), d.warnings)
        assertEquals(listOf("F/M", "Gen"), d.categories)
        assertEquals(listOf("Example Fandom", "Other Fandom & Friends (TV)"), d.fandoms)
        assertEquals(listOf("Mara Vale/Tobias Reed"), d.relationships)
        assertEquals(listOf("Mara Vale", "Tobias Reed", "Original Characters"), d.characters)
        assertEquals(listOf("Slow Burn", "Road Trips", "Hurt/Comfort"), d.tags)
        assertEquals("English", d.language)
        assertEquals(
            listOf(SeriesPart("31415", "Roads & Rivers", 2), SeriesPart("27182", "Fics I wrote on trains", 14)),
            d.series
        )
        assertEquals("2025-03-01", d.published)
        assertEquals("2026-11-20", d.updated)
        assertEquals(53221, d.words)
        assertEquals(3, d.chaptersPosted)
        assertEquals(0, d.chaptersPlanned)
        assertFalse(d.isComplete)
        assertEquals("In progress · 3/?", d.statusLine)
        assertEquals("53,221 words", d.wordsLine)
    }

    @Test
    fun completeWorksAndPlannedLengths() {
        val one = WorkDetails.parse(oneShot)!!
        assertTrue(one.isComplete)
        assertEquals("Complete · 1/1", one.statusLine)
        assertEquals("", one.updated)
        assertEquals(1204, one.words)
        assertTrue(one.series.isEmpty())

        val planned = WorkDetails.parse(wip.replace("Chapters: 3/?", "Chapters: 3/40"))!!
        assertFalse(planned.isComplete)
        assertEquals("In progress · 3/40", planned.statusLine)

        val done = WorkDetails.parse(wip.replace("Updated: 2026-11-20", "Completed: 2026-11-20").replace("Chapters: 3/?", "Chapters: 1,203/1,203").replace("Words: 53,221", "Words: 2,053,221"))!!
        assertTrue(done.isComplete)
        assertEquals(1203, done.chaptersPosted)
        assertEquals("2026-11-20", done.updated)
        assertEquals("2,053,221 words", done.wordsLine)
    }

    @Test
    fun theWorkNumberComesOnlyFromThePostedAtLine() {
        // the "Inspired by" link further down points at another work and must not be mistaken for this one
        assertEquals("4815162342", WorkDetails.parse(wip)!!.workId)
        val noMessage = wip.replace(Regex("""<p class="message">\s*<b>.*?</p>""", RegexOption.DOT_MATCHES_ALL), "")
        assertEquals("", WorkDetails.parse(noMessage)!!.workId)
    }

    @Test
    fun ordinaryPagesHaveNoDetails() {
        assertNull(WorkDetails.parse("<html><body><h1>A page</h1><p>Text.</p></body></html>"))
        assertNull(WorkDetails.parse("<html><body><div id=\"preface\"></div><div id=\"chapters\"><p>Text.</p></div></body></html>"))
        assertNull(WorkDetails.parse(""))
    }

    @Test
    fun savingAndLoading() {
        val d = WorkDetails.parse(wip)!!
        assertEquals(d, WorkDetails.decode(WorkDetails.encode(d)))
        val odd = d.copy(
            title = "Tabs\tand\nbreaks = fine",
            series = listOf(SeriesPart("5", "A | B = C", 3)),
            fandoms = listOf("One, with a comma", "Two")
        )
        val back = WorkDetails.decode(WorkDetails.encode(odd))!!
        assertEquals("Tabs and breaks = fine", back.title)
        assertEquals(listOf(SeriesPart("5", "A | B = C", 3)), back.series)
        assertEquals(listOf("One, with a comma", "Two"), back.fandoms)
        assertNull(WorkDetails.decode(""))
        // a damaged saved form gives what it can and never throws
        assertEquals(0, WorkDetails.decode("words=abc\nseries=x|y|z\tbad\nworkId=12ab3")!!.words)
        assertEquals("123", WorkDetails.decode("workId=12ab3")!!.workId)
        assertTrue(WorkDetails.decode("series=x|y|z\t9|0|n\t7|2|ok")!!.series == listOf(SeriesPart("7", "ok", 2)))
    }

    // ---- the converter against the same real layout ----

    private fun convert(html: String): Pair<File, HtmlBookConverter.Result> {
        val out = File.createTempFile("ao3real", ".epub")
        out.deleteOnExit()
        return out to HtmlBookConverter.convertToEpub(html, out, "fallback")
    }

    @Test
    fun aRealLayoutWorkSplitsIntoItsChaptersOnly() {
        val (epub, result) = convert(wip)
        assertEquals(3, result.chapterCount)   // matches "Chapters: 3/?": the author's own heading in chapter 2 is not a break
        assertEquals(result.chapterCount, result.details!!.chaptersPosted)
        assertEquals("The Long Road", result.title)
        assertEquals("someone", result.author)
        val index = EpubChapterLoader.index(epub)
        assertEquals(listOf("Chapter 1: Leaving", "Chapter 2", "Chapter 3: Rain & More Rain"), index.chapters.map { it.title })
        assertEquals("Mara leaves town. It goes about as well as expected.", index.synopsis)
        val two = EpubChapterLoader.readChapterParagraphs(epub, index.chapters[1].zipEntryPath)
        assertEquals(listOf("Chapter 2", "The river was higher than she remembered.", "Later that night", "She slept badly."), two)
        val all = index.chapters.flatMap { EpubChapterLoader.readChapterParagraphs(epub, it.zipEntryPath) }.joinToString(" ")
        // notes, the tag list, the hidden headings and the afterword are not story text
        for (unwanted in listOf("A note before", "An end note", "Thanks to my beta", "Slow Burn", "Preface", "Afterword", "drop by the Archive", "That's all", "Posted originally")) {
            assertFalse("found “$unwanted” in the story text", all.contains(unwanted))
        }
    }

    @Test
    fun aRealLayoutOneChapterWorkIsOneChapter() {
        val (epub, result) = convert(oneShot)
        assertEquals(1, result.chapterCount)
        val index = EpubChapterLoader.index(epub)
        assertEquals(listOf("The Long Road"), index.chapters.map { it.title })
        assertEquals(
            listOf("The Long Road", "Only one chapter here.", "An author's own heading", "Still the same chapter."),
            EpubChapterLoader.readChapterParagraphs(epub, index.chapters[0].zipEntryPath)
        )
        assertEquals("Complete · 1/1", result.details!!.statusLine)
    }

    @Test
    fun anOrdinaryPageStillConvertsAndHasNoDetails() {
        val (_, result) = convert("<html><head><title>Notes</title></head><body><h1>One</h1><p>First part.</p><h2>Two</h2><p>Second part.</p></body></html>")
        assertEquals(2, result.chapterCount)
        assertNull(result.details)
    }
}
