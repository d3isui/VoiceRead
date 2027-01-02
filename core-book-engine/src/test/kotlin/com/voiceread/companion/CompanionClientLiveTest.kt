package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * English fork: runs the phone's client against a real PC companion. Skipped unless these are set:
 *   VOICEREAD_COMPANION_ADDRESS  for example 127.0.0.1:8765
 *   VOICEREAD_COMPANION_CODE     the pairing code
 *   VOICEREAD_COMPANION_WAV      a 24 kHz speech clip to clone from
 *   VOICEREAD_COMPANION_DESIGN   "1" when the server was started with the voice-design model (optional)
 * The companion build workflow sets them after starting the server it has just built.
 */
class CompanionClientLiveTest {
    private val address = System.getenv("VOICEREAD_COMPANION_ADDRESS")
    private val code = System.getenv("VOICEREAD_COMPANION_CODE")
    private val wav = System.getenv("VOICEREAD_COMPANION_WAV")

    @Test
    fun pairsUploadsAVoiceAndStreamsSpeech() {
        assumeTrue(!address.isNullOrBlank() && !code.isNullOrBlank() && !wav.isNullOrBlank())
        val clip = File(wav!!)
        assertTrue("reference clip missing: $clip", clip.isFile)

        val client = CompanionClient(address!!, code!!)
        assertTrue(client.isReachable())
        assertTrue(client.modelId().isNotBlank())

        // a wrong pairing code is turned away with a message the app can show
        val wrong = runCatching { CompanionClient(address, "WRONG-CODE").modelId() }.exceptionOrNull()
        assertTrue("got: $wrong", wrong is CompanionClient.CompanionException && wrong.message!!.contains("pairing code"))

        // a voice the server has never seen asks the caller to upload it
        val unknown = runCatching { client.synthesize("Hello.", "vr_never_registered", "english", 60, 1.25f) { true } }.exceptionOrNull()
        assertTrue("got: $unknown", unknown is CompanionClient.UnknownVoiceException)

        val name = CompanionClient.voiceName(clip.absolutePath, clip.length(), clip.lastModified(), "")
        client.registerVoice(name, clip.readBytes(), "")

        var samples = 0L
        var chunks = 0
        var peak = 0f
        val status = client.synthesize("The ferry was late again, and nobody was surprised.", name, "english", 200, 1.25f) { pcm ->
            chunks++
            samples += pcm.size
            for (v in pcm) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
            true
        }
        println("live synthesis: status=$status samples=$samples (${samples / 24000.0} s) chunks=$chunks peak=$peak")
        assertEquals(0, status)
        assertTrue("less than one second of audio: $samples samples", samples > 24_000)
        assertTrue("audio is silent", peak > 0.02f)

        // stopping part way reports "cancelled" and leaves the client usable
        var got = 0L
        val stopped = client.synthesize("This sentence is long enough that stopping it early leaves audio unsent.", name, "english", 300, 1.25f) { pcm ->
            got += pcm.size
            false
        }
        assertEquals(CompanionClient.STATUS_CANCELLED, stopped)
        assertTrue(client.isReachable())

        // the expression setting reaches the PC: calm, natural and dramatic all read the sentence through
        val lengths = listOf(0, 50, 100).associateWith { level ->
            var n = 0L
            val st = client.synthesize(
                "The ferry was late again, and nobody was surprised.", name, "english", 200, 1.25f,
                com.voiceread.book.Expression.temperature(level)
            ) { pcm ->
                n += pcm.size
                true
            }
            assertEquals("expression $level", 0, st)
            n
        }
        println("live expression: " + lengths.entries.joinToString { "${it.key} gives ${it.value / 24000.0} s" })
        for ((level, n) in lengths) assertTrue("expression $level gave ${n / 24000.0} s", n in 24_000L..24_000L * 12)
    }

