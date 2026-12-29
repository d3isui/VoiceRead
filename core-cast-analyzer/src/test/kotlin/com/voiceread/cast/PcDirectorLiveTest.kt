package com.voiceread.cast

import com.voiceread.companion.CompanionClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Measures the real PC director against the fast scanner on scenes with known speakers.
 * Runs only when a companion with the director is up:
 *   VOICEREAD_COMPANION_ADDRESS=127.0.0.1:8765 VOICEREAD_COMPANION_CODE=... VOICEREAD_COMPANION_DIRECTOR=1
 *
 * The scenes are few and written for the purpose, so the numbers show whether the director helps on
 * the hard cases, not how it does on books in general.
 */
class PcDirectorLiveTest {
    private fun fastScript(scene: DirectorScenes.Scene): Pair<List<CharacterProfile>, List<ScriptLine>> {
        val cast = FastCastScanner.scanChapters(1) { scene.text }.characters
        return cast to FastCastScanner.parseChapterScript(scene.paragraphs, cast, FastCastScanner.MAX_TOP_NAMED)
    }

    @Test
    fun `the fast scanner's score on the test scenes`() {
        var right = 0
        var total = 0
        for (scene in DirectorScenes.scenes) {
            val (_, script) = fastScript(scene)
            assertEquals(scene.speakers.size, DirectorScenes.quotations(script).size)
            val ok = DirectorScenes.score(scene, script)
            println("    director scenes, fast scan: $ok/${scene.speakers.size} on “${scene.name}”")
            right += ok
            total += scene.speakers.size
        }
        println("    director scenes, fast scan total: $right/$total")
        assertTrue(total > 50)
    }

    @Test
    fun `the real director names more speakers correctly than the fast scanner`() {
        val address = System.getenv("VOICEREAD_COMPANION_ADDRESS")
        assumeTrue("needs a running companion with the director", !address.isNullOrBlank() && System.getenv("VOICEREAD_COMPANION_DIRECTOR") == "1")
        val client = CompanionClient(address!!, System.getenv("VOICEREAD_COMPANION_CODE").orEmpty())
        assertTrue("the companion lists the director", client.canDirect())

        class Tally(var fast: Int = 0, var director: Int = 0, var total: Int = 0, var answered: Int = 0)

        fun run(scenes: List<DirectorScenes.Scene>, label: String): Tally {
            val tally = Tally()
            val started = System.nanoTime()
            for (scene in scenes) {
                val (cast, script) = fastScript(scene)
                val t0 = System.nanoTime()
                val direction = PcDirector.directChapter(script, cast) { request ->
                    client.direct(request.system, request.user, request.grammar, request.maxTokens)
                }
                val seconds = (System.nanoTime() - t0) / 1_000_000_000
                val fullCast = cast + PcDirector.castUpdate(listOf(direction.labels), cast).added
                val directed = PcDirector.apply(script, direction.labels, fullCast, FastCastScanner.MAX_TOP_NAMED)
                val fast = DirectorScenes.score(scene, script)
                val director = DirectorScenes.score(scene, directed)
                println("    $label, “${scene.name}”: fast scan $fast/${scene.speakers.size}, director $director/${scene.speakers.size} in $seconds s")
                val words = direction.labels.associate { it.lineOrder to it.speaker.ifEmpty { "(could not tell)" } }
                DirectorScenes.quotations(directed).forEachIndexed { i, line ->
                    val got = DirectorScenes.speakerOf(line)
                    if (!scene.matches(got, scene.speakers[i])) {
                        println("        $label, missed: “${line.text.take(44)}” is ${scene.speakers[i]}, heard as $got; the director's word: ${words[line.lineOrder] ?: "(no answer)"}")
                    }
                }
                tally.fast += fast
                tally.director += director
                tally.total += scene.speakers.size
                tally.answered += direction.answered
            }
            val seconds = (System.nanoTime() - started) / 1_000_000_000
            println("    $label, total: fast scan ${tally.fast}/${tally.total}, director ${tally.director}/${tally.total} (answered ${tally.answered} of ${tally.total}) in $seconds s")
            return tally
        }

        // the scenes the instructions were tuned on: the director must clearly beat the scanner here
        val tuned = run(DirectorScenes.scenes, "director scenes")
        val fastRight = tuned.fast
        val directorRight = tuned.director
        val total = tuned.total
        val answered = tuned.answered
        // scenes it was never tuned on: reported as they come, with no pass mark
        val fresh = run(DirectorScenes.heldOut, "director scenes held out")
        // speech in capitals without quotation marks: also reported as it comes
        val capitals = run(DirectorScenes.capitals, "director scenes in capitals")
        assertEquals("the director answered every line in capitals", capitals.total, capitals.answered)
        assertEquals("the director answered every held-out quotation", fresh.total, fresh.answered)
        assertEquals("the director answered every quotation", total, answered)
        assertTrue("the director ($directorRight) should beat the fast scanner ($fastRight)", directorRight > fastRight)
        assertTrue("the director should get at least three in four right, got $directorRight/$total", directorRight * 4 >= total * 3)
    }
}
