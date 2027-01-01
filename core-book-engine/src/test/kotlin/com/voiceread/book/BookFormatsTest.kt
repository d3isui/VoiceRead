package com.voiceread.book

import com.voiceread.book.BookFormats.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Each kind of book file, made here with a few lines of its own, recognised and turned into a book with chapters. */
class BookFormatsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Made(val title: String, val author: String, val chapters: List<Pair<String, List<String>>>)

    /** Converts the way the app does, all the way to the book it will read from. */
    private fun book(file: File, name: String = file.name): Made {
        val kind = BookFormats.kindOf(file, name)
        val html = BookFormats.toHtml(kind, file, "Fallback")
        val epub = tmp.newFile("out_${System.nanoTime()}.epub")
        val result = HtmlBookConverter.convertToEpub(html, epub, "Fallback")
        val indexed = EpubChapterLoader.index(epub, "Fallback")
        // a chapter opens with its own title, which is read out; the lists here are what follows it
        return Made(result.title, result.author, indexed.chapters.map { ch ->
            val paragraphs = EpubChapterLoader.readChapterParagraphs(epub, ch.zipEntryPath)
            ch.title to if (paragraphs.firstOrNull() == ch.title) paragraphs.drop(1) else paragraphs
        })
    }

    private fun zip(name: String, vararg entries: Pair<String, String>): File {
        val file = tmp.newFile(name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((path, text) in entries) {
                out.putNextEntry(ZipEntry(path))
                out.write(text.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return file
    }

    private fun text(name: String, content: String, charset: java.nio.charset.Charset = Charsets.UTF_8): File =
        tmp.newFile(name).also { it.writeBytes(content.toByteArray(charset)) }

    // ------------------------------------------------------------------ FictionBook

    private val fb2 = """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
<description><title-info><author><first-name>Ilse</first-name><last-name>Varga</last-name></author>
<book-title>The Salt Road</book-title></title-info></description>
<body>
<section><title><p>One</p><p>The Ferry</p></title>
<p>The ferry left at <emphasis>six</emphasis>, and Ilse was not on it.</p>
<p>“Typical,” said her brother.</p></section>
<section><title><p>Two</p></title><p>By noon the road had turned to salt &amp; glare.</p>
<poem><stanza><v>A line of verse</v><v>and another.</v></stanza></poem></section>
</body>
<body name="notes"><section><p>A footnote nobody reads aloud.</p></section></body>
<binary id="cover.jpg" content-type="image/jpeg">AAAABBBBCCCC</binary>
</FictionBook>"""

    @Test
    fun `an FB2 book keeps its title, author, sections and leaves out notes and pictures`() {
        val made = book(text("salt.fb2", fb2))
        assertEquals("The Salt Road", made.title)
        assertEquals("Ilse Varga", made.author)
        assertEquals(listOf("One The Ferry", "Two"), made.chapters.map { it.first })
        assertEquals(listOf("The ferry left at six, and Ilse was not on it.", "“Typical,” said her brother."), made.chapters[0].second)
        assertEquals(listOf("By noon the road had turned to salt & glare.", "A line of verse", "and another."), made.chapters[1].second)
        assertFalse(made.chapters.flatMap { it.second }.any { "footnote" in it || "AAAA" in it })
    }

    @Test
    fun `an FB2 book inside a ZIP, and one in another alphabet's encoding`() {
        val zipped = zip("salt.fb2.zip", "salt.fb2" to fb2)
        assertEquals(Kind.FB2, BookFormats.kindOf(zipped, "salt.fb2.zip"))
        assertEquals("The Salt Road", book(zipped).title)

        val cyrillic = fb2.replace("UTF-8", "windows-1251").replace("The Salt Road", "Соляная дорога")
        assertEquals("Соляная дорога", book(text("sol.fb2", cyrillic, charset("windows-1251"))).title)
    }

    // ------------------------------------------------------------------ Word and OpenDocument

    @Test
    fun `a Word file's heading styles become chapters`() {
        fun p(text: String, style: String? = null) =
            "<w:p>" + (style?.let { "<w:pPr><w:pStyle w:val=\"$it\"/></w:pPr>" } ?: "") + "<w:r><w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
        val doc = "<w:document><w:body>" + p("The Lighthouse Ledger", "Title") + p("Chapter One", "Heading1") +
            p("Marit counted the lamps twice &amp; wrote the number down.") +
            "<w:p><w:r><w:t>Split </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>across</w:t></w:r><w:r><w:tab/><w:t>runs.</w:t></w:r></w:p>" +
            p("Chapter Two", "Heading1") + p("The second night there were nine.") + p("A small heading", "Heading3") +
            "</w:body></w:document>"
        val file = zip(
            "ledger.docx", "[Content_Types].xml" to "<Types/>", "word/document.xml" to doc,
            "docProps/core.xml" to "<cp:coreProperties><dc:title>The Lighthouse Ledger</dc:title><dc:creator>Marit Oye</dc:creator></cp:coreProperties>"
        )
        assertEquals(Kind.DOCX, BookFormats.kindOf(file, "ledger.bin"))
        val made = book(file)
        assertEquals("The Lighthouse Ledger", made.title)
        assertEquals("Marit Oye", made.author)
        assertEquals(listOf("Chapter One", "Chapter Two"), made.chapters.map { it.first }.takeLast(2))
        val one = made.chapters.first { it.first == "Chapter One" }.second
        assertEquals(listOf("Marit counted the lamps twice & wrote the number down.", "Split across runs."), one)
        assertEquals(listOf("The second night there were nine.", "A small heading"), made.chapters.last().second)
    }

    @Test
    fun `an OpenDocument file's headings become chapters`() {
        val content = """<office:document-content><office:body><office:text>
<text:h text:style-name="H1" text:outline-level="1">First Light</text:h>
<text:p text:style-name="P1">The kettle<text:s/>sang, <text:span text:style-name="T1">loudly</text:span>.</text:p>
<text:h text:outline-level="3">A lesser heading</text:h>
<text:h text:outline-level="1">Second Light</text:h><text:p>Nobody came.</text:p>
</office:text></office:body></office:document-content>"""
        val file = zip(
            "light.odt", "mimetype" to "application/vnd.oasis.opendocument.text", "content.xml" to content,
            "meta.xml" to "<office:meta><dc:title>Two Lights</dc:title><meta:initial-creator>Bo Lind</meta:initial-creator></office:meta>"
        )
        assertEquals(Kind.ODT, BookFormats.kindOf(file, "light.odt"))
        val made = book(file)
        assertEquals("Two Lights", made.title)
        assertEquals("Bo Lind", made.author)
        assertEquals(listOf("First Light", "Second Light"), made.chapters.map { it.first })
        assertEquals(listOf("The kettle sang, loudly.", "A lesser heading"), made.chapters[0].second)
    }

    // ------------------------------------------------------------------ RTF and Markdown

    @Test
    fun `an RTF file gives its text without its fonts, pictures or styles`() {
        val rtf = """{\rtf1\ansi\ansicpg1252\deff0{\fonttbl{\f0\froman Times New Roman;}{\f1 Arial;}}
{\colortbl;\red0\green0\blue0;}{\stylesheet{\s0 Normal;}}{\info{\title The Caf\'e9 Ledger}{\author Ren\'e9e Holt}{\operator someone}}
{\*\generator Some Writer 1.0;}\pard\f0\fs24 Chapter 1\par
{\b Odile} counted the cups\u8212?twice.\par
\ldblquote Nine,\rdblquote  she said. \{Really.\}\par
{\pict\wmetafile8 0102030405}
Chapter 2: The Till\par
It was short by a franc.\par}"""
        val file = text("ledger.rtf", rtf, Charsets.ISO_8859_1)
        assertEquals(Kind.RTF, BookFormats.kindOf(file, "ledger"))
        val made = book(file)
        assertEquals("The Café Ledger", made.title)
        assertEquals("Renée Holt", made.author)
        assertEquals(listOf("Chapter 1", "Chapter 2: The Till"), made.chapters.map { it.first })
        assertEquals(listOf("Odile counted the cups—twice.", "“Nine,” she said. {Really.}"), made.chapters[0].second)
        assertEquals(listOf("It was short by a franc."), made.chapters[1].second)
    }

    @Test
    fun `a Markdown file's headings become chapters and its marks are not read out`() {
        val md = "# The Weather Station\n\n## Monday\n\nThe gauge read **nothing** at all,\nwhich was [unusual](http://example.com).\n\n" +
            "> _Write it down anyway._\n\nTuesday\n-------\n\nRain, `finally`.\n\n### Not a chapter\n\nStill Tuesday.\n"
        val file = text("station.md", md)
        assertEquals(Kind.MARKDOWN, BookFormats.kindOf(file, "station.md"))
        val made = book(file)
        assertEquals("The Weather Station", made.title)
        assertEquals(listOf("Monday", "Tuesday"), made.chapters.map { it.first })
        assertEquals(listOf("The gauge read nothing at all, which was unusual.", "Write it down anyway."), made.chapters[0].second)
        assertEquals(listOf("Rain, finally.", "Not a chapter", "Still Tuesday."), made.chapters[1].second)
    }

    // ------------------------------------------------------------------ telling files apart

    @Test
    fun `files are known by what is in them, and ones the app can't open say so`() {
        assertEquals(Kind.TEXT, BookFormats.kindOf(text("a.txt", "Just a story.\n"), "a.txt"))
        assertEquals(Kind.TEXT, BookFormats.kindOf(text("b", "Chapter 1\n\nNo ending on the name.\n"), "b"))
        assertEquals(Kind.HTML, BookFormats.kindOf(text("c.dat", "<!DOCTYPE html><html><body><p>Hi</p></body></html>"), "c.dat"))
        assertEquals(Kind.PDF, BookFormats.kindOf(text("d.bin", "%PDF-1.7\n%âãÏÓ\n", Charsets.ISO_8859_1), "d.bin"))
        assertEquals(Kind.FB2, BookFormats.kindOf(text("e.xml", fb2), "e.xml"))
        assertEquals(Kind.EPUB, BookFormats.kindOf(zip("f.zip", "mimetype" to "application/epub+zip", "META-INF/container.xml" to "<container/>"), "f.zip"))

        fun refused(file: File, name: String) = runCatching { BookFormats.kindOf(file, name) }.exceptionOrNull()
        val binary = tmp.newFile("g.kfx").also { f -> f.writeBytes(ByteArray(600) { (it % 7).toByte() }) }
        assertTrue("${refused(binary, "g.kfx")}", refused(binary, "g.kfx")?.message?.contains("KFX") == true)
        assertTrue(refused(binary, "g.doc")?.message?.contains(".docx") == true)
        assertTrue(refused(binary, "g.xyz") is BookFormats.UnsupportedBookException)
        assertTrue(refused(zip("h.zip", "photo.jpg" to "x"), "h.zip") is BookFormats.UnsupportedBookException)
    }

    @Test
    fun `chapter headings are told from sentences that begin the same way`() {
        for (yes in listOf("Chapter 12", "CHAPTER XII", "Chapter Twelve: The Road", "Part Two", "Prologue", "EPILOGUE", "Book 3 - Ashes", "Chapter The Last")) {
            assertTrue(yes, BookFormats.looksLikeHeading(yes))
        }
        for (no in listOf("Part of me wanted to go.", "Book in hand, she left.", "Chapter and verse, he quoted it all,", "Act now.", "It was late.", "Pa")) {
            assertFalse(no, BookFormats.looksLikeHeading(no))
        }
    }

    // ------------------------------------------------------------------ PDF page text

    @Test
    fun `a PDF's lines become paragraphs again, without running titles and page numbers`() {
        val pages = listOf(
            "The Cartographer's Daughter 1\nChapter 1\nWren had never liked the way the river bent at the old mill, and she said so to any-\n" +
                "one who would listen, which that spring was nobody.\n“It's only a river,” her father told her.\n" +
                "She drew it straight on every map she made, and he pretended not to notice that the\n",
            "The Cartographer's Daughter 2\nmill had moved a quarter mile.\n\nBy summer the bend was gone from four parishes, on paper at least, and the\n" +
                "miller had begun to look at her strangely.\n3\n",
            "The Cartographer's Daughter 3\nChapter 2\nThe surveyor came in August with a well-\nmade brass level and no sense of humour.\n",
            "The Cartographer's Daughter 4\nHe left in September.\n"
        )
        val blocks = BookFormats.pdfBlocks(pages)
        assertEquals(listOf("Chapter 1", "Chapter 2"), blocks.filter { it.heading }.map { it.text })
        val paragraphs = blocks.filter { !it.heading }.map { it.text }
        assertEquals(
            listOf(
                "Wren had never liked the way the river bent at the old mill, and she said so to anyone who would listen, which that spring was nobody.",
                "“It's only a river,” her father told her.",
                "She drew it straight on every map she made, and he pretended not to notice that the mill had moved a quarter mile.",
                "By summer the bend was gone from four parishes, on paper at least, and the miller had begun to look at her strangely.",
                // a hyphen at the end of a line is taken as a cut word; a real one ("well-made") is lost with it
                "The surveyor came in August with a wellmade brass level and no sense of humour.",
                "He left in September."
            ),
            paragraphs
        )
        assertTrue(BookFormats.pdfBlocks(listOf("", "  \n ")).isEmpty())
    }

    // ------------------------------------------------------------------ Kindle

    /** A Mobipocket book with one text record, stored plain or packed the PalmDOC way with nothing but literals. */
    private fun mobi(html: String, title: String, protected: Boolean = false): ByteArray {
        val text = html.toByteArray(Charsets.UTF_8)
        val name = title.toByteArray(Charsets.UTF_8)
        val headerLength = 0xE8
        val rec0 = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { rec0.write(v shr 8); rec0.write(v) }
        fun u32(v: Int) { u16(v ushr 16); u16(v and 0xFFFF) }
        u16(1); u16(0); u32(text.size); u16(1); u16(4096); u16(if (protected) 2 else 0); u16(0)
        rec0.write("MOBI".toByteArray()); u32(headerLength); u32(2); u32(65001)
        while (rec0.size() < 16 + headerLength) rec0.write(0)
        val r = rec0.toByteArray()
        fun put32(at: Int, v: Int) { r[at] = (v ushr 24).toByte(); r[at + 1] = (v ushr 16).toByte(); r[at + 2] = (v ushr 8).toByte(); r[at + 3] = v.toByte() }
        put32(36, 6)
        put32(0x54, r.size)
        put32(0x58, name.size)
        val record0 = r + name
        val out = java.io.ByteArrayOutputStream()
        out.write("Test_Book".padEnd(32, '\u0000').toByteArray(Charsets.ISO_8859_1))
        out.write(ByteArray(28))
        out.write("BOOKMOBI".toByteArray())
        out.write(ByteArray(8))
        out.write(0); out.write(2)
        val first = 78 + 2 * 8 + 2
        for ((i, at) in listOf(first, first + record0.size).withIndex()) {
            out.write(at ushr 24); out.write(at ushr 16); out.write(at ushr 8); out.write(at)
            out.write(0); out.write(0); out.write(0); out.write(i * 2)
        }
        out.write(0); out.write(0)
        out.write(record0)
        out.write(text)
        return out.toByteArray()
    }

    @Test
    fun `a Kindle book without protection opens, with its page breaks as chapters`() {
        val html = "<html><head><guide></guide></head><body><p>The Tide Table</p><mbp:pagebreak/>" +
            "<p>Low water was at four.</p><p>“Then we go at four,” said Ansel.</p><mbp:pagebreak/><p>They went at five.</p></body></html>"
        val file = tmp.newFile("tide.mobi").also { it.writeBytes(mobi(html, "The Tide Table")) }
        assertEquals(Kind.MOBI, BookFormats.kindOf(file, "tide.azw3"))
        val made = book(file)
        assertEquals("The Tide Table", made.title)
        // page breaks open chapters the book gave no names to: they are numbered, and the number is not read out
        // (the title page before the first break is a line, and is left out)
        assertEquals(listOf("Chapter 1", "Chapter 2"), made.chapters.map { it.first })
        assertEquals(
            listOf(listOf("Low water was at four.", "“Then we go at four,” said Ansel."), listOf("They went at five.")),
            made.chapters.map { it.second }
        )
    }

    @Test
    fun `a copy-protected Kindle book is refused, and says why`() {
        val file = tmp.newFile("locked.mobi").also { it.writeBytes(mobi("<p>Locked.</p>", "Locked", protected = true)) }
        val refused = runCatching { BookFormats.toHtml(Kind.MOBI, file, "Locked") }.exceptionOrNull()
        assertTrue("$refused", refused is MobiReader.ProtectedBookException && refused.message!!.contains("copy-protected"))
    }

    /** Real sample files from the libmobi project, when VOICEREAD_MOBI_SAMPLES names their folder. */
    @Test
    fun `sample Kindle files, packed every way, read the same`() {
        val dir = System.getenv("VOICEREAD_MOBI_SAMPLES")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isDirectory }
            ?: return println("    kindle samples: not here, nothing read")
        fun read(name: String) = MobiReader.read(File(dir, name).readBytes(), "x")
        val plain = read("sample-unicode-uncompressed.mobi")
        val packed = read("sample-unicode-huffdic.mobi")
        assertTrue("the plain sample has text", plain.html.length > 50_000)
        assertEquals("dictionary packing gives the same text", plain.html, packed.html)
        val western = read("sample-cp1252.mobi")
        assertEquals("Libmobi test sample", western.title)
        assertEquals("Bartek Fabiszewski", western.author)
        assertTrue(read("sample-textread.mobi").html.length > 20_000)
        for (locked in listOf("sample-drm-v1.mobi", "sample-drm_pidLTKULBB^5V-v2.mobi")) {
            assertTrue(locked, runCatching { read(locked) }.exceptionOrNull() is MobiReader.ProtectedBookException)
        }
        assertTrue(runCatching { read("sample-invalid-indx.fail") }.exceptionOrNull() is IllegalArgumentException)
        val made = book(File(dir, "sample-cp1252.mobi"))
        println("    kindle samples: ${made.chapters.size} chapters, ${made.chapters.sumOf { it.second.size }} paragraphs from the western sample")
        assertTrue(made.chapters.isNotEmpty() && made.chapters.sumOf { it.second.size } > 5)
    }
}
