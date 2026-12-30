package com.voiceread.cast

import com.voiceread.companion.MiniJson

/** What the PC director decided about one line: who says it. An empty [speaker] means it could not tell. */
data class DirectorLabel(
    val lineOrder: Int,
    val textKey: String,
    val speaker: String,
    val gender: VoiceGender
)

/** The director's labels for one chapter. [scriptKey] ties them to the exact text they were made for. */
data class ChapterDirection(
    val scriptKey: String,
    val labels: List<DirectorLabel>,
    val asked: Int,
    val answered: Int
)

/** Changes to a book's cast after the director has read it. */
data class CastUpdate(
    val added: List<CharacterProfile>,
    val ranks: Map<String, Int>,
    val genders: Map<String, VoiceGender>,
    /** Lines the director gave each character, by character id. */
    val counts: Map<String, Int>,
    /** In how many chapters the director heard each character, by character id. */
    val chapters: Map<String, Int> = emptyMap()
)

/**
 * English fork: the "PC director". A language model on the PC companion reads each scene and says
 * who speaks every quoted line; the fast scanner can only follow "said Anna" patterns and turn-taking.
 *
 * This object holds everything that does not touch the network or the phone: turning a chapter into
 * numbered questions, reading the answers, and applying them to the chapter's lines. The model is
 * reached through the `ask` function handed in, so all of it can be tested without one.
 *
 * The director never changes the text of a book or how it is split into lines. It only supplies the
 * speaker of lines the fast scanner already marked as dialogue, and those answers sit below the
 * reader's own corrections.
 */
object PcDirector {
    const val FORMAT = 1
    const val NARRATOR = "Narrator"
    const val UNKNOWN = "Unknown"

    internal const val MAX_UTTERANCES = 30
    internal const val MAX_PASSAGE_CHARS = 5_000
    internal const val CONTEXT_CHARS = 1_200

    /** How sure the fast scan is of a line's speaker when a "said Anna" stands right beside it. */
    internal const val GIVEN = 0.99f

    /**
     * Whether the director takes such lines as given and is asked only about the rest. Off: measured
     * on samples of eight novels (NovelCorpusTest), asking about every line named the right speaker
     * for 94.5% and 85.6% of quotations, against 86.1% and 81.0% with the sure lines given. On those
     * lines the director was right more often than the scan. Being asked half as much is quicker,
     * and that is all it has for it.
     */
    internal var takeGiven = false
    private const val MAX_NAME_CHARS = 60

    /** One stretch of speech: the dialogue lines of a single quotation. */
    class Utterance(val number: Int, val lines: List<ScriptLine>) {
        val text: String get() = lines.joinToString(" ") { it.text }
    }

    /**
     * One question for the model. [grammar] (llama.cpp's GBNF) fixes the shape of the answer: one
     * compact entry per quotation, already numbered, so the model only fills in names and genders.
     */
    class Request(
        val system: String,
        val user: String,
        val grammar: String,
        val maxTokens: Int,
        val utterances: List<Utterance>
    )

    /** The standing instructions, with one worked example of the things a "said Anna" scanner gets wrong. */
    val SYSTEM_PROMPT: String =
        "You work out who is speaking in fiction. You are given a passage in which each quoted line is marked with a number like [[3]]. " +
            "First you list the people in the passage, then you name who says each marked line. You answer in JSON only.\n\n" +
            "How to tell who is speaking:\n" +
            "- \"said X\", \"X asked\" and the like, next to a line, name its speaker.\n" +
            "- A line with no number that begins with a name in brackets, like (Peter:), has been worked out already. Take it as certain.\n" +
            "- An action in the same paragraph as a line is usually done by its speaker.\n" +
            "- A name inside the quoted words is the person being spoken TO, not the speaker.\n" +
            "- With no other sign, two people talking take turns, each paragraph a new turn.\n" +
            "- A speaker with no name is called by a short description such as \"the porter\".\n\n" +
            "Example passage:\n" +
            "Mrs. Hale was at the window when her son came in. [[1]] “Mother, the car is here,” said Peter.\n" +
            "[[2]] “Tell him to wait.”\n" +
            "[[3]] “He won't, you know.” Peter picked up her bag.\n" +
            "(Mrs. Hale:) “Then he can go without me,” said Mrs. Hale.\n" +
            "A porter put his head round the door. [[4]] “Any more for the station, madam?”\n" +
            "The notice on the wall said [[5]] “No Smoking”.\n" +
            "Example answer:\n" +
            "{\"people\":[{\"name\":\"Mrs. Hale\",\"gender\":\"f\"},{\"name\":\"Peter\",\"gender\":\"m\"},{\"name\":\"the porter\",\"gender\":\"m\"}]," +
            "\"speakers\":[{\"n\":1,\"name\":\"Peter\"},{\"n\":2,\"name\":\"Mrs. Hale\"},{\"n\":3,\"name\":\"Peter\"},{\"n\":4,\"name\":\"the porter\"},{\"n\":5,\"name\":\"Narrator\"}]}"

