package com.voiceread.cast

import com.voiceread.companion.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC director's logic, with a stand-in for the language model. */
class PcDirectorTest {
    private fun castOf(scene: DirectorScenes.Scene): List<CharacterProfile> =
        FastCastScanner.scanChapters(1) { scene.text }.characters

    private fun scriptOf(scene: DirectorScenes.Scene, cast: List<CharacterProfile>): List<ScriptLine> =
        FastCastScanner.parseChapterScript(scene.paragraphs, cast, FastCastScanner.MAX_TOP_NAMED)

    // these tests are about asking: every quotation is asked, none taken as given from the fast scan
    @org.junit.Before
    fun askEverything() {
        PcDirector.takeGiven = false
    }

    @org.junit.After
    fun asUsual() {
        PcDirector.takeGiven = true
    }

    /** A model that always knows: answers each numbered quotation with the scene's true speaker. */
    private fun oracle(
        truth: List<String>,
        seen: MutableList<PcDirector.Request> = ArrayList(),
        genders: Map<String, VoiceGender> = emptyMap()
    ): (PcDirector.Request) -> String {
        var next = 0
        return { request ->
            seen.add(request)
            val names = request.utterances.map { truth[next++] }
            val people = names.distinct().joinToString(",") { name ->
                val g = when (genders[name]) {
                    VoiceGender.MALE -> "m"
                    VoiceGender.FEMALE -> "f"
                    else -> "u"
                }
                """{"name":${MiniJson.quote(name)},"gender":"$g"}"""
            }
            val items = request.utterances.mapIndexed { i, u -> """{"n":${u.number},"name":${MiniJson.quote(names[i])}}""" }.joinToString(",")
            """{"people":[$people],"speakers":[$items]}"""
        }
    }

    @Test
    fun `with a model that is always right every quotation of every scene gets its true speaker`() {
        for (scene in DirectorScenes.scenes + DirectorScenes.heldOut) {
            val cast = castOf(scene)
            val script = scriptOf(scene, cast)
            val quotes = DirectorScenes.quotations(script)
            assertEquals("${scene.name}: the scene's marks and the scanner's quotations line up", scene.speakers.size, quotes.size)

            val direction = PcDirector.directChapter(script, cast, ask = oracle(scene.speakers, genders = scene.genders))
            assertEquals(scene.speakers.size, direction.asked)
            assertEquals(scene.speakers.size, direction.answered)
            // as the app does once a book is read: people the scanner missed join the cast
            val fullCast = cast + PcDirector.castUpdate(listOf(direction.labels), cast).added
            val directed = PcDirector.apply(script, direction.labels, fullCast, FastCastScanner.MAX_TOP_NAMED)
            assertEquals("lines and their text are untouched", script.map { it.lineOrder to it.text }, directed.map { it.lineOrder to it.text })
            DirectorScenes.quotations(directed).forEachIndexed { i, line ->
                val got = DirectorScenes.speakerOf(line)
                assertTrue("${scene.name}, quotation ${i + 1} “${line.text}”: wanted ${scene.speakers[i]}, got $got", scene.matches(got, scene.speakers[i]))
            }
            // every line of a quotation follows its first line
            for (line in directed.filter { it.isDialogue }) {
                val first = DirectorScenes.quotations(directed).last { it.lineOrder <= line.lineOrder }
                assertEquals(first.characterId, line.characterId)
            }
        }
    }

