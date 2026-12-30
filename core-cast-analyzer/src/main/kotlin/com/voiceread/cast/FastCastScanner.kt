package com.voiceread.cast

import com.voiceread.book.ChapterIndexEntry
import com.voiceread.book.SentenceSplitter
import com.voiceread.book.TxtChapterIndexer
import java.io.File
import java.nio.charset.Charset

/**
 * English fork: rule-based character and dialogue scanner for English-language fiction.
 * Needs no model and no extra memory.
 *
 * How it works:
 *  1. Characters are found from speech attributions next to quotations
 *     ("...," said Anna / Anna said, "..." / "...," Anna whispered).
 *  2. Gender is scored from titles (Mr., Mrs., Lady), a list of common first names, and the
 *     pronouns that follow each attribution.
 *  3. Each chapter is then split into narration and dialogue lines. The speaker of a quotation is
 *     taken from an attribution in the same paragraph, then from "he said" / "she said" pointing
 *     at the most recently mentioned man or woman, then from two speakers taking turns.
 *
 * This replaces the original scanner, which was built around Chinese surnames and speech verbs.
 */
object FastCastScanner {
    const val ID_NARRATOR = "narrator"
    const val ID_OTHER_MALE = "other_male"
    const val ID_OTHER_FEMALE = "other_female"
    const val MAX_TOP_NAMED = 30

    private const val NARRATOR_NAME = "Narrator"
    private const val UNLISTED_RANK = 500
    private val ID_UNSAFE = Regex("""[^A-Za-z0-9]+""")

    private val PALETTE = longArrayOf(
        0xFF4F46E5, 0xFFDB2777, 0xFF0284C7, 0xFF059669, 0xFFD97706,
        0xFF7C3AED, 0xFFE11D48, 0xFF0D9488, 0xFFEA580C, 0xFF2563EB,
        0xFF9333EA, 0xFF16A34A, 0xFFCA8A04, 0xFFDC2626, 0xFF0891B2
    )

    private const val VERBS =
        "(?:said|says|asked|asks|replied|answered|cried|shouted|whispered|muttered|murmured|exclaimed|" +
            "called|yelled|snapped|growled|sighed|laughed|added|continued|began|demanded|insisted|" +
            "suggested|agreed|admitted|explained|observed|remarked|repeated|returned|interrupted|" +
            "inquired|enquired|declared|announced|gasped|groaned|grumbled|hissed|screamed|shrieked|" +
            "sobbed|stammered|warned|wondered|mumbled|pleaded|begged|protested|retorted|responded|" +
            "roared|breathed|croaked|drawled|shrugged|grinned|smiled|nodded|went on|put in|" +
            "pointed out|called out|cried out|spoke up|chuckled|giggled|snorted|bellowed|barked|" +
            "promised|offered|urged|ordered|commanded|corrected|conceded|concluded|confessed|" +
            "complained|commented|mused|noted|objected|prompted|pressed|reminded|reported|scoffed|" +
            "sneered|sniffed|stated|teased|ventured|wailed|whimpered|whined|thought|say|rejoined|pursued|resumed|" +
            "faltered|echoed|persisted|assented|ejaculated|queried|recited|read out|sang|sang out|quoted|" +
            "proceeded|argued|advised|acknowledged|affirmed|asserted|blurted|boomed|cautioned|chimed in|" +
            "coaxed|countered|decided|drawled|entreated|finished|fumed|huffed|implored|jeered|lied|moaned|" +
            "panted|piped|purred|quavered|rasped|reasoned|recalled|reflected|remonstrated|" +
            "simpered|soothed|spluttered|sputtered|squeaked|squealed|stuttered|supplied|thundered|" +
            "volunteered|vowed|wheezed|yelped|hinted|guessed|grunted|gulped|chirped|cooed|" +
            "cut in|broke in|burst out|spoke|whispered back|called back|shot back)"

    private const val MALE_TITLES = "Mr|Sir|Lord|Master|Uncle|King|Prince|Father|Brother|Grandpa|Grandfather"
    private const val FEMALE_TITLES = "Mrs|Ms|Miss|Lady|Madam|Madame|Aunt|Auntie|Queen|Princess|Mother|Sister|Grandma|Grandmother"
    private const val OTHER_TITLES = "Dr|Doctor|Professor|Prof|Captain|Capt|Colonel|Major|General|Sergeant|Lieutenant|" +
        "Inspector|Detective|Officer|Judge|Reverend|President|Senator|Governor|Mayor|Chief|Coach|Nurse|Old|Young|Little"
    private const val TITLES = "(?:$MALE_TITLES|$FEMALE_TITLES|$OTHER_TITLES)"

    /** A capitalised word, allowing O'Brien, McKay and hyphenated names. */
    private const val CAP = "[A-Z][a-z]+(?:[-'’][A-Z]?[a-z]+)?"

    /** "Anna", "Anna Reyes", "Mr. Reyes", "Dr. Anna Reyes". */
    private const val NAME = "(?:$TITLES\\.?[ ]+)?$CAP(?:[ ]+$CAP)?"

    private const val OPENING_MARKS = "“\"‘"
    private const val OPEN_Q = "[“\"‘]"

    // Settled by measuring against novels whose speakers people have marked (see NovelCorpusTest):
    // a conversation is still the same one this many paragraphs after its last speech...
    private const val TURN_GAP = 3
    // ...and its speakers are remembered this many paragraphs back.
    private const val TURN_MEMORY = 12
    private const val CLOSE_Q = "[”\"’]"

    /** "...," said Anna.   /   "..." asked Mr. Reyes */
    private val POST_VERB_NAME = Regex("""$CLOSE_Q\s*$VERBS\s+(?:the\s+)?($NAME)""")

    /** "...," Anna said. */
    private val POST_NAME_VERB = Regex("""$CLOSE_Q\s*($NAME)\s+(?:\w+ly\s+)?$VERBS\b""")

    /** Anna said, "..."   /   Anna turned to him and said, "..." */
    private val PRE_NAME_VERB = Regex("""\b($NAME)\b[^.!?“”"\n]{0,60}?\b$VERBS\b[^.!?“”"\n]{0,40}[,:]\s*$OPEN_Q""")

