package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** English fork: the pieces behind "Describe a voice". */
class VoiceDesignTest {
    private fun wav(samples: Int, sampleRate: Int = 24000, extraChunk: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le16(v: Int) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array())
        val extra = if (extraChunk) 8 + 6 else 0
        out.write("RIFF".toByteArray()); le32(36 + extra + samples * 2); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1); le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
        if (extraChunk) { out.write("LIST".toByteArray()); le32(5); out.write(ByteArray(6)) }   // odd size plus its pad byte
        out.write("data".toByteArray()); le32(samples * 2); out.write(ByteArray(samples * 2))
        return out.toByteArray()
    }

    @Test
    fun readsLengthFromAWavHeader() {
        val info = WavInfo.read(wav(36_000))
        assertNotNull(info)
        assertEquals(24000, info!!.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(1.5f, info.durationSec, 0.0001f)
        // another chunk before the audio does not confuse it
        assertEquals(2.0f, WavInfo.read(wav(48_000, extraChunk = true))!!.durationSec, 0.0001f)
    }

    @Test
    fun rejectsThingsThatAreNotAudio() {
        assertNull(WavInfo.read(ByteArray(0)))
        assertNull(WavInfo.read("{\"error\":{\"message\":\"nope\"}}".padEnd(80).toByteArray()))
        assertNull(WavInfo.read(wav(0)))
        assertNull(WavInfo.read(wav(1000).copyOf(40)))
    }

    @Test
    fun presetsAreUsable() {
        assertTrue(VoicePresets.all.size >= 4)
        assertEquals(VoicePresets.all.size, VoicePresets.all.map { it.label }.toSet().size)
        for (p in VoicePresets.all) {
            assertTrue(p.label, p.description.length in 40..400)
            assertTrue(p.label, p.gender == "FEMALE" || p.gender == "MALE")
            // the guess from the words agrees with the preset's own label
            assertEquals(p.label, p.gender, VoicePresets.guessGender(p.description))
        }
        assertTrue(VoicePresets.all.any { it.label == "Woman · American" } && VoicePresets.all.any { it.label == "Man · British" })
        assertTrue(VoicePresets.REFERENCE_TEXT.length in 150..320)
    }

    @Test
    fun genderIsGuessedOnlyWhenTheWordsAreClear() {
        assertEquals("FEMALE", VoicePresets.guessGender("A cheerful girl with a squeaky voice"))
        assertEquals("MALE", VoicePresets.guessGender("Gruff old gentleman, Scottish"))
        assertEquals("NEUTRAL", VoicePresets.guessGender("A calm robotic narrator"))
        assertEquals("NEUTRAL", VoicePresets.guessGender("A man and a woman arguing"))
        assertEquals("NEUTRAL", VoicePresets.guessGender("A human voice, romantic and theatrical"))   // "man" inside other words
    }
}
