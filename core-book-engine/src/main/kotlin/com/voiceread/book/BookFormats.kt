package com.voiceread.book

import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * English fork: the kinds of book file the app takes besides EPUB, plain text and HTML, each turned
 * into a simple HTML page (a title, headings for chapters, paragraphs) that [HtmlBookConverter]
 * makes a book of. A file is recognised by what is in it, not by its name.
 */
object BookFormats {
    enum class Kind { EPUB, HTML, TEXT, MOBI, FB2, DOCX, ODT, RTF, MARKDOWN, PDF }

    /** One piece of a book in reading order: a chapter heading or a paragraph. */
    class Block(val heading: Boolean, val text: String)

    class UnsupportedBookException(message: String) : Exception(message)

    fun kindOf(file: File, name: String): Kind {
        val head = file.inputStream().use { input -> ByteArray(4096).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
        val ext = name.substringAfterLast('.', "").lowercase()
        val start = String(head, Charsets.ISO_8859_1)
        if (start.startsWith("%PDF-")) return Kind.PDF
        if (MobiReader.looksLikeMobi(head)) return Kind.MOBI
        if (start.startsWith("PK\u0003\u0004")) {
            val names = runCatching { ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.toList() } }.getOrDefault(emptyList())
            return when {
                "META-INF/container.xml" in names -> Kind.EPUB
                "word/document.xml" in names -> Kind.DOCX
                "content.xml" in names -> Kind.ODT
                names.any { it.endsWith(".fb2", ignoreCase = true) } -> Kind.FB2
                else -> throw UnsupportedBookException("That ZIP file holds no book the app knows: no EPUB, Word, OpenDocument or FB2 inside.")
            }
        }
        if (start.startsWith("{\\rtf")) return Kind.RTF
        if ("<FictionBook" in start) return Kind.FB2
        if (HtmlBookConverter.looksLikeHtml(start)) return Kind.HTML
        when (ext) {
            "kfx", "azw8" -> throw UnsupportedBookException("Kindle's KFX files can't be opened. MOBI and AZW3 files without copy protection can.")
            "doc" -> throw UnsupportedBookException("Old Word .doc files can't be opened. Save it as .docx from Word or LibreOffice and add that.")
            "djvu", "lit", "cbz", "cbr", "lrf", "pdb" -> throw UnsupportedBookException("The app can't open .$ext files. Converting it to EPUB (with Calibre, for one) makes it readable here.")
        }
        // something that is not text at all
        if (head.count { it.toInt() == 0 } > head.size / 50 && !looksLikeUtf16(head)) {
            throw UnsupportedBookException("The app doesn't know that kind of file. It opens EPUB, PDF, MOBI and AZW3 without copy protection, FB2, Word .docx, OpenDocument .odt, RTF, HTML, Markdown and plain text.")
        }
        return if (ext == "md" || ext == "markdown") Kind.MARKDOWN else Kind.TEXT
    }

