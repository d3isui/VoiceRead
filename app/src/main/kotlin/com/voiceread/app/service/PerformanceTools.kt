package com.voiceread.app.service

import android.content.Context
import android.util.Log
import com.voiceread.tts.TtsDaemonService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * English fork: speed-related settings for the Qwen3 engine.
 *
 * @param threads 0 = let the engine choose, otherwise the number of CPU threads to use.
 * @param useTranscript when true, a voice that has a transcript is cloned from the clip's audio
 *   codes and its text (closer to the speaker, slower); when false only the voiceprint is used.
 * @param smeEnabled when false, the SME matrix kernels are switched off even if the CPU has them.
 */
data class PerfSettingsState(
    val threads: Int = 0,
    val useTranscript: Boolean = true,
    val smeEnabled: Boolean = true,
    /** Save cached speech compressed (about a twelfth of the size). Off keeps plain WAV. */
    val compressAudio: Boolean = true
)

class PerfSettings private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        PerfSettingsState(
            threads = prefs.getInt(KEY_THREADS, 0).takeIf { it in THREAD_CHOICES } ?: 0,
            useTranscript = prefs.getBoolean(KEY_TRANSCRIPT, true),
            smeEnabled = prefs.getBoolean(KEY_SME, true),
            compressAudio = prefs.getBoolean(KEY_COMPRESS, true)
        )
    )
    val state: StateFlow<PerfSettingsState> = _state.asStateFlow()

    init {
        writeEngineFile()
    }

    fun setThreads(threads: Int) {
        val value = threads.takeIf { it in THREAD_CHOICES } ?: 0
        prefs.edit().putInt(KEY_THREADS, value).apply()
        _state.value = _state.value.copy(threads = value)
        writeEngineFile()
        PerfLog.add("Setting: engine threads = ${if (value == 0) "auto" else value.toString()}")
    }

    fun setUseTranscript(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRANSCRIPT, enabled).apply()
        _state.value = _state.value.copy(useTranscript = enabled)
        PerfLog.add("Setting: clone with transcript = ${if (enabled) "on" else "off"}")
    }

    fun setSmeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SME, enabled).apply()
        _state.value = _state.value.copy(smeEnabled = enabled)
        writeEngineFile()
        PerfLog.add("Setting: SME kernels = ${if (enabled) "auto" else "off"}")
    }

    fun setCompressAudio(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_COMPRESS, enabled).apply()
        _state.value = _state.value.copy(compressAudio = enabled)
        PerfLog.add("Setting: compress saved audio = ${if (enabled) "on" else "off"}")
    }

    /**
     * The speech engine runs in its own process, which reads this file each time it loads a model.
     * A setting therefore takes effect the next time the engine starts.
     */
    private fun writeEngineFile() {
        val s = _state.value
        runCatching {
            File(appContext.filesDir, TtsDaemonService.ENGINE_SETTINGS_FILE)
                .writeText("threads=${s.threads}\nsme=${if (s.smeEnabled) 1 else 0}\n")
        }
    }

    companion object {
        private const val PREFS_NAME = "voiceread_perf_prefs"
        private const val KEY_THREADS = "engine_threads"
        private const val KEY_TRANSCRIPT = "use_transcript"
        private const val KEY_SME = "sme_enabled"
        private const val KEY_COMPRESS = "compress_audio"

        /** 0 means automatic. */
        val THREAD_CHOICES = listOf(0, 2, 3, 4, 5, 6, 8)

        @Volatile
        private var instance: PerfSettings? = null

        fun of(context: Context): PerfSettings =
            instance ?: synchronized(this) {
                instance ?: PerfSettings(context).also { instance = it }
            }
    }
}

/**
 * English fork: a short in-memory log of how long each step of speech generation took.
 * Shown on the Models tab and mirrored to logcat under the tag "VoiceReadPerf".
 */
object PerfLog {
    private const val TAG = "VoiceReadPerf"
    private const val MAX_LINES = 150

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun add(message: String) {
        Log.i(TAG, message)
        val stamp = synchronized(clock) { clock.format(Date()) }
        _lines.update { (it + "$stamp  $message").takeLast(MAX_LINES) }
    }

    fun clear() {
        _lines.value = emptyList()
    }

    fun seconds(ms: Long): String = String.format(Locale.US, "%.1f s", ms / 1000.0)

    /**
     * One generated line. [engineMs] excludes time the engine spent waiting for playback to
     * catch up, so RTF (time taken divided by audio length) reflects the engine alone.
     * RTF below 1.0 is faster than real time.
     */
    fun addLine(
        label: String,
        chars: Int,
        audioSamples: Long,
        sampleRate: Int,
        engineMs: Long,
        firstChunkMs: Long,
        status: Int,
        transcriptMode: Boolean
    ) {
        val audioSec = audioSamples.toDouble() / sampleRate.coerceAtLeast(1)
        val engineSec = engineMs.coerceAtLeast(1L) / 1000.0
        // English fork: every line made also teaches the listening-time estimate how fast the voices speak
        if (status == 0) SpeechRate.learn(chars, audioSec)
        val rtf = if (audioSec > 0.05) engineSec / audioSec else 0.0
        add(
            String.format(
                Locale.US,
                "%s: %d chars -> %.1f s audio in %.1f s (first sound %.1f s) | RTF %.2f | %s%s",
                label,
                chars,
                audioSec,
                engineSec,
                firstChunkMs.coerceAtLeast(0L) / 1000.0,
                rtf,
                if (transcriptMode) "transcript" else "voiceprint only",
                if (status != 0) " | status $status" else ""
            )
        )
    }
}
