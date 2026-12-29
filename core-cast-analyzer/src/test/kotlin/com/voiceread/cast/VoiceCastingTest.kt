package com.voiceread.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCastingTest {
    private val notes = CastingBook.notes()

    private fun about(name: String) = notes.getValue(name).about.joinToString("\n")

    @Test
    fun `the scanner finds the four people of the test story`() {
        assertEquals(setOf("Aunt Odile", "Tobias", "Captain Marsh", "Wren"), notes.keys)
    }

    @Test
    fun `what the book says about a voice reaches the notes of the right person`() {
        assertTrue(about("Aunt Odile"), "thin and papery" in about("Aunt Odile"))
        assertTrue(about("Aunt Odile"), "white-haired" in about("Aunt Odile"))
        assertTrue(about("Aunt Odile"), "dry whisper of a voice" in about("Aunt Odile"))
        assertTrue(about("Tobias"), "high, piping voice" in about("Tobias"))
        assertTrue(about("Tobias"), "nine years old" in about("Tobias"))
        assertTrue(about("Captain Marsh"), "deep and rolling" in about("Captain Marsh"))
        assertTrue(about("Captain Marsh"), "a broad man of fifty" in about("Captain Marsh"))
        assertTrue(about("Captain Marsh"), "he rumbled" in about("Captain Marsh"))
    }

    @Test
    fun `the second story's people and their voices are found too`() {
        val held = CastingBook.notes(CastingBook.heldOut)
        assertEquals(setOf("Dr. Okafor", "Pim", "Mr. Vane"), held.keys)
        fun about(name: String) = held.getValue(name).about.joinToString("\n")
        assertTrue(about("Dr. Okafor"), "unhurried contralto" in about("Dr. Okafor") && "sixty-two" in about("Dr. Okafor"))
        assertTrue(about("Pim"), "cracked on the second word" in about("Pim") && "fifteen" in about("Pim") && "squeak" in about("Pim"))
        assertTrue(about("Mr. Vane"), "quick, clipped steps" in about("Mr. Vane") && "through his nose" in about("Mr. Vane"))
        assertFalse(about("Pim"), "contralto" in about("Pim"))
        val pim = """{"clues":["His voice cracked on the second word","He was fifteen"],"sex":"m","age":"teenager","pitch":"high","pace":"steady","sound":"cracked","manner":"shy","accent":""}"""
        assertEquals(listOf("His voice cracked on the second word", "He was fifteen"), VoiceCasting.parse(pim, held.getValue("Pim"))!!.clues)
        assertFalse(about("Dr. Okafor"), "through his nose" in about("Dr. Okafor"))
    }

    @Test
    fun `one person's voice is not put in another's notes`() {
        assertFalse(about("Wren"), "papery" in about("Wren"))
        assertFalse(about("Wren"), "piping" in about("Wren"))
        assertFalse(about("Wren"), "past eighty" in about("Wren"))
        assertTrue(about("Aunt Odile"), "past eighty" in about("Aunt Odile"))
        assertFalse(about("Tobias"), "deep and rolling" in about("Tobias"))
        assertFalse(about("Captain Marsh"), "papery" in about("Captain Marsh"))
        assertFalse(about("Aunt Odile"), "piping" in about("Aunt Odile"))
    }

    @Test
    fun `a few of the things a person says are kept`() {
        val wren = notes.getValue("Wren").lines
        assertTrue(wren.toString(), wren.size in 2..5)
        assertTrue(wren.toString(), "The boat was late," in wren || "The boat was late" in wren.joinToString { it.trimEnd(',') })
    }

    @Test
    fun `notes stay within what the director is shown`() {
        val cast = listOf(CharacterProfile("a", 1, "Anna", "", VoiceGender.FEMALE, 0, 0, ""))
        val collector = VoiceCasting.Collector(cast)
        val script = (0 until 400).flatMap { p ->
            listOf(
                ScriptLine(p * 2, p, "Anna spoke in a low voice about thing number $p, at some length, to nobody in particular.", false, FastCastScanner.ID_NARRATOR, "Narrator", "english"),
                ScriptLine(p * 2 + 1, p, "Line $p", true, "a", "Anna", "english")
            )
        }
        collector.add(script)
        val n = collector.notes().getValue("a")
        assertTrue(n.about.size <= VoiceCasting.MAX_NOTES)
        assertTrue(n.about.sumOf { it.length } <= VoiceCasting.MAX_NOTES_CHARS)
        assertTrue(n.about.first().contains("number 0"))
        assertTrue(n.lines.size <= 5)
    }

    @Test
    fun `a short name two people share is not taken for either`() {
        val cast = listOf(
            CharacterProfile("m", 1, "Mrs. Hale", "", VoiceGender.FEMALE, 0, 0, ""),
            CharacterProfile("p", 2, "Mr. Hale", "", VoiceGender.MALE, 0, 0, "")
        )
        val collector = VoiceCasting.Collector(cast)
        collector.add(listOf(ScriptLine(0, 0, "Hale had a voice like a rusty gate.", false, FastCastScanner.ID_NARRATOR, "Narrator", "english")))
        collector.add(listOf(ScriptLine(1, 1, "Mrs. Hale had a soft voice.", false, FastCastScanner.ID_NARRATOR, "Narrator", "english")))
        val n = collector.notes()
        assertEquals(listOf("Mrs. Hale had a soft voice."), n.getValue("m").about)
        assertTrue(n.getValue("p").about.isEmpty())
    }

    @Test
    fun `the question shows the notes and asks about the one character`() {
        val ask = VoiceCasting.ask(notes.getValue("Tobias"))
        assertTrue(ask.user, ask.user.startsWith("CHARACTER: Tobias"))
        assertTrue(ask.user, "piping" in ask.user)
        assertTrue(ask.user.endsWith("How should Tobias's voice sound?"))
        assertTrue(ask.grammar, ask.grammar.startsWith("root ::= \"{\\\"clues\\\":[\""))
        val nobody = VoiceCasting.ask(VoiceCasting.Notes(notes.getValue("Wren").character, emptyList(), emptyList()))
        assertTrue("(the book does not describe them)" in nobody.user)
    }

    private val odile = """{"clues":["thin and papery","white-haired woman","a voice like honey","She was past eighty"],"sex":"m","age":"elderly","pitch":"high","pace":"slow","sound":"Thin, papery, dry.","manner":"sparing with words","accent":"None"}"""

    @Test
    fun `an answer is read, and clues that are not in the book are dropped`() {
        val brief = VoiceCasting.parse(odile, notes.getValue("Aunt Odile"))!!
        assertEquals(listOf("thin and papery", "white-haired woman", "She was past eighty"), brief.clues)
        assertEquals("elderly", brief.age)
        assertEquals("thin, papery, dry", brief.sound)
        assertEquals("", brief.accent)
    }

    @Test
    fun `words of the book that say nothing about a voice are not passed off as clues`() {
        val answer = """{"clues":["started up the hill without waiting","You are late","dry whisper of a voice"],"sex":"f","age":"elderly","pitch":"high","pace":"slow","sound":"thin","manner":"curt","accent":""}"""
        assertEquals(listOf("dry whisper of a voice"), VoiceCasting.parse(answer, notes.getValue("Aunt Odile"))!!.clues)
        val wren = """{"clues":["The ferry put Wren ashore at dusk","Captain Marsh looked Wren over, slowly","I'll watch him"],"sex":"f","age":"twenties","pitch":"medium","pace":"steady","sound":"clear, calm","manner":"direct","accent":""}"""
        assertTrue(VoiceCasting.parse(wren, notes.getValue("Wren"))!!.clues.isEmpty())
    }

    @Test
    fun `the gender the reader set wins over the director's`() {
        val character = notes.getValue("Aunt Odile").character
        val known = VoiceCasting.Notes(character.copy(gender = VoiceGender.FEMALE), notes.getValue("Aunt Odile").about, emptyList())
        assertEquals(VoiceGender.FEMALE, VoiceCasting.parse(odile, known)!!.gender)
        val unknown = VoiceCasting.Notes(character.copy(gender = VoiceGender.NEUTRAL), emptyList(), emptyList())
        assertEquals(VoiceGender.MALE, VoiceCasting.parse(odile, unknown)!!.gender)
    }

    @Test
    fun `something that is not an answer gives nothing`() {
        val n = notes.getValue("Wren")
        assertNull(VoiceCasting.parse("I think she sounds nice.", n))
        assertNull(VoiceCasting.parse("""{"clues":[],"sex":"f","age":"twenties","pitch":"squeaky","pace":"slow","sound":"a","manner":"b","accent":""}""", n))
        assertNotNull(VoiceCasting.parse("""{"clues":[],"sex":"f","age":"unknown","pitch":"medium","pace":"steady","sound":"clear, even","manner":"plain","accent":""}""", n))
    }

    private fun brief(gender: VoiceGender, age: String, accent: String = "", sound: String = "rough, dry", manner: String = "gruff") =
        VoiceBrief(gender, age, "low", "slow", sound, manner, accent, emptyList())

    @Test
    fun `descriptions read like the ready-made ones`() {
        assertEquals(
            "An elderly man with a General American accent. A low-pitched, rough, dry voice. Speaks slowly, gruff.",
            VoiceCasting.describe(brief(VoiceGender.MALE, "elderly"), VoiceCasting.DefaultAccent.AMERICAN)
        )
        assertEquals(
            "A woman in her forties with an Irish accent. A low-pitched, rough, dry voice. Speaks slowly, gruff.",
            VoiceCasting.describe(brief(VoiceGender.FEMALE, "forties", accent = "Irish accent"), VoiceCasting.DefaultAccent.AMERICAN)
        )
        assertEquals(
            "A young boy. A low-pitched voice. Speaks slowly.",
            VoiceCasting.describe(brief(VoiceGender.MALE, "child", sound = "", manner = ""), VoiceCasting.DefaultAccent.OPEN)
        )
        assertEquals(
            "A teenage girl from Yorkshire. A low-pitched, rough, dry voice. Speaks slowly, gruff.",
            VoiceCasting.describe(brief(VoiceGender.FEMALE, "teenager", accent = "from Yorkshire"), VoiceCasting.DefaultAccent.BRITISH)
        )
        assertEquals(
            "An elderly woman. A low-pitched, unhurried, contralto voice. Speaks slowly, gruff.",
            VoiceCasting.describe(brief(VoiceGender.FEMALE, "elderly", sound = "low, unhurried, contralto"), VoiceCasting.DefaultAccent.OPEN)
        )
        assertTrue(VoiceCasting.describe(brief(VoiceGender.NEUTRAL, ""), VoiceCasting.DefaultAccent.BRITISH).startsWith("An adult with a southern English British accent. "))
        assertTrue(VoiceCasting.describe(brief(VoiceGender.NEUTRAL, "thirties"), VoiceCasting.DefaultAccent.OPEN).startsWith("A person in their thirties. "))
    }

    @Test
    fun `only the top named characters are cast`() {
        val cast = CastingBook.scan().first
        assertEquals(0, VoiceCasting.castable(cast, 1).size)
        assertEquals(2, VoiceCasting.castable(cast, 3).size)
        assertEquals(4, VoiceCasting.castable(cast, 30).size)
        assertTrue(VoiceCasting.castable(cast, 30).none { it.id == FastCastScanner.ID_NARRATOR })
    }

    @Test
    fun `a casting sheet survives being written down`() {
        val sheet = listOf(
            CastingEntry("anna", "A woman in her forties.\tLow voice.", listOf("a low voice", "past forty"), "v_1"),
            CastingEntry("dir_tobias", "A young boy.", emptyList(), "")
        )
        val back = VoiceCasting.decode(VoiceCasting.encode(sheet))
        assertEquals(sheet[0].copy(description = "A woman in her forties. Low voice."), back[0])
        assertEquals(sheet[1], back[1])
        assertTrue(VoiceCasting.decode("director\t1\tabc\t1\t1\n").isEmpty())
    }

    @Test
    fun `voices are named for the character and the book`() {
        assertEquals("Anna · The Quiet Orchard", VoiceCasting.voiceName("Anna", "The Quiet Orchard"))
        assertEquals("Anna · A Very Long Title That Go…", VoiceCasting.voiceName("Anna", "A Very Long Title That Goes On And On"))
    }
}

/** Prints what the director would be shown for the test story. */
fun main() {
    for ((_, n) in CastingBook.notes(CastingBook.heldOut)) println(VoiceCasting.ask(n).user + "\n")
    println(VoiceCasting.grammar())
}
