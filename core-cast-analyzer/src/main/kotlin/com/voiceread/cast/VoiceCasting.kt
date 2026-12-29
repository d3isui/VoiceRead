package com.voiceread.cast

import com.voiceread.companion.MiniJson

/** How the director says a character should sound, and the words of the book it went by. */
data class VoiceBrief(
    val gender: VoiceGender,
    /** One of [VoiceCasting.AGES], or "" when the book gives no idea. */
    val age: String,
    /** "low", "medium" or "high". */
    val pitch: String,
    /** "slow", "steady" or "quick". */
    val pace: String,
    /** A few words for the voice itself: "rough, dry". */
    val sound: String,
    /** How the character speaks: "blunt and impatient". */
    val manner: String,
    /** An accent the book names, or "". */
    val accent: String,
    /** Phrases of the book that say how the character sounds. Only ones really found there, in such a sentence, are kept. */
    val clues: List<String>
)

/** One character's line on a book's casting sheet. [voiceId] is the voice made from [description], or "". */
data class CastingEntry(
    val characterId: String,
    val description: String,
    val clues: List<String>,
    val voiceId: String
)

/**
 * English fork: "voices from the book". The PC's director is shown what a book says about one
 * character and decides how that character should sound; the answer becomes a description for the
 * PC's voice-design model, which makes the voice.
 *
 * Everything here works without a network or a phone: choosing what to show the director, the
 * question and the shape of its answer, reading the answer, and writing the description.
 */
object VoiceCasting {
    const val FORMAT = 1

    val AGES = listOf("child", "teenager", "twenties", "thirties", "forties", "fifties", "sixties", "elderly")
    private val PITCHES = listOf("low", "medium", "high")
    private val PACES = listOf("slow", "steady", "quick")

    internal const val MAX_NOTES_CHARS = 2_400
    internal const val MAX_NOTES = 14
    private const val MAX_NOTE_CHARS = 320
    private const val MAX_LINE_CHARS = 200
    private const val MAX_CLUES = 4

    /** The accent used when a book names none, so that a cast does not come out in a mix of accents. */
    enum class DefaultAccent(val label: String, internal val phrase: String) {
        AMERICAN("American", "a General American accent"),
        BRITISH("British", "a southern English British accent"),
        OPEN("Leave open", "")
    }

    /** What is shown to the director about one character. */
    class Notes(val character: CharacterProfile, val about: List<String>, val lines: List<String>) {
        val isEmpty: Boolean get() = about.isEmpty() && lines.isEmpty()
    }

    /** One question for the director. [grammar] (llama.cpp's GBNF) fixes the shape of the answer. */
    class Ask(val system: String, val user: String, val grammar: String, val maxTokens: Int)

    // ------------------------------------------------------------------ what the book says

    // words about a voice or a way of speaking
    private val VOICE_CUE = Regex(
        """\b(voice[sd]?|tones?|accent(ed)?|brogue|drawl\w*|lilt\w*|burr|twang|whisper\w*|murmur\w*|mutter\w*|growl\w*|rasp\w*|""" +
            """husk\w*|hoarse\w*|gravel\w*|croak\w*|squeak\w*|shrill\w*|boom\w*|rumbl\w*|bark(ed|ing)?|snarl\w*|purr\w*|hiss\w*|""" +
            """dron(e|ed|ing)|sing-?song|baritone|tenor|soprano|contralto|falsetto|stammer\w*|stutter\w*|lisp\w*|soft-spoken|""" +
            """softly|quietly|loudly|gruff\w*|breathy|nasal|reedy|piping|treble|thunder\w*|bellow\w*|roar\w*|chirp\w*|trill\w*|""" +
            """slurr\w*|clipped|silky|smoky|honeyed|velvet\w*|melodi\w*|musical|monotone|wheez\w*|squawk\w*|rasping|creak\w*)\b""",
        RegexOption.IGNORE_CASE
    )

