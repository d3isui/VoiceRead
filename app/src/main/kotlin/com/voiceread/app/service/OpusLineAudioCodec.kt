package com.voiceread.app.service

import com.voiceread.tts.OpusCodec

/** English fork: the audio cache's compression, done by the native Opus codec. */
object OpusLineAudioCodec : LineAudioCodec {
    override val available: Boolean get() = OpusCodec.available
    override fun encode(pcm: FloatArray, sampleRate: Int): ByteArray? = OpusCodec.encode(pcm, sampleRate)
    override fun decode(bytes: ByteArray): Pair<FloatArray, Int>? = OpusCodec.decode(bytes)
}
