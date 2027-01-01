package com.voiceread.book

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * English fork: turns a single-file HTML book into a small EPUB the app can import.
 *
 * It is written for the HTML file that Archive of Our Own gives from a work's Download button
 * (a preface, then every chapter under an h2 heading, then an afterword), and it also copes with
 * plain HTML pages: anything with headings is split at them, anything without becomes one chapter.
 * The AO3 handling follows the archive's own open-source download template (otwarchive,
 * app/views/downloads): chapters of a multi-chapter work each start with a "meta group" block
 * holding the chapter heading, and a one-chapter work has a single hidden heading. Every step
 * still has a fallback for files that do not match.
 */
object HtmlBookConverter {
    /** [details] is set for an AO3 download: its tags, series and numbers (see [WorkDetails]). */
    data class Result(val title: String, val author: String, val chapterCount: Int, val details: WorkDetails? = null)

    private val DOT_ALL_I = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val SCRIPT_OR_STYLE = Regex("""<(script|style)\b[^>]*>.*?</\1\s*>""", DOT_ALL_I)
    private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val TAG = Regex("""<[^>]+>""")
    private val WHITESPACE = Regex("""\s+""")
    private val H1 = Regex("""<h1\b[^>]*>(.*?)</h1\s*>""", DOT_ALL_I)
    private val TITLE = Regex("""<title\b[^>]*>(.*?)</title\s*>""", DOT_ALL_I)
    private val AUTHOR_LINK = Regex("""<a\b[^>]*rel\s*=\s*["']author["'][^>]*>(.*?)</a\s*>""", DOT_ALL_I)
    private val BYLINE = Regex("""<div\b[^>]*class\s*=\s*["'][^"']*byline[^"']*["'][^>]*>(.*?)</div\s*>""", DOT_ALL_I)
    private val META_AUTHOR = Regex("""<meta\b[^>]*name\s*=\s*["']author["'][^>]*content\s*=\s*["']([^"']*)["']""", DOT_ALL_I)
    private val SUMMARY = Regex("""<p\b[^>]*>\s*Summary\s*</p\s*>\s*<blockquote\b[^>]*>(.*?)</blockquote\s*>""", DOT_ALL_I)
    private val BODY = Regex("""<body\b[^>]*>(.*)</body\s*>""", DOT_ALL_I)
    private val CHAPTERS_START = Regex("""<div\b[^>]*id\s*=\s*["']chapters["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val AFTERWORD_START = Regex("""<div\b[^>]*id\s*=\s*["']afterword["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val H2 = Regex("""<h2\b[^>]*>(.*?)</h2\s*>""", DOT_ALL_I)
    // AO3: the heading that opens each chapter of a multi-chapter work. Headings an author wrote
    // inside the story text are not chapter breaks.
    private val AO3_CHAPTER_HEADING = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*\bmeta\b[^"']*["'][^>]*>\s*<h2\b[^>]*>(.*?)</h2\s*>""",
        DOT_ALL_I
    )
    // AO3: the hidden heading above the text of a one-chapter work
    private val AO3_LEADING_HEADING = Regex(
        """^\s*<h2\b[^>]*class\s*=\s*["'][^"']*toc-heading[^"']*["'][^>]*>(.*?)</h2\s*>""",
        DOT_ALL_I
    )
    private val H1_OR_H2 = Regex("""<h[12]\b[^>]*>(.*?)</h[12]\s*>""", DOT_ALL_I)
    private val LINE_BREAK = Regex("""<(?:br|hr)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val TRAILING_OPEN_DIV = Regex("""<div\b[^>]*>\s*$""", RegexOption.IGNORE_CASE)

    private const val CONTENT_START = "<!--chapter content-->"
    private const val CONTENT_END = "<!--/chapter content-->"

    /** True when the text is an HTML page and not, say, a ZIP or plain text. */
    fun looksLikeHtml(head: String): Boolean {
        val h = head.take(4000).lowercase()
        return "<html" in h || "<!doctype html" in h || "<body" in h
    }

    /** [named]: the book gave this chapter its title. One the app had to number itself is not read out as if written. */
    private class Chapter(val title: String, val html: String, val named: Boolean = true)

    /**
     * Writes an EPUB to [out]. Throws IllegalArgumentException when the page holds no readable text.
     */
    fun convertToEpub(html: String, out: File, fallbackTitle: String): Result {
        val cleaned = SCRIPT_OR_STYLE.replace(html, " ")

        val prefaceEnd = CHAPTERS_START.find(cleaned)?.range?.first ?: cleaned.length
        val preface = cleaned.substring(0, prefaceEnd)

        val isAo3Layout = prefaceEnd < cleaned.length
        val h1Title = H1.find(preface)?.groupValues?.get(1)?.let(::plainText)?.takeIf { it.isNotEmpty() }
        val pageTitle = TITLE.find(cleaned)?.groupValues?.get(1)?.let(::plainText)
            ?.let { if (isAo3Layout) it.substringBefore(" - ") else it }?.trim()?.takeIf { it.isNotEmpty() }
        // AO3 puts the work's name in the preface h1; on an ordinary page the first h1 is a chapter
        val title = (if (isAo3Layout) h1Title ?: pageTitle else pageTitle ?: h1Title)
            ?: fallbackTitle.ifBlank { "Untitled" }

        val authors = AUTHOR_LINK.findAll(preface).map { plainText(it.groupValues[1]) }.filter { it.isNotEmpty() }.distinct().toList()
        val author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ")
            ?: BYLINE.find(preface)?.groupValues?.get(1)?.let(::plainText)?.removePrefix("by ")?.trim()?.takeIf { it.isNotEmpty() }
            ?: META_AUTHOR.find(cleaned)?.groupValues?.get(1)?.let(::plainText)?.takeIf { it.isNotEmpty() }
            ?: "Unknown author"

        val summary = SUMMARY.find(preface)?.groupValues?.get(1)?.let(::plainText).orEmpty().take(300)

        val chapters = splitChapters(cleaned, title)
        require(chapters.isNotEmpty()) { "No readable text was found in that HTML file." }

        writeEpub(out, title, author, summary, chapters)
        val details = if (isAo3Layout) runCatching { WorkDetails.parse(html) }.getOrNull() else null
        return Result(title, author, chapters.size, details)
    }

    private fun splitChapters(cleaned: String, bookTitle: String): List<Chapter> {
        val chaptersStart = CHAPTERS_START.find(cleaned)
        val isAo3Layout = chaptersStart != null
        val region = if (chaptersStart != null) {
            val from = chaptersStart.range.last + 1
            val to = AFTERWORD_START.find(cleaned, from)?.range?.first ?: cleaned.length
            cleaned.substring(from, to)
        } else {
            BODY.find(cleaned)?.groupValues?.get(1) ?: cleaned
        }

        val out = ArrayList<Chapter>()
        var headings = emptyList<MatchResult>()
        var ao3Region = region
        if (isAo3Layout) {
            headings = AO3_CHAPTER_HEADING.findAll(region).toList()
            if (headings.isEmpty()) {
                // a one-chapter work: its hidden heading repeats the title and is not read out
                val lead = AO3_LEADING_HEADING.find(region)
                if (lead != null) ao3Region = region.substring(lead.range.last + 1)
                // an author's own headings inside the text stay part of the one chapter
                if (lead != null || !H2.containsMatchIn(region)) headings = emptyList()
                else headings = H2.findAll(region).toList()   // an AO3-like page that follows neither layout
            }
        } else {
            headings = H1_OR_H2.findAll(region).toList()
        }

        fun add(title: String, rawHtml: String) {
            var body = rawHtml
            // AO3 marks the story text of each chapter, which leaves the author's notes out
            if (CONTENT_START in body) {
                body = body.substringAfter(CONTENT_START).substringBefore(CONTENT_END)
            }
            body = COMMENT.replace(body, " ")
            // the wrapper that opens just before the next chapter's heading
            body = TRAILING_OPEN_DIV.replace(body, "")
            body = LINE_BREAK.replace(body, "\n")
            if (plainText(body).length < 2) return
            out.add(Chapter(title.ifBlank { "Chapter ${out.size + 1}" }, body, named = title.isNotBlank()))
        }

        if (headings.isEmpty()) {
            add(bookTitle, ao3Region)
            return out
        }
        // text before the first heading is kept only if it is more than a line or two
        val lead = region.substring(0, headings.first().range.first)
        if (plainText(COMMENT.replace(lead, " ")).length >= 200) add(bookTitle, lead)
        for ((i, h) in headings.withIndex()) {
            val start = h.range.last + 1
            val end = if (i + 1 < headings.size) headings[i + 1].range.first else region.length
            add(plainText(h.groupValues[1]), region.substring(start, end))
        }
        return out
    }

    private fun plainText(fragment: String): String =
        WHITESPACE.replace(EpubChapterLoader.decodeEntities(TAG.replace(fragment, " ")), " ").trim()

    private fun xml(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun writeEpub(out: File, title: String, author: String, summary: String, chapters: List<Chapter>) {
        out.parentFile?.mkdirs()
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("mimetype", "application/epub+zip")
            entry(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""
            )
            val manifest = StringBuilder()
            val spine = StringBuilder()
            chapters.forEachIndexed { i, ch ->
                val id = "ch%04d".format(i + 1)
                manifest.append("    <item id=\"$id\" href=\"$id.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
                spine.append("    <itemref idref=\"$id\"/>\n")
                entry(
                    "OEBPS/$id.xhtml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\">\n" +
                        "<head><title>${xml(ch.title)}</title></head>\n<body>\n${if (ch.named) "<h1>${xml(ch.title)}</h1>\n" else ""}" +
                        ch.html + "\n</body>\n</html>\n"
                )
            }
            entry(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">voiceread-html-${title.hashCode()}</dc:identifier>
    <dc:title>${xml(title)}</dc:title>
    <dc:creator>${xml(author)}</dc:creator>
    <dc:description>${xml(summary)}</dc:description>
    <dc:language>en</dc:language>
  </metadata>
  <manifest>
$manifest  </manifest>
  <spine>
$spine  </spine>
</package>
"""
            )
        }
    }
}
