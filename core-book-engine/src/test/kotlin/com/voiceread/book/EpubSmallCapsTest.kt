package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubSmallCapsTest {
    private fun epub(css: String, body: String, head: String = ""): File {
        val file = File.createTempFile("smallcaps", ".epub").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("OEBPS/styles/book.css"))
            zip.write(css.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><head>$head</head><body>$body</body></html>".toByteArray())
            zip.closeEntry()
        }
        return file
    }

    private fun read(css: String, body: String, head: String = "") =
        EpubChapterLoader.readChapterParagraphs(epub(css, body, head), "OEBPS/ch1.xhtml")

    @Test
    fun `text the stylesheet prints in small capitals is read as capitals`() {
        val css = "p { margin: 0 } span.sc, .calibre7 { font-variant: small-caps; } .loud { text-transform:uppercase }"
        val out = read(
            css,
            """<p><span class="sc">I am not late</span>, said Dusk.</p>
               <p>He paused. <span class="x calibre7">There is no hurry.</span></p>
               <p><span class="loud">Yes.</span></p>
               <p><span class="plain">Nothing here changes.</span></p>"""
        )
        assertEquals(listOf("I AM NOT LATE, said Dusk.", "He paused. THERE IS NO HURRY.", "YES.", "Nothing here changes."), out)
    }

    @Test
    fun `a style written on the element or in the page counts too`() {
        val out = read(
            "",
            """<p><span style="font-variant: small-caps">Good morning</span>, said Dusk.</p>
               <p><i class="voice">It is <b>not</b> my clock.</i></p>
               <p class="voice">A whole paragraph of it.</p>""",
            head = "<style>.voice { font-variant-caps: all-small-caps }</style>"
        )
        assertEquals(listOf("GOOD MORNING, said Dusk.", "IT IS NOT MY CLOCK.", "A WHOLE PARAGRAPH OF IT."), out)
    }

    @Test
    fun `entities and tags inside survive`() {
        val out = read(".sc{font-variant:small-caps}", """<p><span class="sc">Caf&eacute; &amp; bar, <em>now</em></span></p>""")
        assertEquals(listOf("CAFé & BAR, NOW"), out)
    }

    @Test
    fun `a book without such styles is read exactly as before`() {
        val body = """<p>“Hello,” said <span class="name">Anna</span>.</p><p>He worked at <small>NASA</small>.</p>"""
        assertEquals(listOf("“Hello,” said Anna.", "He worked at NASA."), read("p { text-indent: 1em } .name { font-style: italic }", body))
        assertTrue(EpubChapterLoader.classesStyledAsCapitals("p { color: red }").isEmpty())
    }
}