    /** The note under a character's name once the director has read the whole book. */
    fun summary(rank: Int, lines: Int, chapters: Int): String = when {
        lines == 0 -> "The PC director heard no lines from them"
        rank == 1 -> "Speaks most often in this book"
        chapters > 1 -> "Speaks in $chapters chapters"
        else -> "Speaking character"
    }

    // ------------------------------------------------------------------ keys

    /** A short fingerprint of a line's text, so labels are never applied to different words. */
    fun textKey(text: String): String {
        var h = 0x811c9dc5.toInt()
        for (ch in text) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return String.format("%08x", h)
    }

    /** A fingerprint of every dialogue line of a chapter, in order. */
    fun scriptKey(script: List<ScriptLine>): String {
        var h = 0x811c9dc5.toInt()
        for (line in script) {
            if (!line.isDialogue) continue
            for (ch in "${line.lineOrder}:${line.text}\n") {
                h = h xor ch.code
                h *= 0x01000193
            }
        }
        return String.format("%08x", h)
    }

    // ------------------------------------------------------------------ asking

    private val THE = Regex("""^[Tt]he\s+(?=[A-Z])""")

    private class Piece(val text: String, val lines: List<ScriptLine>, val isDialogue: Boolean) {
        /** Who the fast scan is sure says this, from a "said Anna" right beside it; null when it is not sure. */
        val given: String? = if (!isDialogue || lines.any { it.confidence < GIVEN }) null else lines.first().let { line ->
            when {
                lines.any { it.characterId != line.characterId || it.characterName != line.characterName } -> null
                line.characterId == FastCastScanner.ID_NARRATOR -> NARRATOR
                line.characterName.startsWith("Other ") && line.characterName.endsWith(")") -> line.characterName.substringAfter('(').dropLast(1)
                else -> line.characterName
            }
        }
        val givenGender: VoiceGender = when (lines.firstOrNull()?.characterId) {
            FastCastScanner.ID_OTHER_MALE -> if (lines.first().characterName.startsWith("Other male")) VoiceGender.MALE else VoiceGender.NEUTRAL
            FastCastScanner.ID_OTHER_FEMALE -> VoiceGender.FEMALE
            else -> VoiceGender.NEUTRAL
        }
    }

    /**
     * Whether [name] is being called to inside [quotation] ("No, Anna." / "Anna, come here"): then
     * Anna is being spoken to and is not the one speaking.
     */
    internal fun calledByName(quotation: String, forms: List<String>): Boolean {
        for (form in forms) {
            if (form.length < 2) continue
            for (m in Regex("""(?<![\p{L}])${Regex.escape(form)}(?![\p{L}])""").findAll(quotation)) {
                var a = m.range.first - 1
                while (a >= 0 && quotation[a] == ' ') a--
                var b = m.range.last + 1
                while (b < quotation.length && quotation[b] == ' ') b++
                val before = a < 0 || quotation[a] in ",;!?—–-…"
                val after = b >= quotation.length || quotation[b] in ",;!?.—–-…"
                // a lone "Anna." or one at the very start needs the comma or the call mark, or it is the subject of a sentence
                if (before && after && !(a < 0 && b < quotation.length && quotation[b] == '.')) return true
            }
        }
        return false
    }
    private class Para(val pieces: List<Piece>) {
        val chars: Int get() = pieces.sumOf { it.text.length + 1 }
        val utterances: Int get() = pieces.count { it.isDialogue }
    }

