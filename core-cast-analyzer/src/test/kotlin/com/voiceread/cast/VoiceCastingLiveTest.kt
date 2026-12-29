package com.voiceread.cast

import com.voiceread.companion.CompanionClient
import com.voiceread.companion.VoicePresets
import com.voiceread.companion.WavInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Asks the real PC director how the people of two short stories should sound, and has the real
 * voice-design model make one of the voices. Runs only when a companion with both is up:
 *   VOICEREAD_COMPANION_ADDRESS=127.0.0.1:8765 VOICEREAD_COMPANION_CODE=... VOICEREAD_COMPANION_DIRECTOR=1 VOICEREAD_COMPANION_DESIGN=1
 *
 * The first story is the one the director's instructions were written against. The second is never
 * used for that; what the director says about it is printed as it comes.
 */
class VoiceCastingLiveTest {
    private fun client(): CompanionClient {
        val address = System.getenv("VOICEREAD_COMPANION_ADDRESS")
        assumeTrue("needs a running companion with the director", !address.isNullOrBlank() && System.getenv("VOICEREAD_COMPANION_DIRECTOR") == "1")
        return CompanionClient(address!!, System.getenv("VOICEREAD_COMPANION_CODE").orEmpty())
    }

    private fun cast(client: CompanionClient, story: List<String>, label: String): Map<String, Pair<VoiceBrief?, String>> {
        val out = LinkedHashMap<String, Pair<VoiceBrief?, String>>()
        for ((name, notes) in CastingBook.notes(story)) {
            val ask = VoiceCasting.ask(notes)
            val t0 = System.nanoTime()
            val answer = client.direct(ask.system, ask.user, ask.grammar, ask.maxTokens)
            val seconds = (System.nanoTime() - t0) / 1_000_000_000
            val brief = VoiceCasting.parse(answer, notes)
            println("    voice casting $label, $name, the director's answer in $seconds s: $answer")
            if (brief != null) {
                println("    voice casting $label, $name, clues found in the book: ${brief.clues}")
                println("    voice casting $label, $name, description: ${VoiceCasting.describe(brief, VoiceCasting.DefaultAccent.AMERICAN)}")
            }
            out[name] = brief to answer
        }
        return out
    }

    @Test
    fun `the real director hears in the book how each person sounds`() {
        val client = client()
        assertTrue("the companion lists the director", client.canDirect())

        val tuned = cast(client, CastingBook.chapters, "story")
        for ((name, result) in tuned) assertNotNull("an answer that can be read for $name: ${result.second}", result.first)
        val odile = tuned.getValue("Aunt Odile").first!!
        val tobias = tuned.getValue("Tobias").first!!
        val marsh = tuned.getValue("Captain Marsh").first!!
        val wren = tuned.getValue("Wren").first!!
        assertEquals("Aunt Odile is past eighty", "elderly", odile.age)
        assertEquals("Tobias is nine", "child", tobias.age)
        assertTrue("Captain Marsh is a man of fifty, heard as ${marsh.age}", marsh.age in listOf("forties", "fifties", "sixties"))
        assertEquals("Captain Marsh's voice is deep", "low", marsh.pitch)
        assertEquals("Tobias's voice is high and piping", "high", tobias.pitch)
        for ((name, brief) in listOf("Aunt Odile" to odile, "Tobias" to tobias, "Captain Marsh" to marsh)) {
            assertTrue("$name is described in the book, and the director should point at the words", brief.clues.isNotEmpty())
        }
        // the story names no accent, and says nothing about how Wren sounds
        for ((name, result) in tuned) assertEquals("no accent is named for $name", "", result.first!!.accent)
        assertTrue("nothing in the book says how Wren sounds: ${wren.clues}", wren.clues.size <= 1)

        // not tuned on: reported, and only required to be answers
        val fresh = cast(client, CastingBook.heldOut, "held out")
        for ((name, result) in fresh) assertNotNull("an answer that can be read for $name: ${result.second}", result.first)
        val right = listOf(
            fresh.getValue("Dr. Okafor").first!!.age == "sixties",
            fresh.getValue("Dr. Okafor").first!!.pitch == "low",
            fresh.getValue("Dr. Okafor").first!!.accent.contains("Lagos", ignoreCase = true) || fresh.getValue("Dr. Okafor").first!!.accent.contains("Nigeria", ignoreCase = true),
            fresh.getValue("Pim").first!!.age == "teenager",
            fresh.getValue("Mr. Vane").first!!.age == "thirties",
            fresh.getValue("Mr. Vane").first!!.pace == "quick",
            fresh.getValue("Pim").first!!.accent.isEmpty() && fresh.getValue("Mr. Vane").first!!.accent.isEmpty()
        )
        println("    voice casting held out, total: ${right.count { it }} of ${right.size} points right $right")
    }

    @Test
    fun `the PC makes a voice from the director's description`() {
        val client = client()
        assumeTrue("needs the voice-design model", System.getenv("VOICEREAD_COMPANION_DESIGN") == "1")
        assertTrue("the companion lists the voice-design model", client.canDesignVoices())
        val notes = CastingBook.notes(CastingBook.chapters).getValue("Captain Marsh")
        val ask = VoiceCasting.ask(notes)
        val brief = VoiceCasting.parse(client.direct(ask.system, ask.user, ask.grammar, ask.maxTokens), notes)!!
        val description = VoiceCasting.describe(brief, VoiceCasting.DefaultAccent.AMERICAN)
        val t0 = System.nanoTime()
        val wav = client.designVoice(description, VoicePresets.REFERENCE_TEXT)
        val seconds = (System.nanoTime() - t0) / 1_000_000_000
        val info = WavInfo.read(wav)
        println("    voice casting, a voice for Captain Marsh from “$description”: ${wav.size} bytes, ${info?.durationSec} s of sound, made in $seconds s")
        assertNotNull(info)
        assertTrue("the clip is long enough to clone from: ${info!!.durationSec} s", info.durationSec >= 4f)
    }
}
