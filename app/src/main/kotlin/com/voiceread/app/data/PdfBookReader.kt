package com.voiceread.app.data

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.voiceread.book.BookFormats
import java.io.File

/**
 * English fork: reads the text of a PDF (with PdfBox-Android, Apache 2.0) and hands it on as a
 * simple page of chapters and paragraphs.
 *
 * A PDF is pages of placed lines, so this is the roughest of the formats: paragraphs are put back
 * together by [BookFormats.pdfBlocks], and a PDF of scanned pages has no text to read at all. A PDF
 * locked with a password, or one whose maker has switched off copying its text, is refused.
 */
object PdfBookReader {
    class PdfProblem(message: String) : Exception(message)

    fun toHtml(context: Context, file: File, fallbackTitle: String): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        val doc = try {
            PDDocument.load(file, MemoryUsageSetting.setupMixed(48L shl 20))
        } catch (e: InvalidPasswordException) {
            throw PdfProblem("This PDF is locked with a password, so the app can't open it.")
        }
        doc.use {
            if (!doc.currentAccessPermission.canExtractContent()) {
                throw PdfProblem("Whoever made this PDF switched off copying its text, so the app can't read it.")
            }
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                lineSeparator = "\n"
                // a blank line where the page shows a new paragraph
                addMoreFormatting = true
            }
            val pages = (1..doc.numberOfPages).map { n ->
                stripper.startPage = n
                stripper.endPage = n
                runCatching { stripper.getText(doc) }.getOrDefault("")
            }
            val blocks = BookFormats.pdfBlocks(pages)
            if (blocks.sumOf { it.text.length } < 200) {
                throw PdfProblem("No text was found in that PDF. It is probably scanned pages (pictures of text), which the app can't read.")
            }
            val info = runCatching { doc.documentInformation }.getOrNull()
            // a PDF's own title is often the name of the file it was printed from
            val title = info?.title?.trim().orEmpty()
                .takeIf { it.length >= 2 && !JUNK_TITLE.containsMatchIn(it) } ?: fallbackTitle
            return BookFormats.page(title, info?.author?.trim().orEmpty(), blocks)
        }
    }

    private val JUNK_TITLE = Regex("""(?i)\.(?:docx?|rtf|odt|indd|pdf|qxd|tex|pages)\b|^microsoft word|^untitled""")
}