    /** Attributions inside one paragraph's narration (no quotation marks needed). */
    // "said Anna", and "said the Dean" for someone known by what they are
    private val ATTR_VERB_NAME = Regex("""(?<!\b(?:he|He|she|She|they|They|we|We|you|You|I)\s)\b$VERBS\s+(?:the\s+)?($NAME)""")
    /** The teller of the story speaking: "I said", "said I". */
    private val ATTR_I = Regex("""\b(?:I\s+(?:\w+ly\s+)?$VERBS|$VERBS\s+I)\b""")
    private val ATTR_NAME_VERB = Regex("""\b($NAME)\s+(?:\w+ly\s+)?$VERBS\b""")
    /** A titled name opening a sentence: "Dr. Okafor opened one eye." */
    private val SUBJECT_AT_START = Regex("""^\s*($TITLES\.?[ ]+$CAP(?:[ ]+$CAP)?)\b""")
    /** Unnamed speakers: "said the old man," / "the driver said". */
    // "said the old man", "cried his wife", "said a voice": a speaker described, not named
    private const val DESCRIBED = """(?:the|his|her|their|my|our|a|an)\s+(?![a-z]+ly\b)[A-Za-z]+(?:\s+(?![a-z]+ly\b)[A-Za-z]+)?"""
    private val ATTR_VERB_THE = Regex("""\b$VERBS\s+($DESCRIBED)(?:\s+[a-z]+ly)?\s*[,.;:!?]""")
    private val ATTR_THE_VERB = Regex("""\b((?:[Tt]he|[Hh]is|[Hh]er|[Tt]heir|[Mm]y|[Oo]ur|[Aa]n?)\s+[A-Za-z]+(?:\s+[A-Za-z]+)?)\s+$VERBS\b""")
    /** Who words are said to: "she told Anna", "he said to Tom", "looking at Mr. Reyes". */
    private val SPOKEN_TO = Regex("""\b(?:to|told|at|towards?|addressing|asked|answered|interrupted)\s+($NAME)""")
    private val CALLED_AFTER = Regex("""\b(?:dear|dearest|poor|old|my|good|little|darling|oh|o|ah|why|well|now|but|and|yes|no|come|please|thank you|thanks)\s+$""", RegexOption.IGNORE_CASE)
    private val MALE_NOUNS = Regex(
        """\b(?:man|boy|gentleman|father|husband|son|brother|uncle|king|prince|lord|waiter|policeman|""" +
            """fisherman|priest|monk|grandfather|landlord|butler|sailor|soldier|fellow|lad|footman|coachman|""" +
            """cabman|postman|barman|chairman|clergyman|vicar|parson|bishop|mariner|host|nephew|grandson|""" +
            """sergeant|colonel|major|general|captain|constable|magistrate|beadle|valet|men|boys|gentlemen)\b""",
        RegexOption.IGNORE_CASE
    )
    private val FEMALE_NOUNS = Regex(
        """\b(?:woman|girl|lady|mother|wife|daughter|sister|aunt|queen|princess|waitress|nurse|maid|""" +
            """grandmother|landlady|nun|widow|housekeeper|hostess|barmaid|niece|granddaughter|governess|matron|""" +
            """mistress|housemaid|""" +
            """women|girls|ladies)\b""",
        RegexOption.IGNORE_CASE
    )
    /** Words for a person that say nothing of man or woman. A described speaker without one may be a sign or a book. */
    private val PERSON_NOUNS = Regex(
        """\b(?:doctor|cook|driver|clerk|officer|servant|stranger|child|guard|porter|voice|inspector|professor|""" +
            """teacher|lawyer|judge|detective|conductor|youth|baby|kid|crowd|other|others|latter|former|speaker|""" +
            """visitor|guest|bartender|chauffeur|attendant|secretary|president|curate|friend|companion|cousin|""" +
            """neighbour|neighbor|student|pilot|agent|guide|manager|assistant|prisoner|patient|witness|reporter|""" +
            """editor|artist|poet|author|writer|singer|player|dealer|shopkeeper|farmer|miller|baker|butcher|""" +
            """tailor|smith|gardener|beggar|thief|children|people|person|someone|somebody)\b""",
        RegexOption.IGNORE_CASE
    )
    /** Described speakers who are one of the people already talking: "the other", "his wife". */
    private val POINTS_BACK = Regex("""^(?:(?:his|her|their|my|our)\s|the\s+(?:other|latter|former|speaker)\b)""", RegexOption.IGNORE_CASE)
    /** What may stand between "X said" and the quotation it leads into: the rest of that clause. */
    private val LEAD_IN = Regex("""[^.!?;“”"]{0,60}""")
    private val ATTR_HE = Regex("""\b(?:[Hh]e\s+(?:\w+ly\s+)?$VERBS|$VERBS\s+he)\b""")
    private val ATTR_SHE = Regex("""\b(?:[Ss]he\s+(?:\w+ly\s+)?$VERBS|$VERBS\s+she)\b""")

    private val DOUBLE_QUOTE = Regex("""[“"]([^“”"\n]{1,4000})[”"]""")

    /** British style: ‘...’. The closing mark must not be followed by a letter, so "don’t" is safe. */
    private val SINGLE_QUOTE = Regex("""‘([^‘\n]{2,900}?)’(?![A-Za-z])""")

    // ---- speech in capitals without quotation marks ("I AM NOT LATE, said the Collector.")
    private const val CAPS_WORD = """[A-Z0-9][A-Z0-9'’]*(?:-[A-Z0-9'’]+)*"""

    /** One or more words in capitals, with the punctuation between and after them. */
    private val CAPS_RUN = Regex("""(?<![\p{L}\p{N}'’-])$CAPS_WORD(?:[,;:.!?…—–-]*[ ]+$CAPS_WORD)*[,;:.!?…—–]*(?![\p{L}\p{N}])""")
    private const val CLAUSE_END = ".,;:!?…—–”\"’'"

    /** "YES, said Anna."  /  "YES, Anna said."  /  "Anna said, YES" */
    private val CAPS_VERB_NAME = Regex("""\b[A-Z][A-Z'’]*[,.!?…]+\s+$VERBS\s+($NAME)""")
    private val CAPS_NAME_VERB = Regex("""\b[A-Z][A-Z'’]*[,.!?…]+\s+($NAME)\s+(?:\w+ly\s+)?$VERBS\b""")
    private val NAME_VERB_CAPS = Regex("""\b($NAME)\s+$VERBS[,:]?\s+[A-Z]{2,}\b""")

    private val MALE_PRONOUNS = Regex("""\b(?:he|him|his|himself)\b""", RegexOption.IGNORE_CASE)
    private val FEMALE_PRONOUNS = Regex("""\b(?:she|her|hers|herself)\b""", RegexOption.IGNORE_CASE)
    private val MALE_TITLE_REGEX = Regex("""^(?:$MALE_TITLES)\b""")
    private val FEMALE_TITLE_REGEX = Regex("""^(?:$FEMALE_TITLES)\b""")
    private val TITLE_PREFIX_REGEX = Regex("""^$TITLES\.?\s+""")

    /** Capitalised words that start sentences or follow speech verbs but are not names. */
    private val NOT_NAMES: Set<String> = (
        "He She It They We I You The A An And But Then There This That These Those What When Where Why How " +
            "Who Whom Whose Which Yes No Oh Ah Well Now So If As At In On Of To For With His Her Their My Your " +
            "Our Its Not Do Did Does Is Was Are Were Am Be Been Have Has Had Will Would Could Should Shall May " +
            "Might Must Can Let Come Go Look Please Thank Thanks God Lord Heaven One Two Three Some All Any " +
            "Nothing Everything Something Everyone Someone Nobody Anybody Everybody Somebody None Both Each " +
            "Either Neither Another Others Here Still Just Only Even Never Always Perhaps Maybe After Before " +
            "While Once Again Suddenly Finally Instead Meanwhile Later Soon Today Tomorrow Yesterday Tonight " +
            "Monday Tuesday Wednesday Thursday Friday Saturday Sunday January February March April June July " +
            "August September October November December Chapter Part Book Volume Prologue Epilogue Sir Madam " +
            "Mister Missus English French German Spanish Italian American British Christmas Easter"
        ).split(' ').toSet()

    private val FEMALE_NAMES: Set<String> = (
        "Mary Anna Anne Ann Emma Elizabeth Eliza Lizzy Lizzie Beth Jane Margaret Meg Maggie Sarah Sara Alice " +
            "Helen Ruth Dorothy Clara Catherine Katherine Kate Katie Kitty Lydia Charlotte Emily Amelia Sophia " +
            "Sophie Olivia Isabella Bella Ava Mia Grace Lily Lucy Ella Chloe Zoe Hannah Laura Julia Juliet Rose " +
            "Rosa Rachel Rebecca Becky Susan Sue Nancy Karen Linda Barbara Jessica Jennifer Jenny Amy Angela " +
            "Anita Diana Diane Eleanor Ellen Nell Nora Fiona Florence Frances Fanny Georgiana Harriet Hermione " +
            "Ginny Irene Isabel Jo Josephine Joan Joanna Judith Judy Louisa Louise Marianne Maria Marie Martha " +
            "Matilda Molly Polly Natalie Nina Penelope Penny Phoebe Rosalind Sally Sylvia Tess Tessa Victoria " +
            "Violet Wendy Agnes Agatha Bertha Bridget Caroline Carrie Cecilia Daisy Edith Elinor Elsie Esther " +
            "Eve Evelyn Hazel Ivy Mabel Maud Mildred Minnie Myra Pearl Winifred Abigail Madison Ashley Samantha " +
            "Megan Lauren Kayla Brianna Nicole Stephanie Michelle Melissa Amanda Kim Kimberly Lisa Sandra Donna " +
            "Carol Sharon Cynthia Deborah Debbie Pamela Heather Erin Shannon Kelly Christina Christine Andrea " +
            "Monica Veronica Claire Elena Leah Naomi Miriam Esme Astrid Freya Ingrid Maya Priya Aisha Fatima " +
            "Leila Yuki Mei Mother Mum Mom Mama Mamma Grandma Granny Nana"
        ).split(' ').toSet()