    @Test
    fun `the question shows the cast, numbers each quotation and fixes the shape of the answer`() {
        val scene = DirectorScenes.scenes[3]
        val cast = castOf(scene)
        val seen = ArrayList<PcDirector.Request>()
        PcDirector.directChapter(scriptOf(scene, cast), cast, ask = oracle(scene.speakers, seen))
        assertEquals(1, seen.size)
        val request = seen.single()
        val n = scene.speakers.size
        assertTrue(request.user.contains("NAMES ALREADY KNOWN FROM THIS BOOK"))
        assertTrue(request.system.contains("the person being spoken TO"))
        assertTrue("a character the scanner found is listed", request.user.contains("- Samuel"))
        assertTrue(request.user.contains("PASSAGE\n"))
        for (i in 1..n) assertTrue("number $i is in the passage", request.user.contains("[[$i]] “"))
        assertFalse(request.user.contains("[[${n + 1}]]"))
        assertTrue(request.user.contains("[[1]] “Doctor, you need to see this,” said Samuel, the night porter"))
        assertTrue("the answer's grammar numbers every entry", request.grammar.contains("{\\\"n\\\":$n,\" entry \"]}\""))
        assertTrue(request.grammar.startsWith("root ::= \"{\\\"people\\\":[\" person"))
        assertFalse(request.grammar.contains("\\\"n\\\":${n + 1},"))
        assertTrue(request.maxTokens > 40 * n)
    }

    @Test
    fun `a long chapter is asked in pieces, each told what was worked out before`() {
        val paragraphs = ArrayList<String>()
        val truth = ArrayList<String>()
        paragraphs.add("Anna Reyes and Tobias Hale argued all the way down the hill.")
        for (i in 1..70) {
            val anna = i % 2 == 1
            paragraphs.add(if (i == 1) "“Line one, and I mean it,” said Anna." else if (i == 2) "“Line two,” said Tobias." else "“Line $i, since you ask.”")
            truth.add(if (anna) "Anna Reyes" else "Tobias Hale")
            if (i % 10 == 0) paragraphs.add("They walked on for a while. " + "The road went on and so did the rain. ".repeat(12))
        }
        val text = paragraphs.joinToString("\n")
        val cast = FastCastScanner.scanChapters(1) { text }.characters
        val script = FastCastScanner.parseChapterScript(paragraphs, cast, 30)
        val seen = ArrayList<PcDirector.Request>()
        val direction = PcDirector.directChapter(script, cast, ask = oracle(truth, seen))

        assertTrue("asked in ${seen.size} pieces", seen.size >= 3)
        assertEquals(70, seen.sumOf { it.utterances.size })
        assertEquals(70, direction.answered)
        for (request in seen) {
            assertTrue(request.utterances.size <= PcDirector.MAX_UTTERANCES)
            assertEquals("numbers start again at 1", 1, request.utterances.first().number)
            assertTrue(request.user.length < PcDirector.MAX_PASSAGE_CHARS + PcDirector.CONTEXT_CHARS + 1500)
        }
        assertFalse(seen.first().user.contains("EARLIER IN THIS CHAPTER"))
        val second = seen[1].user
        assertTrue(second.contains("EARLIER IN THIS CHAPTER"))
        assertTrue("earlier lines carry the names already worked out", Regex("""\((Anna Reyes|Tobias Hale):\) “Line \d+""").containsMatchIn(second.substringBefore("PASSAGE\n")))
        // nothing is asked twice and nothing is skipped
        val asked = seen.flatMap { r -> r.utterances.map { it.lines.first().lineOrder } }
        assertEquals(asked.size, asked.toSet().size)
        assertEquals(DirectorScenes.quotations(script).map { it.lineOrder }, asked)
    }

    @Test
    fun `stopping part way keeps what was answered`() {
        val scene = DirectorScenes.scenes[0]
        val cast = castOf(scene)
        var calls = 0
        val direction = PcDirector.directChapter(scriptOf(scene, cast), cast, shouldStop = { calls > 0 }) { request ->
            calls++
            oracle(scene.speakers)(request)
        }
        assertEquals(1, calls)
        assertTrue(direction.answered > 0)
    }

