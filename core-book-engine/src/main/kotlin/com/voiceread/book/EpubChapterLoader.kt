package com.voiceread.book

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

data class EpubChapterRef(
    val index: Int,
    val title: String,
    val zipEntryPath: String
)

data class IndexedEpubBook(
    val title: String,
    val author: String,
    val synopsis: String,
    val coverZipPath: String?,
    val chapters: List<EpubChapterRef>
)

/**
 * 超轻量纯原生 EPUB 解析器（零 WebView、零重依赖，直接基于 ZipFile 按章懒加载）。
 */
object EpubChapterLoader {
    private val TAG_BLOCK_REGEX = Regex("""<(?:p|div|h[1-6]|li|blockquote)[^>]*>(.*?)</(?:p|div|h[1-6]|li|blockquote)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val STRIP_TAG_REGEX = Regex("""<[^>]+>""")
    // source line breaks inside a paragraph are not paragraph breaks
    private val INNER_WHITESPACE_REGEX = Regex("""[ \t\r\n]+""")
    private val TITLE_TAG_REGEX = Regex("""<(?:h1|h2|h3|title)[^>]*>(.*?)</(?:h1|h2|h3|title)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun index(file: File, fallbackTitle: String = file.nameWithoutExtension): IndexedEpubBook {
        ZipFile(file).use { zip ->
            val containerEntry = zip.getEntry("META-INF/container.xml")
                ?: return IndexedEpubBook(fallbackTitle, "Unknown author", "", null, emptyList())
            val opfPath = parseOpfPath(zip.getInputStream(containerEntry))
                ?: return IndexedEpubBook(fallbackTitle, "Unknown author", "", null, emptyList())
            val opfEntry = zip.getEntry(opfPath)
                ?: return IndexedEpubBook(fallbackTitle, "Unknown author", "", null, emptyList())

            val opfDir = opfPath.substringBeforeLast('/', "")
            val doc = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }.newDocumentBuilder().parse(zip.getInputStream(opfEntry))

            val title = firstTagText(doc.documentElement, "dc:title")
                ?: firstTagText(doc.documentElement, "title")
                ?: fallbackTitle
            val author = firstTagText(doc.documentElement, "dc:creator")
                ?: firstTagText(doc.documentElement, "creator")
                ?: "Unknown author"
            val synopsis = (firstTagText(doc.documentElement, "dc:description") ?: "").take(180)

            val manifest = HashMap<String, String>()
            var coverPath: String? = null
            val items = doc.getElementsByTagName("item")
            for (i in 0 until items.length) {
                val el = items.item(i) as? Element ?: continue
                val id = el.getAttribute("id")
                val href = el.getAttribute("href")
                val props = el.getAttribute("properties")
                val fullPath = if (opfDir.isEmpty()) href else "$opfDir/$href"
                manifest[id] = fullPath
                if (props.contains("cover-image") || id.contains("cover", ignoreCase = true) && href.endsWith(".jpg", true)) {
                    coverPath = fullPath
                }
            }

            val chapters = ArrayList<EpubChapterRef>()
            val spineRefs = doc.getElementsByTagName("itemref")
            for (i in 0 until spineRefs.length) {
                val el = spineRefs.item(i) as? Element ?: continue
                val idref = el.getAttribute("idref")
                val path = manifest[idref] ?: continue
                val entry = zip.getEntry(path) ?: continue
                val htmlHead = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { r ->
                    val buf = CharArray(2048)
                    val n = r.read(buf)
                    if (n > 0) String(buf, 0, n) else ""
                }
                val chTitle = TITLE_TAG_REGEX.find(htmlHead)?.groupValues?.getOrNull(1)
                    ?.let { decodeEntities(STRIP_TAG_REGEX.replace(it, "")).trim() }
                    ?.takeIf { it.isNotEmpty() && it.length <= 45 }
                    ?: "Chapter ${chapters.size + 1}"
                chapters.add(EpubChapterRef(chapters.size, chTitle, path))
            }

            return IndexedEpubBook(title, author, synopsis, coverPath, chapters)
        }
    }

