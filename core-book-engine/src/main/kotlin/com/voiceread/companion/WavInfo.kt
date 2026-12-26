package com.voiceread.companion

/** English fork: the few facts needed about a WAV file, read from its header. */
class WavInfo(val sampleRate: Int, val channels: Int, val bitsPerSample: Int, val dataBytes: Int) {
    val durationSec: Float
        get() {
            val bytesPerSecond = sampleRate.toLong() * channels * (bitsPerSample / 8)
            return if (bytesPerSecond <= 0) 0f else dataBytes.toFloat() / bytesPerSecond
        }

    companion object {
        /** Returns null when [bytes] is not a PCM WAV file with audio in it. */
        fun read(bytes: ByteArray): WavInfo? {
            if (bytes.size < 44 || tag(bytes, 0) != "RIFF" || tag(bytes, 8) != "WAVE") return null
            var pos = 12
            var sampleRate = 0
            var channels = 0
            var bits = 0
            while (pos + 8 <= bytes.size) {
                val id = tag(bytes, pos)
                val size = int32(bytes, pos + 4)
                if (size < 0) return null
                val body = pos + 8
                if (id == "fmt " && body + 16 <= bytes.size) {
                    channels = int16(bytes, body + 2)
                    sampleRate = int32(bytes, body + 4)
                    bits = int16(bytes, body + 14)
                } else if (id == "data") {
                    val available = minOf(size, bytes.size - body)
                    if (sampleRate <= 0 || channels <= 0 || bits <= 0 || available <= 0) return null
                    return WavInfo(sampleRate, channels, bits, available)
                }
                pos = body + size + (size and 1)
            }
            return null
        }

        private fun tag(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
        private fun int16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        private fun int32(b: ByteArray, at: Int) = int16(b, at) or (int16(b, at + 2) shl 16)
    }
}