    /**
     * Very short lines, with the real engine: how long each comes out when the voice is cloned from
     * a clip and its words (the way that ended one word lines at once on a phone) and from the clip
     * alone, each with and without the shortest-length guard. Mostly a measurement, printed for the
     * build log; what is required is that with the guard no line is shorter than its floor.
     */
    @Test
    fun shortLinesAreSpoken() {
        assumeTrue(!address.isNullOrBlank() && !code.isNullOrBlank() && !wav.isNullOrBlank())
        val clip = File(wav!!)
        val client = CompanionClient(address!!, code!!)
        // the build makes this clip itself, so its words are known
        val words = "The ferry was late again, and nobody on the island was surprised."
        val withWords = CompanionClient.voiceName(clip.absolutePath, clip.length(), clip.lastModified(), words)
        val clipOnly = CompanionClient.voiceName(clip.absolutePath, clip.length(), clip.lastModified(), "")
        client.registerVoice(withWords, clip.readBytes(), words)
        client.registerVoice(clipOnly, clip.readBytes(), "")

        fun seconds(text: String, voice: String, penalty: Float, guard: Boolean): Double {
            var samples = 0L
            val status = client.synthesize(text, voice, "english", 240, penalty, minNewTokens = if (guard) -1 else 0) { pcm -> samples += pcm.size; true }
            assertEquals(0, status)
            return samples / 24000.0
        }
        // the PC's rule (min-frames.h): 0.4 frames for each letter or digit, 3 at least, 80 ms a frame
        fun floor(text: String): Double = maxOf(3, (text.count { it.isLetterOrDigit() } * 2 + 4) / 5) * 0.08

        val texts = listOf("No.", "What?", "Gideon!", "I know.", "Not a chance.", "She said nothing at all.", "He shrugged, and went back to his newspaper.")
        var shortWithoutGuard = 0
        for (text in texts) {
            val wordsBare = seconds(text, withWords, 1.5f, guard = false)
            val wordsGuard = seconds(text, withWords, 1.5f, guard = true)
            val clipBare = seconds(text, clipOnly, 1.25f, guard = false)
            val clipGuard = seconds(text, clipOnly, 1.25f, guard = true)
            if (wordsBare < floor(text) - 0.01) shortWithoutGuard++
            println(
                "short lines: \"$text\" floor ${"%.2f".format(floor(text))} s | clip and words: ${"%.2f".format(wordsBare)} s bare, " +
                    "${"%.2f".format(wordsGuard)} s guarded | clip alone: ${"%.2f".format(clipBare)} s bare, ${"%.2f".format(clipGuard)} s guarded"
            )
            assertTrue("\"$text\" came out at $wordsGuard s with the guard", wordsGuard >= floor(text) - 0.01)
            assertTrue("\"$text\" came out at $clipGuard s with the guard", clipGuard >= floor(text) - 0.01)
        }
        println("short lines: $shortWithoutGuard of ${texts.size} were under their floor without the guard (clip and words)")
    }