    fun readChapterParagraphs(file: File, zipEntryPath: String): List<String> {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(zipEntryPath) ?: return emptyList()
            val html = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val bodyStart = html.indexOf("<body", ignoreCase = true).takeIf { it >= 0 } ?: 0
            // English fork: words the book prints in small capitals are read as capitals (see smallCapsToCapitals)
            val smallCaps = smallCapsClasses(file, zip) + classesStyledAsCapitals(html.substring(0, bodyStart))
            val body = smallCapsToCapitals(html.substring(bodyStart), smallCaps)

            val paragraphs = ArrayList<String>()
            for (m in TAG_BLOCK_REGEX.findAll(body)) {
                val wholeBlock = isStyledAsCapitals(m.value.substringBefore('>'), smallCaps)
                val clean = decodeEntities(STRIP_TAG_REGEX.replace(m.groupValues[1], ""))
                    .replace('\u00A0', ' ')
                    .replace(INNER_WHITESPACE_REGEX, " ")
                    .trim()
                    .trimStart('\u3000')
                    .trim()
                if (clean.isNotEmpty()) paragraphs.add(if (wholeBlock) clean.uppercase() else clean)
            }
            if (paragraphs.isEmpty()) {
                val fallback = decodeEntities(STRIP_TAG_REGEX.replace(body, ""))
                fallback.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { paragraphs.add(it) }
            }
            return paragraphs
        }
    }

    // ------------------------------------------------------------------ English fork: small capitals
    //
    // Some books print one character's speech in small capitals with no quotation marks. In the file
    // that is often ordinary lower-case text with a style on it, and with the styling stripped the
    // words would look like narration. Text styled as small capitals or as upper case is therefore
    // turned into real capitals, which is also how it looks on paper.

    private val CSS_RULE = Regex("""([^{}]+)\{([^{}]*)\}""")
    private val CAPITALS_STYLE = Regex("""font-variant(?:-caps)?\s*:[^;}]*small-caps|text-transform\s*:\s*uppercase""", RegexOption.IGNORE_CASE)
    private val CLASS_AT_END = Regex("""\.([A-Za-z_][\w-]*)$""")
    private val STYLE_BLOCK = Regex("""<style[^>]*>(.*?)</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val CLASS_ATTR = Regex("""\bclass\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val STYLE_ATTR = Regex("""\bstyle\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val INLINE_ELEMENT = Regex(
        """<(span|small|i|em|b|strong|a|font|cite|u)\b([^>]*)>(.*?)</\1\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TEXT_BETWEEN_TAGS = Regex("""(?<=^|>)[^<]+""")

    private val smallCapsByBook = HashMap<String, Set<String>>()

    /** The class names a stylesheet gives small capitals or upper case to. */
    internal fun classesStyledAsCapitals(css: String): Set<String> {
        val text = if (css.contains("<style", ignoreCase = true)) STYLE_BLOCK.findAll(css).joinToString("\n") { it.groupValues[1] } else css
        val out = HashSet<String>()
        for (rule in CSS_RULE.findAll(text)) {
            if (!CAPITALS_STYLE.containsMatchIn(rule.groupValues[2])) continue
            for (selector in rule.groupValues[1].split(',')) CLASS_AT_END.find(selector.trim())?.let { out.add(it.groupValues[1]) }
        }
        return out
    }

    /** The same, for all the stylesheets of a book; read once per book file. */
    private fun smallCapsClasses(file: File, zip: ZipFile): Set<String> {
        val key = file.absolutePath + "|" + file.length() + "|" + file.lastModified()
        synchronized(smallCapsByBook) {
            smallCapsByBook[key]?.let { return it }
            val found = HashSet<String>()
            runCatching {
                for (entry in zip.entries()) {
                    if (entry.isDirectory || !entry.name.endsWith(".css", ignoreCase = true) || entry.size > 2_000_000) continue
                    found += classesStyledAsCapitals(zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() })
                }
            }
            if (smallCapsByBook.size > 8) smallCapsByBook.clear()
            smallCapsByBook[key] = found
            return found
        }
    }

    /** True when a tag's own attributes ("class=… style=…") print its text as capitals. */
    private fun isStyledAsCapitals(attributes: String, classes: Set<String>): Boolean {
        STYLE_ATTR.find(attributes)?.let { if (CAPITALS_STYLE.containsMatchIn(it.groupValues[1])) return true }
        if (classes.isEmpty()) return false
        val named = CLASS_ATTR.find(attributes)?.groupValues?.get(1) ?: return false
        return named.split(' ', '\t', '\n').any { it in classes }
    }

    /** Turns the text of elements styled as small capitals into real capitals. Tags and entities are left as they are. */
    internal fun smallCapsToCapitals(html: String, classes: Set<String>): String {
        if (classes.isEmpty() && !html.contains("small-caps", ignoreCase = true) && !html.contains("uppercase", ignoreCase = true)) return html
        return INLINE_ELEMENT.replace(html) { m ->
            if (!isStyledAsCapitals(m.groupValues[2], classes)) return@replace m.value
            val inner = TEXT_BETWEEN_TAGS.replace(m.groupValues[3]) { t ->
                // an entity such as &eacute; keeps its spelling: only the text around entities is raised
                ENTITY_REGEX.split(t.value).zip(ENTITY_REGEX.findAll(t.value).map { it.value }.toList() + "").joinToString("") { (text, entity) -> text.uppercase() + entity }
            }
            "<${m.groupValues[1]}${m.groupValues[2]}>$inner</${m.groupValues[1]}>"
        }
    }

    private fun parseOpfPath(stream: java.io.InputStream): String? {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stream)
        val nodes = doc.getElementsByTagName("rootfile")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val path = el.getAttribute("full-path")
            if (path.isNotBlank()) return path
        }
        return null
    }

    private fun firstTagText(root: Element, tagName: String): String? {
        val list = root.getElementsByTagName(tagName)
        if (list.length == 0) return null
        return list.item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }

    // English fork: English EPUBs lean heavily on numeric and typographic entities
    // (&#8217; &mdash; &hellip;), which the original short list left in the text.
    private val NAMED_ENTITIES = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’", "sbquo" to "‚", "bdquo" to "„",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "shy" to "", "ensp" to " ", "emsp" to " ",
        "thinsp" to " ", "zwnj" to "", "zwj" to "", "copy" to "©", "reg" to "®", "trade" to "™",
        "deg" to "°", "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "times" to "×", "pound" to "£",
        "euro" to "€", "cent" to "¢", "sect" to "§", "para" to "¶", "middot" to "·", "bull" to "•",
        "laquo" to "«", "raquo" to "»", "prime" to "′", "Prime" to "″", "dagger" to "†",
        "eacute" to "é", "egrave" to "è", "ecirc" to "ê", "euml" to "ë", "aacute" to "á",
        "agrave" to "à", "acirc" to "â", "auml" to "ä", "aring" to "å", "aelig" to "æ",
        "ccedil" to "ç", "iacute" to "í", "igrave" to "ì", "icirc" to "î", "iuml" to "ï",
        "ntilde" to "ñ", "oacute" to "ó", "ograve" to "ò", "ocirc" to "ô", "ouml" to "ö",
        "oslash" to "ø", "oelig" to "œ", "szlig" to "ß", "uacute" to "ú", "ugrave" to "ù",
        "ucirc" to "û", "uuml" to "ü", "Eacute" to "É", "Egrave" to "È", "Aacute" to "Á",
        "Agrave" to "À", "Ccedil" to "Ç", "Ntilde" to "Ñ", "Ouml" to "Ö", "Uuml" to "Ü", "Auml" to "Ä",
        "AElig" to "Æ", "OElig" to "Œ"
    )
    private val ENTITY_REGEX = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,10});""")

    internal fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        return ENTITY_REGEX.replace(s) { m ->
            val body = m.groupValues[1]
            if (body[0] == '#') {
                val code = if (body[1] == 'x' || body[1] == 'X') body.substring(2).toIntOrNull(16) else body.substring(1).toIntOrNull()
                if (code != null && code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else m.value
            } else {
                NAMED_ENTITIES[body] ?: m.value
            }
        }
    }
}
