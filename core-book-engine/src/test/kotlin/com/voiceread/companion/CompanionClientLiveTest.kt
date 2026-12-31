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