    /**
     * "Hand the book to the PC" end to end, with the real engine: the lines are handed over, the PC
     * makes them with nobody asking for them one by one, and they are collected afterwards.
     */
    @Test
    fun handsOverLinesAndCollectsThemLater() {
        assumeTrue(!address.isNullOrBlank() && !code.isNullOrBlank() && !wav.isNullOrBlank())
        val clip = File(wav!!)
        val client = CompanionClient(address!!, code!!)
        val voice = CompanionClient.voiceName(clip.absolutePath, clip.length(), clip.lastModified(), "")
        val texts = listOf(
            "The ferry was late again, and nobody was surprised.",
            "\"Is it always like this?\" she asked.",
            "He shrugged, and went back to his newspaper."
        )
        fun line(text: String) = CompanionClient.JobLine(text, voice, "english", 200, 1.25f, com.voiceread.book.Expression.temperature(50))

        val job = client.createJob("Live test book")
        // a job is only reached with the pairing code, like everything else
        val wrong = runCatching { CompanionClient(address, "WRONG-CODE").jobStatus(job) }.exceptionOrNull()
        assertTrue("got: $wrong", wrong is CompanionClient.CompanionException && wrong.message!!.contains("pairing code"))

        client.addJobVoice(job, voice, clip.readBytes(), "")
        assertEquals(2, client.addJobLines(job, 0, texts.take(2).map(::line), last = false).total)
        assertEquals("the same batch sent twice is taken once", 2, client.addJobLines(job, 0, texts.take(2).map(::line), last = false).total)
        val sealed = client.addJobLines(job, 2, texts.drop(2).map(::line), last = true)
        assertTrue(sealed.sealed && sealed.total == 3)

        // someone listening while the book is being made is still served
        var live = 0L
        assertEquals(0, client.synthesize("A line read while the book is being made.", voice, "english", 200, 1.25f) { pcm -> live += pcm.size; true })
        assertTrue(live > 12_000)

        val deadline = System.currentTimeMillis() + 10 * 60 * 1000L
        var status = client.jobStatus(job)
        while (!status.finished && status.state != "stopped" && System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            status = client.jobStatus(job)
        }
        assertTrue("the job ended as ${status.state}: ${status.problem}", status.finished)
        assertEquals(3, status.made)
        assertEquals(0, status.failed)

        val seconds = HashMap<Int, Double>()
        var from = 0
        while (true) {
            val came = client.jobAudio(job, from) { index, pcm ->
                assertTrue("line $index came without sound", pcm != null && pcm.any { kotlin.math.abs(it) > 0.02f })
                seconds[index] = pcm!!.size / 24000.0
            }
            if (came == 0) break
            from += came
        }
        println("live book job: " + seconds.toSortedMap().entries.joinToString { "line ${it.key} is ${"%.2f".format(it.value)} s" })
        assertEquals(setOf(0, 1, 2), seconds.keys)
        for ((index, s) in seconds) assertTrue("line $index is $s s", s in 0.8..15.0)

        client.deleteJob(job)
        assertTrue(runCatching { client.jobStatus(job) }.exceptionOrNull() is CompanionClient.UnknownJobException)
    }

    /** "Describe a voice" end to end: the PC invents a voice, and that clip then works as a cloned voice. */
    @Test
    fun designsAVoiceFromADescriptionAndThenClonesIt() {
        assumeTrue(!address.isNullOrBlank() && !code.isNullOrBlank())
        assumeTrue(System.getenv("VOICEREAD_COMPANION_DESIGN") == "1")
        val client = CompanionClient(address!!, code!!)
        assertTrue("models: " + client.models(), client.canDesignVoices())

        val preset = VoicePresets.all.first { it.label == "Man · British" }
        val started = System.currentTimeMillis()
        val wav = client.designVoice(preset.description, VoicePresets.REFERENCE_TEXT)
        val info = WavInfo.read(wav)!!
        println("voice design: ${info.durationSec} s of audio at ${info.sampleRate} Hz in ${(System.currentTimeMillis() - started) / 1000} s")
        assertEquals(24000, info.sampleRate)
        assertEquals(1, info.channels)
        assertTrue("clip is ${info.durationSec} s", info.durationSec in 5f..40f)

        // the designed clip, with its known words, is an ordinary reference clip for cloning
        val name = "vr_designed_test"
        client.registerVoice(name, wav, VoicePresets.REFERENCE_TEXT)
        var samples = 0L
        val status = client.synthesize("And that is how the new voice sounds.", name, "english", 120, 1.5f) { pcm ->
            samples += pcm.size
            true
        }
        println("cloned from the designed voice: status=$status samples=$samples")
        assertEquals(0, status)
        assertTrue(samples > 12_000)

        // an empty description is refused before anything is sent
        val refused = runCatching { client.designVoice("  ", "Hello.") }.exceptionOrNull()
        assertTrue(refused is CompanionClient.CompanionException)
    }
}