    private val MALE_NAMES: Set<String> = (
        "John James William Will Bill Billy Thomas Tom Tommy George Charles Charlie Henry Harry Edward Ed " +
            "Ned Ted Robert Rob Bob Bobby Richard Dick Rick Joseph Joe David Dave Michael Mike Daniel Dan " +
            "Danny Matthew Matt Mark Luke Paul Peter Pete Andrew Andy Simon Stephen Steven Steve Philip Phil " +
            "Samuel Sam Benjamin Ben Jacob Jake Jack Jonathan Nathan Nathaniel Nick Nicholas Alexander Alex " +
            "Arthur Albert Alfred Fred Frederick Frank Francis Walter Harold Howard Ralph Roger Ronald Ron " +
            "Raymond Ray Lawrence Larry Leonard Leo Louis Lewis Martin Maurice Oliver Oscar Patrick Pat " +
            "Percy Hugh Hugo Ian Isaac Ivan Jasper Jerome Jim Jimmy Julian Kevin Brian Bruce Carl Christopher " +
            "Chris Colin Dennis Derek Donald Don Douglas Doug Dudley Duncan Edgar Edmund Edwin Eric Ernest " +
            "Eugene Felix Gabriel Gary Geoffrey Gerald Gilbert Gordon Graham Greg Gregory Guy Neville Noah " +
            "Liam Mason Ethan Logan Lucas Elijah Aiden Jackson Sebastian Owen Caleb Ryan Tyler Brandon Justin " +
            "Kyle Jason Jeremy Aaron Adam Anthony Tony Timothy Tim Victor Vincent Wayne Zachary Zach Darcy " +
            "Bingley Sherlock Watson Holmes Fitzwilliam Heathcliff Rochester Dmitri Sergei Ahmed Omar Raj " +
            "Kenji Hiro Wei Marcus Marco Theo Theodore Max Miles Elliot Henrik Father Dad Daddy Papa Pa Grandpa Grandad"
        ).split(' ').toSet()

    // -------------------------------------------------------------------------------------
    // Whole-book scan
    // -------------------------------------------------------------------------------------

    /** Scans a local TXT book for its main characters, reading one chapter at a time. */
    fun scanTxtBook(
        file: File,
        chapters: List<ChapterIndexEntry>,
        charset: Charset
    ): CastScanReport {
        val t0 = System.currentTimeMillis()
        return scanChapters(chapters.size) { idx ->
            TxtChapterIndexer.readChapterParagraphs(file, chapters[idx], charset).joinToString("\n")
        }.let { it.copy(elapsedMs = System.currentTimeMillis() - t0) }
    }

    fun scanChapters(
        chapterCount: Int,
        chapterTextProvider: (Int) -> String
    ): CastScanReport {
        val t0 = System.currentTimeMillis()
        val rawCounts = HashMap<String, Int>(512)
        val chapSpread = HashMap<String, MutableSet<Int>>(512)
        val sampleLines = HashMap<String, String>(256)
        val nearFemale = HashMap<String, Int>(256)
        val nearMale = HashMap<String, Int>(256)

        // Very long books are sampled: the opening chapters in full, then an even spread.
        val indicesToScan: List<Int> = if (chapterCount <= 420) {
            (0 until chapterCount).toList()
        } else {
            val head = (0 until 150).toList()
            val step = ((chapterCount - 150) / 250.0).coerceAtLeast(1.0)
            val tail = (0 until 250).map { (150 + it * step).toInt().coerceAtMost(chapterCount - 1) }
            (head + tail).distinct()
        }

        for (ci in indicesToScan) {
            val ch = chapterTextProvider(ci)
            if (ch.isEmpty()) continue

            fun record(rawName: String, matchStart: Int, matchEnd: Int, quoteBefore: Boolean) {
                val name = normalizeName(rawName) ?: return
                rawCounts[name] = (rawCounts[name] ?: 0) + 1
                chapSpread.getOrPut(name) { HashSet() }.add(ci)
                // pronouns in the narration that follows the attribution usually refer to the speaker
                val windowEnd = (matchEnd + 140).coerceAtMost(ch.length)
                val window = ch.substring(matchEnd.coerceAtMost(ch.length), windowEnd).substringBefore('\n')
                val narration = window.replace(DOUBLE_QUOTE, " ")
                val m = MALE_PRONOUNS.findAll(narration).count()
                val f = FEMALE_PRONOUNS.findAll(narration).count()
                if (m > f) nearMale[name] = (nearMale[name] ?: 0) + 1
                if (f > m) nearFemale[name] = (nearFemale[name] ?: 0) + 1
                if (name !in sampleLines) {
                    val quote = if (quoteBefore) {
                        // the quotation that ends exactly where the attribution starts
                        val from = (matchStart - 400).coerceAtLeast(0)
                        val window = ch.substring(from, (matchStart + 1).coerceAtMost(ch.length))
                        (DOUBLE_QUOTE.findAll(window) + SINGLE_QUOTE.findAll(window))
                            .firstOrNull { it.range.last == window.length - 1 }
                            ?.groupValues?.getOrNull(1)
                    } else {
                        DOUBLE_QUOTE.find(ch, (matchEnd - 1).coerceAtLeast(0))?.groupValues?.getOrNull(1)
                    }
                    val q = quote?.trim()?.trimEnd(',')
                    if (q != null && q.length in 12..110) sampleLines[name] = "“$q”"
                }
            }

            for (m in POST_VERB_NAME.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, true)
            for (m in POST_NAME_VERB.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, true)
            for (m in PRE_NAME_VERB.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, false)
            // someone who speaks in capitals without quotation marks is a speaker too
            for (m in CAPS_VERB_NAME.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, true)
            for (m in CAPS_NAME_VERB.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, true)
            for (m in NAME_VERB_CAPS.findAll(ch)) record(m.groupValues[1], m.range.first, m.range.last + 1, false)
        }

        // Merge "Anna" into "Anna Reyes" and "Reyes" into "Mr. Reyes" when there is one clear owner.
        val merged = mergeNameForms(rawCounts, chapSpread, nearFemale, nearMale, sampleLines)

        val minChapters = if (indicesToScan.size >= 10) 2 else 1
        val minCount = if (indicesToScan.size >= 10) 4 else 1

        val sortedNamed = merged.counts.entries
            .filter { (n, cnt) -> cnt >= minCount && (merged.spread[n]?.size ?: 0) >= minChapters }
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { merged.spread[it.key]?.size ?: 0 }
                    .thenBy { it.key }
            )
            .take(MAX_TOP_NAMED)

        val result = ArrayList<CharacterProfile>(sortedNamed.size + 3)
        result.add(
            CharacterProfile(
                id = ID_NARRATOR,
                rankOrder = 0,
                canonicalName = NARRATOR_NAME,
                roleSummary = "Narration, description and inner thoughts",
                gender = VoiceGender.NEUTRAL,
                dialogueCount = 0,
                chaptersAppeared = chapterCount,
                sampleLine = "The story begins quietly, as night settles over the far side of the valley.",
                colorHex = 0xFF64748B
            )
        )

