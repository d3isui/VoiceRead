package com.voiceread.tts

/**
 * English fork: compresses cached speech with Opus (about a twelfth of the size of WAV).
 *
 * A compressed line is a small ".vro" file. Decoding gives back exactly as many samples as were
 * encoded, in the same position, so lines still join cleanly. If the native library cannot be
 * loaded, or fails its own check on this device, [available] is false and callers keep using WAV:
 * the worst case is no saving, never broken audio.
 */
object OpusCodec {
    const val EXTENSION = "vro"

    /** Enough for clean 24 kHz speech; the real average is lower because pauses cost little. */
    const val BITRATE = 40_000

    private const val HEADER_BYTES = 20

    val available: Boolean by lazy {
        try {
            System.loadLibrary("voiceread_opus")
            selfTest()
        } catch (_: Throwable) {
            false
        }
    }

    /** Returns the compressed file, or null when compression is not available for this audio. */
    fun encode(pcm: FloatArray, sampleRate: Int): ByteArray? {
        if (!available || pcm.isEmpty()) return null
        return try {
            nativeEncode(pcm, sampleRate, BITRATE)
        } catch (_: Throwable) {
            null
        }
    }

    /** Returns the audio and its sample rate, or null when [data] is not a complete compressed line. */
    fun decode(data: ByteArray): Pair<FloatArray, Int>? {
        if (!available) return null
        val rate = sampleRateOf(data) ?: return null
        return try {
            nativeDecode(data)?.let { it to rate }
        } catch (_: Throwable) {
            null
        }
    }

    /** The sample rate written in the file's header, or null when it is not one of these files. */
    fun sampleRateOf(data: ByteArray): Int? {
        if (data.size < HEADER_BYTES || data[0] != 'V'.code.toByte() || data[1] != 'R'.code.toByte() ||
            data[2] != 'O'.code.toByte() || data[3] != '1'.code.toByte()
        ) return null
        val rate = (data[4].toInt() and 0xFF) or ((data[5].toInt() and 0xFF) shl 8) or
            ((data[6].toInt() and 0xFF) shl 16) or ((data[7].toInt() and 0xFF) shl 24)
        return rate.takeIf { it in 8_000..48_000 }
    }

    /** Half a second of a tone goes through the codec and must come back the same length and the same sound. */
    private fun selfTest(): Boolean {
        val rate = 24_000
        val tone = FloatArray(rate / 2 + 37) { i -> (0.4 * Math.sin(2.0 * Math.PI * 220.0 * i / rate)).toFloat() }
        val packed = nativeEncode(tone, rate, BITRATE) ?: return false
        if (packed.size >= tone.size * 2 || sampleRateOf(packed) != rate) return false
        val back = nativeDecode(packed) ?: return false
        if (back.size != tone.size) return false
        var dot = 0.0
        var a = 0.0
        var b = 0.0
        for (i in 2400 until tone.size - 2400) {
            dot += tone[i] * back[i]
            a += tone[i] * tone[i]
            b += back[i] * back[i]
        }
        return dot / Math.sqrt(a * b + 1e-12) > 0.9
    }

    private external fun nativeEncode(pcm: FloatArray, sampleRate: Int, bitrate: Int): ByteArray?
    private external fun nativeDecode(data: ByteArray): FloatArray?
}