    @Test
    fun `answers that are broken, partial or out of range are read as far as they make sense`() {
        assertTrue(PcDirector.parseAnswer("not json", 3).isEmpty())
        assertTrue(PcDirector.parseAnswer("""{"speakers":"nobody"}""", 3).isEmpty())
        // cut off part way: the entries that are whole still count
        assertEquals(
            mapOf(1 to ("Anna" to VoiceGender.FEMALE), 2 to ("Mr. \"Red\" Hale" to VoiceGender.MALE)),
            PcDirector.parseAnswer("""Here you go: {"speakers":[{"n":1,"name":"Anna","gender":"f"}, { "n" : 2 , "name" : "Mr. \"Red\" Hale" , "gender" : "m" },{"n":3,"name":"Tob""", 3)
        )

        // the grammar's own form, exactly as the model writes it: genders come from the list of people
        val compact = """{"people":[{"name":"Priya","gender":"f"},{"name":"The Guard","gender":"m"}],"speakers":[{"n":1,"name":"Priya"},{"n":2,"name":"the guard"},{"n":3,"name":"Unknown"},{"n":4,"name":"Someone else"}]}"""
        assertEquals(
            listOf("Priya" to VoiceGender.FEMALE, "the guard" to VoiceGender.MALE, "" to VoiceGender.NEUTRAL, "Someone else" to VoiceGender.NEUTRAL),
            PcDirector.parseAnswer(compact, 4).values.toList()
        )
        // ...and the same answer cut off before its end
        assertEquals(
            listOf("Priya" to VoiceGender.FEMALE, "the guard" to VoiceGender.MALE),
            PcDirector.parseAnswer(compact.substringBefore(""",{"n":3"""), 4).values.toList()
        )
        val read = PcDirector.parseAnswer(
            """ {"speakers":[{"n":1,"name":" “Anna Reyes” ","gender":"F"},{"n":1,"name":"Again","gender":"m"},{"n":2,"name":"unknown","gender":"u"},
               {"n":3,"name":"The Narrator","gender":"x"},{"n":9,"name":"Nobody","gender":"m"},{"name":"No number","gender":"m"},{"n":4,"gender":"m"}]} """, 4
        )
        assertEquals(setOf(1, 2, 3), read.keys)
        assertEquals("Anna Reyes" to VoiceGender.FEMALE, read[1])
        assertEquals("" to VoiceGender.NEUTRAL, read[2])
        assertEquals(PcDirector.NARRATOR to VoiceGender.NEUTRAL, read[3])
    }

    private fun named(id: String, rank: Int, name: String, gender: VoiceGender) = CharacterProfile(id, rank, name, "", gender, 1, 1, "")
    private val narrator = CharacterProfile(FastCastScanner.ID_NARRATOR, 0, "Narrator", "", VoiceGender.NEUTRAL, 0, 1, "")
    private fun line(order: Int, text: String, dialogue: Boolean, id: String = FastCastScanner.ID_NARRATOR, name: String = "Narrator") =
        ScriptLine(order, order / 2, text, dialogue, id, name, "en")
    private fun label(order: Int, text: String, speaker: String, gender: VoiceGender = VoiceGender.NEUTRAL) =
        DirectorLabel(order, PcDirector.textKey(text), speaker, gender)

