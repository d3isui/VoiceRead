package com.voiceread.book

/** English fork: one pronunciation fix: wherever [word] is written, the voice is given [sayAs] instead. */
data class PronunciationRule(val word: String, val sayAs: String)

/**
 * English fork: a set of pronunciation fixes, applied to the text that is sent to the speech
 * engine. The page keeps showing the book's own spelling.
 *
 * - Whole words only: a fix for "Ron" does not touch "Ronald" or "iron". Phrases work too.
 * - Capitals do not matter ("hermione" fixes "Hermione"), except for a word written entirely in
 *   capitals, which only matches in capitals: "US" does not change "us".
 * - Where two fixes could apply, the longer one wins. Text put in by one fix is never changed by another.
 */
class PronunciationRules(rules: List<PronunciationRule>) {
    private val exact = HashMap<String, String>()      // ALL-CAPS words, matched as written
    private val anyCase = HashMap<String, String>()    // everything else, keyed in lower case
    private val pattern: Regex?

    init {
        for (rule in rules) {
            val word = clean(rule.word)
            val sayAs = clean(rule.sayAs)
            if (word.isEmpty() || sayAs.isEmpty()) continue
            if (isAllCaps(word)) exact.putIfAbsent(word, sayAs) else anyCase.putIfAbsent(word.lowercase(), sayAs)
        }
        val words = (exact.keys + anyCase.keys).sortedWith(compareByDescending<String> { it.length }.thenBy { it })
        pattern = if (words.isEmpty()) {
            null
        } else {
            // not directly after or before a letter or digit, so only whole words and phrases match
            Regex(
                "(?<![\\p{L}\\p{N}])(?:" + words.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}])",
                setOf(RegexOption.IGNORE_CASE)
            )
        }
    }

    val isEmpty: Boolean get() = pattern == null

    val size: Int get() = exact.size + anyCase.size

    /** [text] as the voice should be asked to say it. */
    fun apply(text: String): String {
        val p = pattern ?: return text
        // a match found only by ignoring case against an ALL-CAPS fix has no entry in either map and stays as written
        return p.replace(text) { m -> exact[m.value] ?: anyCase[m.value.lowercase()] ?: m.value }
    }

    companion object {
        val NONE = PronunciationRules(emptyList())

        const val MAX_RULES = 300
        const val MAX_LENGTH = 80

        /** A word written entirely in capitals (at least two letters), such as "US" or "WHO". */
        fun isAllCaps(word: String): Boolean {
            val letters = word.filter { it.isLetter() }
            return letters.length >= 2 && letters.all { it.isUpperCase() }
        }

        /** One line of text, with tabs and line breaks turned into spaces. */
        fun clean(field: String): String =
            field.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(MAX_LENGTH)

        /** Saved form: one fix per line, the word, a tab, then how to say it. */
        fun encode(rules: List<PronunciationRule>): String =
            rules.joinToString("\n") { clean(it.word) + "\t" + clean(it.sayAs) }

        fun decode(text: String): List<PronunciationRule> =
            text.split('\n').mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size != 2) return@mapNotNull null
                val word = clean(parts[0])
                val sayAs = clean(parts[1])
                if (word.isEmpty() || sayAs.isEmpty()) null else PronunciationRule(word, sayAs)
            }.take(MAX_RULES)

        /** The same word, for deciding whether a new fix replaces an old one. */
        fun sameWord(a: String, b: String): Boolean {
            val x = clean(a)
            val y = clean(b)
            return if (isAllCaps(x) || isAllCaps(y)) x == y else x.equals(y, ignoreCase = true)
        }

        /** [rules] with a fix added, replacing an earlier fix for the same word. Newest first. */
        fun withRule(rules: List<PronunciationRule>, word: String, sayAs: String): List<PronunciationRule> {
            val w = clean(word)
            val s = clean(sayAs)
            if (w.isEmpty() || s.isEmpty()) return rules
            return (listOf(PronunciationRule(w, s)) + rules.filterNot { sameWord(it.word, w) }).take(MAX_RULES)
        }

        fun without(rules: List<PronunciationRule>, word: String): List<PronunciationRule> =
            rules.filterNot { sameWord(it.word, word) }

        /** Fixes for one book: its own first, then the ones for all books. A book's fix for a word wins. */
        fun merged(book: List<PronunciationRule>, allBooks: List<PronunciationRule>): PronunciationRules =
            PronunciationRules(book + allBooks.filterNot { g -> book.any { sameWord(it.word, g.word) } })

        /** Words from a line that someone might want to fix: names and longer words, in reading order. */
        fun candidateWords(line: String, limit: Int = 10): List<String> {
            val seen = LinkedHashSet<String>()
            for (m in Regex("[\\p{L}][\\p{L}'’\\-]*[\\p{L}]|[\\p{L}]").findAll(line)) {
                val w = m.value
                val capitalised = w.first().isUpperCase()
                if (w.length >= 6 || (capitalised && w.length >= 3)) {
                    if (seen.none { it.equals(w, ignoreCase = true) }) seen.add(w)
                }
            }
            // names first: they are what voices most often get wrong
            return (seen.filter { it.first().isUpperCase() } + seen.filterNot { it.first().isUpperCase() }).take(limit)
        }
    }
}