    // words about age and build, which a voice follows
    private val LOOKS_CUE = Regex(
        """\b(old|older|elderly|aged|ancient|young|younger|youth\w*|boy|girl|child|kid|teen\w*|lad|lass|grandm\w*|grandf\w*|granny|""" +
            """gr[ae]y-?haired|white-?haired|wrinkl\w*|years old|year-old|teens|twenties|thirties|forties|fifties|sixties|seventies|""" +
            """eighties|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|fifty|sixty|seventy|eighty|ninety|middle-aged|huge|giant|enormous|burly|towering|tiny|slight|petite|frail|stout|bearded)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SENTENCE_END = Regex(
        """(?<!\bMr\.)(?<!\bMrs\.)(?<!\bMs\.)(?<!\bDr\.)(?<!\bSt\.)(?<!\bProf\.)(?<!\bCapt\.)(?<=[.!?…])\s+(?=[\p{Lu}“"‘'])"""
    )
    private val SPOKEN = Regex("""“[^”]*”""")
    private val PRONOUN_START = Regex("""^\W*(He|She|His|Her|They|Their)\b""")

    private class Found(val order: Long, val score: Int, val text: String)

    private class Person(val cp: CharacterProfile, val names: Regex?) {
        val found = ArrayList<Found>()
        val seen = HashSet<String>()
        var introductions = 0
        val firstLines = ArrayList<String>(2)
        val longLines = ArrayList<String>()

        fun note(order: Long, score: Int, text: String) {
            val t = text.trim()
            if (t.length < 12 || !seen.add(t)) return
            found.add(Found(order, score, if (t.length > MAX_NOTE_CHARS) t.take(MAX_NOTE_CHARS - 1).trimEnd() + "…" else t))
            if (found.size > 120) {
                // a very long book: keep the strongest, earliest notes
                val kept = found.sortedWith(compareByDescending<Found> { it.score }.thenBy { it.order }).take(60)
                found.clear()
                found.addAll(kept)
            }
        }

        fun line(text: String) {
            val t = text.trim()
            if (t.length < 3 || t.length > MAX_LINE_CHARS) return
            if (firstLines.size < 2) {
                firstLines.add(t)
                return
            }
            if (t in firstLines || t in longLines) return
            longLines.add(t)
            if (longLines.size > 12) {
                longLines.sortByDescending { it.length }
                while (longLines.size > 6) longLines.removeAt(longLines.lastIndex)
            }
        }
    }

    /**
     * Reads a book chapter by chapter and keeps, for every named character, the sentences that tell
     * how they sound: narration that names them (or plainly means them) with a word about voice, age
     * or build, the first sentences that introduce them, and a few of the things they say.
     *
     * The lines given to [add] must carry each quotation's speaker, as the reader will hear it.
     */
    class Collector(characters: List<CharacterProfile>) {
        private val people = LinkedHashMap<String, Person>()
        private var order = 0L

        init {
            val named = characters.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }
            // a short form shared by two characters ("Hale") names neither of them
            val owners = HashMap<String, MutableSet<String>>()
            val forms = named.associate { cp ->
                val all = (listOf(cp.canonicalName) + cp.aliases + FastCastScanner.aliasesFor(cp.canonicalName)).distinct().filter { it.length >= 2 }
                for (f in all) owners.getOrPut(f) { HashSet() }.add(cp.id)
                cp.id to all
            }
            for (cp in named) {
                val own = forms.getValue(cp.id).filter { it == cp.canonicalName || owners.getValue(it).size == 1 }.sortedByDescending { it.length }
                val pattern = if (own.isEmpty()) null else Regex("""(?<![\p{L}\p{N}])(?:""" + own.joinToString("|") { Regex.escape(it) } + """)(?![\p{L}\p{N}])""")
                people[cp.id] = Person(cp, pattern)
            }
        }

        fun add(script: List<ScriptLine>) {
            var start = 0
            while (start < script.size) {
                var end = start
                while (end < script.size && script[end].paragraphIndex == script[start].paragraphIndex) end++
                paragraph(script.subList(start, end))
                start = end
            }
        }

        private fun paragraph(lines: List<ScriptLine>) {
            order++
            val speakers = lines.filter { it.isDialogue }.mapNotNull { people[it.characterId] }.distinct()
            for (line in lines) if (line.isDialogue) people[line.characterId]?.line(line.text)
            val narration = lines.filter { !it.isDialogue }
            if (narration.isEmpty()) return
            val whole = lines.joinToString(" ") { if (it.isDialogue) "“${it.text}”" else it.text }
            val narrated = narration.joinToString(" ") { it.text }
            val mentioned = people.values.filter { it.names?.containsMatchIn(narrated) == true }
            val around = (speakers + mentioned).distinct()

            for (sentence in narration.flatMap { it.text.split(SENTENCE_END) }) {
                val voice = VOICE_CUE.containsMatchIn(sentence)
                val cue = (if (voice) 3 else 0) + (if (LOOKS_CUE.containsMatchIn(sentence)) 2 else 0)
                val named = people.values.filter { it.names?.containsMatchIn(sentence) == true }
                val pronounFirst = PRONOUN_START.containsMatchIn(sentence)
                val about: List<Person> = when {
                    // "She was past eighty, and climbed faster than Wren did." is about the one speaking, not about Wren
                    pronounFirst && named.isNotEmpty() -> if (cue > 0 && speakers.size == 1) speakers else emptyList()
                    named.isNotEmpty() -> named
                    cue == 0 -> emptyList()
                    // "Her voice was low." after a paragraph that is about one person
                    around.size == 1 && (speakers.isNotEmpty() || pronounFirst) -> around
                    // "“Sit,” he growled." with someone else named in passing
                    voice && speakers.size == 1 -> speakers
                    else -> emptyList()
                }
                for (person in about) {
                    val isNamed = person in named
                    when {
                        // with the words being said, when they are this person's: "“Sit,” he growled."
                        cue > 0 -> {
                            person.note(order, cue + (if (isNamed) 1 else 0), if (person in speakers && whole.length <= MAX_NOTE_CHARS) whole else sentence)
                            if (isNamed) person.introductions++
                        }
                        // the first whole sentences that name them; "said Tobias." after a quotation says nothing
                        person.introductions < 2 && sentence.length >= 25 && sentence.first().isUpperCase() -> {
                            person.note(order, 1, sentence)
                            person.introductions++
                        }
                    }
                }
            }
        }

        /** The notes on every named character, by character id. */
        fun notes(): Map<String, Notes> = people.mapValues { (_, p) ->
            val chosen = ArrayList<Found>()
            var chars = 0
            for (f in p.found.sortedWith(compareByDescending<Found> { it.score }.thenBy { it.order })) {
                if (chosen.size >= MAX_NOTES || chars + f.text.length > MAX_NOTES_CHARS) continue
                chosen.add(f)
                chars += f.text.length
            }
            // a sentence that is already inside a longer note says nothing new
            chosen.removeAll { f -> chosen.any { it !== f && it.text.contains(f.text) } }
            val lines = (p.firstLines + p.longLines.sortedByDescending { it.length }.take(3)).distinct()
            Notes(p.cp, chosen.sortedBy { it.order }.map { it.text }, lines)
        }
    }

    /** The characters who get a voice of their own with [topX] separate voices: the top named ones. */
    fun castable(characters: List<CharacterProfile>, topX: Int): List<CharacterProfile> =
        characters.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }
            .sortedBy { it.rankOrder }
            .take((topX.coerceAtMost(FastCastScanner.MAX_TOP_NAMED) - 1).coerceAtLeast(0))