        sortedNamed.forEachIndexed { idx, (name, cnt) ->
            val gender = inferGender(name, merged.nearFemale[name] ?: 0, merged.nearMale[name] ?: 0)
            val spread = merged.spread[name]?.size ?: 1
            val summary = when {
                idx == 0 -> "Speaks most often in this book"
                spread > 1 -> "Speaks in $spread chapters"
                else -> "Speaking character"
            }
            result.add(
                CharacterProfile(
                    id = "char_${idx + 1}_" + name.replace(ID_UNSAFE, "_"),
                    rankOrder = idx + 1,
                    canonicalName = name,
                    roleSummary = summary,
                    gender = gender,
                    dialogueCount = cnt,
                    chaptersAppeared = spread,
                    sampleLine = merged.samples[name] ?: "“I have something to say about that.”",
                    aliases = aliasesFor(name),
                    colorHex = PALETTE[idx % PALETTE.size]
                )
            )
        }

        result.add(
            CharacterProfile(
                id = ID_OTHER_MALE,
                rankOrder = 998,
                canonicalName = "Other male characters",
                roleSummary = "Minor male characters share this voice",
                gender = VoiceGender.MALE,
                dialogueCount = 0,
                chaptersAppeared = chapterCount,
                sampleLine = "“One moment, if you please. Let me say a word.”",
                colorHex = 0xFF0EA5E9
            )
        )
        result.add(
            CharacterProfile(
                id = ID_OTHER_FEMALE,
                rankOrder = 999,
                canonicalName = "Other female characters",
                roleSummary = "Minor female characters share this voice",
                gender = VoiceGender.FEMALE,
                dialogueCount = 0,
                chaptersAppeared = chapterCount,
                sampleLine = "“Mind the path ahead. It gets steep after the bridge.”",
                colorHex = 0xFFEC4899
            )
        )

