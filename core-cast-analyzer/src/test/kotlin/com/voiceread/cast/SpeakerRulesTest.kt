package com.voiceread.cast

import com.voiceread.companion.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules that say who is speaking, each on a few lines written for it, and what the PC director
 * does with the lines the fast scan is sure of.
 */
class SpeakerRulesTest {
    private fun cast(text: String) = FastCastScanner.scanChapters(1) { text }.characters

    private fun script(text: String, cast: List<CharacterProfile> = cast(text)): List<ScriptLine> =
        FastCastScanner.parseChapterScript(text.trim().split('\n').map { it.trim() }.filter { it.isNotEmpty() }, cast, FastCastScanner.MAX_TOP_NAMED)

    private fun who(script: List<ScriptLine>, fragment: String): String =
        DirectorScenes.speakerOf(script.first { it.isDialogue && it.text.contains(fragment) })

    private val faculty = """
“We cannot simply leave it there,” said the Dean.
“We can if nobody looks at it,” said the Bursar.
“That is not how looking works,” said the Dean.
“It has always worked for me,” said the Bursar.
The Dean said, “Fetch a ladder.”
“Fetch it yourself,” said the Senior Tutor, who had only just come in.
"""

    @Test
    fun `someone known by what they are is a character like any other`() {
        val people = cast(faculty)
        val names = people.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }.map { it.canonicalName }
        assertTrue("found $names", names.containsAll(listOf("Dean", "Bursar")))
        val lines = script(faculty, people)
        assertEquals("Dean", who(lines, "cannot simply"))
        assertEquals("Bursar", who(lines, "nobody looks"))
        assertEquals("Dean", who(lines, "Fetch a ladder"))
        // said once, by someone in no list: still not the narrator
        assertEquals("Senior Tutor", who(lines, "Fetch it yourself"))
        assertTrue(lines.first { it.text.contains("Fetch it yourself") }.characterId != FastCastScanner.ID_NARRATOR)
    }

    @Test
    fun `the teller of the story speaks in the narrator's voice and takes turns like anyone`() {
        val lines = script(
            """
“You're late,” said Corinne.
“The bridge was up,” I said.
“It is always up when you are late.”
“That is how bridges work.”
"""
        )
        assertEquals("Corinne", who(lines, "You're late"))
        assertEquals(PcDirector.NARRATOR, who(lines, "The bridge was up"))
        assertEquals("Corinne", who(lines, "always up"))
        assertEquals(PcDirector.NARRATOR, who(lines, "how bridges work"))
    }

    @Test
    fun `two people in one paragraph each keep their own words`() {
        val lines = script("“I only meant,” Odile began, but Bertrand cut in, “You always only mean.”\n“Enough,” said Odile.")
        assertEquals("Odile", who(lines, "I only meant"))
        assertEquals("Bertrand", who(lines, "always only mean"))
    }

    @Test
    fun `a person called by name is the one spoken to, and answers next`() {
        val lines = script(
            """
“Is the boat ready?” asked Henrik.
“Nearly,” said Solveig.
Rain had started again over the harbour, and the gulls had gone quiet.
“Solveig, you said that an hour ago.”
“And it was true an hour ago.”
“Then come and look at the mast, Henrik,” she said.
"""
        )
        assertEquals("Henrik", who(lines, "an hour ago.”".dropLast(1).substringBefore("an hour ago") + "you said"))
        assertEquals("Solveig", who(lines, "it was true"))
        assertEquals("Solveig", who(lines, "look at the mast"))
    }

    @Test
    fun `she said, between two women, is the one whose turn it is`() {
        val lines = script(
            """
“You moved the chairs,” said Ottilie.
“They were in the way,” said Margit.
“They were where I put them,” she said.
“Which was in the way,” she answered.
"""
        )
        assertEquals("Ottilie", who(lines, "where I put them"))
        assertEquals("Margit", who(lines, "Which was in the way"))
    }

    @Test
    fun `a speech that runs over several paragraphs stays with its speaker`() {
        val lines = script(
            """
“Sit down,” said Anselm.
“I would rather stand,” said Petra.
“Then stand and listen. It began the winter the river froze.
“We were nine in that house, and one stove.
“Nobody spoke of it afterwards.”
“And now you are speaking of it,” said Petra.
"""
        )
        assertEquals("Anselm", who(lines, "river froze"))
        assertEquals("Anselm", who(lines, "nine in that house"))
        assertEquals("Anselm", who(lines, "Nobody spoke"))
        assertEquals("Petra", who(lines, "now you are speaking"))
    }

    @Test
    fun `a sign is read by the narrator, a described person is not`() {
        val lines = script(
            """
The board by the gate said “Closed until spring” in letters a foot high.
“You'll want the other entrance,” said the gardener.
“There's another entrance?” said Lotte.
“Round the back,” replied the other.
"""
        )
        assertEquals(PcDirector.NARRATOR, who(lines, "Closed until spring"))
        assertEquals("the gardener", who(lines, "other entrance,"))
        assertEquals("Lotte", who(lines, "another entrance?"))
        // "the other" is whoever she was talking to
        assertEquals("the gardener", who(lines, "Round the back"))
    }

    // ------------------------------------------------------------------ the director and what is given

    private val kitchen = """
“Who left the gate open?” said Mrs. Arkwright.
“Not me.”
“Nor me,” said Denny.
“Well, somebody did, Wilf.”
“It was open when I came,” Wilf said.
"""

    @org.junit.After
    fun asUsual() {
        PcDirector.takeGiven = false
    }

    @Test
    fun `asked to, the director leaves alone the lines the fast scan is sure of`() {
        PcDirector.takeGiven = true
        val people = cast(kitchen)
        val lines = script(kitchen, people)
        val seen = ArrayList<PcDirector.Request>()
        val direction = PcDirector.directChapter(lines, people) { request ->
            seen.add(request)
            // "Not me." is Wilf; for the line that calls Wilf by name, a wrong answer: Wilf himself
            val items = request.utterances.joinToString(",") { """{"n":${it.number},"name":"Wilf"}""" }
            """{"people":[{"name":"Wilf","gender":"m"}],"speakers":[$items]}"""
        }
        assertEquals(1, seen.size)
        assertEquals("only the two lines with no “said” beside them are asked", 2, direction.asked)
        val passage = seen[0].user.substringAfter("PASSAGE")
        assertTrue(passage, passage.contains("(Mrs. Arkwright:) “Who left the gate open?”"))
        assertTrue(passage, passage.contains("[[1]] “Not me.”"))
        assertTrue(passage, passage.contains("(Denny:) “Nor me,”"))
        assertFalse(passage.contains("[[0]]"))

        val byText = direction.labels.associate { l -> lines.first { it.lineOrder == l.lineOrder }.text to l.speaker }
        assertEquals("Mrs. Arkwright", byText["Who left the gate open?"])
        assertEquals("Wilf", byText["Not me."])
        assertEquals("Denny", byText["Nor me,"])
        assertEquals("Wilf", byText["It was open when I came,"])
        // Wilf is called by name in this one, so he is not saying it: the answer is dropped
        assertEquals("", byText["Well, somebody did, Wilf."])
        val directed = PcDirector.apply(lines, direction.labels, people, FastCastScanner.MAX_TOP_NAMED)
        assertEquals(who(lines, "somebody did"), who(directed, "somebody did"))
    }

    @Test
    fun `as it comes, the director is asked about every line, and an answer naming the person spoken to is dropped`() {
        val people = cast(kitchen)
        val lines = script(kitchen, people)
        val direction = PcDirector.directChapter(lines, people) { request ->
            val items = request.utterances.joinToString(",") { """{"n":${it.number},"name":"Wilf"}""" }
            """{"people":[{"name":"Wilf","gender":"m"}],"speakers":[$items]}"""
        }
        assertEquals(5, direction.asked)
        val byText = direction.labels.associate { l -> lines.first { it.lineOrder == l.lineOrder }.text to l.speaker }
        assertEquals("Wilf", byText["Who left the gate open?"])
        assertEquals("", byText["Well, somebody did, Wilf."])
    }

    @Test
    fun `being called by name is told apart from being talked about`() {
        assertTrue(PcDirector.calledByName("No, Anna.", listOf("Anna")))
        assertTrue(PcDirector.calledByName("Anna, come here", listOf("Anna Reyes", "Anna")))
        assertTrue(PcDirector.calledByName("Anna!", listOf("Anna")))
        assertFalse(PcDirector.calledByName("Anna is not coming.", listOf("Anna")))
        assertFalse(PcDirector.calledByName("I saw Anna.", listOf("Anna")))
        assertFalse(PcDirector.calledByName("Annabel, come here", listOf("Anna")))
    }

    @Test
    fun `the Dean and Dean are one person to the director, and a new one can join the cast`() {
        val people = cast(faculty)
        val lines = script(faculty, people)
        val dean = people.first { it.canonicalName == "Dean" }
        val labels = lines.filter { it.isDialogue }.map { DirectorLabel(it.lineOrder, PcDirector.textKey(it.text), "the Dean", VoiceGender.MALE) }
        assertTrue(PcDirector.apply(lines, labels, people, FastCastScanner.MAX_TOP_NAMED).filter { it.isDialogue }.all { it.characterId == dean.id })

        val unknown = lines.filter { it.isDialogue }.map { DirectorLabel(it.lineOrder, PcDirector.textKey(it.text), "the Librarian", VoiceGender.MALE) }
        val update = PcDirector.castUpdate(listOf(unknown), people)
        assertEquals(listOf("Librarian"), update.added.map { it.canonicalName })
        assertEquals(MiniJson.quote("x"), "\"x\"")
    }
}
