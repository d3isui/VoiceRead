package com.voiceread.book

/** English fork: a work's place in an AO3 series: "Part [part] of [name]". */
data class SeriesPart(val seriesId: String, val name: String, val part: Int)

/**
 * English fork: what Archive of Our Own writes at the top of a work's downloaded file: its tags
 * and its numbers. Read once when the work is imported (or checked for new chapters) and shown on
 * the bookshelf. Everything here comes from the file itself; nothing is looked up online.
 */
data class WorkDetails(
    val workId: String = "",
    val title: String = "",
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val language: String = "",
    val series: List<SeriesPart> = emptyList(),
    val published: String = "",
    /** The date after "Updated:" or "Completed:", when the file has one. */
    val updated: String = "",
    val words: Int = 0,
    val chaptersPosted: Int = 0,
    /** How many chapters the author plans; 0 when the file says "?". */
    val chaptersPlanned: Int = 0
) {
    /** AO3 counts a work as complete when every planned chapter is posted. */
    val isComplete: Boolean get() = chaptersPlanned > 0 && chaptersPosted >= chaptersPlanned

    val hasChapterCount: Boolean get() = chaptersPosted > 0

    /** "12/?" or "12/12", the way AO3 writes it. */
    val chapterStatus: String
        get() = if (!hasChapterCount) "" else "$chaptersPosted/" + (if (chaptersPlanned > 0) chaptersPlanned.toString() else "?")

    /** "Complete · 12/12" or "In progress · 12/?"; empty when the file gave no chapter count. */
    val statusLine: String
        get() = if (!hasChapterCount) "" else (if (isComplete) "Complete" else "In progress") + " · " + chapterStatus

    /** "53,221 words", or empty. */
    val wordsLine: String get() = if (words <= 0) "" else String.format(java.util.Locale.US, "%,d words", words)

    /** A short form of the rating for a crowded line. */
    val shortRating: String
        get() = when {
            rating.startsWith("General", ignoreCase = true) -> "General"
            rating.startsWith("Teen", ignoreCase = true) -> "Teen"
            else -> rating
        }

    companion object {
        private val DOT_ALL_I = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        private val SCRIPT_OR_STYLE = Regex("""<(script|style)\b[^>]*>.*?</\1\s*>""", DOT_ALL_I)
        private val CHAPTERS_START = Regex("""<div\b[^>]*id\s*=\s*["']chapters["'][^>]*>""", RegexOption.IGNORE_CASE)
        private val TAGS_BLOCK = Regex("""<dl\b[^>]*class\s*=\s*["'][^"']*\btags\b[^"']*["'][^>]*>(.*?)</dl\s*>""", DOT_ALL_I)
        private val PAIR = Regex("""<dt\b[^>]*>(.*?)</dt\s*>\s*<dd\b[^>]*>(.*?)</dd\s*>""", DOT_ALL_I)
        private val LINK = Regex("""<a\b[^>]*>(.*?)</a\s*>""", DOT_ALL_I)
        private val MESSAGE = Regex("""<p\b[^>]*class\s*=\s*["'][^"']*\bmessage\b[^"']*["'][^>]*>(.*?)</p\s*>""", DOT_ALL_I)
        private val WORK_LINK = Regex("""href\s*=\s*["']https?://(?:www\.)?(?:archiveofourown\.org|archiveofourown\.com|ao3\.org)/works/(\d{1,12})\b""", RegexOption.IGNORE_CASE)
        private val SERIES_ITEM = Regex(
            """Part\s+([\d,.]+)\s+of\s+<a\b[^>]*href\s*=\s*["'][^"']*/series/(\d{1,12})[^"']*["'][^>]*>(.*?)</a\s*>""",
            DOT_ALL_I
        )
        private val H1 = Regex("""<h1\b[^>]*>(.*?)</h1\s*>""", DOT_ALL_I)
        private val TAG = Regex("""<[^>]+>""")
        private val WHITESPACE = Regex("""\s+""")
        private val DATE = """(\d{4}-\d{2}-\d{2})"""
        private val PUBLISHED = Regex("""Published:\s*$DATE""", RegexOption.IGNORE_CASE)
        private val UPDATED = Regex("""(?:Updated|Completed):\s*$DATE""", RegexOption.IGNORE_CASE)
        private val WORDS = Regex("""Words:\s*([\d][\d,.\u00A0 ]*)""", RegexOption.IGNORE_CASE)
        private val CHAPTERS = Regex("""Chapters:\s*([\d][\d,.]*)\s*/\s*([\d][\d,.]*|\?)""", RegexOption.IGNORE_CASE)

        private const val MAX_ITEMS = 60
        private const val MAX_TEXT = 120

        /**
         * Reads the details from an AO3 download. Returns null for a page that has no AO3 tag list,
         * such as an ordinary saved web page.
         */
        fun parse(html: String): WorkDetails? {
            val cleaned = SCRIPT_OR_STYLE.replace(html, " ")
            val prefaceEnd = CHAPTERS_START.find(cleaned)?.range?.first ?: return null
            val preface = cleaned.substring(0, prefaceEnd)
            val block = TAGS_BLOCK.find(preface)?.groupValues?.get(1) ?: return null

            var d = WorkDetails(
                // only the "Posted originally ... at" line counts: later links can point at other works
                workId = MESSAGE.find(preface)?.groupValues?.get(1)?.let { WORK_LINK.find(it) }?.groupValues?.get(1).orEmpty(),
                title = H1.find(preface)?.groupValues?.get(1)?.let(::plain).orEmpty()
            )
            var seen = false
            for (m in PAIR.findAll(block)) {
                val label = plain(m.groupValues[1]).lowercase().trimEnd(':').trim()
                val body = m.groupValues[2]
                when {
                    label.startsWith("rating") -> d = d.copy(rating = items(body).joinToString(", "))
                    label.startsWith("archive warning") -> d = d.copy(warnings = items(body))
                    label.startsWith("categor") -> d = d.copy(categories = items(body))
                    label.startsWith("fandom") -> d = d.copy(fandoms = items(body))
                    label.startsWith("relationship") -> d = d.copy(relationships = items(body))
                    label.startsWith("character") -> d = d.copy(characters = items(body))
                    label.startsWith("additional tag") -> d = d.copy(tags = items(body))
                    label.startsWith("language") -> d = d.copy(language = plain(body).take(MAX_TEXT))
                    label.startsWith("series") -> d = d.copy(
                        series = SERIES_ITEM.findAll(body).mapNotNull { s ->
                            val part = number(s.groupValues[1])
                            val name = plain(s.groupValues[3]).take(MAX_TEXT)
                            if (part <= 0 || name.isEmpty()) null else SeriesPart(s.groupValues[2], name, part)
                        }.take(MAX_ITEMS).toList()
                    )
                    label.startsWith("stats") -> {
                        val text = plain(body)
                        val chapters = CHAPTERS.find(text)
                        d = d.copy(
                            published = PUBLISHED.find(text)?.groupValues?.get(1).orEmpty(),
                            updated = UPDATED.find(text)?.groupValues?.get(1).orEmpty(),
                            words = WORDS.find(text)?.groupValues?.get(1)?.let(::number) ?: 0,
                            chaptersPosted = chapters?.groupValues?.get(1)?.let(::number) ?: 0,
                            chaptersPlanned = chapters?.groupValues?.get(2)?.takeIf { it != "?" }?.let(::number) ?: 0
                        )
                    }
                    else -> continue
                }
                seen = true
            }
            return if (seen) d else null
        }

        /** The entries of a tag list: the linked names, or the comma-separated text when nothing is linked. */
        private fun items(body: String): List<String> {
            val linked = LINK.findAll(body).map { plain(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
            val all = if (linked.isNotEmpty()) linked else plain(body).split(", ").map { it.trim() }.filter { it.isNotEmpty() }
            return all.map { it.take(MAX_TEXT) }.distinct().take(MAX_ITEMS)
        }

        private fun plain(fragment: String): String =
            WHITESPACE.replace(EpubChapterLoader.decodeEntities(TAG.replace(fragment, " ")), " ").trim()

        /** "53,221" or "53.221" or "53 221" as a number; 0 when it is not one. */
        private fun number(text: String): Int =
            text.filter { it.isDigit() }.take(9).toIntOrNull() ?: 0

        // ---- saved form: one "key=value" per line; lists separated by tabs ----

        private fun clean(text: String): String = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

        fun encode(d: WorkDetails): String {
            fun list(values: List<String>) = values.joinToString("\t") { clean(it) }
            return listOf(
                "workId=" + clean(d.workId),
                "title=" + clean(d.title),
                "rating=" + clean(d.rating),
                "warnings=" + list(d.warnings),
                "categories=" + list(d.categories),
                "fandoms=" + list(d.fandoms),
                "relationships=" + list(d.relationships),
                "characters=" + list(d.characters),
                "tags=" + list(d.tags),
                "language=" + clean(d.language),
                // id, part, name: the name comes last because it may contain any character
                "series=" + d.series.joinToString("\t") { clean(it.seriesId) + "|" + it.part + "|" + clean(it.name) },
                "published=" + clean(d.published),
                "updated=" + clean(d.updated),
                "words=" + d.words,
                "chaptersPosted=" + d.chaptersPosted,
                "chaptersPlanned=" + d.chaptersPlanned
            ).joinToString("\n")
        }

        fun decode(text: String): WorkDetails? {
            val map = HashMap<String, String>()
            for (line in text.split('\n')) {
                val at = line.indexOf('=')
                if (at > 0) map[line.substring(0, at)] = line.substring(at + 1)
            }
            if (map.isEmpty()) return null
            fun list(key: String) = map[key].orEmpty().split('\t').map { it.trim() }.filter { it.isNotEmpty() }
            fun int(key: String) = map[key]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            return WorkDetails(
                workId = map["workId"].orEmpty().filter { it.isDigit() },
                title = map["title"].orEmpty(),
                rating = map["rating"].orEmpty(),
                warnings = list("warnings"),
                categories = list("categories"),
                fandoms = list("fandoms"),
                relationships = list("relationships"),
                characters = list("characters"),
                tags = list("tags"),
                language = map["language"].orEmpty(),
                series = list("series").mapNotNull { item ->
                    val parts = item.split('|', limit = 3)
                    val part = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val id = parts.getOrNull(0).orEmpty()
                    if (parts.size != 3 || part <= 0 || id.isEmpty() || !id.all { it.isDigit() }) null
                    else SeriesPart(id, parts[2], part)
                },
                published = map["published"].orEmpty(),
                updated = map["updated"].orEmpty(),
                words = int("words"),
                chaptersPosted = int("chaptersPosted"),
                chaptersPlanned = int("chaptersPlanned")
            )
        }
    }
}
