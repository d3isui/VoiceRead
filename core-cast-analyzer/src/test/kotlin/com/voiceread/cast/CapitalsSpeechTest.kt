package com.voiceread.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Speech printed in capitals with no quotation marks, as some books give one character. The story
 * is written for this test: Dusk speaks that way, everyone else in quotation marks.
 */
class CapitalsSpeechTest {
    private val story = """
        CHAPTER TWO
        THE MORNING WAS cold, and the ferry was late again.
        Mrs. Pell was counting eggs when Dusk came in without opening the door.
        GOOD MORNING, said Dusk.
        “We're closed,” said Mrs. Pell, not looking up.
        I AM AWARE OF THAT, said Dusk. I HAVE COME ABOUT THE CLOCK.
        “It was SO expensive,” said Mrs. Pell. “And it has never once been right.”
        YES.
        “Is that all you have to say?”
        IT IS NOT MY CLOCK, said Dusk, BUT I AM TOLD IT MATTERS.
        Mrs. Pell put down the eggs. “Mr. Hobb,” she called, “there's a gentleman about the clock.”
        “Tell him it's broken,” said Mr. Hobb from the back room.
        HE KNOWS, said Dusk.
        The sign on the door said NO HAWKERS, and Mr. Hobb pointed at it. “Can't you read?” said Mr. Hobb. I CAN READ.
    """.trimIndent()

    private val paragraphs = story.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    private val cast = FastCastScanner.scanChapters(1) { story }.characters
    private val script = FastCastScanner.parseChapterScript(paragraphs, cast, FastCastScanner.MAX_TOP_NAMED)
    private fun spoken() = script.filter { it.isDialogue }
    private fun line(text: String) = script.first { it.text.startsWith(text) }

    @Test
    fun `speech in capitals is speech, by whoever the book says`() {
        for (text in listOf("GOOD MORNING,", "I AM AWARE OF THAT,", "I HAVE COME ABOUT THE CLOCK.", "IT IS NOT MY CLOCK,", "BUT I AM TOLD IT MATTERS.", "HE KNOWS,")) {
            val l = line(text)
            assertTrue(text, l.isDialogue && l.unquoted)
            assertTrue("$text is said by ${DirectorScenes.speakerOf(l)}", DirectorScenes.speakerOf(l) == "Dusk")
        }
    }

    @Test
    fun `capitals with no said go to the one who speaks that way`() {
        for (text in listOf("YES.", "I CAN READ.")) {
            val l = line(text)
            assertTrue(text, l.isDialogue && l.unquoted)
            assertTrue("$text is said by ${DirectorScenes.speakerOf(l)}", DirectorScenes.speakerOf(l) == "Dusk")
        }
    }

    @Test
    fun `a heading, an opening in capitals, a stressed word and a sign are not speech`() {
        assertFalse(line("CHAPTER TWO").isDialogue)
        assertFalse(script.first { it.text.startsWith("THE MORNING WAS cold") }.isDialogue)
        assertTrue(spoken().none { it.text == "SO" })
        assertTrue(spoken().first { it.text.startsWith("It was SO expensive") }.let { !it.unquoted })
        assertTrue(spoken().none { it.text.contains("NO HAWKERS") })
    }

    @Test
    fun `people who speak in quotation marks keep their lines`() {
        assertEquals("Mrs. Pell", DirectorScenes.speakerOf(line("We're closed,")))
        assertEquals("Mr. Hobb", DirectorScenes.speakerOf(line("Tell him it's broken,")))
        assertEquals("Mr. Hobb", DirectorScenes.speakerOf(line("Can't you read?")))
        // nobody is named here: it is Mrs. Pell's turn, never Dusk's, who does not use quotation marks
        assertEquals("Mrs. Pell", DirectorScenes.speakerOf(line("Is that all you have to say?")))
        assertTrue(spoken().filter { !it.unquoted }.none { DirectorScenes.speakerOf(it) == "Dusk" })
    }

