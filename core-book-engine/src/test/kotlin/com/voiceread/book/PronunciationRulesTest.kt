package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** English fork: pronunciation fixes. */
class PronunciationRulesTest {
    private fun rules(vararg pairs: Pair<String, String>) = PronunciationRules(pairs.map { PronunciationRule(it.first, it.second) })

    @Test
    fun replacesWholeWordsOnly() {
        val r = rules("Ron" to "Rawn")
        assertEquals("Rawn laughed.", r.apply("Ron laughed."))
        assertEquals("Ronald took the iron from Rawn.", r.apply("Ronald took the iron from Ron."))
        assertEquals("“Rawn!” Rawn's owl. Rawn—wait.", r.apply("“Ron!” Ron's owl. Ron—wait."))
        assertEquals("R2Ron and Ron2 stay", r.apply("R2Ron and Ron2 stay"))
    }

    @Test
    fun capitalsDoNotMatterForOrdinaryWords() {
        val r = rules("hermione" to "her-MY-oh-nee")
        assertEquals("her-MY-oh-nee and her-MY-oh-nee and her-MY-oh-nee", r.apply("Hermione and HERMIONE and hermione"))
    }

    @Test
    fun aWordInCapitalsOnlyMatchesInCapitals() {
        val r = rules("US" to "U S", "WHO" to "W H O")
        assertEquals("The U S told us.", r.apply("The US told us."))
        assertEquals("Who called the W H O?", r.apply("Who called the WHO?"))
        // an ordinary rule for the same letters still works beside it
        val both = rules("US" to "U S", "us" to "uss")
        assertEquals("U S and uss and uss", both.apply("US and us and Us"))
    }

    @Test
    fun longerFixesWinAndFixesDoNotChain() {
        val r = rules("Tír" to "Teer", "Tír na nÓg" to "Teer nuh Nohg", "Teer" to "WRONG")
        assertEquals("To Teer nuh Nohg, past Teer.", r.apply("To Tír na nÓg, past Tír."))
        val swap = rules("cat" to "dog", "dog" to "cat")
        assertEquals("dog chases cat", swap.apply("cat chases dog"))
    }

    @Test
    fun oddCharactersAreTakenLiterally() {
        val r = rules("C++" to "C plus plus", "Mr." to "Mister", "$5" to "five dollars", "a.b" to "a dot b")
        assertEquals("I like C plus plus, Mister Fox. It cost five dollars. See a dot b but not axb.", r.apply("I like C++, Mr. Fox. It cost $5. See a.b but not axb."))
        // the replacement is literal too
        assertEquals("pay \$1 \\ now", rules("fee" to "\$1 \\").apply("pay fee now"))
    }

    @Test
    fun noRulesChangesNothing() {
        assertTrue(PronunciationRules.NONE.isEmpty)
        assertEquals("Same text.", PronunciationRules.NONE.apply("Same text."))
        assertTrue(rules("" to "x", "y" to "  ").isEmpty)
    }

    @Test
    fun savingAndLoading() {
        val list = listOf(PronunciationRule("Hermione", "her-MY-oh-nee"), PronunciationRule("Tír na nÓg", "Teer nuh Nohg"))
        assertEquals(list, PronunciationRules.decode(PronunciationRules.encode(list)))
        assertEquals(emptyList<PronunciationRule>(), PronunciationRules.decode(""))
        assertEquals(listOf(PronunciationRule("a b", "c")), PronunciationRules.decode("junk\na\tb\tc\n a b \t c \n\tonly\n"))
        val messy = PronunciationRules.withRule(emptyList(), "Na\tme\n", " say\rit ")
        assertEquals(listOf(PronunciationRule("Na me", "say it")), PronunciationRules.decode(PronunciationRules.encode(messy)))
    }

    @Test
    fun addingReplacesAnEarlierFixForTheSameWord() {
        var list = PronunciationRules.withRule(emptyList(), "Sirius", "SEER-ee-us")
        list = PronunciationRules.withRule(list, "Lupin", "LOO-pin")
        list = PronunciationRules.withRule(list, "sirius", "SIH-ree-us")
        assertEquals(listOf(PronunciationRule("sirius", "SIH-ree-us"), PronunciationRule("Lupin", "LOO-pin")), list)
        assertEquals(listOf(PronunciationRule("sirius", "SIH-ree-us")), PronunciationRules.without(list, "lupin"))
        // "US" and "us" are different words
        assertFalse(PronunciationRules.sameWord("US", "us"))
        assertEquals(2, PronunciationRules.withRule(PronunciationRules.withRule(emptyList(), "US", "U S"), "us", "uss").size)
        assertEquals(list, PronunciationRules.withRule(list, " ", "x"))
    }

    @Test
    fun aBooksOwnFixBeatsTheOneForAllBooks() {
        val merged = PronunciationRules.merged(
            book = listOf(PronunciationRule("Leicester", "LESS-ter-shire")),
            allBooks = listOf(PronunciationRule("leicester", "LESS-ter"), PronunciationRule("Worcester", "WUSS-ter"))
        )
        assertEquals("LESS-ter-shire and WUSS-ter", merged.apply("Leicester and Worcester"))
        assertEquals(2, merged.size)
    }

    @Test
    fun suggestsNamesFromALine() {
        val words = PronunciationRules.candidateWords("“Hermione,” said Ron, “the Wingardium spell is extraordinary, isn't it? Hermione?”")
        assertEquals(listOf("Hermione", "Ron", "Wingardium", "extraordinary"), words)
        assertEquals(emptyList<String>(), PronunciationRules.candidateWords("it was a dim day"))
    }
}