    private fun looksLikeUtf16(head: ByteArray): Boolean =
        head.size >= 2 && ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) || (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))

    /** The book as an HTML page. For the kinds this file converts: not EPUB, HTML, plain text or PDF. */
    fun toHtml(kind: Kind, file: File, fallbackTitle: String): String = when (kind) {
        Kind.MOBI -> mobi(file.readBytes(), fallbackTitle)
        Kind.FB2 -> fb2(file, fallbackTitle)
        Kind.DOCX -> docx(file, fallbackTitle)
        Kind.ODT -> odt(file, fallbackTitle)
        Kind.RTF -> rtf(file.readBytes(), fallbackTitle)
        Kind.MARKDOWN -> markdown(file.readBytes().toString(Charsets.UTF_8), fallbackTitle)
        else -> throw IllegalArgumentException("$kind is not converted here")
    }

    // ------------------------------------------------------------------ the page everything becomes

    fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun head(title: String, author: String): String =
        "<html><head><title>${escape(title)}</title>" +
            (if (author.isBlank()) "" else "<meta name=\"author\" content=\"${escape(author).replace("\"", "&quot;")}\">") + "</head>"

    fun page(title: String, author: String, blocks: List<Block>): String {
        val sb = StringBuilder(head(title, author)).append("<body>\n")
        for (b in blocks) {
            val text = b.text.trim()
            if (text.isEmpty()) continue
            if (b.heading) sb.append("<h2>").append(escape(text)).append("</h2>\n") else sb.append("<p>").append(escape(text)).append("</p>\n")
        }
        return sb.append("</body></html>").toString()
    }

    private val CHAPTER_WORD = Regex(
        """^(?:chapter|part|book|volume|prologue|epilogue|interlude|preface|foreword|afterword|introduction|act)\b[\s\S]{0,70}$""",
        RegexOption.IGNORE_CASE
    )

    /** A line that stands alone and reads like the start of a chapter: "Chapter 12", "PART TWO: The Road", "Epilogue". */
    fun looksLikeHeading(line: String): Boolean {
        val t = line.trim()
        if (t.length !in 3..80 || t.endsWith(",") || t.endsWith(";")) return false
        if (!CHAPTER_WORD.matches(t)) return false
        // "Part of me wanted to go." is a sentence, not a heading
        val words = t.split(Regex("""\s+"""))
        val second = words.getOrNull(1)?.trimEnd(':', '.', '-', '—').orEmpty()
        return words.size == 1 || second.any { it.isDigit() } || second.matches(NUMBER_WORD) || second.firstOrNull()?.isUpperCase() == true && !t.endsWith(".")
    }

    private val NUMBER_WORD = Regex(
        """(?i)[ivxlc]+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty.*|thirty.*|forty.*|fifty.*|the"""
    )

    private val TAG = Regex("""<[^>]+>""")
    private val SPACES = Regex("""\s+""")
    private val DOT_ALL = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)

    private fun inner(xml: String): String = SPACES.replace(TAG.replace(xml, " "), " ").trim()

    // ------------------------------------------------------------------ Kindle and Mobipocket

    private val HEAD_BLOCK = Regex("""<head\b.*?</head\s*>""", DOT_ALL)
    private val WRAPPER = Regex("""<\?xml[^>]*\?>|<!DOCTYPE[^>]*>|</?(?:html|body)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val PAGE_BREAK = Regex("""<mbp:pagebreak\b[^>]*>(?:\s*</mbp:pagebreak\s*>)?""", RegexOption.IGNORE_CASE)
    private val ANY_HEADING = Regex("""<h[12]\b""", RegexOption.IGNORE_CASE)
    private val H3 = Regex("""<(/?)h3\b""", RegexOption.IGNORE_CASE)

    private fun mobi(bytes: ByteArray, fallbackTitle: String): String {
        val book = MobiReader.read(bytes, fallbackTitle)
        // the newer Kindle form is many small pages one after another, each with its own wrapper
        var body = WRAPPER.replace(HEAD_BLOCK.replace(book.html, " "), " ")
        if (!ANY_HEADING.containsMatchIn(body)) {
            // no large headings: smaller ones open the chapters, and failing those each page break does
            body = if (H3.containsMatchIn(body)) H3.replace(body, "<$1h2") else PAGE_BREAK.replace(body, "<h2></h2>")
        }
        return head(book.title, book.author) + "<body>" + body + "</body></html>"
    }

    // ------------------------------------------------------------------ FictionBook

    private val XML_ENCODING = Regex("""<\?xml[^>]*encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val FB2_BODY = Regex("""<body\b([^>]*)>(.*?)</body\s*>""", DOT_ALL)
    private val FB2_TITLE = Regex("""<title\b[^>]*>(.*?)</title\s*>""", DOT_ALL)
    private val FB2_BINARY = Regex("""<binary\b.*?</binary\s*>""", DOT_ALL)
    private val FB2_LINE = Regex("""<(/?)(?:v|subtitle|text-author)\b[^>]*>""", RegexOption.IGNORE_CASE)

    private fun fb2(file: File, fallbackTitle: String): String {
        val bytes = if (file.inputStream().use { it.read() } == 'P'.code) {
            ZipFile(file).use { zip ->
                val entry = zip.entries().asSequence().first { it.name.endsWith(".fb2", ignoreCase = true) }
                zip.getInputStream(entry).use { it.readBytes() }
            }
        } else file.readBytes()
        val declared = XML_ENCODING.find(String(bytes, 0, minOf(bytes.size, 300), Charsets.ISO_8859_1))?.groupValues?.get(1)
        val charset = declared?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        val xml = FB2_BINARY.replace(String(bytes, charset), " ")

        val info = Regex("""<title-info\b.*?</title-info\s*>""", DOT_ALL).find(xml)?.value.orEmpty()
        val title = Regex("""<book-title\b[^>]*>(.*?)</book-title\s*>""", DOT_ALL).find(info)?.groupValues?.get(1)?.let(::inner).orEmpty()
        val author = Regex("""<author\b[^>]*>(.*?)</author\s*>""", DOT_ALL).find(info)?.groupValues?.get(1)?.let { a ->
            listOf("first-name", "middle-name", "last-name").mapNotNull { part ->
                Regex("""<$part\b[^>]*>(.*?)</$part\s*>""", DOT_ALL).find(a)?.groupValues?.get(1)?.let(::inner)?.takeIf { it.isNotEmpty() }
            }.joinToString(" ").ifEmpty { inner(a) }
        }.orEmpty()

        // the story is in the bodies without a name; "notes" and "comments" are footnotes
        val bodies = FB2_BODY.findAll(xml).filter { !Regex("""\bname\s*=""").containsMatchIn(it.groupValues[1]) }.map { it.groupValues[2] }.toList()
            .ifEmpty { FB2_BODY.findAll(xml).take(1).map { it.groupValues[2] }.toList() }
        require(bodies.isNotEmpty()) { "That FB2 file has no text in it." }
        val body = bodies.joinToString("\n") { b ->
            FB2_LINE.replace(FB2_TITLE.replace(b) { m -> "<h2>${inner(m.groupValues[1])}</h2>" }, "<$1p>")
        }
        return head(title.ifBlank { fallbackTitle }, author) + "<body>" + body + "</body></html>"
    }

    // ------------------------------------------------------------------ Word and OpenDocument

    private fun zipText(zip: ZipFile, name: String): String? =
        zip.getEntry(name)?.let { e -> zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }

    private fun dc(xml: String?, tag: String): String =
        xml?.let { Regex("""<$tag\b[^>]*>(.*?)</$tag\s*>""", DOT_ALL).find(it)?.groupValues?.get(1)?.let(::inner) }.orEmpty()

    private val W_PARAGRAPH = Regex("""<w:p\b[^>]*>(.*?)</w:p>""", RegexOption.DOT_MATCHES_ALL)
    private val W_STYLE = Regex("""<w:pStyle\b[^>]*w:val\s*=\s*"([^"]*)"""")
    private val W_PIECE = Regex("""<w:t\b[^>]*>(.*?)</w:t>|<w:(?:tab|br|cr)\b[^>]*/>""", RegexOption.DOT_MATCHES_ALL)
    private val HEADING_STYLE = Regex("""(?i)^(?:heading|title|chapter)\s*[12]?$""")

    private fun docx(file: File, fallbackTitle: String): String = ZipFile(file).use { zip ->
        val doc = zipText(zip, "word/document.xml") ?: throw IllegalArgumentException("That Word file has no document in it.")
        val core = zipText(zip, "docProps/core.xml")
        val sb = StringBuilder()
        for (p in W_PARAGRAPH.findAll(doc)) {
            val inside = p.groupValues[1]
            // the text as Word holds it is already escaped for a page
            val text = SPACES.replace(W_PIECE.findAll(inside).joinToString("") { it.groupValues[1].ifEmpty { if (it.value.startsWith("<w:t>") || it.value.startsWith("<w:t ")) "" else " " } }, " ").trim()
            if (text.isEmpty()) continue
            val heading = W_STYLE.find(inside)?.groupValues?.get(1)?.let { HEADING_STYLE.matches(it) } == true
            sb.append(if (heading) "<h2>$text</h2>\n" else "<p>$text</p>\n")
        }
        require(sb.isNotEmpty()) { "That Word file has no text in it." }
        head(dc(core, "dc:title").ifBlank { fallbackTitle }, dc(core, "dc:creator")) + "<body>\n" + sb + "</body></html>"
    }

    private val ODT_BLOCK = Regex("""<text:(h|p)\b([^>]*)>(.*?)</text:\1>""", RegexOption.DOT_MATCHES_ALL)
    private val ODT_LEVEL = Regex("""text:outline-level\s*=\s*"(\d+)"""")
    private val ODT_SPACE = Regex("""<text:(?:s|tab|line-break)\b[^>]*/>""")

    private fun odt(file: File, fallbackTitle: String): String = ZipFile(file).use { zip ->
        val doc = zipText(zip, "content.xml") ?: throw IllegalArgumentException("That OpenDocument file has no text in it.")
        require("<office:text" in doc) { "That OpenDocument file is not a text document." }
        val meta = zipText(zip, "meta.xml")
        val sb = StringBuilder()
        for (b in ODT_BLOCK.findAll(doc.substringAfter("<office:text"))) {
            val text = SPACES.replace(TAG.replace(ODT_SPACE.replace(b.groupValues[3], " "), ""), " ").trim()
            if (text.isEmpty()) continue
            val level = ODT_LEVEL.find(b.groupValues[2])?.groupValues?.get(1)?.toIntOrNull() ?: 1
            sb.append(if (b.groupValues[1] == "h" && level <= 2) "<h2>$text</h2>\n" else "<p>$text</p>\n")
        }
        require(sb.isNotEmpty()) { "That OpenDocument file has no text in it." }
        head(dc(meta, "dc:title").ifBlank { fallbackTitle }, dc(meta, "dc:creator").ifBlank { dc(meta, "meta:initial-creator") }) +
            "<body>\n" + sb + "</body></html>"
    }

    // ------------------------------------------------------------------ RTF

    private val RTF_SKIPPED = setOf(
        "fonttbl", "colortbl", "stylesheet", "pict", "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr",
        "footerf", "footnote", "object", "themedata", "colorschememapping", "latentstyles", "datastore", "generator", "listtable",
        "listoverridetable", "rsidtbl", "xmlnstbl", "fldinst", "operator", "company", "doccomm", "subject", "keywords", "manager",
        "category", "comment", "bkmkstart", "bkmkend", "revtbl", "pgdsctbl", "filetbl"
    )
    private val RTF_CHARS = mapOf(
        "emdash" to "—", "endash" to "–", "lquote" to "‘", "rquote" to "’", "ldblquote" to "“", "rdblquote" to "”",
        "bullet" to "•", "tab" to " ", "emspace" to " ", "enspace" to " ", "cell" to " "
    )

    private fun rtf(bytes: ByteArray, fallbackTitle: String): String {
        val src = String(bytes, Charsets.ISO_8859_1)
        val codePage = Regex("""\\ansicpg(\d+)""").find(src.take(400))?.groupValues?.get(1)
        val charset = runCatching { Charset.forName("windows-${codePage ?: "1252"}") }.getOrDefault(Charset.forName("windows-1252"))

        // where text goes inside a group: the book, nowhere, the title or the author
        class State(var into: Int, var skipAfterUnicode: Int)
        val stack = ArrayDeque<State>()
        var state = State(0, 1)
        val body = StringBuilder()
        val title = StringBuilder()
        val author = StringBuilder()
        var toSkip = 0
        var inInfo = 0
        fun put(text: String) {
            when (state.into) {
                0 -> body.append(text)
                2 -> title.append(text)
                3 -> author.append(text)
            }
        }
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c == '{' -> {
                    stack.addLast(state)
                    state = State(state.into, state.skipAfterUnicode)
                    if (inInfo > 0) inInfo++
                    i++
                }
                c == '}' -> {
                    if (stack.isNotEmpty()) state = stack.removeLast()
                    if (inInfo > 0) inInfo--
                    toSkip = 0
                    i++
                }
                c == '\\' && i + 1 < n -> {
                    val next = src[i + 1]
                    if (next.isLetter()) {
                        var j = i + 1
                        while (j < n && src[j].isLetter() && src[j].code < 128) j++
                        val word = src.substring(i + 1, j)
                        var k = j
                        if (k < n && (src[k] == '-' || src[k].isDigit())) {
                            k++
                            while (k < n && src[k].isDigit()) k++
                        }
                        val number = src.substring(j, k).toIntOrNull()
                        if (k < n && src[k] == ' ') k++
                        i = k
                        when {
                            word == "info" -> { state.into = 1; inInfo = 1 }
                            word == "title" && inInfo > 0 -> state.into = 2
                            word == "author" && inInfo > 0 -> state.into = 3
                            word in RTF_SKIPPED -> state.into = 1
                            word == "par" || word == "sect" || word == "page" || word == "row" -> put("\n")
                            word == "line" -> put(" ")
                            word == "uc" -> state.skipAfterUnicode = number ?: 1
                            word == "u" && number != null -> {
                                put((if (number < 0) number + 65536 else number).toChar().toString())
                                toSkip = state.skipAfterUnicode
                            }
                            word in RTF_CHARS -> put(RTF_CHARS.getValue(word))
                        }
                    } else {
                        i += 2
                        when (next) {
                            '\'' -> {
                                val hex = src.substring(i, (i + 2).coerceAtMost(n)).toIntOrNull(16)
                                i = (i + 2).coerceAtMost(n)
                                if (toSkip > 0) toSkip-- else if (hex != null) put(String(byteArrayOf(hex.toByte()), charset))
                            }
                            '*' -> state.into = 1
                            '\\', '{', '}' -> if (toSkip > 0) toSkip-- else put(next.toString())
                            '~' -> put(" ")
                            '_' -> put("-")
                            '\n', '\r' -> put("\n")
                        }
                    }
                }
                c == '\r' || c == '\n' -> i++
                else -> {
                    if (toSkip > 0) toSkip-- else put(c.toString())
                    i++
                }
            }
        }
        val blocks = body.split('\n').map { SPACES.replace(it, " ").trim() }.filter { it.isNotEmpty() }.map { Block(looksLikeHeading(it), it) }
        require(blocks.isNotEmpty()) { "That RTF file has no text in it." }
        return page(title.toString().trim().ifBlank { fallbackTitle }, author.toString().trim(), blocks)
    }

    // ------------------------------------------------------------------ Markdown

    private val MD_LINK = Regex("""!?\[([^\]]*)]\([^)]*\)""")
    private val MD_MARKS = Regex("""(\*\*|__|\*|_|`|~~)(?=\S)(.+?)(?<=\S)\1""")

    private fun markdown(text: String, fallbackTitle: String): String {
        fun plain(s: String): String = MD_MARKS.replace(MD_MARKS.replace(MD_LINK.replace(s, "$1"), "$2"), "$2").trim()
        val blocks = ArrayList<Block>()
        val para = StringBuilder()
        fun flush() {
            if (para.isNotBlank()) blocks.add(Block(false, plain(para.toString())))
            para.setLength(0)
        }
        var title = ""
        val lines = text.replace("\r", "").split('\n')
        for ((idx, raw) in lines.withIndex()) {
            val line = raw.trim()
            val next = lines.getOrNull(idx + 1)?.trim().orEmpty()
            when {
                line.isEmpty() -> flush()
                line.matches(Regex("""^(=+|-{3,}|\*{3,}|_{3,})$""")) -> flush()
                line.startsWith("#") -> {
                    flush()
                    val level = line.takeWhile { it == '#' }.length
                    val words = plain(line.trimStart('#').trimEnd('#'))
                    if (level == 1 && title.isEmpty() && blocks.isEmpty()) title = words
                    else blocks.add(Block(level <= 2, words))
                }
                next.isNotEmpty() && next.matches(Regex("""^=+$""")) && para.isEmpty() -> {
                    if (title.isEmpty() && blocks.isEmpty()) title = plain(line) else blocks.add(Block(true, plain(line)))
                }
                next.matches(Regex("""^-{3,}$""")) && para.isEmpty() -> blocks.add(Block(true, plain(line)))
                else -> para.append(if (para.isEmpty()) "" else " ").append(line.removePrefix("> ").removePrefix(">"))
            }
        }
        flush()
        require(blocks.isNotEmpty()) { "That file has no text in it." }
        return page(title.ifBlank { fallbackTitle }, "", blocks)
    }

    // ------------------------------------------------------------------ PDF

    private val PAGE_NUMBER = Regex("""^\W*(?:page\s+)?\d{1,4}(?:\s*(?:of|/)\s*\d{1,4})?\W*$""", RegexOption.IGNORE_CASE)
    private val ENDS_SENTENCE = Regex("""[.!?:…]["”’')\]]*$""")

    /**
     * Makes paragraphs of the text of a PDF's pages. A PDF holds lines placed on pages, not
     * paragraphs: the lines are joined again, words cut by a hyphen at the end of a line are
     * mended, and what repeats at the top or bottom of the pages (running titles, page numbers)
     * is left out. [pages] is each page's text, one line of the page per line.
     */
    fun pdfBlocks(pages: List<String>): List<Block> {
        val perPage = pages.map { p -> p.replace("\r", "").split('\n').map { SPACES.replace(it, " ").trim() } }
        fun shape(line: String) = line.lowercase().replace(Regex("""\d+"""), "#")
        val edges = HashMap<String, Int>()
        for (lines in perPage) {
            val real = lines.filter { it.isNotEmpty() }
            for (edge in setOfNotNull(real.firstOrNull(), real.lastOrNull())) edges[shape(edge)] = (edges[shape(edge)] ?: 0) + 1
        }
        val often = maxOf(3, pages.size / 4)
        fun isFurniture(line: String) = PAGE_NUMBER.matches(line) || (edges[shape(line)] ?: 0) >= often

        val kept = ArrayList<String>()   // "" marks a gap the page itself shows
        for (lines in perPage) {
            var from = lines.indexOfFirst { it.isNotEmpty() }
            var to = lines.indexOfLast { it.isNotEmpty() }
            if (from < 0) continue
            if (isFurniture(lines[from])) from++
            if (to >= from && isFurniture(lines[to])) to--
            for (k in from..to) kept.add(lines[k])
            // the end of a page is a gap too: a sentence that ends there ends its paragraph
            kept.add("")
        }
        val lengths = kept.filter { it.isNotEmpty() }.map { it.length }.sorted()
        if (lengths.isEmpty()) return emptyList()
        val full = lengths[(lengths.size * 9 / 10).coerceAtMost(lengths.lastIndex)]

        val blocks = ArrayList<Block>()
        val para = StringBuilder()
        fun flush() {
            if (para.isNotBlank()) blocks.add(Block(false, para.toString().trim()))
            para.setLength(0)
        }
        for ((idx, line) in kept.withIndex()) {
            if (line.isEmpty()) {
                // a gap ends a paragraph, unless the line before it plainly runs on (a gap between pages)
                if (para.isNotEmpty() && (ENDS_SENTENCE.containsMatchIn(para) || para.length < full / 2)) flush()
                continue
            }
            if (looksLikeHeading(line) && line.length < full * 3 / 4 && (para.isEmpty() || ENDS_SENTENCE.containsMatchIn(para))) {
                flush()
                blocks.add(Block(true, line))
                continue
            }
            if (para.isEmpty()) para.append(line)
            else if (para.last() == '-' && para.length >= 2 && para[para.length - 2].isLetter() && line.first().isLowerCase()) {
                para.setLength(para.length - 1)
                para.append(line)
            } else para.append(' ').append(line)
            // a short line that ends a sentence is the last line of its paragraph
            val next = kept.getOrNull(idx + 1)
            if (line.length < full * 7 / 10 && ENDS_SENTENCE.containsMatchIn(line) && next != null) flush()
        }
        flush()
        return blocks
    }
}