        return CastScanReport(
            mode = CastAnalysisMode.FAST_ZERO_MODEL,
            totalChaptersScanned = indicesToScan.size,
            elapsedMs = System.currentTimeMillis() - t0,
            characters = result
        )
    }

    // -------------------------------------------------------------------------------------
    // Per-chapter script
    // -------------------------------------------------------------------------------------

    /**
     * Splits one chapter into narration and dialogue lines, following the Top-X setting:
     *  - topX == 1: the narrator reads everything;
     *  - topX >= 2: the first (topX - 1) named characters keep their own voice, and everyone else
     *    falls back to the shared "other male" / "other female" voices.
     */
    fun parseChapterScript(
        paragraphs: List<String>,
        bookCharacters: List<CharacterProfile>,
        topX: Int
    ): List<ScriptLine> {
        val caps = if (topX <= 1) null else capsSpeech(paragraphs)
        if (caps == null) return parse(paragraphs, bookCharacters, topX, null, null).lines
        // Speech in capitals often has no "said": it is given to whoever the chapter itself says
        // speaks that way most, which takes one reading to find out and a second to use.
        val whoSpeaksInCapitals = parse(paragraphs, bookCharacters, topX, caps, null).capsSpeakers.maxByOrNull { it.value.second }?.value?.first
        return parse(paragraphs, bookCharacters, topX, caps, whoSpeaksInCapitals).lines
    }

    /**
     * Where a chapter has speech printed in capitals without quotation marks: for each paragraph,
     * the stretches of it. Null when the chapter has none.
     *
     * Capitals are also used for other things, so a stretch counts only when it stands as a clause
     * of its own: not a chapter opening that runs on in small letters ("THE MORNING WAS cold"), not
     * a word stressed inside a sentence ("she was SO tired"), not a heading ("CHAPTER TWO"). A single
     * word ("YES.") counts only in a chapter that clearly has such speech.
     */
    private fun capsSpeech(paragraphs: List<String>): List<List<IntRange>>? {
        class Run(val paragraph: Int, val range: IntRange, val words: Int)
        val runs = ArrayList<Run>()
        for ((pIdx, para) in paragraphs.withIndex()) {
            if (para.none { it.isUpperCase() }) continue
            val narration = StringBuilder(para)
            for (q in findQuotes(para)) for (i in q.range) narration.setCharAt(i, ' ')
            for (m in CAPS_RUN.findAll(narration)) {
                val text = m.value
                val words = text.split(' ').count { w -> w.any { it.isLetter() } }
                val letters = text.count { it.isLetter() }
                if (letters < 2 || (words >= 2 && letters < 3)) continue
                val endsClause = text.last() in CLAUSE_END
                val before = para.substring(0, m.range.first).trimEnd().lastOrNull()
                val after = para.substring(m.range.last + 1).trimStart().firstOrNull()
                if (before != null && before !in CLAUSE_END) continue          // stressed words inside a sentence
                if (!endsClause && after != null && after.isLowerCase()) continue // an opening that runs on in small letters
                val wholeParagraph = before == null && after == null
                if (wholeParagraph && text.last() !in ".!?…" && words <= 8) continue // a heading
                if (words == 1 && !endsClause && !wholeParagraph) continue
                runs.add(Run(pIdx, m.range, words))
            }
        }
        val phrases = runs.count { it.words >= 2 }
        if (phrases == 0) return null
        val kept = if (phrases >= 2) runs else runs.filter { it.words >= 2 }
        val byParagraph = kept.groupBy({ it.paragraph }, { it.range })
        return paragraphs.indices.map { byParagraph[it].orEmpty() }
    }

    private class Parsed(val lines: List<ScriptLine>, val capsSpeakers: Map<String, Pair<CharacterProfile, Int>>)

    private fun parse(
        paragraphs: List<String>,
        bookCharacters: List<CharacterProfile>,
        topX: Int,
        caps: List<List<IntRange>>?,
        whoSpeaksInCapitals: CharacterProfile?
    ): Parsed {
        val clampedX = topX.coerceIn(1, MAX_TOP_NAMED)
        val narrator = bookCharacters.firstOrNull { it.id == ID_NARRATOR }
            ?: CharacterProfile(ID_NARRATOR, 0, NARRATOR_NAME, "", VoiceGender.NEUTRAL, 0, 1, "")
        val namedAll = bookCharacters.filter { it.rankOrder in 1..MAX_TOP_NAMED }.sortedBy { it.rankOrder }
        val activeNamedIds = namedAll.take((clampedX - 1).coerceAtLeast(0)).map { it.id }.toSet()

        // Every way a character can be referred to ("Anna Reyes", "Anna"), longest first. A short
        // form shared by two characters ("Reyes" for a husband and wife) is dropped as ambiguous.
        val formOwners = HashMap<String, MutableList<CharacterProfile>>()
        for (cp in namedAll) {
            val forms = (listOf(cp.canonicalName) + cp.aliases + aliasesFor(cp.canonicalName)).distinct()
            for (f in forms) formOwners.getOrPut(f) { ArrayList() }.add(cp)
        }
        val matchers: List<Pair<Regex, CharacterProfile>> = formOwners.entries
            .filter { it.value.size == 1 || it.key == it.value.first().canonicalName }
            .sortedByDescending { it.key.length }
            .map { Regex("""\b${Regex.escape(it.key)}\b""") to it.value.first() }

        var recentMale: CharacterProfile? = null
        var recentFemale: CharacterProfile? = null
        val recentSpeakers = ArrayDeque<CharacterProfile>()

        fun firstMention(text: String): Pair<Int, CharacterProfile>? {
            var best: Pair<Int, CharacterProfile>? = null
            for ((rx, cp) in matchers) {
                val pos = rx.find(text)?.range?.first ?: continue
                if (best == null || pos < best!!.first) best = pos to cp
            }
            return best
        }

        // A speaker who is named but is not in the cast list ("said the Porter", a one-scene
        // character) gets a temporary profile, so the line goes to the shared male/female voice
        // instead of being pinned on whoever spoke last.
        val unlisted = HashMap<String, CharacterProfile>()

        fun lookup(rawName: String): CharacterProfile? {
            val name = normalizeName(rawName) ?: return null
            firstMention(name)?.let { return it.second }
            return unlisted.getOrPut(name) {
                CharacterProfile(
                    id = "unlisted_" + name.replace(ID_UNSAFE, "_"),
                    rankOrder = UNLISTED_RANK,
                    canonicalName = name,
                    roleSummary = "",
                    gender = inferGender(name, 0, 0),
                    dialogueCount = 0,
                    chaptersAppeared = 1,
                    sampleLine = ""
                )
            }
        }

        // descriptions seen straight after a quotation with a verb of speaking: "…," said the beadle.
        val knownToSpeak = HashSet<String>()

        fun unnamed(phrase: String, afterSpeech: Boolean = false): CharacterProfile? {
            val label = phrase.trim().replace(Regex("""\s+"""), " ").replaceFirstChar { it.lowercase() }
            if (afterSpeech) knownToSpeak.add(label)
            // "the others", "the same" and similar are not people
            if (label.split(' ').size < 2 || label.split(' ').drop(1).any { it.replaceFirstChar { c -> c.uppercase() } in NOT_NAMES }) return null
            return unlisted.getOrPut(label) {
                val gender = when {
                    FEMALE_NOUNS.containsMatchIn(label) -> VoiceGender.FEMALE
                    MALE_NOUNS.containsMatchIn(label) -> VoiceGender.MALE
                    else -> VoiceGender.NEUTRAL
                }
                CharacterProfile("unlisted_" + label.replace(ID_UNSAFE, "_"), UNLISTED_RANK, label, "", gender, 0, 1, "")
            }
        }

        fun noteMentions(text: String) {
            // the most recently named man and woman are who "he said" / "she said" point back to
            lastMentionOfGender(text, matchers, VoiceGender.MALE)?.let { recentMale = it }
            lastMentionOfGender(text, matchers, VoiceGender.FEMALE)?.let { recentFemale = it }
        }

        // "the sign said", "the guidebook called it": described, and no word for a person in it
        fun notAPerson(cp: CharacterProfile): Boolean =
            cp.rankOrder == UNLISTED_RANK && cp.canonicalName.firstOrNull()?.isLowerCase() == true &&
                cp.canonicalName !in knownToSpeak && !PERSON_NOUNS.containsMatchIn(cp.canonicalName)

        fun resolveToTopX(charProfile: CharacterProfile?): Pair<String, String> {
            if (clampedX <= 1 || charProfile == null) return ID_NARRATOR to narrator.canonicalName
            if (charProfile.id in activeNamedIds) return charProfile.id to charProfile.canonicalName
            return when (charProfile.gender) {
                VoiceGender.FEMALE -> ID_OTHER_FEMALE to "Other female (${charProfile.canonicalName})"
                VoiceGender.MALE -> ID_OTHER_MALE to "Other male (${charProfile.canonicalName})"
                // Someone the book names as speaking is not the narrator, whatever else is unknown
                // about them: the line goes to a shared voice, and the label says who it is.
                VoiceGender.NEUTRAL ->
                    if (charProfile.id == ID_NARRATOR || notAPerson(charProfile)) ID_NARRATOR to narrator.canonicalName
                    else ID_OTHER_MALE to "Other (${charProfile.canonicalName})"
            }
        }

        val lines = ArrayList<ScriptLine>(paragraphs.size * 2)
        var order = 0

        // who was said, in so many words, to speak in capitals, and how often
        val capsSpeakers = HashMap<String, Pair<CharacterProfile, Int>>()
        whoSpeaksInCapitals?.let { capsSpeakers[it.id] = it to 0 }

        fun addLines(
            text: String, pIdx: Int, isDialogue: Boolean, charId: String, charName: String, unquoted: Boolean = false, sure: Float = 1f
        ) {
            for (seg in SentenceSplitter.splitForTts(text)) {
                lines.add(
                    ScriptLine(
                        lineOrder = order++,
                        paragraphIndex = pIdx,
                        text = seg,
                        isDialogue = isDialogue,
                        characterId = charId,
                        characterName = charName,
                        detectedLang = SentenceSplitter.detectLanguageCode(seg),
                        confidence = sure,
                        unquoted = unquoted
                    )
                )
            }
        }

        var previousParagraphWasDialogue = false

        // The conversation so far: who spoke in which paragraph and to whom, and who was still
        // speaking when a paragraph ended in the middle of a speech.
        class Turn(val para: Int, val who: CharacterProfile, val spokenTo: List<CharacterProfile>)
        val turns = ArrayDeque<Turn>()
        var stillSpeaking: CharacterProfile? = null

        /** Every place [text] names someone in the cast, longer names winning over the short forms inside them. */
        fun mentionsIn(text: String): List<Pair<IntRange, CharacterProfile>> {
            val found = ArrayList<Pair<IntRange, CharacterProfile>>()
            for ((rx, cp) in matchers) for (m in rx.findAll(text)) {
                if (found.none { it.first.first <= m.range.last && m.range.first <= it.first.last }) found.add(m.range to cp)
            }
            return found.sortedBy { it.first.first }
        }

        /** Whether the name at [r] is someone being called ("No, Anna." / "Anna, come here") and not talked about. */
        fun isCalledByName(text: String, r: IntRange): Boolean {
            var a = r.first - 1
            while (a >= 0 && text[a] == ' ') a--
            val before = a < 0 || text[a] in ",;!?.—–-…" || CALLED_AFTER.containsMatchIn(text.substring(0, r.first))
            var b = r.last + 1
            while (b < text.length && text[b] == ' ') b++
            val after = b >= text.length || text[b] in ",;!?.—–-…"
            return before && after
        }

        for (pIdx in paragraphs.indices) {
            val para = paragraphs[pIdx]
            // With a single voice there is nothing to cast, so paragraphs are left whole. The
            // narrator then reads complete sentences instead of fragments cut at every quotation mark.
            val quotes = if (clampedX <= 1) emptyList() else findQuotes(para)
            val capsRuns = caps?.get(pIdx).orEmpty()
            if (quotes.isEmpty() && capsRuns.isEmpty()) {
                noteMentions(para)
                stillSpeaking = null
                addLines(para, pIdx, false, ID_NARRATOR, narrator.canonicalName)
                previousParagraphWasDialogue = false
                continue
            }

            // narration of this paragraph with everything spoken blanked out
            val narration = StringBuilder(para)
            for (q in quotes) for (i in q.range) narration.setCharAt(i, ' ')
            for (r in capsRuns) for (i in r) narration.setCharAt(i, ' ')
            val narrationText = narration.toString()

            // someone named in the lead-in ("Mrs. Whitlow came down the pier.") is who a following
            // "she said" refers to
            val firstSpeech = minOf(quotes.firstOrNull()?.range?.first ?: Int.MAX_VALUE, capsRuns.firstOrNull()?.first ?: Int.MAX_VALUE)
            noteMentions(narrationText.substring(0, firstSpeech))

            // Who says the quotations of this paragraph, and how sure that is.
            var quoteSpeaker: CharacterProfile? = null
            var sure = 0f
            val spokenTo = LinkedHashMap<String, CharacterProfile>()
            if (quotes.isNotEmpty()) {
                val ranges = quotes.map { it.range }
                // people the words are said TO are not saying them
                for (q in quotes) for ((r, cp) in mentionsIn(q.text)) if (isCalledByName(q.text, r)) spokenTo[cp.id] = cp
                for (m in SPOKEN_TO.findAll(narrationText)) {
                    normalizeName(m.groupValues[1])?.let { firstMention(it)?.second }?.let { spokenTo[it.id] = it }
                }

                val explicit = detectParagraphSpeaker(
                    narration = narrationText,
                    quoteRanges = ranges,
                    lookup = ::lookup,
                    unnamed = { phrase, afterSpeech -> unnamed(phrase, afterSpeech) },
                    firstMention = ::firstMention,
                    recentMale = recentMale,
                    recentFemale = recentFemale,
                    recentSpeakers = recentSpeakers,
                    continuesConversation = previousParagraphWasDialogue,
                    notByTurn = capsSpeakers.keys,
                    otherSpeech = capsRuns,
                    narrator = narrator,
                    explicitOnly = true
                )
                val he = ATTR_HE.containsMatchIn(narrationText)
                val she = ATTR_SHE.containsMatchIn(narrationText)
                val pronoun = when {
                    she && !he -> VoiceGender.FEMALE
                    he && !she -> VoiceGender.MALE
                    else -> null
                }
                val lastTurn = turns.lastOrNull()?.takeIf { pIdx - it.para <= TURN_GAP }

                // a character who speaks in capitals does not also speak in quotation marks; "he said"
                // is never the teller of the story
                fun fits(cp: CharacterProfile, gender: VoiceGender?): Boolean =
                    cp.id !in spokenTo && cp.id !in capsSpeakers.keys &&
                        (gender == null || cp.gender == gender || (cp.gender == VoiceGender.NEUTRAL && cp.id != ID_NARRATOR))

                /** Whose turn it is: whoever the last speaker spoke to, else whoever spoke before them. */
                fun nextInTurn(gender: VoiceGender?): CharacterProfile? {
                    val last = lastTurn ?: return null
                    fun ok(cp: CharacterProfile) = cp.id != last.who.id && fits(cp, gender)
                    last.spokenTo.firstOrNull(::ok)?.let { return it }
                    for (t in turns.reversed()) {
                        if (last.para - t.para > TURN_MEMORY) break
                        if (ok(t.who)) return t.who
                    }
                    return null
                }

                val firstQuoteStart = ranges.first().first
                val before = narrationText.substring(0, firstQuoteStart.coerceAtMost(narrationText.length)).trim()
                val lastSentence = SentenceSplitter.latinSentences(before).lastOrNull().orEmpty()
                // someone doing something just before the words, or just after them
                val subject = firstMention(lastSentence)?.second
                    ?: SUBJECT_AT_START.find(lastSentence)?.let { m -> lookup(m.groupValues[1]) }
                val afterStart = (ranges.first().last + 1).coerceAtMost(narrationText.length)
                val actor = firstMention(narrationText.substring(afterStart).trimStart().take(60))?.second
                val carriesOn = stillSpeaking?.takeIf { para.firstOrNull { !it.isWhitespace() }?.let { it in OPENING_MARKS } == true }
                val described = explicit != null && explicit.rankOrder == UNLISTED_RANK && explicit.canonicalName.firstOrNull()?.isLowerCase() == true

                when {
                    explicit != null && !described -> {
                        quoteSpeaker = explicit
                        sure = 1f
                    }
                    carriesOn != null -> {
                        quoteSpeaker = carriesOn
                        sure = 0.9f
                    }
                    explicit != null -> {
                        // "said the other", "cried his wife": one of the people already talking, when it
                        // is their turn. "Said the old man" is left alone: he may have just walked in.
                        val turn = if (previousParagraphWasDialogue && POINTS_BACK.containsMatchIn(explicit.canonicalName)) {
                            nextInTurn(explicit.gender.takeIf { it != VoiceGender.NEUTRAL })
                        } else null
                        quoteSpeaker = turn ?: explicit
                        sure = if (turn != null) 0.6f else 0.9f
                    }
                    pronoun != null -> {
                        val named = subject?.takeIf { fits(it, pronoun) }
                        val recent = (if (pronoun == VoiceGender.FEMALE) recentFemale else recentMale)?.takeIf { it.id !in spokenTo }
                        quoteSpeaker = named
                            ?: (if (previousParagraphWasDialogue) nextInTurn(pronoun) else null)
                            ?: recent
                            ?: nextInTurn(pronoun)
                            ?: lastTurn?.who?.takeIf { fits(it, pronoun) }
                            // "she said", and no woman anywhere near: someone who has not been named
                            ?: unnamed(if (pronoun == VoiceGender.FEMALE) "a woman" else "a man")
                        sure = if (named != null) 0.8f else 0.6f
                    }
                    else -> {
                        val acting = subject?.takeIf { fits(it, null) } ?: actor?.takeIf { fits(it, null) }
                        quoteSpeaker = acting
                            ?: nextInTurn(null)
                            ?: lastTurn?.who?.takeIf { previousParagraphWasDialogue && fits(it, null) }
                        sure = if (acting != null) 0.7f else 0.5f
                    }
                }
            }
            // Speech in capitals: "said X" beside it decides. Without one it is whoever speaks that
            // way in this chapter, and only failing that whoever the narration points at.
            var capsSpeaker: CharacterProfile? = null
            if (capsRuns.isNotEmpty()) {
                fun detect(namedOnly: Boolean) = detectParagraphSpeaker(
                    narration = narrationText,
                    quoteRanges = capsRuns,
                    lookup = ::lookup,
                    unnamed = { phrase, afterSpeech -> unnamed(phrase, afterSpeech) },
                    firstMention = ::firstMention,
                    recentMale = null,
                    recentFemale = null,
                    recentSpeakers = recentSpeakers,
                    continuesConversation = false,
                    namedOnly = namedOnly,
                    otherSpeech = quotes.map { it.range },
                    // with no quotation marks to lean on, only a "said X" right against the words counts
                    // ("The sign on the door said…" two sentences away does not)
                    maxGap = if (namedOnly) 4 else Int.MAX_VALUE
                )
                val named = detect(namedOnly = true)
                if (named != null) capsSpeakers[named.id] = named to ((capsSpeakers[named.id]?.second ?: 0) + capsRuns.size)
                capsSpeaker = named ?: whoSpeaksInCapitals ?: detect(namedOnly = false)
            }
            noteMentions(narrationText)
            quoteSpeaker?.let { who ->
                if (who.gender == VoiceGender.FEMALE) recentFemale = who
                else if (who.gender == VoiceGender.MALE) recentMale = who
            }
            for (speaker in listOfNotNull(quoteSpeaker, capsSpeaker)) {
                recentSpeakers.addLast(speaker)
                if (recentSpeakers.size > 6) recentSpeakers.removeFirst()
            }
            val quoteVoice = resolveToTopX(quoteSpeaker)
            val capsVoice = resolveToTopX(capsSpeaker)

            // Two people can speak in one paragraph ("…," Anna began, but Tom cut in, "…"). A
            // quotation with a "said X" of its own takes that; the others follow the one before
            // them, and the first follows the paragraph.
            val speakers = ArrayList<CharacterProfile>()
            val ownSure = ArrayList<Float>()
            val ownVoices: List<Pair<String, String>> = if (quotes.size < 2) quotes.map { quoteSpeaker?.let(speakers::add); ownSure.add(sure); quoteVoice } else {
                var carried: CharacterProfile? = null
                val own = quotes.indices.map { i ->
                    val from = if (i == 0) 0 else quotes[i - 1].range.last + 1
                    val to = if (i == quotes.lastIndex) narrationText.length else quotes[i + 1].range.first
                    val zone = StringBuilder(narrationText)
                    for (k in zone.indices) if (k < from || k >= to) zone.setCharAt(k, ' ')
                    detectParagraphSpeaker(
                        narration = zone.toString(),
                        quoteRanges = listOf(quotes[i].range),
                        lookup = ::lookup,
                        unnamed = { phrase, afterSpeech -> unnamed(phrase, afterSpeech) },
                        firstMention = ::firstMention,
                        recentMale = null,
                        recentFemale = null,
                        recentSpeakers = recentSpeakers,
                        continuesConversation = false,
                        otherSpeech = capsRuns,
                        narrator = narrator,
                        adjacentOnly = true
                    )
                }
                // when nothing else says who speaks first, it is whoever the first "said X" names
                val first = own.firstOrNull { it != null }
                quotes.indices.map { i ->
                    carried = own[i] ?: carried
                    val who = carried ?: (if (quoteSpeaker != null) quoteSpeaker else first)
                    if (who != null && speakers.lastOrNull()?.id != who.id) speakers.add(who)
                    ownSure.add(if (own[i] != null) 1f else if (carried != null) 0.9f else sure)
                    resolveToTopX(who)
                }
            }
            for (who in speakers) {
                turns.addLast(Turn(pIdx, who, spokenTo.values.filter { it.id != who.id }))
                if (turns.size > 16) turns.removeFirst()
            }
            stillSpeaking = if (quotes.lastOrNull()?.open == true) speakers.lastOrNull() else null

            class Speech(val range: IntRange, val text: String, val unquoted: Boolean, val voice: Pair<String, String>, val sure: Float)
            val spoken = (quotes.mapIndexed { i, q -> Speech(q.range, q.text.trim(), false, ownVoices[i], if (ownVoices[i].first == ID_NARRATOR && quoteSpeaker?.id != ID_NARRATOR) 0f else ownSure[i]) } +
                capsRuns.map { Speech(it, para.substring(it.first, it.last + 1).trim(), true, capsVoice, 0.8f) }).sortedBy { it.range.first }

            var cursor = 0
            for (sp in spoken) {
                if (sp.range.first > cursor) {
                    val narrPart = para.substring(cursor, sp.range.first).trim()
                    if (hasSpeakableText(narrPart)) addLines(narrPart, pIdx, false, ID_NARRATOR, narrator.canonicalName)
                }
                val (id, name) = sp.voice
                if (hasSpeakableText(sp.text)) addLines(sp.text, pIdx, true, id, name, sp.unquoted, sp.sure)
                cursor = sp.range.last + 1
            }
            if (cursor < para.length) {
                val tailNarr = para.substring(cursor).trim()
                if (hasSpeakableText(tailNarr)) addLines(tailNarr, pIdx, false, ID_NARRATOR, narrator.canonicalName)
            }
            previousParagraphWasDialogue = true
        }
        return Parsed(lines, capsSpeakers)
    }

    /** A stretch of quoted speech in a paragraph. [open]: the paragraph ends before the speech does. */
    private class Quoted(val range: IntRange, val text: String, val open: Boolean = false)

    private fun findQuotes(para: String): List<Quoted> {
        val doubles = DOUBLE_QUOTE.findAll(para).map { Quoted(it.range, it.groupValues[1]) }.toMutableList()
        // A speech that runs on into the next paragraph has no closing mark at the end of this one.
        val from = doubles.lastOrNull()?.range?.last?.plus(1) ?: 0
        val opener = para.indexOfAny(charArrayOf('“', '"'), from)
        if (opener >= 0 && para.indexOfAny(charArrayOf('”', '"'), opener + 1) < 0) {
            val rest = para.substring(opener + 1)
            val startsSpeech = opener == 0 || para[opener - 1].isWhitespace()
            if (startsSpeech && rest.count { it.isLetter() } >= 2) doubles.add(Quoted(opener until para.length, rest, open = true))
        }
        if (doubles.isNotEmpty()) return doubles
        return SINGLE_QUOTE.findAll(para).map { Quoted(it.range, it.groupValues[1]) }.toList()
    }

    private fun hasSpeakableText(text: String): Boolean = text.any { it.isLetterOrDigit() }

    private fun lastMentionOfGender(
        text: String,
        matchers: List<Pair<Regex, CharacterProfile>>,
        gender: VoiceGender
    ): CharacterProfile? {
        var bestPos = -1
        var best: CharacterProfile? = null
        for ((rx, cp) in matchers) {
            if (cp.gender != gender) continue
            val pos = rx.findAll(text).lastOrNull()?.range?.first ?: continue
            if (pos > bestPos) {
                bestPos = pos
                best = cp
            }
        }
        return best
    }

    private fun detectParagraphSpeaker(
        narration: String,
        quoteRanges: List<IntRange>,
        lookup: (String) -> CharacterProfile?,
        unnamed: (String, Boolean) -> CharacterProfile?,
        firstMention: (String) -> Pair<Int, CharacterProfile>?,
        recentMale: CharacterProfile?,
        recentFemale: CharacterProfile?,
        recentSpeakers: ArrayDeque<CharacterProfile>,
        continuesConversation: Boolean,
        /** Ids that are never chosen just because it would be their turn to speak. */
        notByTurn: Set<String> = emptySet(),
        /** Only a speaker the narration names as speaking ("said Anna", "said the old man"). */
        namedOnly: Boolean = false,
        /** Where the paragraph's other kind of speech is: capitals when looking at quotations, and the reverse. */
        otherSpeech: List<IntRange> = emptyList(),
        /** How far from the speech a "said X" may stand and still count. */
        maxGap: Int = Int.MAX_VALUE,
        /** Who "I said" is. */
        narrator: CharacterProfile? = null,
        /**
         * Only a "said X" that belongs to this one quotation: straight after it, or leading into it
         * ("X said, in a low voice, “…”"). For telling apart two speakers in one paragraph.
         */
        adjacentOnly: Boolean = false,
        /** Only what the narration says outright: "said Anna", "I said", "said the old man". */
        explicitOnly: Boolean = false
    ): CharacterProfile? {
        val firstQuoteStart = quoteRanges.first().first
        if (narration.isNotBlank()) {
            // 1. An explicit attribution with a name: "said Anna" / "Anna said". When there are
            //    several, the one closest to a quotation mark wins, so in
            //    "...," said Anna. Tom nodded.   the speaker is Anna, and in
            //    "...?" Tom asked Anna.          the speaker is Tom.
            fun gap(r: IntRange, to: List<IntRange>): Int = to.minOf { q ->
                when {
                    r.last < q.first -> q.first - r.last
                    r.first > q.last -> r.first - q.last
                    else -> 0
                }
            }
            fun gapToQuote(r: IntRange): Int = gap(r, quoteRanges)
            val only = quoteRanges.first()
            fun adjacent(r: IntRange): Boolean = when {
                !adjacentOnly -> true
                r.first > only.last -> r.first - only.last <= 4
                r.last < only.first -> LEAD_IN.matches(narration.substring(r.last + 1, only.first))
                else -> false
            }
            var best: CharacterProfile? = null
            var bestGap = Int.MAX_VALUE
            for (rx in listOf(ATTR_NAME_VERB, ATTR_VERB_NAME)) {
                for (m in rx.findAll(narration)) {
                    val cp = lookup(m.groupValues[1]) ?: continue
                    val gap = gapToQuote(m.range)
                    // a "said X" that sits against the paragraph's other kind of speech belongs to that
                    if (otherSpeech.isNotEmpty() && gap(m.range, otherSpeech) < gap) continue
                    if (gap > maxGap || !adjacent(m.range)) continue
                    if (gap < bestGap) {
                        bestGap = gap
                        best = cp
                    }
                }
            }
            val he = ATTR_HE.containsMatchIn(narration)
            val she = ATTR_SHE.containsMatchIn(narration)
            val pronounGender = when {
                she && !he -> VoiceGender.FEMALE
                he && !she -> VoiceGender.MALE
                else -> null
            }
            // an unlisted speaker of unknown gender takes it from "he said" / "she said"
            fun withPronoun(cp: CharacterProfile): CharacterProfile =
                if (cp.rankOrder == UNLISTED_RANK && cp.gender == VoiceGender.NEUTRAL && pronounGender != null) {
                    cp.copy(gender = pronounGender)
                } else cp

            best?.let { return withPronoun(it) }
            // 1a. The teller of the story: "I said".
            if (narrator != null && !namedOnly) {
                ATTR_I.findAll(narration).firstOrNull { gapToQuote(it.range) <= 3 && adjacent(it.range) }?.let { return narrator }
            }
            // 1b. An unnamed speaker: "said the old man" / "the driver said".
            //     A description counts only right against a quotation: "as we resumed our journey" two
            //     sentences on is not someone speaking.
            fun against(r: IntRange): Boolean = quoteRanges.any { q ->
                (r.first > q.last && r.first - q.last <= 4) || (r.last < q.first && LEAD_IN.matches(narration.substring(r.last + 1, q.first)))
            }
            val verbFirst = ATTR_VERB_THE.findAll(narration).toList()
            (verbFirst + ATTR_THE_VERB.findAll(narration))
                .filter { gapToQuote(it.range) <= maxGap && adjacent(it.range) && against(it.range) }.minByOrNull { gapToQuote(it.range) }?.let { m ->
                    val afterSpeech = m in verbFirst && quoteRanges.any { q -> m.range.first > q.last && m.range.first - q.last <= 4 }
                    unnamed(m.groupValues[1], afterSpeech)?.let { return withPronoun(it) }
                }
            if (namedOnly || adjacentOnly || explicitOnly) return null
            // 2. A named character acting just before the quotation: Anna looked up. "..."
            //    The subject is normally the first name in that last sentence. If "she said"
            //    follows and that character is a man, the pronoun rule below decides instead.
            val before = narration.substring(0, firstQuoteStart.coerceAtMost(narration.length)).trim()
            val lastSentence = SentenceSplitter.latinSentences(before).lastOrNull().orEmpty()
            val subject = firstMention(lastSentence)?.second
                ?: SUBJECT_AT_START.find(lastSentence)?.let { m -> lookup(m.groupValues[1]) }
            if (subject != null) {
                val candidate = withPronoun(subject)
                if (pronounGender == null || candidate.gender == pronounGender || candidate.gender == VoiceGender.NEUTRAL) {
                    return candidate
                }
            }
            // 3. A pronoun attribution: "he said" / "she asked".
            if (pronounGender == VoiceGender.FEMALE && recentFemale != null) return recentFemale
            if (pronounGender == VoiceGender.MALE && recentMale != null) return recentMale
            // 4. A named character acting right after it: "..." Anna looked away.
            val afterStart = (quoteRanges.first().last + 1).coerceAtMost(narration.length)
            val after = narration.substring(afterStart).trimStart()
            firstMention(after.take(60))?.let { return it.second }
        }
        if (namedOnly || adjacentOnly || explicitOnly) return null
        // 5. Unattributed lines in a running conversation alternate between the last two speakers.
        if (continuesConversation && recentSpeakers.size >= 2) {
            val prev2 = recentSpeakers.elementAt(recentSpeakers.size - 2)
            val prev1 = recentSpeakers.last()
            if (prev2.id != prev1.id && prev2.id !in notByTurn) return prev2
        }
        return if (continuesConversation) recentSpeakers.lastOrNull { it.id !in notByTurn } else null
    }

    // -------------------------------------------------------------------------------------
    // Names
    // -------------------------------------------------------------------------------------

    /** Cleans a matched name: "Mr Reyes" -> "Mr. Reyes". Returns null for words that are not names. */
    internal fun normalizeName(raw: String): String? {
        val words = raw.trim().split(Regex("""\s+""")).toMutableList()
        if (words.isEmpty()) return null
        var title: String? = null
        val first = words[0].trimEnd('.')
        if (Regex("""^$TITLES$""").matches(first) && words.size >= 2) {
            title = first
            words.removeAt(0)
        }
        // a second capitalised word is often the start of the next sentence, not a surname
        while (words.size > 1 && words.last() in NOT_NAMES) words.removeAt(words.lastIndex)
        if (words.any { it in NOT_NAMES }) {
            // "Then Anna" -> "Anna"
            words.removeAll { it in NOT_NAMES }
        }
        if (words.isEmpty()) return null
        val body = words.joinToString(" ")
        if (body.length < 2) return null
        return if (title != null) "${abbreviateTitle(title)} $body" else body
    }

    private fun abbreviateTitle(title: String): String = when (title) {
        "Mr", "Mrs", "Ms", "Dr", "Prof", "Capt" -> "$title."
        else -> title
    }

    /** Shorter forms a character is also known by: "Anna Reyes" -> "Anna"; "Mr. Reyes" -> "Reyes". */
    internal fun aliasesFor(name: String): List<String> {
        val titled = TITLE_PREFIX_REGEX.containsMatchIn(name)
        val body = TITLE_PREFIX_REGEX.replace(name, "")
        val parts = body.split(' ').filter { it.isNotEmpty() }
        val out = ArrayList<String>(3)
        if (titled) {
            // "Uncle Ned" is called "Ned"; "Mr. Reyes" is called "Reyes"
            out.add(parts.last())
            if (name.contains('.')) out.add(name.replace(".", ""))
        } else if (parts.size >= 2) {
            out.add(parts.first())
        }
        return out.filter { it != name && it !in NOT_NAMES && it.length >= 2 }.distinct()
    }

    private class MergedNames(
        val counts: HashMap<String, Int>,
        val spread: HashMap<String, MutableSet<Int>>,
        val nearFemale: HashMap<String, Int>,
        val nearMale: HashMap<String, Int>,
        val samples: HashMap<String, String>
    )

    private fun mergeNameForms(
        rawCounts: Map<String, Int>,
        chapSpread: Map<String, MutableSet<Int>>,
        nearFemale: Map<String, Int>,
        nearMale: Map<String, Int>,
        sampleLines: Map<String, String>
    ): MergedNames {
        // A short form is folded into a longer form when exactly one longer form owns it.
        val owners = HashMap<String, MutableList<String>>()
        for (name in rawCounts.keys) {
            for (alias in aliasesFor(name)) owners.getOrPut(alias) { ArrayList() }.add(name)
        }
        val target = HashMap<String, String>()
        for (name in rawCounts.keys) {
            val longer = owners[name]?.distinct().orEmpty().filter { it != name }
            target[name] = if (longer.size == 1) longer.first() else name
        }
        // keep the form readers see most often as the display name
        val groups = rawCounts.keys.groupBy { target[it] ?: it }
        val counts = HashMap<String, Int>()
        val spread = HashMap<String, MutableSet<Int>>()
        val nf = HashMap<String, Int>()
        val nm = HashMap<String, Int>()
        val samples = HashMap<String, String>()
        for ((longName, members) in groups) {
            val all = (members + longName).distinct()
            val display = all.filter { it in rawCounts }.maxWithOrNull(
                compareBy<String> { rawCounts[it] ?: 0 }.thenBy { it.length }
            ) ?: longName
            // prefer the fuller form unless the short form is far more common
            val key = if ((rawCounts[longName] ?: 0) * 4 >= (rawCounts[display] ?: 0)) longName else display
            counts[key] = all.sumOf { rawCounts[it] ?: 0 }
            spread[key] = all.flatMapTo(HashSet()) { chapSpread[it].orEmpty() }
            nf[key] = all.sumOf { nearFemale[it] ?: 0 }
            nm[key] = all.sumOf { nearMale[it] ?: 0 }
            all.firstNotNullOfOrNull { sampleLines[it] }?.let { samples[key] = it }
        }
        return MergedNames(counts, spread, nf, nm, samples)
    }

    private fun inferGender(name: String, nearF: Int, nearM: Int): VoiceGender {
        var fScore = 0.0
        var mScore = 0.0
        if (FEMALE_TITLE_REGEX.containsMatchIn(name)) fScore += 50.0
        if (MALE_TITLE_REGEX.containsMatchIn(name)) mScore += 50.0

        val body = TITLE_PREFIX_REGEX.replace(name, "")
        val firstWord = body.substringBefore(' ')
        if (firstWord in FEMALE_NAMES) fScore += 12.0
        if (firstWord in MALE_NAMES) mScore += 12.0

        // pronouns that followed this character's attributions, capped so that one scene cannot
        // outvote a title or a well-known first name
        fScore += nearF.coerceAtMost(12) * 1.5
        mScore += nearM.coerceAtMost(12) * 1.5

        return when {
            fScore > mScore + 1.0 -> VoiceGender.FEMALE
            mScore > fScore + 1.0 -> VoiceGender.MALE
            else -> VoiceGender.NEUTRAL
        }
    }
}