    @Test
    fun `labels follow the Top-X rule, never touch narration, and give way when the words differ`() {
        val cast = listOf(
            narrator,
            named("anna", 1, "Anna Reyes", VoiceGender.FEMALE),
            named("tobias", 2, "Tobias Hale", VoiceGender.MALE),
            named("mrs_whitlow", 3, "Mrs. Whitlow", VoiceGender.FEMALE)
        )
        val script = listOf(
            line(0, "The ferry was late.", false),
            line(1, "Where is it?", true, "tobias", "Tobias Hale"),
            line(2, "Gone.", true),
            line(3, "Come up to the house.", true),
            line(4, "Tickets, please.", true),
            line(5, "Rooms", true, "anna", "Anna Reyes"),
            line(6, "Who knows.", true, "anna", "Anna Reyes"),
            line(7, "Changed words.", true, "anna", "Anna Reyes"),
            line(8, "No idea who.", true)
        )
        val labels = listOf(
            label(0, "The ferry was late.", "Anna Reyes"),
            label(1, "Where is it?", "anna"),                     // a short form, any capitals
            label(2, "Gone.", "Tobias"),
            label(3, "Come up to the house.", "Mrs Whitlow"),     // written without the full stop
            label(4, "Tickets, please.", "the old man", VoiceGender.MALE),
            label(5, "Rooms", PcDirector.NARRATOR),
            label(6, "Who knows.", ""),                           // the director could not tell
            label(7, "Different words.", "Tobias Hale"),          // made for other text
            label(8, "No idea who.", "a voice")                   // no name, no gender
        )
        val all = PcDirector.apply(script, labels, cast, 30)
        assertEquals(listOf("narrator", "anna", "tobias", "mrs_whitlow", FastCastScanner.ID_OTHER_MALE, "narrator", "anna", "anna", FastCastScanner.ID_OTHER_MALE), all.map { it.characterId })
        assertEquals("Other (a voice)", all[8].characterName)
        assertEquals("Other male (the old man)", all[4].characterName)
        assertEquals("Anna Reyes", all[1].characterName)

        // Top-X of 3: the narrator and the first two named characters keep their voices
        val three = PcDirector.apply(script, labels, cast, 3)
        assertEquals(FastCastScanner.ID_OTHER_FEMALE, three[3].characterId)
        assertEquals("Other female (Mrs. Whitlow)", three[3].characterName)
        assertEquals("tobias", three[2].characterId)

        // one voice for everything: nothing to apply
        assertEquals(script, PcDirector.apply(script, labels, cast, 1))
        assertEquals(script, PcDirector.apply(script, emptyList(), cast, 30))
    }

    @Test
    fun `a short name two characters share is not guessed at`() {
        val cast = listOf(narrator, named("mr_reyes", 1, "Mr. Reyes", VoiceGender.MALE), named("mrs_reyes", 2, "Mrs. Reyes", VoiceGender.FEMALE))
        val script = listOf(line(0, "Evening.", true))
        val out = PcDirector.apply(script, listOf(label(0, "Evening.", "Reyes", VoiceGender.MALE)), cast, 30)
        assertEquals(FastCastScanner.ID_OTHER_MALE, out[0].characterId)
        val exact = PcDirector.apply(script, listOf(label(0, "Evening.", "Mrs. Reyes")), cast, 30)
        assertEquals("mrs_reyes", exact[0].characterId)
    }

    @Test
    fun `after a whole book the cast gains who the scanner missed and is ranked by who speaks most`() {
        val cast = listOf(
            narrator,
            named("anna", 1, "Anna Reyes", VoiceGender.FEMALE),
            named("tobias", 2, "Tobias Hale", VoiceGender.MALE),
            named("sam", 3, "Sam", VoiceGender.NEUTRAL),
            named("quiet", 4, "Quentin", VoiceGender.MALE),
            CharacterProfile(FastCastScanner.ID_OTHER_MALE, 998, "Other male", "", VoiceGender.MALE, 0, 1, "")
        )
        fun many(n: Int, speaker: String, g: VoiceGender, from: Int) = (0 until n).map { label(from + it, "x", speaker, g) }
        val chapterOne = many(4, "Tobias", VoiceGender.MALE, 0) + many(2, "Anna Reyes", VoiceGender.FEMALE, 10) + many(5, "Halloran", VoiceGender.MALE, 20) +
            many(3, "Sam", VoiceGender.FEMALE, 30) + many(9, "the guard", VoiceGender.MALE, 40) + many(2, "Bystander", VoiceGender.MALE, 60) +
            many(6, PcDirector.NARRATOR, VoiceGender.NEUTRAL, 70) + many(4, "", VoiceGender.NEUTRAL, 80)
        val chapterTwo = many(3, "Halloran", VoiceGender.MALE, 0) + many(1, "Sam", VoiceGender.FEMALE, 10)
        val update = PcDirector.castUpdate(listOf(chapterOne, chapterTwo), cast)

        assertEquals("only a name heard often enough becomes a character", listOf("Halloran"), update.added.map { it.canonicalName })
        val halloran = update.added.single()
        assertEquals(VoiceGender.MALE, halloran.gender)
        assertEquals(8, halloran.dialogueCount)
        assertEquals(2, halloran.chaptersAppeared)
        assertEquals("dir_halloran", halloran.id)
        // Halloran 8, Tobias 4, Sam 4, Anna 2, Quentin 0 (ties keep the old order)
        assertEquals(mapOf("dir_halloran" to 1, "tobias" to 2, "sam" to 3, "anna" to 4, "quiet" to 5), update.ranks)
        assertEquals(1, halloran.rankOrder)
        assertEquals("a character with no gender gets the one the director heard", mapOf("sam" to VoiceGender.FEMALE), update.genders)
    }