    // ------------------------------------------------------------------ asking

    val SYSTEM_PROMPT: String =
        "You cast voices for an audiobook. You are given notes on one character of a book: sentences from the book about them, " +
            "and a few things they say. You decide how the character's speaking voice should sound. You answer in JSON only.\n\n" +
            "Rules:\n" +
            "- Go by what the book says about the character's voice, age and build.\n" +
            "- \"clues\": up to four short phrases copied word for word from the notes that tell how the character sounds or how old they are. " +
            "Leave it empty when the notes say nothing of the kind.\n" +
            "- Where the book does not say, choose what suits the character's age, sex and the way they talk, and keep it ordinary.\n" +
            "- \"age\": child, teenager, twenties, thirties, forties, fifties, sixties or elderly. Use unknown only when nothing gives a hint.\n" +
            "- \"sound\": two to four plain words for the voice itself, like \"deep, rough, tired\".\n" +
            "- \"manner\": a few words for how they speak, like \"blunt and impatient\".\n" +
            "- \"accent\": only an accent or home region that the book names. Otherwise leave it empty. Never guess one from a name.\n\n" +
            "Example notes:\n" +
            "CHARACTER: Mr. Bell (male)\n" +
            "FROM THE BOOK:\n" +
            "- Mr. Bell had kept the light for forty years, and his voice had gone as rough as the rope he hauled.\n" +
            "- “Mind the third step,” he rumbled, not turning round.\n" +
            "- The old man laughed, a dry, slow sound.\n" +
            "THINGS THEY SAY:\n" +
            "- “Mind the third step.”\n" +
            "- “I've no use for visitors, and less for their questions.”\n" +
            "Example answer:\n" +
            "{\"clues\":[\"his voice had gone as rough as the rope\",\"he rumbled\",\"The old man\",\"a dry, slow sound\"]," +
            "\"sex\":\"m\",\"age\":\"elderly\",\"pitch\":\"low\",\"pace\":\"slow\",\"sound\":\"rough, dry, rumbling\"," +
            "\"manner\":\"gruff and short with strangers\",\"accent\":\"\"}"

