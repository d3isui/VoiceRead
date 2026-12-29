package com.voiceread.book

/**
 * English fork: words printed IN CAPITALS, as a voice should be asked to say them.
 *
 * A voice model given a sentence in capitals may shout it, stumble, or spell words out ("AM" as
 * "A.M."). Capitals that are a way of printing speech, a heading or a stressed phrase are therefore
 * handed over in ordinary letters. A lone word in capitals inside a sentence is left as it is,
 * because that is usually a set of initials: "the BBC", "NASA".
 */
object SpeechCase {
    private val WORD = Regex("""\S+""")
    private val SENTENCE_END = setOf('.', '!', '?', '…')

    /** Two-letter words that are words; any other pair of capitals on its own is taken for initials. */
    private val SHORT_WORDS = setOf(
        "NO", "OH", "AH", "SO", "GO", "HA", "HM", "ME", "WE", "HE", "IT", "IS", "UP", "MY", "DO", "IF", "OR", "AT", "ON", "IN", "TO",
        "AM", "AN", "AS", "BE", "BY", "OF", "OK", "US", "HI", "YE", "OW", "UH", "UM", "ER", "EH"
    )

    private fun letters(word: String) = word.count { it.isLetter() }
    private fun isCaps(word: String) = word.any { it.isLetter() } && word.none { it.isLowerCase() }

    fun forSpeech(text: String): String {
        if (text.none { it.isUpperCase() }) return text
        val words = WORD.findAll(text).toList()
        val out = StringBuilder(text)
        var i = 0
        while (i < words.size) {
            if (!isCaps(words[i].value)) {
                i++
                continue
            }
            var j = i
            while (j + 1 < words.size && isCaps(words[j + 1].value)) j++
            val count = j - i + 1
            val wholeText = i == 0 && j == words.size - 1
            val single = words[i].value
            val lower = when {
                // a phrase; "I" alone beside one other word ("I AM") still makes a phrase
                count >= 2 -> (i..j).sumOf { letters(words[it].value) } >= 3
                // one word that is the whole of what is said: "YES." but not "TV."
                wholeText -> letters(single) >= 3 || single.filter { it.isLetter() } in SHORT_WORDS
                else -> false
            }
            if (lower) {
                for (k in i..j) {
                    val m = words[k]
                    val before = text.substring(0, m.range.first).trimEnd().lastOrNull()
                    val startsSentence = before == null || before in SENTENCE_END
                    var w = m.value.lowercase()
                    // the word "I", alone or in "I'm", "I'll"
                    val firstLetter = w.indexOfFirst { it.isLetter() }
                    val core = w.filter { it.isLetter() || it == '\'' || it == '’' }
                    if (core == "i" || core.startsWith("i'") || core.startsWith("i’") || startsSentence) {
                        if (firstLetter >= 0) w = w.substring(0, firstLetter) + w[firstLetter].uppercaseChar() + w.substring(firstLetter + 1)
                    }
                    out.replace(m.range.first, m.range.last + 1, w)
                }
            }
            i = j + 1
        }
        return out.toString()
    }
}
