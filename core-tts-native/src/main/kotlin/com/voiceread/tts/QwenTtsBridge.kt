package com.voiceread.tts

interface NativeChunkCallback {
    fun onAudioChunk(samples: FloatArray): Boolean
}

object QwenTtsBridge {
    init {
        System.loadLibrary("qwentts_jni")
    }

    external fun nativeInit(talkerPath: String, codecPath: String, codecChunkSec: Float): Long

    external fun nativeExtractVoiceRefToFiles(
        handle: Long,
        refAudio24k: FloatArray,
        outSpkPath: String,
        outCodesPath: String
    ): Boolean

    external fun nativeSynthesizeStream(
        handle: Long,
        text: String,
        lang: String,
        spkEmbPath: String?,
        refCodesPath: String?,
        refText: String?,
        fallbackAudio24k: FloatArray?,
        maxTokens: Int,
        repPenalty: Float,
        callback: NativeChunkCallback
    ): Int

    external fun nativeCancel(handle: Long)

    /** English fork: the sampling temperature for the lines made from now on; 0 for the model's own. */
    external fun nativeSetTemperature(temperature: Float)

    /** English fork: where the time of the last line went, in the engine's own words; empty before the first line. */
    external fun nativeLastPerf(): String
    external fun nativeFree(handle: Long)
    external fun nativeLastError(): String
    external fun nativePinPerfCores()

    /** threads: 0 = automatic. smeMode: 1 = automatic, 0 = SME kernels off. Call before nativeInit. */
    external fun nativeConfigure(threads: Int, smeMode: Int)

    /** One line describing the CPU and the thread count the engine is using. */
    external fun nativeEngineInfo(): String
}