    @Test
    fun `someone the director named in one chapter is on the list it is given for the next`() {
        val scene = DirectorScenes.scenes[1] // the scanner finds none of its three speakers
        val cast = castOf(scene)
        val first = PcDirector.directChapter(scriptOf(scene, cast), cast, ask = oracle(scene.speakers, genders = scene.genders))
        val known = cast + PcDirector.castUpdate(listOf(first.labels), cast).added
        assertEquals(setOf("Halloran", "Tess", "Bram"), known.map { it.canonicalName }.toSet() intersect setOf("Halloran", "Tess", "Bram"))

        val seen = ArrayList<PcDirector.Request>()
        PcDirector.directChapter(scriptOf(scene, cast), known, ask = oracle(scene.speakers, seen, scene.genders))
        val listed = seen.single().user.substringBefore("PASSAGE\n")
        assertTrue(listed.contains("- Halloran, male"))
        assertTrue(listed.contains("- Tess, female"))
        assertTrue(listed.contains("- Bram, male"))
    }

    @Test
    fun `a full cast takes no more characters`() {
        val cast = listOf(narrator) + (1..30).map { named("c$it", it, "Person$it", VoiceGender.MALE) }
        val labels = (0 until 9).map { label(it, "x", "Newcomer", VoiceGender.FEMALE) }
        val update = PcDirector.castUpdate(listOf(labels), cast)
        assertTrue(update.added.isEmpty())
        assertEquals(30, update.ranks.size)
    }

    @Test
    fun `labels survive being written down and read back`() {
        val direction = ChapterDirection(
            "0a1b2c3d",
            listOf(label(3, "Hello.", "Anna Reyes", VoiceGender.FEMALE), label(4, "No.", "", VoiceGender.NEUTRAL), label(9, "Hm.", "the\told man\nagain", VoiceGender.MALE)),
            asked = 5, answered = 3
        )
        val back = PcDirector.decode(PcDirector.encode(direction))
        assertNotNull(back)
        assertEquals("0a1b2c3d", back!!.scriptKey)
        assertEquals(5, back.asked)
        assertEquals(3, back.answered)
        assertEquals(direction.labels.take(2), back.labels.take(2))
        assertEquals("the old man again", back.labels[2].speaker)
        assertNull(PcDirector.decode(""))
        assertNull(PcDirector.decode("something else\n1\t2\t3"))
        assertNull(PcDirector.decode("director\t99\tabc\t1\t1\n"))
    }

    @Test
    fun `the chapter fingerprint changes with the dialogue and not with who speaks it`() {
        val a = listOf(line(0, "Narration.", false), line(1, "Hello.", true))
        val b = listOf(line(0, "Other narration.", false), line(1, "Hello.", true, "anna", "Anna"))
        val c = listOf(line(0, "Narration.", false), line(1, "Hello!", true))
        assertEquals(PcDirector.scriptKey(a), PcDirector.scriptKey(b))
        assertFalse(PcDirector.scriptKey(a) == PcDirector.scriptKey(c))
        assertEquals(8, PcDirector.textKey("anything").length)
    }
}
