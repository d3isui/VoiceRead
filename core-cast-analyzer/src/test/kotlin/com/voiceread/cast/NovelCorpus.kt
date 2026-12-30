package com.voiceread.cast

import java.io.File

/**
 * English fork: whole novels in which every quotation has been marked with its speaker by people,
 * for measuring how often the app names the right one.
 *
 * The novels are not part of this project. They are the Project Dialogism Novel Corpus
 * (Vishnubhotla, Hammond and Hirst, 2022; https://github.com/Priya22/project-dialogism-novel-corpus,
 * CC BY 4.0), read from the folder named by VOICEREAD_NOVEL_CORPUS when it is set.
 */
object NovelCorpus {
    class Quote(val start: Int, val text: String, val speaker: String, val type: String)
    class Person(val name: String, val forms: Set<String>)
    class Para(val start: Int, val text: String)

    /** [narrator] is who tells the story as "I", when someone does. */
    class Novel(
        val name: String, val chapters: List<List<Para>>, val quotes: List<Quote>, val people: Map<String, Person>, val narrator: String?
    ) {
        /** The marked quotations of one chapter. */
        fun quotesIn(i: Int): List<Quote> {
            val from = chapters[i].first().start
            val to = chapters[i].last().let { it.start + it.text.length }
            return quotes.filter { it.start in from until to }
        }

        fun chapterText(i: Int): String = chapters[i].joinToString("\n") { it.text }
        fun paragraphs(i: Int): List<String> = chapters[i].map { it.text }
    }

    /** One marked quotation and what the app made of it. */
    class Heard(val quote: Quote, val line: ScriptLine?, val heardAs: String, val right: Boolean)