    @Test
    fun `whoever speaks in capitals is found as a character and counted`() {
        val dusk = cast.first { it.canonicalName == "Dusk" }
        assertEquals(1, dusk.rankOrder)
        assertEquals(4, dusk.dialogueCount)
    }

    @Test
    fun `the scene the real director is given is cut where its speakers are marked`() {
        val scene = DirectorScenes.capitals.single()
        val people = FastCastScanner.scanChapters(1) { scene.text }.characters
        val lines = FastCastScanner.parseChapterScript(scene.paragraphs, people, FastCastScanner.MAX_TOP_NAMED)
        val quotations = DirectorScenes.quotations(lines)
        assertEquals(quotations.joinToString(" | ") { it.text }, scene.speakers.size, quotations.size)
        // the phone alone already gets the lines in capitals right, with or without a "said"
        quotations.forEachIndexed { i, line -> if (line.unquoted) assertEquals(line.text, "Dusk", scene.speakers[i]) }
        assertEquals(7, quotations.count { it.unquoted && DirectorScenes.speakerOf(it) == "Dusk" })
    }

    @Test
    fun `the director's counts replace the scan's once it has read the book`() {
        val scene = DirectorScenes.capitals.single()
        val people = FastCastScanner.scanChapters(1) { scene.text }.characters
        val lines = FastCastScanner.parseChapterScript(scene.paragraphs, people, FastCastScanner.MAX_TOP_NAMED)
        val labels = lines.filter { it.isDialogue }.map { DirectorLabel(it.lineOrder, PcDirector.textKey(it.text), if (it.unquoted) "Dusk" else "Hester", VoiceGender.NEUTRAL) }
        val update = PcDirector.castUpdate(listOf(labels, labels), people)
        val dusk = people.first { it.canonicalName == "Dusk" }
        assertEquals(2 * lines.count { it.unquoted }, update.counts[dusk.id])
        assertEquals(2, update.chapters[dusk.id])
        assertEquals("Speaks in 2 chapters", PcDirector.summary(2, 14, 2))
        assertEquals("The PC director heard no lines from them", PcDirector.summary(3, 0, 0))
    }

    @Test
    fun `nothing is lost or repeated`() {
        fun letters(s: String) = s.filter { it.isLetterOrDigit() }
        assertEquals(letters(paragraphs.joinToString("")), letters(script.joinToString("") { it.text }))
    }

    @Test
    fun `a book with no such speech is read exactly as before`() {
        val plain = listOf("“Hello,” said Anna.", "Tom worked at NASA. He was VERY proud of it.", "THE END")
        val people = FastCastScanner.scanChapters(1) { plain.joinToString("\n") }.characters
        val lines = FastCastScanner.parseChapterScript(plain, people, FastCastScanner.MAX_TOP_NAMED)
        assertEquals(listOf("Hello,"), lines.filter { it.isDialogue }.map { it.text })
        assertTrue(lines.none { it.unquoted })
    }

    @Test
    fun `one shouted word does not make a chapter of capitals`() {
        val plain = listOf("The door flew open.", "BANG.", "“What was that?” said Anna.", "It was the WIND, said nobody. It was nothing.")
        val people = FastCastScanner.scanChapters(1) { plain.joinToString("\n") }.characters
        assertTrue(FastCastScanner.parseChapterScript(plain, people, FastCastScanner.MAX_TOP_NAMED).none { it.unquoted })
    }
}

fun main() {
    val t = CapitalsSpeechTest()
    val f = CapitalsSpeechTest::class.java.getDeclaredField("script").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    for (l in f.get(t) as List<ScriptLine>) println((if (l.isDialogue) (if (l.unquoted) "CAPS  " else "QUOTE ") else "      ") + DirectorScenes.speakerOf(l).padEnd(16) + l.text)
    val c = CapitalsSpeechTest::class.java.getDeclaredField("cast").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    for (p in c.get(t) as List<CharacterProfile>) println("${p.rankOrder} ${p.canonicalName} ${p.dialogueCount} ${p.gender}")
}