    /** The chapter as paragraphs of narration and quotations, a quotation being a run of dialogue lines. */
    private fun paragraphs(script: List<ScriptLine>): List<Para> {
        val out = ArrayList<Para>()
        var pieces = ArrayList<Piece>()
        var run = ArrayList<ScriptLine>()
        var paragraph = Int.MIN_VALUE
        fun endRun() {
            if (run.isEmpty()) return
            pieces.add(Piece(run.joinToString(" ") { it.text }, run, run.first().isDialogue))
            run = ArrayList()
        }
        fun endParagraph() {
            endRun()
            if (pieces.isNotEmpty()) out.add(Para(pieces))
            pieces = ArrayList()
        }
        for (line in script) {
            if (line.paragraphIndex != paragraph) {
                endParagraph()
                paragraph = line.paragraphIndex
            }
            if (run.isNotEmpty() && run.first().isDialogue != line.isDialogue) endRun()
            run.add(line)
        }
        endParagraph()
        return out
    }

    private fun castList(cast: List<CharacterProfile>): String {
        val named = cast.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }.sortedBy { it.rankOrder }
        if (named.isEmpty()) return "(none known yet)"
        return named.joinToString("\n") { cp ->
            val also = (cp.aliases + FastCastScanner.aliasesFor(cp.canonicalName)).distinct().filter { it != cp.canonicalName }
            val gender = when (cp.gender) {
                VoiceGender.FEMALE -> ", female"
                VoiceGender.MALE -> ", male"
                VoiceGender.NEUTRAL -> ""
            }
            "- ${cp.canonicalName}$gender" + if (also.isEmpty()) "" else " (also called ${also.joinToString(", ")})"
        }
    }

    internal const val MAX_PEOPLE = 10

    /**
     * The answer's grammar: {"people":[{"name":"...","gender":"f"},...],"speakers":[{"n":1,"name":"..."},{"n":2,...}]}
     * with one to [MAX_PEOPLE] people, exactly [count] speakers numbered in order, and no spaces or line
     * breaks. Listing the people first makes the model look at who is in the scene before it assigns
     * lines; spelling the numbers out keeps it on the right line.
     */
    internal fun grammar(count: Int): String {
        val q = "\\\"" // a quotation mark inside a grammar string: \"
        return buildString {
            append("root ::= \"{").append(q).append("people").append(q).append(":[\" person (\",\" person){0,").append(MAX_PEOPLE - 1).append("} \"],")
            append(q).append("speakers").append(q).append(":[\"")
            for (i in 1..count) {
                append(" \"").append(if (i > 1) "," else "").append("{").append(q).append("n").append(q).append(":").append(i).append(",\" entry")
            }
            append(" \"]}\"\n")
            append("person ::= \"{").append(q).append("name").append(q).append(":").append(q).append("\" name \"").append(q).append(",")
            append(q).append("gender").append(q).append(":").append(q).append("\" [mfu] \"").append(q).append("}\"\n")
            append("entry ::= \"").append(q).append("name").append(q).append(":").append(q).append("\" name \"").append(q).append("}\"\n")
            append("name ::= [^\"\\\\\\x00-\\x1F]{1,").append(MAX_NAME_CHARS).append("}\n")
        }
    }

    private fun buildRequest(cast: List<CharacterProfile>, earlier: String, passage: String, utterances: List<Utterance>): Request {
        val n = utterances.size
        val user = buildString {
            append("NAMES ALREADY KNOWN FROM THIS BOOK (use these spellings for these people; the passage may have other speakers too):\n")
            append(castList(cast)).append("\n\n")
            if (earlier.isNotBlank()) {
                append("EARLIER IN THIS CHAPTER (already worked out, for context only):\n").append(earlier.trim()).append("\n\n")
            }
            append("PASSAGE\n").append(passage.trim()).append("\n\n")
            append("Answer for the numbers 1 to $n.\n")
            append("\"people\": everyone who speaks in the passage, each with \"gender\" \"m\" or \"f\" (\"u\" if the passage does not say).\n")
            append("\"speakers\": for each number, the \"name\" of who says that line, spelled as in \"people\". ")
            append("Use \"$NARRATOR\" when the quoted words are not spoken by anyone in the scene (a sign, a title, a word being mentioned) ")
            append("or when the story's own narrator (\"I\") says them. Use \"$UNKNOWN\" only when there is no way to tell.")
        }
        // room for long names; the grammar ends the answer well before this
        return Request(SYSTEM_PROMPT, user, grammar(n), 200 + 40 * n, utterances)
    }

    private val ENTRY = Regex(""""n"\s*:\s*(\d{1,3})\s*,\s*"name"\s*:\s*"((?:[^"\\]|\\.)*)"(?:\s*,\s*"gender"\s*:\s*"([A-Za-z]?)")?""")
    private val PERSON = Regex("""\{\s*"name"\s*:\s*"((?:[^"\\]|\\.)*)"\s*,\s*"gender"\s*:\s*"([A-Za-z]?)"""")

    private fun genderOf(raw: String?): VoiceGender = when (raw?.lowercase()) {
        "m" -> VoiceGender.MALE
        "f" -> VoiceGender.FEMALE
        else -> VoiceGender.NEUTRAL
    }

    private fun personKey(name: String): String = name.trim().lowercase().replace(Regex("""\s+"""), " ").replace(".", "")

    /**
     * Reads the model's answer: number -> (name, gender). A speaker's gender comes from the list of
     * people the model gave first. An answer that is not whole JSON (cut off part way, or wrapped in
     * other text) still gives up every complete entry in it; anything else malformed is left out.
     */
    fun parseAnswer(answer: String, count: Int): Map<Int, Pair<String, VoiceGender>> {
        val people = HashMap<String, VoiceGender>()
        val named = ArrayList<Triple<Int, String, String?>>()
        val root = try {
            MiniJson.parse(answer.trim()) as? Map<*, *>
        } catch (e: MiniJson.JsonException) {
            null
        }
        if (root != null) {
            for (item in (root["people"] as? List<*>).orEmpty()) {
                val map = item as? Map<*, *> ?: continue
                people.putIfAbsent(personKey(cleanName(map["name"] as? String ?: continue)), genderOf(map["gender"] as? String))
            }
            for (item in (root["speakers"] as? List<*>).orEmpty()) {
                val map = item as? Map<*, *> ?: continue
                named.add(Triple((map["n"] as? Double)?.toInt() ?: continue, map["name"] as? String ?: continue, map["gender"] as? String))
            }
        } else {
            fun unquote(raw: String): String? = try {
                MiniJson.parse("\"" + raw + "\"") as? String
            } catch (e: MiniJson.JsonException) {
                null
            }
            for (m in PERSON.findAll(answer)) {
                people.putIfAbsent(personKey(cleanName(unquote(m.groupValues[1]) ?: continue)), genderOf(m.groupValues[2]))
            }
            for (m in ENTRY.findAll(answer)) {
                named.add(Triple(m.groupValues[1].toIntOrNull() ?: continue, unquote(m.groupValues[2]) ?: continue, m.groupValues[3].ifEmpty { null }))
            }
        }
        val out = LinkedHashMap<Int, Pair<String, VoiceGender>>()
        for ((n, rawName, rawGender) in named) {
            if (n !in 1..count || n in out) continue
            val name = cleanName(rawName)
            val own = genderOf(rawGender)
            out[n] = name to (if (own != VoiceGender.NEUTRAL) own else people[personKey(name)] ?: VoiceGender.NEUTRAL)
        }
        return out
    }

    private fun cleanName(raw: String): String {
        val name = raw.replace(Regex("""[\t\r\n]+"""), " ").trim().trim('"', '“', '”', '\'', '.', ',', ':').trim().take(MAX_NAME_CHARS)
        return when {
            name.isEmpty() || name.equals(UNKNOWN, ignoreCase = true) || name.equals("none", ignoreCase = true) -> ""
            name.equals(NARRATOR, ignoreCase = true) || name.equals("the narrator", ignoreCase = true) -> NARRATOR
            else -> name
        }
    }

    /**
     * Has the director label every quotation of one chapter. [script] must be the chapter parsed with
     * more than one voice (a Top-X of 2 or more), or it holds no dialogue lines to label.
     * [ask] sends one request to the model and returns its answer; anything it throws ends the chapter.
     */
    fun directChapter(
        script: List<ScriptLine>,
        cast: List<CharacterProfile>,
        shouldStop: () -> Boolean = { false },
        ask: (Request) -> String
    ): ChapterDirection {
        val paras = paragraphs(script)
        val labels = ArrayList<DirectorLabel>()
        val said = HashMap<Int, String>() // first line order of a quotation -> who the director said speaks it
        var asked = 0
        var answered = 0

        val finder = NameFinder(cast.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED })
        fun given(piece: Piece): String? = if (takeGiven) piece.given else null

        fun render(para: Para, numberOf: ((Piece) -> Int)?): String = para.pieces.joinToString(" ") { piece ->
            when {
                !piece.isDialogue -> piece.text
                numberOf != null && given(piece) != null -> "(${given(piece)}:) “${piece.text}”"
                numberOf != null -> "[[${numberOf(piece)}]] “${piece.text}”"
                else -> {
                    val who = said[piece.lines.first().lineOrder].orEmpty()
                    if (who.isEmpty()) "“${piece.text}”" else "($who:) “${piece.text}”"
                }
            }
        }

        var start = 0
        while (start < paras.size) {
            if (shouldStop()) break
            // take paragraphs until the passage is long enough or holds enough quotations
            var end = start
            var chars = 0
            var count = 0
            while (end < paras.size) {
                val p = paras[end]
                val asking = p.pieces.count { it.isDialogue && given(it) == null }
                if (end > start && (chars + p.chars > MAX_PASSAGE_CHARS || count + asking > MAX_UTTERANCES)) break
                chars += p.chars
                count += asking
                end++
            }
            val chunk = paras.subList(start, end)
            // what the fast scan is sure of stands as it is, and tells the director who is in the scene
            for (p in chunk) for (piece in p.pieces) {
                val name = given(piece) ?: continue
                said[piece.lines.first().lineOrder] = name
                val gender = finder.find(name)?.gender?.takeIf { it != VoiceGender.NEUTRAL } ?: piece.givenGender
                for (line in piece.lines) labels.add(DirectorLabel(line.lineOrder, textKey(line.text), name, gender))
            }
            if (count > 0) {
                val numbers = HashMap<Piece, Int>()
                val utterances = ArrayList<Utterance>()
                for (p in chunk) for (piece in p.pieces) if (piece.isDialogue && given(piece) == null) {
                    numbers[piece] = utterances.size + 1
                    utterances.add(Utterance(utterances.size + 1, piece.lines))
                }
                // narration at the very start with no speech near it tells the model nothing: drop it
                val firstWithSpeech = chunk.indexOfFirst { it.utterances > 0 }
                val shown = chunk.subList((firstWithSpeech - 2).coerceAtLeast(0), chunk.size)
                val passage = shown.joinToString("\n") { render(it) { piece -> numbers[piece] ?: 0 } }

                val earlier = StringBuilder()
                var back = start + (firstWithSpeech - 2).coerceAtLeast(0) - 1
                while (back >= 0 && earlier.length < CONTEXT_CHARS) {
                    earlier.insert(0, render(paras[back], null) + "\n")
                    back--
                }

                val request = buildRequest(cast, earlier.toString(), passage, utterances)
                asked += utterances.size
                val answers = parseAnswer(ask(request), utterances.size)
                for (u in utterances) {
                    var (name, gender) = answers[u.number] ?: continue
                    answered++
                    // someone called by name inside the words is being spoken to: an answer that names
                    // them as the speaker is dropped, and the fast scan's guess stands
                    if (name.isNotEmpty() && name != NARRATOR) {
                        val forms = finder.find(name)?.let { finder.formsOf(it) } ?: listOf(name, name.replace(THE, ""))
                        if (calledByName(u.text, forms)) name = ""
                    }
                    if (name.isNotEmpty()) said[u.lines.first().lineOrder] = name
                    for (line in u.lines) labels.add(DirectorLabel(line.lineOrder, textKey(line.text), name, gender))
                }
            }
            start = end
        }
        return ChapterDirection(scriptKey(script), labels, asked, answered)
    }

    // ------------------------------------------------------------------ applying

    /** Finds the character a name refers to, by full name or by a short form only one character has. */
    internal class NameFinder(named: List<CharacterProfile>) {
        private val byForm = HashMap<String, CharacterProfile>()

        init {
            val owners = HashMap<String, MutableList<CharacterProfile>>()
            for (cp in named) {
                val forms = (listOf(cp.canonicalName) + cp.aliases + FastCastScanner.aliasesFor(cp.canonicalName)).distinct()
                for (f in forms) owners.getOrPut(key(f)) { ArrayList() }.add(cp)
            }
            for ((form, list) in owners) {
                val exact = list.firstOrNull { key(it.canonicalName) == form }
                if (exact != null) byForm[form] = exact else if (list.size == 1) byForm[form] = list.first()
            }
        }

        fun find(name: String): CharacterProfile? {
            byForm[key(name)]?.let { return it }
            val normal = FastCastScanner.normalizeName(name.trim().replace(THE, "")) ?: return null
            return byForm[key(normal)]
        }

        /** Every way [who] is written, for finding them inside a quotation. */
        fun formsOf(who: CharacterProfile): List<String> =
            (listOf(who.canonicalName) + who.aliases + FastCastScanner.aliasesFor(who.canonicalName)).distinct()

        // "the Dean" and "Dean" are one person
        private fun key(name: String): String = name.trim().lowercase().replace(Regex("""\s+"""), " ").replace(".", "").removePrefix("the ")
    }

    /**
     * Puts the director's speakers onto a chapter's lines, following the same Top-X rule as the fast
     * scanner: characters inside the Top-X keep their own voice, everyone else falls back to the shared
     * male or female voice. Labels made for different words are ignored.
     */
    fun apply(script: List<ScriptLine>, labels: List<DirectorLabel>, characters: List<CharacterProfile>, topX: Int): List<ScriptLine> {
        if (labels.isEmpty() || topX <= 1) return script
        val byOrder = labels.associateBy { it.lineOrder }
        val narratorName = characters.firstOrNull { it.id == FastCastScanner.ID_NARRATOR }?.canonicalName ?: NARRATOR
        val named = characters.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }.sortedBy { it.rankOrder }
        val active = named.take((topX.coerceAtMost(FastCastScanner.MAX_TOP_NAMED) - 1).coerceAtLeast(0)).map { it.id }.toSet()
        val finder = NameFinder(named)
        return script.map { line ->
            val label = byOrder[line.lineOrder]
            if (label == null || !line.isDialogue || label.speaker.isEmpty() || label.textKey != textKey(line.text)) return@map line
            if (label.speaker == NARRATOR) {
                return@map line.copy(characterId = FastCastScanner.ID_NARRATOR, characterName = narratorName)
            }
            val who = finder.find(label.speaker)
            val shownName = who?.canonicalName ?: label.speaker
            val gender = who?.gender?.takeIf { it != VoiceGender.NEUTRAL } ?: label.gender
            when {
                who != null && who.id in active -> line.copy(characterId = who.id, characterName = who.canonicalName)
                gender == VoiceGender.FEMALE -> line.copy(characterId = FastCastScanner.ID_OTHER_FEMALE, characterName = "Other female ($shownName)")
                gender == VoiceGender.MALE -> line.copy(characterId = FastCastScanner.ID_OTHER_MALE, characterName = "Other male ($shownName)")
                // named as a speaker, so not the narrator; with nothing known of them, a shared voice
                else -> line.copy(characterId = FastCastScanner.ID_OTHER_MALE, characterName = "Other ($shownName)")
            }
        }
    }

    // ------------------------------------------------------------------ the cast after a whole book

    private val COLOURS = longArrayOf(
        0xFF0EA5E9, 0xFFF43F5E, 0xFF22C55E, 0xFFEAB308, 0xFFA855F7, 0xFFF97316, 0xFF14B8A6, 0xFF6366F1
    )
    private val NOT_A_NAME = Regex("""^(the|a|an|some|someone|somebody|everyone|both|all|voice|man|woman|boy|girl)\b""", RegexOption.IGNORE_CASE)
    private const val MIN_LINES_FOR_NEW_CHARACTER = 3

    /**
     * After the director has read a book: characters it named that the fast scanner missed, a ranking
     * of all named characters by how much the director heard them speak, and a gender for characters
     * that had none. [chapters] holds each chapter's labels.
     */
    fun castUpdate(chapters: Collection<List<DirectorLabel>>, characters: List<CharacterProfile>): CastUpdate {
        val named = characters.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }.sortedBy { it.rankOrder }
        val finder = NameFinder(named)
        val counts = HashMap<String, Int>()
        val spread = HashMap<String, HashSet<Int>>()
        val votes = HashMap<String, IntArray>() // character id or new name -> [male, female]

        class Unlisted(val name: String) {
            var lines = 0
            val chapters = HashSet<Int>()
        }
        val unlisted = LinkedHashMap<String, Unlisted>()

        chapters.forEachIndexed { chapterIndex, labels ->
            for (label in labels) {
                if (label.speaker.isEmpty() || label.speaker == NARRATOR) continue
                val who = finder.find(label.speaker)
                val key: String
                if (who != null) {
                    key = who.id
                    counts[key] = (counts[key] ?: 0) + 1
                    spread.getOrPut(key) { HashSet() }.add(chapterIndex)
                } else {
                    // "the Dean" is a name of its own kind; "the old man" is not
                    val name = label.speaker.trim().replace(THE, "")
                    if (name.isEmpty() || !name.first().isUpperCase() || NOT_A_NAME.containsMatchIn(name) || name.length > 40) continue
                    key = "new:" + name.lowercase()
                    val u = unlisted.getOrPut(key) { Unlisted(name) }
                    u.lines++
                    u.chapters.add(chapterIndex)
                }
                val v = votes.getOrPut(key) { IntArray(2) }
                if (label.gender == VoiceGender.MALE) v[0]++ else if (label.gender == VoiceGender.FEMALE) v[1]++
            }
        }
        fun voted(key: String): VoiceGender {
            val v = votes[key] ?: return VoiceGender.NEUTRAL
            return when {
                v[0] > v[1] * 2 -> VoiceGender.MALE
                v[1] > v[0] * 2 -> VoiceGender.FEMALE
                else -> VoiceGender.NEUTRAL
            }
        }

        val room = (FastCastScanner.MAX_TOP_NAMED - named.size).coerceAtLeast(0)
        val usedIds = characters.map { it.id }.toMutableSet()
        val added = unlisted.entries
            .filter { it.value.lines >= MIN_LINES_FOR_NEW_CHARACTER }
            .sortedByDescending { it.value.lines }
            .take(room)
            .mapIndexed { i, (key, u) ->
                var id = "dir_" + u.name.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").trim('_').ifEmpty { "character" }
                while (!usedIds.add(id)) id += "_"
                counts[id] = u.lines
                spread[id] = u.chapters
                CharacterProfile(
                    id = id,
                    rankOrder = 0, // set below
                    canonicalName = u.name,
                    roleSummary = "Found by the PC director",
                    gender = voted(key),
                    dialogueCount = u.lines,
                    chaptersAppeared = u.chapters.size,
                    sampleLine = "",
                    colorHex = COLOURS[i % COLOURS.size]
                )
            }

        // rank: most lines first; characters the director never heard keep their old order after the rest
        val everyone = named + added
        val ranked = everyone.sortedWith(
            compareByDescending<CharacterProfile> { counts[it.id] ?: 0 }.thenBy { if (it.rankOrder == 0) Int.MAX_VALUE else it.rankOrder }
        )
        val ranks = ranked.mapIndexed { i, cp -> cp.id to i + 1 }.toMap()
        val genders = named.filter { it.gender == VoiceGender.NEUTRAL && voted(it.id) != VoiceGender.NEUTRAL }.associate { it.id to voted(it.id) }
        return CastUpdate(added.map { it.copy(rankOrder = ranks.getValue(it.id)) }, ranks, genders, counts, spread.mapValues { it.value.size })
    }

    // ------------------------------------------------------------------ keeping

    /** One chapter's labels as text: a header line, then one line per label, tab separated. */
    fun encode(direction: ChapterDirection): String = buildString {
        append("director\t").append(FORMAT).append('\t').append(direction.scriptKey).append('\t')
        append(direction.asked).append('\t').append(direction.answered).append('\n')
        for (l in direction.labels) {
            val g = when (l.gender) {
                VoiceGender.MALE -> 'm'
                VoiceGender.FEMALE -> 'f'
                VoiceGender.NEUTRAL -> 'u'
            }
            append(l.lineOrder).append('\t').append(l.textKey).append('\t').append(g).append('\t')
            append(l.speaker.replace(Regex("""[\t\r\n]+"""), " ")).append('\n')
        }
    }

    /** The reverse of [encode]. Returns null for text that is not a set of labels in this format. */
    fun decode(text: String): ChapterDirection? {
        val lines = text.split('\n')
        val head = lines.firstOrNull()?.split('\t') ?: return null
        if (head.size < 5 || head[0] != "director" || head[1].toIntOrNull() != FORMAT) return null
        val labels = ArrayList<DirectorLabel>(lines.size)
        for (row in lines.drop(1)) {
            if (row.isEmpty()) continue
            val f = row.split('\t', limit = 4)
            if (f.size < 4) continue
            val order = f[0].toIntOrNull() ?: continue
            val gender = when (f[2]) {
                "m" -> VoiceGender.MALE
                "f" -> VoiceGender.FEMALE
                else -> VoiceGender.NEUTRAL
            }
            labels.add(DirectorLabel(order, f[1], f[3], gender))
        }
        return ChapterDirection(head[2], labels, head[3].toIntOrNull() ?: labels.size, head[4].toIntOrNull() ?: labels.size)
    }
}