    fun folder(): File? = System.getenv("VOICEREAD_NOVEL_CORPUS")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isDirectory }

    /** The novels looked at while the rules were being written; the others were only ever scored. */
    val WORKED_ON = setOf(
        "AlicesAdventuresInWonderland", "TheInvisibleMan", "PrideAndPrejudice", "OliverTwist", "TheManWhoWasThursday",
        "AnneOfGreenGables", "TheSignOfTheFour", "ARoomWithAView", "TheSunAlsoRises", "HardTimes"
    )

    fun names(root: File): List<String> = root.listFiles().orEmpty().filter { File(it, "quotation_info.csv").isFile }.map { it.name }.sorted()

    fun load(root: File, name: String): Novel {
        val dir = File(root, name)
        val text = File(dir, "novel_text.txt").readText()
        val rows = csv(File(dir, "quotation_info.csv").readText())
        val head = rows.first()
        val iSpans = head.indexOf("quoteByteSpans")
        val iSpeaker = head.indexOf("speaker")
        val iType = head.indexOf("quoteType")
        val iSaid = head.indexOf("referringExpression")
        val saidByI = HashMap<String, Int>()
        var saidWithName = 0
        val quotes = rows.drop(1).mapNotNull { r ->
            if (r.size <= maxOf(iSpans, iSpeaker, iType)) return@mapNotNull null
            val span = Regex("""\d+""").findAll(r[iSpans]).map { it.value.toInt() }.take(2).toList()
            if (span.size < 2 || span[1] > text.length || span[0] >= span[1]) return@mapNotNull null
            val said = r.getOrNull(iSaid).orEmpty()
            if (Regex("""^(?:I \w+|\w+ I)\b""").containsMatchIn(said)) saidByI[r[iSpeaker].trim()] = (saidByI[r[iSpeaker].trim()] ?: 0) + 1
            if (r[iType].trim() == "Explicit") saidWithName++
            Quote(span[0], text.substring(span[0], span[1]), r[iSpeaker].trim(), r[iType].trim())
        }.sortedBy { it.start }
        val people = HashMap<String, Person>()
        val who = csv(File(dir, "character_info.csv").readText())
        val wHead = who.first()
        for (r in who.drop(1)) {
            val main = r.getOrNull(wHead.indexOf("Main Name"))?.trim().orEmpty()
            if (main.isEmpty()) continue
            val also = Regex("""'((?:[^'\\]|\\.)*)'|"((?:[^"\\]|\\.)*)"""").findAll(r.getOrNull(wHead.indexOf("Aliases")).orEmpty())
                .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
            people[main] = Person(main, (also + main).map { form(it) }.filter { it.isNotEmpty() }.toSet())
        }
        // a story told by "I": one person owns nearly all the "I said", and there are many of them
        val top = saidByI.maxByOrNull { it.value }
        val narrator = top?.takeIf { it.value >= 25 && it.value * 10 >= saidByI.values.sum() * 8 }?.key
        return Novel(name, chapters(text), quotes, people, narrator)
    }

    private val HEADING = Regex("""^\s*(?:(?:CHAPTER|Chapter|BOOK|Book|PART|Part|VOLUME|Volume)\b.{0,60}|[IVXLC]{1,7}\.?)\s*$""")

    /** Paragraphs are set apart by blank lines; a line break inside one becomes a space, so offsets hold. */
    private fun chapters(text: String): List<List<Para>> {
        val paras = ArrayList<Para>()
        var at = 0
        for (m in Regex("""\n[ \t\r]*\n""").findAll(text) + sequenceOf(null)) {
            val end = m?.range?.first ?: text.length
            if (end > at) {
                val raw = text.substring(at, end)
                val lead = raw.length - raw.trimStart().length
                val body = raw.trim().replace('\n', ' ').replace('\r', ' ')
                if (body.isNotEmpty()) paras.add(Para(at + lead, body))
            }
            at = if (m == null) text.length else m.range.last + 1
        }
        val out = ArrayList<List<Para>>()
        var cur = ArrayList<Para>()
        for (p in paras) {
            if (HEADING.matches(p.text) && cur.size >= 8) {
                out.add(cur)
                cur = ArrayList()
            }
            cur.add(p)
        }
        if (cur.isNotEmpty()) out.add(cur)
        // a book with no headings this finds is cut into stretches of even length
        return if (out.size >= 4) out else paras.chunked(120)
    }

    /** A name as written, reduced to what is compared: small letters, no full stops, no "the". */
    fun form(name: String): String =
        name.lowercase().replace(".", "").replace('’', '\'').replace(Regex("""\s+"""), " ").trim().removePrefix("the ").trim()

    private fun letters(text: String, max: Int): String {
        val sb = StringBuilder()
        for (ch in text) {
            if (ch.isLetterOrDigit()) sb.append(ch.lowercaseChar())
            if (sb.length >= max) break
        }
        return sb.toString()
    }

    /** The name the app gave a line's speaker, without the "Other male (…)" wrapping. */
    fun speakerOf(line: ScriptLine): String = when {
        line.characterId == FastCastScanner.ID_NARRATOR -> PcDirector.NARRATOR
        line.characterId == FastCastScanner.ID_OTHER_MALE || line.characterId == FastCastScanner.ID_OTHER_FEMALE ->
            line.characterName.substringAfter('(', line.characterName).substringBeforeLast(')')
        else -> line.characterName
    }

    fun same(novel: Novel, heardAs: String, speaker: String): Boolean {
        // what the teller of the story says aloud is read in the narrator's voice, which is theirs
        if (heardAs == PcDirector.NARRATOR) return speaker == novel.narrator
        val person = novel.people[speaker] ?: return form(heardAs) == form(speaker)
        val got = form(heardAs)
        if (got in person.forms) return true
        // "Elizabeth Bennet" for someone the book's markers list as "Elizabeth": a shorter form of the
        // name the app chose, when that form is this person's and nobody else's
        if (FastCastScanner.aliasesFor(heardAs).map { form(it) }.any { f -> f in person.forms && novel.people.values.count { f in it.forms } == 1 }) return true
        // "Wadgers" for "Mr. Sandy Wadgers", "Miss Harris" for "Miss Lucillia Harris": every word of
        // the name the app chose is in one of this person's names, and in nobody else's
        val words = got.split(' ').filter { it.isNotEmpty() }.toSet()
        fun within(p: Person) = p.forms.any { f -> f.split(' ').toSet().containsAll(words) }
        return words.isNotEmpty() && within(person) && novel.people.values.count { within(it) } == 1
    }

    /**
     * Pairs the marked quotations of one chapter with the lines the app made of it. With
     * [paragraphs], only the chapter's first so many paragraphs were given to the app.
     */
    fun hear(novel: Novel, chapter: Int, script: List<ScriptLine>, paragraphs: Int = Int.MAX_VALUE): List<Heard> {
        val paras = novel.chapters[chapter].take(paragraphs)
        val byPara = script.filter { it.isDialogue }.groupBy { it.paragraphIndex }
        val out = ArrayList<Heard>()
        for ((pIdx, p) in paras.withIndex()) {
            val end = p.start + p.text.length
            val lo = novel.quotes.binarySearchBy(p.start) { it.start }.let { if (it < 0) -it - 1 else it }
            val lines = byPara[pIdx].orEmpty()
            var from = 0
            var qi = lo
            while (qi < novel.quotes.size && novel.quotes[qi].start < end) {
                val q = novel.quotes[qi++]
                val want = letters(q.text, 14)
                if (want.isEmpty()) continue
                var found: ScriptLine? = null
                for (k in from until lines.size) {
                    val have = letters(lines[k].text, 14)
                    if (have.isNotEmpty() && (want.startsWith(have) || have.startsWith(want))) {
                        found = lines[k]
                        from = k + 1
                        break
                    }
                }
                val heardAs = found?.let { speakerOf(it) } ?: "(not taken as speech)"
                out.add(Heard(q, found, heardAs, found != null && same(novel, heardAs, q.speaker)))
            }
        }
        return out
    }

    /** Reads comma-separated text in which a field in quotation marks may hold commas, line breaks and doubled quotation marks. */
    fun csv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> { row.add(field.toString()); field.setLength(0) }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(field.toString()); field.setLength(0)
                    if (row.size > 1 || row[0].isNotEmpty()) rows.add(row)
                    row = ArrayList()
                }
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows.add(row) }
        return rows
    }
}