    /**
     * The answer's grammar: the fields in a fixed order with no spaces, the clues first so that the
     * model looks at the book before it decides, and the choices spelled out where there are only a few.
     */
    internal fun grammar(): String {
        val q = "\\\"" // a quotation mark inside a grammar string: \"
        fun key(name: String) = "$q$name$q:"
        fun choice(items: List<String>) = items.joinToString(" | ") { "\"$it\"" }
        return buildString {
            append("root ::= \"{").append(key("clues")).append("[\" (clue (\",\" clue){0,").append(MAX_CLUES - 1).append("})? \"],")
            append(key("sex")).append(q).append("\" [mfu] \"").append(q).append(",")
            append(key("age")).append(q).append("\" age \"").append(q).append(",")
            append(key("pitch")).append(q).append("\" pitch \"").append(q).append(",")
            append(key("pace")).append(q).append("\" pace \"").append(q).append(",")
            append(key("sound")).append(q).append("\" words \"").append(q).append(",")
            append(key("manner")).append(q).append("\" words \"").append(q).append(",")
            append(key("accent")).append(q).append("\" place \"").append(q).append("}\"\n")
            append("clue ::= \"").append(q).append("\" [^\"\\\\\\x00-\\x1F]{2,100} \"").append(q).append("\"\n")
            append("age ::= ").append(choice(AGES + "unknown")).append("\n")
            append("pitch ::= ").append(choice(PITCHES)).append("\n")
            append("pace ::= ").append(choice(PACES)).append("\n")
            append("words ::= [^\"\\\\\\x00-\\x1F]{2,80}\n")
            append("place ::= [^\"\\\\\\x00-\\x1F]{0,40}\n")
        }
    }

    private fun genderWord(gender: VoiceGender): String = when (gender) {
        VoiceGender.MALE -> " (male)"
        VoiceGender.FEMALE -> " (female)"
        VoiceGender.NEUTRAL -> ""
    }

    /** The question about one character. */
    fun ask(notes: Notes): Ask {
        val user = buildString {
            append("CHARACTER: ").append(notes.character.canonicalName).append(genderWord(notes.character.gender)).append('\n')
            append("FROM THE BOOK:\n")
            if (notes.about.isEmpty()) append("(the book does not describe them)\n")
            for (a in notes.about) append("- ").append(a).append('\n')
            append("THINGS THEY SAY:\n")
            if (notes.lines.isEmpty()) append("(none found)\n")
            for (l in notes.lines) append("- “").append(l).append("”\n")
            append("\nHow should ").append(notes.character.canonicalName).append("'s voice sound?")
        }
        return Ask(SYSTEM_PROMPT, user, grammar(), 320)
    }

    // ------------------------------------------------------------------ the answer

    private fun plain(text: String): String =
        text.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private val NOTHING = Regex("""^(none|unknown|not stated|not given|unspecified|n/?a|no accent.*|neutral|standard|-+)$""", RegexOption.IGNORE_CASE)

    private fun words(raw: Any?, max: Int): String {
        val text = (raw as? String).orEmpty().replace(Regex("""\s+"""), " ").trim().trim('.', ',', ';', ':', '"', '“', '”').trim()
        return if (text.isEmpty() || NOTHING.matches(text)) "" else text.take(max)
    }

    /**
     * Reads the director's answer about the character in [notes]. Null when it is not an answer in
     * the expected shape. A clue is kept only when its words really are in the notes; the character's
     * known gender wins over the director's.
     */
    fun parse(answer: String, notes: Notes): VoiceBrief? {
        val root = try {
            MiniJson.parse(answer.trim()) as? Map<*, *>
        } catch (e: MiniJson.JsonException) {
            null
        } ?: return null
        val pitch = (root["pitch"] as? String)?.lowercase()?.takeIf { it in PITCHES } ?: return null
        val pace = (root["pace"] as? String)?.lowercase()?.takeIf { it in PACES } ?: return null
        // The director is asked for the words that say how the character sounds, and sometimes hands
        // back whatever was in front of it. A clue counts only when it comes from a sentence of the
        // narration that speaks of a voice, an age or a build; the character's own lines never do.
        val telling = notes.about
            .flatMap { SPOKEN.replace(it, " ").split(SENTENCE_END) }
            .filter { VOICE_CUE.containsMatchIn(it) || LOOKS_CUE.containsMatchIn(it) }
            .map(::plain)
        val clues = (root["clues"] as? List<*>).orEmpty()
            .mapNotNull { (it as? String)?.replace(Regex("""\s+"""), " ")?.trim()?.trim('"', '“', '”') }
            .filter { clue -> plain(clue).let { c -> c.length >= 3 && telling.any { it.contains(c) } } }
            .distinct()
            .take(MAX_CLUES)
        val said = when ((root["sex"] as? String)?.lowercase()) {
            "m" -> VoiceGender.MALE
            "f" -> VoiceGender.FEMALE
            else -> VoiceGender.NEUTRAL
        }
        return VoiceBrief(
            gender = notes.character.gender.takeIf { it != VoiceGender.NEUTRAL } ?: said,
            age = (root["age"] as? String)?.lowercase()?.takeIf { it in AGES }.orEmpty(),
            pitch = pitch,
            pace = pace,
            sound = words(root["sound"], 80).replaceFirstChar { it.lowercase() },
            manner = words(root["manner"], 80).replaceFirstChar { it.lowercase() },
            accent = words(root["accent"], 40),
            clues = clues
        )
    }

