package com.voiceread.app.data

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A real PDF, made here a line at a time the way a book's pages are, read back as chapters and paragraphs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PdfBookReaderTest {
    private val context: android.content.Context get() = RuntimeEnvironment.getApplication()

    private fun pdf(name: String, title: String?, pages: List<List<String>>): File {
        PDFBoxResourceLoader.init(context)
        val file = File(context.cacheDir, name)
        PDDocument().use { doc ->
            if (title != null) doc.documentInformation.title = title
            doc.documentInformation.author = "Una Keld"
            for ((n, lines) in pages.withIndex()) {
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { out ->
                    out.beginText()
                    out.setFont(PDType1Font.TIMES_ROMAN, 12f)
                    out.newLineAtOffset(72f, 740f)
                    out.showText("The Glass Orchard          ${n + 1}")
                    for (line in lines) {
                        // a blank entry is the wider gap a page leaves between paragraphs
                        out.newLineAtOffset(0f, if (line.isEmpty()) -14f else -15f)
                        if (line.isNotEmpty()) out.showText(line)
                    }
                    out.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun `a PDF's pages come back as chapters and paragraphs`() {
        val file = pdf(
            "orchard.pdf", "Microsoft Word - orchard_final2.docx",
            listOf(
                listOf(
                    "", "Chapter 1", "",
                    "Nobody had pruned the glass trees since the old keeper left, and by the",
                    "second winter the paths between them were a hazard to anyone without",
                    "boots. Pell wore boots.", "",
                    "She also carried a broom, which her aunt considered an affectation and",
                    "Pell considered the only sensible tool for the job."
                ),
                listOf(
                    "It was the broom that found the door, in the end, by knocking against",
                    "something that rang the wrong note.", "", "Chapter 2", "",
                    "The door had no handle. This did not strike Pell as a difficulty so much",
                    "as an invitation, and she went to fetch a lever."
                ),
                listOf("Her aunt, watching from the house, poured a second cup of tea and", "resolved to say nothing until asked.")
            )
        )
        val html = PdfBookReader.toHtml(context, file, "orchard")
        println("    pdf: " + html.replace("\n", " ").take(900))
        // the title inside the file was the name of a Word file, so the file's own name is used
        assertTrue(html, "<title>orchard</title>" in html)
        assertTrue(html, "content=\"Una Keld\"" in html)
        assertTrue(html, "<h2>Chapter 1</h2>" in html && "<h2>Chapter 2</h2>" in html)
        assertTrue(html, "the second winter the paths between them were a hazard to anyone without boots. Pell wore boots.</p>" in html)
        assertTrue(html, "the only sensible tool for the job.</p>" in html)
        assertTrue(html, "by knocking against something that rang the wrong note.</p>" in html)
        // the running title at the top of every page is gone
        assertFalse(html, "The Glass Orchard" in html)
    }

    @Test
    fun `a PDF with no text in it says it is probably scanned`() {
        val file = pdf("blank.pdf", "Blank", listOf(emptyList(), emptyList(), emptyList(), emptyList()))
        val refused = runCatching { PdfBookReader.toHtml(context, file, "blank") }.exceptionOrNull()
        // its only words are the running title, which is left out like any other
        assertTrue("$refused", refused is PdfBookReader.PdfProblem && refused.message!!.contains("scanned"))
    }
}