    private fun who(gender: VoiceGender, age: String): String {
        val (man, his, boy) = when (gender) {
            VoiceGender.MALE -> Triple("man", "his", "boy")
            VoiceGender.FEMALE -> Triple("woman", "her", "girl")
            VoiceGender.NEUTRAL -> Triple("person", "their", "child")
        }
        return when (age) {
            "child" -> "A young $boy"
            "teenager" -> if (gender == VoiceGender.NEUTRAL) "A teenager" else "A teenage $boy"
            "elderly" -> "An elderly $man"
            in AGES -> "A $man in $his $age"
            else -> if (gender == VoiceGender.NEUTRAL) "An adult" else "A $man"
        }
    }

    /**
     * The description handed to the voice-design model, in the style of the app's ready-made ones:
     * "An elderly man with a General American accent. A low-pitched, rough, dry voice. Speaks slowly, gruff and short with strangers."
     */
    fun describe(brief: VoiceBrief, defaultAccent: DefaultAccent): String = buildString {
        append(who(brief.gender, brief.age))
        val accent = brief.accent.replace(Regex("""\s+accent$""", RegexOption.IGNORE_CASE), "").trim()
        when {
            accent.startsWith("from ", ignoreCase = true) -> append(" from ").append(accent.substring(5).trim())
            accent.isNotEmpty() -> append(" with ").append(if (accent.first().lowercaseChar() in "aeiou") "an " else "a ").append(accent).append(" accent")
            defaultAccent.phrase.isNotEmpty() -> append(" with ").append(defaultAccent.phrase)
        }
        append(". ")
        val pitch = when (brief.pitch) {
            "low" -> "low-pitched"
            "high" -> "high-pitched"
            else -> "mid-pitched"
        }
        append("A ").append(pitch)
        // "low-pitched, low, unhurried" says low twice
        val sound = brief.sound.split(',').map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(brief.pitch, ignoreCase = true) && !it.equals(pitch, ignoreCase = true) }
            .joinToString(", ")
        if (sound.isNotEmpty()) append(", ").append(sound)
        append(" voice. ")
        append(
            when (brief.pace) {
                "slow" -> "Speaks slowly"
                "quick" -> "Speaks quickly"
                else -> "Speaks at a steady pace"
            }
        )
        if (brief.manner.isNotEmpty()) append(", ").append(brief.manner)
        append('.')
    }

    /** The name a voice made for a character is saved under in the voice library. */
    fun voiceName(character: String, bookTitle: String): String {
        val title = bookTitle.trim()
        val short = if (title.length > 26) title.take(25).trimEnd() + "…" else title
        return if (short.isEmpty()) character else "$character · $short"
    }

    // ------------------------------------------------------------------ keeping

    private fun field(text: String): String = text.replace(Regex("""[\t\r\n\u001F]+"""), " ").trim()

    /** A book's casting sheet as text: a header line, then one tab-separated line per character. */
    fun encode(entries: Collection<CastingEntry>): String = buildString {
        append("casting\t").append(FORMAT).append('\n')
        for (e in entries) {
            append(field(e.characterId)).append('\t').append(field(e.voiceId)).append('\t').append(field(e.description)).append('\t')
            append(e.clues.map(::field).filter { it.isNotEmpty() }.joinToString("\u001F")).append('\n')
        }
    }

    /** The reverse of [encode]. Text that is not a casting sheet in this format gives an empty list. */
    fun decode(text: String): List<CastingEntry> {
        val rows = text.split('\n')
        val head = rows.firstOrNull()?.split('\t').orEmpty()
        if (head.size < 2 || head[0] != "casting" || head[1].toIntOrNull() != FORMAT) return emptyList()
        return rows.drop(1).mapNotNull { row ->
            val f = row.split('\t')
            if (f.size < 4 || f[0].isEmpty()) null
            else CastingEntry(f[0], f[2], f[3].split('\u001F').filter { it.isNotEmpty() }, f[1])
        }
    }
}
