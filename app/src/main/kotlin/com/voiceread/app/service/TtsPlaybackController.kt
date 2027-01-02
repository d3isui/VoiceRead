package com.voiceread.app.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.DeadObjectException
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.voiceread.companion.CompanionClient
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.VoiceProfileEntity
import com.voiceread.book.Expression
import com.voiceread.book.SpeechCase
import com.voiceread.book.SentenceSplitter
import com.voiceread.cast.ScriptLine
import com.voiceread.tts.AudioDspPostProcessor
import com.voiceread.tts.DspPreset
import com.voiceread.tts.ITtsDaemon
import com.voiceread.tts.ITtsStreamCallback
import com.voiceread.tts.TtsDaemonService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val isSynthesizing: Boolean = false,
    val bookId: String? = null,
    val bookTitle: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val currentLineOrder: Int = -1,
    val currentLineText: String = "",
    val currentCharacterId: String = "",
    val currentCharacterName: String = "",
    val currentVoiceName: String = "",
    val currentCharacterColor: Long = 0xFF0A6655,
    val currentLineFromCache: Boolean = false,
    val languageOverride: String = "auto",
    val playbackSpeed: Float = 1.0f,
    val dspPresetId: String = DspPreset.WARM_GUARD.id,
    /** -1 = 按剧本角色分配, 0 = 全书锁定清润女声(sid=0), 1 = 全书锁定温婉女声(sid=1) */
    val customVoiceMode: Int = -1,
    val activeSampleRate: Int = 24000,
    val statusHint: String = "",
    // English fork: sleep timer. Minutes left (0: off), or stop when the chapter ends.
    // English fork: how much feeling the voices read with, 0 to 100 (see Expression)
    val expression: Int = 50,
    val sleepMinutesLeft: Int = 0,
    val sleepAtChapterEnd: Boolean = false,
    val ttsProcessAlive: Boolean = false,
    val isPrecaching: Boolean = false,
    val precacheBookId: String? = null,
    val precacheChapterIndex: Int = -1,
    val precacheDone: Int = 0,
    val precacheTotal: Int = 0,
    /** English fork: true while the whole book is being cached, chapter after chapter. */
    val precacheWholeBook: Boolean = false,
    /** English fork: how many of the book's chapters are finished, and how many there are. */
    val precacheChaptersDone: Int = 0,
    val precacheChapterCount: Int = 0
)

private sealed interface PlaybackPacket {
    data class LineStarted(
        val lineOrder: Int,
        val text: String,
        val characterId: String,
        val characterName: String,
        val voiceName: String,
        val colorHex: Long,
        val fromCache: Boolean,
        val prebufferSamples: Int
    ) : PlaybackPacket

    data class AudioChunk(val pcm: FloatArray, val sampleRate: Int) : PlaybackPacket
    data object LineEnded : PlaybackPacket
    data object ChapterDone : PlaybackPacket
}

/**
 * 多人有声剧高性能四档引擎 + 原生采样率无损直通 + 广播级 DSP 润色 + 本地章节缓存播放总控：
 *  - 专属定制离线引擎 (CUSTOM_VITS / MeloTTS FP32)：免参考音频直播，原生 44.1kHz 零重采样直通 AudioTrack，
 *    短句切分（<=34字）+ 标点分级停顿 + 声学时长空间无损变速（0.8x~1.5x）+ 实时纯 Kotlin 因果 DSP 链；
 *  - 极速克隆引擎（Matcha + Vocos + OpenVoice V2）与 Qwen3-TTS 0.6B/1.7B 完整保留兼容；
 *  - 缓存键隔离「引擎档位 + 权重版本 + 语速档位 + 声线 + 文本」，实时切换 DSP 听感档位秒生效且不浪费缓存。
 */
class TtsPlaybackController(
    private val context: Context,
    private val modelManager: ModelDownloadManager,
    val audioCache: ChapterAudioCacheManager,
    private val onLatentsExtracted: suspend (voiceId: String, spkPath: String, codesPath: String) -> Unit,
    private val onProgressUpdated: suspend (bookId: String, chapterIdx: Int, lineOrder: Int) -> Unit,
    /**
     * English fork: fetches a chapter of a book for reading aloud, or null when the book has no
     * such chapter. With this the player goes on to the next chapter by itself; it used to be the
     * reader's screen that did so, and a book stopped at the end of the chapter when that screen
     * was not open.
     */
    private val loadChapter: suspend (bookId: String, chapterIndex: Int) -> ChapterToPlay? = { _, _ -> null }
) {
    class ChapterToPlay(
        val bookTitle: String,
        val chapterTitle: String,
        val lines: List<ScriptLine>,
        val characters: List<BookCharacterEntity>,
        val voices: List<VoiceProfileEntity>
    )

    companion object {
        private const val TAG = "VoiceReadPlayback"
        /** English fork: a line longer than this is not handed to the PC as part of a book job (the PC refuses very long lines). */
        private const val MAX_HANDOFF_LINE_CHARS = 4000
        private const val PREFS_NAME = "voiceread_playback_prefs"
        private const val KEY_SPEED = "playback_speed"
        private const val KEY_DSP_PRESET = "dsp_preset_id"
        private const val KEY_CUSTOM_VOICE_MODE = "custom_voice_mode"
        private const val DEFAULT_SAMPLE_RATE = 24000
        private const val CUSTOM_VITS_ENGINE_TYPE = "melo_vits"
        const val BUILTIN_CUSTOM_VOICE_ID = "builtin_custom_vits"
        const val BUILTIN_CUSTOM_VOICE_SID0_ID = "builtin_custom_vits_sid0"
        const val BUILTIN_CUSTOM_VOICE_SID1_ID = "builtin_custom_vits_sid1"
        private const val BUILTIN_CUSTOM_VOICE_NAME = "Built-in female voice 1 (Chinese)"
        private const val BUILTIN_CUSTOM_VOICE_SID1_NAME = "Built-in female voice 2 (Chinese)"
        private const val PREBUFFER_FAST_SEC = 0.6f
        private const val PREBUFFER_QWEN_SEC = 3.5f
        private const val HIGHLIGHT_POLL_MS = 25L
        private const val STAMP_AGE_NANOS = 200_000_000L
        private const val KEEP_FED_POLL_MS = 10L
        private const val KEEP_FED_PIECE_MS = 20
        private const val KEEP_FED_AHEAD_MS = 60
        const val SLEEP_AT_CHAPTER_END = -1
        private const val START_AFTER_MS = 50
        private const val NOT_STARTING_MS = 300L

        val BUILTIN_CUSTOM_VOICE_SID0 = VoiceProfileEntity(
            id = BUILTIN_CUSTOM_VOICE_SID0_ID,
            customName = BUILTIN_CUSTOM_VOICE_NAME,
            gender = "FEMALE",
            f0MedianHz = 0f,
            isBuiltIn = true,
            isNarratorPreferred = true,
            sourceType = "BUILTIN",
            dirPath = "",
            cleanWavPath = "",
            rawWavPath = ""
        )

        val BUILTIN_CUSTOM_VOICE_SID1 = VoiceProfileEntity(
            id = BUILTIN_CUSTOM_VOICE_SID1_ID,
            customName = BUILTIN_CUSTOM_VOICE_SID1_NAME,
            gender = "FEMALE",
            f0MedianHz = 0f,
            isBuiltIn = true,
            isNarratorPreferred = false,
            sourceType = "BUILTIN",
            dirPath = "",
            cleanWavPath = "",
            rawWavPath = ""
        )

        fun builtInBertVoices(): List<VoiceProfileEntity> =
            listOf(BUILTIN_CUSTOM_VOICE_SID0, BUILTIN_CUSTOM_VOICE_SID1)

        fun speakerIdForVoiceId(voiceId: String?): Int = when (voiceId) {
            BUILTIN_CUSTOM_VOICE_SID1_ID -> 1
            else -> 0
        }

        val SUPPORTED_SPEEDS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        // English fork: any speed in between, by slider
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.5f
        private const val KEY_EXPRESSION = "expression_level"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val initialSpeed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(MIN_SPEED, MAX_SPEED)
    private val initialDsp = DspPreset.fromId(prefs.getString(KEY_DSP_PRESET, DspPreset.WARM_GUARD.id))
    private val initialCustomVoiceMode = prefs.getInt(KEY_CUSTOM_VOICE_MODE, -1).coerceIn(-1, 1)

    private val _state = MutableStateFlow(
        PlaybackUiState(
            playbackSpeed = initialSpeed,
            expression = Expression.level(prefs.getInt(KEY_EXPRESSION, Expression.DEFAULT)),
            dspPresetId = initialDsp.id,
            customVoiceMode = initialCustomVoiceMode
        )
    )
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private data class PlaybackSession(
        val bookId: String,
        val bookTitle: String,
        val chapterIndex: Int,
        val chapterTitle: String,
        val scriptLines: List<ScriptLine>,
        val characters: List<BookCharacterEntity>,
        val voices: List<VoiceProfileEntity>,
        val onChapterFinished: () -> Unit
    )

    @Volatile private var daemon: ITtsDaemon? = null
    @Volatile private var fgsActive: Boolean = false
    @Volatile private var lastSession: PlaybackSession? = null

    // English fork: the sound is asked for while reading, and reading stops when it is taken or
    // the headphones come out
    private val focus = PlaybackFocus(
        context = context,
        isReading = { _state.value.isPlaying },
        stopForNow = { stopPlaybackInternal(stopFgs = true) },
        goOn = { resumeLastPlayback() },
        stopAsListener = { stopPlaybackOnly() }
    )
    private var sleepJob: Job? = null

    // English fork: what has been learned of each engine's pace, for holding a line back until it can play through
    private val holdbacks = java.util.concurrent.ConcurrentHashMap<String, LineHoldback>()
    private fun holdbackFor(tier: String): LineHoldback = holdbacks.getOrPut(tier) { LineHoldback() }

    /** How hot the phone says it is, in its own word, or nothing when it is not warm. */
    private fun phoneHeat(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
        return runCatching { EngineLoad.heatName(power.currentThermalStatus) }.getOrNull()
    }

    /** The engine's own account of a line, cut down to what matters: the prompt, each stage per frame, the sound decoder. */
    private fun shortPerf(raw: String): String {
        fun pick(name: String, what: Regex): String? =
            raw.split("; ").firstOrNull { it.startsWith(name) }?.let { what.find(it)?.groupValues?.get(1) }
        val perFrame = Regex("""([\d.]+) ms/frame""")
        val whole = Regex("""^\w+ ([\d.]+) ms""")
        val parts = listOfNotNull(
            pick("Prefill", whole)?.let { "prompt ${it.substringBefore('.')} ms" },
            pick("TalkerDecode", perFrame)?.let { "talker $it ms a frame" },
            pick("CodePredictor", perFrame)?.let { "code predictor $it ms a frame" },
            pick("CodecDecode", whole)?.let { "sound decoder ${it.substringBefore('.')} ms in all" },
            Regex("""\((\d+) frames""").find(raw)?.groupValues?.get(1)?.let { "$it frames (80 ms of speech each)" }
        )
        return if (parts.isEmpty()) raw.take(300) else parts.joinToString(", ")
    }
    private var bindDeferred: CompletableDeferred<ITtsDaemon?>? = null
    private var playbackJob: Job? = null
    private var precacheJob: Job? = null
    private var prewarmJob: Job? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var audioTrackSampleRate: Int = 0
    @Volatile private var trackSpeed: Float = 1f

    private val builtinCustomVoice = BUILTIN_CUSTOM_VOICE_SID0

    private val perfSettings = PerfSettings.of(context)

    /** English fork: pronunciation fixes. The engine and the audio cache both see the fixed text. */
    private val pronunciation = PronunciationStore.of(context)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val d = ITtsDaemon.Stub.asInterface(service)
            daemon = d
            _state.value = _state.value.copy(ttsProcessAlive = true)
            bindDeferred?.complete(d)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            daemon = null
            _state.value = _state.value.copy(
                ttsProcessAlive = false,
                isPlaying = false,
                isSynthesizing = false,
                isPrecaching = false,
                precacheWholeBook = false
            )
        }
    }

    private suspend fun ensureDaemonBound(): ITtsDaemon? {
        daemon?.let { return it }
        val deferred = CompletableDeferred<ITtsDaemon?>()
        bindDeferred = deferred
        val intent = Intent(context, TtsDaemonService::class.java)
        val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_ABOVE_CLIENT
        context.bindService(intent, connection, flags)
        return withTimeoutOrNull(10_000L) { deferred.await() }
    }

    private suspend fun loadActiveEngineOnDaemon(d: ITtsDaemon): Triple<Boolean, String, Int> {
        val engineId = modelManager.resolveEffectiveTtsEngineId()
        var loadErrorDetail = ""
        val loadStartMs = SystemClock.elapsedRealtime()
        val loaded = try {
            when (engineId) {
                ModelDownloadManager.PACK_TTS_CUSTOM_VITS ->
                    d.ensureCustomVitsLoaded(
                        modelManager.customVitsModelDir().absolutePath,
                        CUSTOM_VITS_ENGINE_TYPE
                    )
                ModelDownloadManager.PACK_TTS_PC -> {
                    val companion = CompanionSettings.of(context).state.value
                    d.ensureRemoteLoaded(companion.address, companion.pairingCode)
                }
                else ->
                    d.ensureModelLoaded(
                        modelManager.activeTalkerGgufFile().absolutePath,
                        modelManager.activeCodecGgufFile().absolutePath
                    )
            }
        } catch (_: DeadObjectException) {
            daemon = null
            loadErrorDetail = "The speech engine stopped unexpectedly. Try again."
            false
        } catch (t: Throwable) {
            loadErrorDetail = t.message?.take(80).orEmpty()
            false
        }
        if (loaded) {
            val loadMs = SystemClock.elapsedRealtime() - loadStartMs
            // a call that returns at once means the model was already in memory
            if (loadMs >= 300L) {
                PerfLog.add(
                    "Engine loaded in ${PerfLog.seconds(loadMs)} (${ModelDownloadManager.displayNameForEngine(engineId)})"
                )
                val info = runCatching { d.engineInfo }.getOrDefault("").orEmpty()
                if (info.isNotBlank()) PerfLog.add(info)
            }
            val sr = runCatching { d.activeSampleRate }.getOrDefault(DEFAULT_SAMPLE_RATE)
                .takeIf { it in 8000..96000 } ?: DEFAULT_SAMPLE_RATE
            _state.value = _state.value.copy(activeSampleRate = sr)
            return Triple(true, "", sr)
        }

        val nativeErr = if (loadErrorDetail.isBlank()) {
            runCatching { d.lastError }.getOrDefault("")
        } else ""
        val isPc = engineId == ModelDownloadManager.PACK_TTS_PC
        val reason = loadErrorDetail.ifBlank { if (isPc) nativeErr else nativeErr.take(80) }
        val hint = when {
            isPc -> reason.ifBlank { "Can't use the PC companion. Check it on the Models tab." }
            engineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS && !modelManager.isCustomVitsReady() ->
                "Model files are missing. Import the pack on the Models tab."
            engineId != ModelDownloadManager.PACK_TTS_CUSTOM_VITS &&
                (!modelManager.activeTalkerGgufFile().isFile || !modelManager.activeCodecGgufFile().isFile) ->
                "Model files are missing. Download them on the Models tab."
            reason.isNotBlank() -> "Speech engine failed to load: $reason"
            else -> "Speech engine failed to load. Try again or switch models."
        }
        return Triple(false, hint, DEFAULT_SAMPLE_RATE)
    }

    /**
     * 进入阅读器时在后台静默预热本地引擎（闲置 60 秒后仍会自动销毁归零内存）。
     */
    fun prewarmEngine() {
        if (!modelManager.isTtsCoreReady()) return
        if (prewarmJob?.isActive == true || _state.value.isPlaying || _state.value.isPrecaching) return
        prewarmJob = scope.launch {
            val d = ensureDaemonBound() ?: return@launch
            runCatching { loadActiveEngineOnDaemon(d) }
        }
    }

    fun setLanguageOverride(lang: String) {
        _state.value = _state.value.copy(languageOverride = lang)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val changed = kotlin.math.abs(_state.value.playbackSpeed - clamped) > 0.005f
        prefs.edit().putFloat(KEY_SPEED, clamped).apply()
        _state.value = _state.value.copy(playbackSpeed = clamped)
        val isCustomVits =
            modelManager.resolveEffectiveTtsEngineId() == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        if (changed && _state.value.isPlaying && isCustomVits) {
            hotRestartCurrentLine()
        }
        applyTrackSpeed()
    }

    /**
     * English fork: Qwen3-TTS has no synthesis-time speed control, so speed is applied at playback
     * with Android's pitch-preserving time stretch. The Chinese VITS engine bakes speed into the
     * audio it generates, so its track always plays at 1.0x.
     */
    /**
     * English fork: how much feeling the voices read with, 0 (calm) to 100 (dramatic). It applies to
     * lines made from now on by the phone's Qwen engine or the PC; lines already saved were made at
     * whatever the setting was then, and are kept apart by it.
     */
    fun setExpression(level: Int) {
        val now = Expression.level(level)
        val changed = now != _state.value.expression
        prefs.edit().putInt(KEY_EXPRESSION, now).apply()
        _state.update { it.copy(expression = now) }
        runCatching { daemon?.setExpression(Expression.temperature(now)) }
        if (changed && _state.value.isPlaying) hotRestartCurrentLine()
    }

    private fun applyTrackSpeed() {
        val track = audioTrack ?: return
        val isCustomVits =
            modelManager.resolveEffectiveTtsEngineId() == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        val speed = if (isCustomVits) 1.0f else _state.value.playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        runCatching {
            track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1.0f)
            trackSpeed = speed
        }
    }

    fun setDspPreset(presetId: String) {
        val preset = DspPreset.fromId(presetId)
        val changed = _state.value.dspPresetId != preset.id
        prefs.edit().putString(KEY_DSP_PRESET, preset.id).apply()
        _state.value = _state.value.copy(dspPresetId = preset.id)
        if (changed && _state.value.isPlaying) {
            hotRestartCurrentLine()
        }
    }

    /**
     * 切换离线精调原声模式（-1=按角色剧本分声，0=全书用清润女声 sid=0，1=全书用温婉女声 sid=1），
     * 播放中切换立即热重启当前句生效。
     */
    fun setCustomVoiceMode(mode: Int) {
        val clamped = mode.coerceIn(-1, 1)
        val changed = _state.value.customVoiceMode != clamped
        prefs.edit().putInt(KEY_CUSTOM_VOICE_MODE, clamped).apply()
        _state.value = _state.value.copy(customVoiceMode = clamped)
        if (changed && _state.value.isPlaying) {
            hotRestartCurrentLine()
        }
    }

    fun resumeLastPlayback(): Boolean {
        val session = lastSession ?: return false
        val startOrder = _state.value.currentLineOrder.coerceAtLeast(0)
        startChapterPlayback(
            bookId = session.bookId,
            bookTitle = session.bookTitle,
            chapterIndex = session.chapterIndex,
            chapterTitle = session.chapterTitle,
            scriptLines = session.scriptLines,
            startFromOrder = startOrder,
            characters = session.characters,
            voices = session.voices,
            onChapterFinished = session.onChapterFinished
        )
        return true
    }

    fun togglePlayPause() {
        if (_state.value.isPlaying) {
            stopPlaybackOnly()
        } else {
            resumeLastPlayback()
        }
    }

    /**
     * 播放中切换语速或 DSP 听感风格时，自动清空旧队列并从当前句无缝热重播，无需用户手动暂停重启。
     */
    private fun hotRestartCurrentLine() {
        val session = lastSession ?: return
        val resumeOrder = _state.value.currentLineOrder.coerceAtLeast(0)
        startChapterPlayback(
            bookId = session.bookId,
            bookTitle = session.bookTitle,
            chapterIndex = session.chapterIndex,
            chapterTitle = session.chapterTitle,
            scriptLines = session.scriptLines,
            startFromOrder = resumeOrder,
            characters = session.characters,
            voices = session.voices,
            onChapterFinished = session.onChapterFinished
        )
    }

    private fun currentDspPreset(): DspPreset = DspPreset.fromId(_state.value.dspPresetId)

    private fun resolveVoiceForLine(
        isCustomVits: Boolean,
        charEntity: BookCharacterEntity?,
        voiceMap: Map<String, VoiceProfileEntity>,
        fallbackVoice: VoiceProfileEntity?
    ): VoiceProfileEntity? {
        if (isCustomVits) {
            return when (_state.value.customVoiceMode) {
                0 -> BUILTIN_CUSTOM_VOICE_SID0
                1 -> BUILTIN_CUSTOM_VOICE_SID1
                else -> when (charEntity?.assignedVoiceId) {
                    BUILTIN_CUSTOM_VOICE_SID1_ID -> BUILTIN_CUSTOM_VOICE_SID1
                    BUILTIN_CUSTOM_VOICE_SID0_ID, BUILTIN_CUSTOM_VOICE_ID -> BUILTIN_CUSTOM_VOICE_SID0
                    else -> BUILTIN_CUSTOM_VOICE_SID0
                }
            }
        }
        val assigned = charEntity?.assignedVoiceId?.let { voiceMap[it] }
            ?.takeIf { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile }
        return assigned ?: fallbackVoice
    }

    private fun buildLineKey(
        bookId: String,
        chapterIndex: Int,
        tierTag: String,
        modelVersion: String,
        speedBucket: String,
        voiceId: String,
        line: ScriptLine,
        langOverride: String
    ): LineAudioKey {
        val lang = langOverride.takeIf { it != "auto" } ?: line.detectedLang
        val isVits = modelManager.resolveEffectiveTtsEngineId() == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        return LineAudioKey(
            bookId = bookId,
            chapterIndex = chapterIndex,
            tierTag = tierTag,
            voiceId = voiceId,
            lineOrder = line.lineOrder,
            // English fork: the words as they will be spoken, so a changed pronunciation fix re-makes
            // only the lines it touches
            text = SpeechCase.forSpeech(pronunciation.rulesFor(bookId).apply(line.text)),
            lang = lang,
            // English fork: audio made at another expression setting is other audio
            modelVersion = modelVersion + if (isVits) "" else Expression.tag(_state.value.expression),
            speedBucket = speedBucket,
            speakerId = speakerIdForVoiceId(voiceId)
        )
    }

    /** 计算指定章节在当前引擎档位、模型版本、语速与配音方案下已缓存的句数 */
    fun buildChapterCacheKeys(
        bookId: String,
        chapterIndex: Int,
        scriptLines: List<ScriptLine>,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>
    ): List<LineAudioKey> {
        val engineId = modelManager.resolveEffectiveTtsEngineId()
        val isCustomVits = engineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        val voiceMap = voices.associateBy { it.id }
        val charMap = characters.associateBy { it.characterId }
        val fallbackVoice = if (isCustomVits) {
            builtinCustomVoice
        } else {
            voices.firstOrNull { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile }
                ?: return emptyList()
        }
        val tierTag = modelManager.activeTtsTierTag()
        val modelVersion = modelManager.activeModelVersionTag()
        val speedBucket = ChapterAudioCacheManager.formatSpeedBucket(
            if (isCustomVits) _state.value.playbackSpeed else 1.0f
        )
        val langOverride = _state.value.languageOverride
        return scriptLines.map { line ->
            val assigned = resolveVoiceForLine(isCustomVits, charMap[line.characterId], voiceMap, fallbackVoice)
                ?: fallbackVoice
            buildLineKey(bookId, chapterIndex, tierTag, modelVersion, speedBucket, assigned.id, line, langOverride)
        }
    }

    fun startChapterPlayback(
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        scriptLines: List<ScriptLine>,
        startFromOrder: Int,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>,
        onChapterFinished: () -> Unit = {}
    ) {
        cancelPrecacheInternal(stopFgs = false)
        stopPlaybackInternal(stopFgs = false)

        val engineId = modelManager.resolveEffectiveTtsEngineId()
        val isCustomVits = engineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        val voiceMap = voices.associateBy { it.id }
        val charMap = characters.associateBy { it.characterId }
        val fallbackVoice = if (isCustomVits) {
            builtinCustomVoice
        } else {
            voices.firstOrNull { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile }
        }
        if (fallbackVoice == null) {
            stopPlaybackFgs()
            _state.value = _state.value.copy(
                isPlaying = false,
                statusHint = "Add a voice on the Voices tab first, then press play."
            )
            return
        }

        val startIdx = scriptLines.indexOfFirst { it.lineOrder >= startFromOrder }.coerceAtLeast(0)
        val tierTag = modelManager.activeTtsTierTag()
        val modelVersion = modelManager.activeModelVersionTag()
        val speedSnapshot = if (isCustomVits) _state.value.playbackSpeed else 1.0f
        val speedBucket = ChapterAudioCacheManager.formatSpeedBucket(speedSnapshot)
        val engineReady = modelManager.isTtsCoreReady()

        val firstLine = scriptLines.getOrNull(startIdx)
        val firstCached = if (firstLine != null) {
            val assigned = resolveVoiceForLine(isCustomVits, charMap[firstLine.characterId], voiceMap, fallbackVoice)
                ?: fallbackVoice
            val key = buildLineKey(
                bookId, chapterIndex, tierTag, modelVersion, speedBucket,
                assigned.id, firstLine, _state.value.languageOverride
            )
            audioCache.isCached(key)
        } else false

        if (!engineReady && !firstCached) {
            stopPlaybackFgs()
            _state.value = _state.value.copy(
                isPlaying = false,
                statusHint = "Download a speech engine on the Models tab first."
            )
            return
        }

        // English fork: during a phone call Android gives the sound to nobody, and reading aloud waits
        if (!focus.acquire()) {
            stopPlaybackFgs()
            _state.value = _state.value.copy(
                isPlaying = false,
                statusHint = "Something else has the sound (a call?). Try again when it is over."
            )
            return
        }

        lastSession = PlaybackSession(
            bookId = bookId,
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            scriptLines = scriptLines,
            characters = characters,
            voices = voices,
            onChapterFinished = onChapterFinished
        )
        startPlaybackFgs(bookTitle)
        ensurePersistentPlaybackBarRunning()

        playbackJob = scope.launch {
            _state.value = _state.value.copy(
                isPlaying = true,
                isSynthesizing = !firstCached,
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                // English fork: the line last heard belongs to the chapter it was heard in
                currentLineOrder = _state.value.let { if (it.bookId == bookId && it.chapterIndex == chapterIndex) it.currentLineOrder else -1 },
                statusHint = if (firstCached) "Playing from cache…" else "Starting the speech engine…"
            )

            var activeDaemon: ITtsDaemon? = null
            var engineLoaded = false
            var activeSr = if (isCustomVits) 44100 else DEFAULT_SAMPLE_RATE

            suspend fun ensureEngineReadyForSynthesis(): ITtsDaemon? {
                if (engineLoaded && activeDaemon != null) return activeDaemon
                if (!modelManager.isTtsCoreReady()) {
                    _state.value = _state.value.copy(statusHint = "The next lines aren't cached. Set up a speech engine on the Models tab.")
                    return null
                }
                val d = ensureDaemonBound()
                if (d == null) {
                    _state.value = _state.value.copy(statusHint = "Can't connect to the speech engine")
                    return null
                }
                val (ok, errHint, loadedSr) = loadActiveEngineOnDaemon(d)
                if (!ok) {
                    _state.value = _state.value.copy(statusHint = errHint)
                    return null
                }
                activeDaemon = d
                activeSr = loadedSr
                engineLoaded = true
                return d
            }

            val packetQueue = Channel<PlaybackPacket>(capacity = 96)

            val consumerJob = launch(Dispatchers.IO) {
                val pendingPrebuf = ArrayList<PlaybackPacket.AudioChunk>(16)
                var prebufSamples = 0
                var prebufTarget = 0
                var isPrebuffering = false

                fun applyLineMeta(meta: PlaybackPacket.LineStarted) {
                    val cacheBadge = if (meta.fromCache) " · cached" else ""
                    _state.update {
                        it.copy(
                            currentLineOrder = meta.lineOrder,
                            currentLineText = meta.text,
                            currentCharacterId = meta.characterId,
                            currentCharacterName = meta.characterName,
                            currentVoiceName = meta.voiceName,
                            currentCharacterColor = meta.colorHex,
                            currentLineFromCache = meta.fromCache,
                            statusHint = "Reading · ${meta.characterName} (${meta.voiceName}$cacheBadge)"
                        )
                    }
                    launch { onProgressUpdated(bookId, chapterIndex, meta.lineOrder) }
                }

                // English fork: the highlight follows what is heard. Sentences are marked on this
                // timeline as they are queued, and shown when the track has played that far.
                val timeline = SpeechTimeline<PlaybackPacket.LineStarted>()

                fun showHeardLine() = synchronized(timeline) {
                    val heard = heardFrame()
                    if (isActive) timeline.reached(heard)?.let { applyLineMeta(it) }
                }

                val follower = launch {
                    while (isActive) {
                        showHeardLine()
                        delay(HIGHLIGHT_POLL_MS)
                    }
                }

                /**
                 * Waits until everything queued has been heard. Silence is fed in behind it: a track
                 * that holds less than its starting amount would otherwise never play at all.
                 */
                suspend fun playOut() {
                    val end = timeline.written
                    if (audioTrack == null || end <= 0L) return
                    val sr = audioTrackSampleRate.coerceAtLeast(1)
                    val silence = FloatArray(sr / 20)
                    val waitMs = (end - heardFrame()).coerceAtLeast(0L) * 1000L / sr * 2 + 3_000L
                    val giveUpAt = SystemClock.elapsedRealtime() + waitMs
                    while (isActive && heardFrame() < end && SystemClock.elapsedRealtime() < giveUpAt) {
                        val wrote = runCatching {
                            audioTrack?.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) ?: -1
                        }.getOrDefault(-1)
                        if (wrote < 0) break
                        delay(HIGHLIGHT_POLL_MS)
                    }
                    if (isActive) showHeardLine()
                }

                suspend fun writeAudioChunkBlocking(chunk: PlaybackPacket.AudioChunk) {
                    if (audioTrack != null && audioTrackSampleRate != trackRate(chunk.sampleRate)) {
                        // a new track is needed, and making it throws away what the old one still holds
                        playOut()
                        if (!isActive) return
                        timeline.trackReplaced()
                    }
                    ensureAudioTrackStarted(chunk.sampleRate)
                    val track = audioTrack ?: return
                    var off = 0
                    while (off < chunk.pcm.size && isActive) {
                        // in short pieces, so the count of queued frames keeps up with the track
                        val n = minOf(audioTrackSampleRate / 10, chunk.pcm.size - off)
                        timeline.beforeWrite(chunk.pcm, off, n, audioTrackSampleRate)
                        val wrote = track.write(chunk.pcm, off, n, AudioTrack.WRITE_BLOCKING)
                        if (wrote <= 0) return
                        timeline.wrote(wrote)
                        off += wrote
                    }
                }

                suspend fun flushPrebuffer() {
                    if (pendingPrebuf.isEmpty()) {
                        isPrebuffering = false
                        return
                    }
                    for (buf in pendingPrebuf) {
                        if (!isActive) return
                        writeAudioChunkBlocking(buf)
                    }
                    pendingPrebuf.clear()
                    prebufSamples = 0
                    isPrebuffering = false
                }

                /**
                 * Between two sentences the phone's own engine can take longer than the sentences
                 * last. Left alone, the output runs dry, goes to sleep and has to wake for the next
                 * one, and its clock is no use across the break. A trickle of silence keeps it
                 * running: just enough to stay ahead, so the next sentence is not held up.
                 */
                val filler = FloatArray(DEFAULT_SAMPLE_RATE * KEEP_FED_PIECE_MS / 1000)
                var lastTakenSeen = -1L
                var takenSeenAt = 0L
                fun keepTrackFed() {
                    // (also while the next line is being held back: the output stays awake through the wait)
                    val track = audioTrack ?: return
                    runCatching {
                        val taken = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                        val ahead = timeline.written - taken
                        val now = SystemClock.elapsedRealtime()
                        if (taken != lastTakenSeen) {
                            lastTakenSeen = taken
                            takenSeenAt = now
                        }
                        // Before Android 12 a track cannot be told to start early (see
                        // ensureAudioTrackStarted): one that holds sound and is not playing it is
                        // waiting for a full queue, and gets silence until it starts.
                        val notStarting = Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
                            ahead > 0 && now - takenSeenAt > NOT_STARTING_MS
                        if (ahead > audioTrackSampleRate * trackSpeed * KEEP_FED_AHEAD_MS / 1000 && !notStarting) return
                        val n = minOf(filler.size, audioTrackSampleRate * KEEP_FED_PIECE_MS / 1000)
                        val wrote = track.write(filler, 0, n, AudioTrack.WRITE_NON_BLOCKING)
                        timeline.wroteFiller(wrote)
                    }
                }

                var isFirstLine = true
                var chapterDone = false
                while (isActive && !chapterDone) {
                    val next = packetQueue.tryReceive()
                    val pkt = next.getOrNull()
                    if (pkt == null) {
                        if (next.isClosed) break
                        // nothing to play yet: the engine is still making the next sentence
                        keepTrackFed()
                        delay(KEEP_FED_POLL_MS)
                        continue
                    }
                    when (pkt) {
                        is PlaybackPacket.LineStarted -> {
                            // English fork: any line may be held back, not only the first: as much of
                            // it as a slow engine needs ready for it to play through (LineHoldback)
                            val needPrebuf = !pkt.fromCache && pkt.prebufferSamples > 0
                            val isOpeningLine = isFirstLine
                            isFirstLine = false
                            if (needPrebuf && !isOpeningLine) {
                                if (isPrebuffering) flushPrebuffer()
                                isPrebuffering = true
                                prebufTarget = pkt.prebufferSamples
                                // the line before is still being heard: the highlight stays with it
                                timeline.lineStarted(pkt)
                            } else if (needPrebuf) {
                                isPrebuffering = true
                                prebufTarget = pkt.prebufferSamples
                                _state.value = _state.value.copy(
                                    currentLineOrder = pkt.lineOrder,
                                    currentLineText = pkt.text,
                                    currentCharacterId = pkt.characterId,
                                    currentCharacterName = pkt.characterName,
                                    currentVoiceName = pkt.voiceName,
                                    currentCharacterColor = pkt.colorHex,
                                    currentLineFromCache = false,
                                    statusHint = "Buffering first line · ${pkt.characterName} (${pkt.voiceName})…"
                                )
                                timeline.lineStarted(pkt)
                            } else {
                                if (isPrebuffering) flushPrebuffer()
                                // the line that was tapped answers at once, the others wait for the voice
                                if (isOpeningLine) applyLineMeta(pkt)
                                timeline.lineStarted(pkt)
                            }
                        }

                        is PlaybackPacket.AudioChunk -> {
                            if (isPrebuffering) {
                                pendingPrebuf.add(pkt)
                                prebufSamples += pkt.pcm.size
                                if (prebufSamples >= prebufTarget) {
                                    flushPrebuffer()
                                }
                            } else {
                                writeAudioChunkBlocking(pkt)
                            }
                        }

                        PlaybackPacket.LineEnded -> {
                            if (isPrebuffering && pendingPrebuf.isNotEmpty()) {
                                flushPrebuffer()
                            }
                            timeline.lineEnded()
                        }

                        PlaybackPacket.ChapterDone -> {
                            flushPrebuffer()
                            chapterDone = true
                        }
                    }
                }
                // the chapter is over when its last word has been heard, not when it has been queued
                if (isActive) playOut()
                outputDelayMs()?.let { PerfLog.add("Sound output: about $it ms from the app to the ear") }
                holdbacks.values.firstNotNullOfOrNull { it.describe() }?.let { PerfLog.add(it) }
                follower.cancel()
            }

            var finishedNormally = true
            try {
                for (i in startIdx until scriptLines.size) {
                    if (!isActive) break
                    val line = scriptLines[i]
                    val nextLine = scriptLines.getOrNull(i + 1)
                    val isParagraphEnd = nextLine == null || nextLine.paragraphIndex != line.paragraphIndex
                    val charEntity = charMap[line.characterId]
                    val assigned = resolveVoiceForLine(isCustomVits, charEntity, voiceMap, fallbackVoice)
                        ?: fallbackVoice
                    val curSpeed = if (isCustomVits) _state.value.playbackSpeed else 1.0f
                    val curSpeedBucket = ChapterAudioCacheManager.formatSpeedBucket(curSpeed)
                    val cacheKey = buildLineKey(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        tierTag = tierTag,
                        modelVersion = modelVersion,
                        speedBucket = curSpeedBucket,
                        voiceId = assigned.id,
                        line = line,
                        langOverride = _state.value.languageOverride
                    )

                    val cached = audioCache.readLineAudio(cacheKey)
                    if (cached != null && cached.pcm.isNotEmpty()) {
                        Log.i(
                            TAG,
                            "[AudioCache] HIT ch=$chapterIndex line=${line.lineOrder} tier=$tierTag " +
                                "sr=${cached.sampleRate} samples=${cached.pcm.size}"
                        )
                        _state.value = _state.value.copy(activeSampleRate = cached.sampleRate)
                        val processed = applyPlaybackDspIfNeeded(cached.pcm, cached.sampleRate, isCustomVits)
                        packetQueue.send(
                            PlaybackPacket.LineStarted(
                                lineOrder = line.lineOrder,
                                text = line.text,
                                characterId = line.characterId,
                                characterName = line.characterName,
                                voiceName = assigned.customName,
                                colorHex = charEntity?.colorHex ?: 0xFF0A6655,
                                fromCache = true,
                                prebufferSamples = 0
                            )
                        )
                        sendPcmInChunks(packetQueue, processed, cached.sampleRate)
                        packetQueue.send(PlaybackPacket.LineEnded)
                        continue
                    }

                    val d = ensureEngineReadyForSynthesis()
                    if (d == null) {
                        finishedNormally = false
                        break
                    }
                    _state.value = _state.value.copy(isSynthesizing = true)

                    if (isCustomVits) {
                        packetQueue.send(
                            PlaybackPacket.LineStarted(
                                lineOrder = line.lineOrder,
                                text = line.text,
                                characterId = line.characterId,
                                characterName = line.characterName,
                                voiceName = assigned.customName,
                                colorHex = charEntity?.colorHex ?: 0xFF0A6655,
                                fromCache = false,
                                prebufferSamples = 0
                            )
                        )
                        val synthRes = synthesizeCustomVitsLine(
                            d = d,
                            line = line,
                            isParagraphEnd = isParagraphEnd,
                            speed = curSpeed,
                            speakerId = speakerIdForVoiceId(assigned.id),
                            sampleRate = activeSr,
                            isJobActive = { isActive }
                        )
                        val (status, errMsg, rawLinePcm) = synthRes
                        if (!isActive || status == -5) {
                            finishedNormally = false
                            break
                        }
                        if (status == 0 && rawLinePcm.isNotEmpty()) {
                            audioCache.writeLinePcm(cacheKey, rawLinePcm, activeSr)
                            val processed = AudioDspPostProcessor.process(
                                pcm = rawLinePcm,
                                sampleRate = activeSr,
                                preset = currentDspPreset()
                            )
                            sendPcmInChunks(packetQueue, processed, activeSr)
                        } else if (status != 0) {
                            if (status == -4) {
                                daemon = null
                                activeDaemon = null
                                engineLoaded = false
                            }
                            if (errMsg.isNotBlank()) {
                                _state.value = _state.value.copy(statusHint = "Reading stopped: $errMsg")
                            }
                            if (status == -4) {
                                finishedNormally = false
                                break
                            }
                        }
                        packetQueue.send(PlaybackPacket.LineEnded)
                        continue
                    }

                    // FAST_CLONE / QWEN 既有路径（零回退）
                    val (spkPath, codesPath) = ensureVoiceEmbeddingReady(
                        d = d,
                        assigned = assigned,
                        tierTag = tierTag,
                        showHint = (i == startIdx)
                    )
                    val prebufSec = if (tierTag == "fast") PREBUFFER_FAST_SEC else PREBUFFER_QWEN_SEC
                    val prebufTargetSamples = (activeSr * prebufSec).toInt()

                    packetQueue.send(
                        PlaybackPacket.LineStarted(
                            lineOrder = line.lineOrder,
                            text = line.text,
                            characterId = line.characterId,
                            characterName = line.characterName,
                            voiceName = assigned.customName,
                            colorHex = charEntity?.colorHex ?: 0xFF0A6655,
                            fromCache = false,
                            prebufferSamples = (
                                holdbackFor(tierTag).seconds(cacheKey.text.length, trackSpeed, unknown = prebufSec) * activeSr
                                ).toInt().coerceAtMost(prebufTargetSamples.coerceAtLeast(activeSr * 45))
                        )
                    )

                    val maxTokens = SentenceSplitter.estimateMaxTokens(cacheKey.text)
                    // Performance setting: without the transcript the engine clones from the
                    // voiceprint alone, which gives it a much shorter prompt for every line.
                    // English fork: a very short line is cloned from the clip alone; with the clip's words the model ends it at once
                    val useTranscript = com.voiceread.book.ShortLines.cloneWithWords(cacheKey.text, perfSettings.state.value.useTranscript)
                    val refTextArg = if (useTranscript) assigned.refText else ""
                    val codesArg = if (useTranscript) codesPath else ""
                    val transcriptMode = refTextArg.isNotBlank() && (codesArg.isNotBlank() || tierTag == "pc")
                    val repPenalty = if (transcriptMode) 1.5f else 1.25f

                    val synthStartMs = SystemClock.elapsedRealtime()
                    val firstChunkMs = AtomicLong(-1L)
                    val waitedForPlaybackMs = AtomicLong(0L)

                    val lineAccum = ArrayList<FloatArray>(16)
                    val lineDone = CompletableDeferred<Pair<Int, String>>()
                    try {
                        d.setExpression(Expression.temperature(_state.value.expression))
                        d.synthesizeStream(
                            cacheKey.text,
                            cacheKey.lang,
                            spkPath,
                            codesArg,
                            refTextArg,
                            assigned.cleanWavPath,
                            maxTokens,
                            repPenalty,
                            object : ITtsStreamCallback.Stub() {
                                override fun onPcmChunk(pcm24k: FloatArray): Boolean {
                                    if (!isActive) return false
                                    firstChunkMs.compareAndSet(-1L, SystemClock.elapsedRealtime() - synthStartMs)
                                    val copy = pcm24k.copyOf()
                                    lineAccum.add(copy)
                                    val pkt = PlaybackPacket.AudioChunk(copy, activeSr)
                                    val res = packetQueue.trySend(pkt)
                                    if (res.isSuccess) return isActive
                                    // the queue is full: the engine is ahead of playback and has to wait
                                    val waitStartMs = SystemClock.elapsedRealtime()
                                    val sent = runCatching {
                                        kotlinx.coroutines.runBlocking { packetQueue.send(pkt) }
                                        true
                                    }.getOrDefault(false)
                                    waitedForPlaybackMs.addAndGet(SystemClock.elapsedRealtime() - waitStartMs)
                                    return sent && isActive
                                }

                                override fun onComplete(statusCode: Int, errorMessage: String?) {
                                    lineDone.complete(statusCode to errorMessage.orEmpty())
                                }
                            }
                        )
                    } catch (_: DeadObjectException) {
                        daemon = null
                        activeDaemon = null
                        engineLoaded = false
                        lineDone.complete(-4 to "The speech engine stopped unexpectedly. Try again.")
                    } catch (t: Throwable) {
                        lineDone.complete(-3 to (t.message ?: "Synthesis error"))
                    }
                    val (status, errMsg) = lineDone.await()
                    // where the time went, from the phone's own engine: its figures for the line just made
                    if (status == 0 && tierTag != "pc") {
                        runCatching { d.lastPerf() }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                            PerfLog.add("    of which: ${shortPerf(it)}")
                            EngineLoad.describe(it, phoneHeat())?.let { load -> PerfLog.add("    the phone gave it: $load") }
                        }
                    }
                    if (status == 0) {
                        holdbackFor(tierTag).learned(
                            letters = cacheKey.text.length,
                            speechSeconds = totalSamples(lineAccum).toFloat() / activeSr,
                            workSeconds = (SystemClock.elapsedRealtime() - synthStartMs - waitedForPlaybackMs.get()) / 1000f
                        )
                    }
                    PerfLog.addLine(
                        label = "Line ${line.lineOrder + 1}",
                        chars = line.text.length,
                        audioSamples = totalSamples(lineAccum),
                        sampleRate = activeSr,
                        engineMs = SystemClock.elapsedRealtime() - synthStartMs - waitedForPlaybackMs.get(),
                        firstChunkMs = firstChunkMs.get(),
                        status = status,
                        transcriptMode = transcriptMode
                    )
                    if (!isActive || status == -5) {
                        finishedNormally = false
                        break
                    }
                    if (status == 0 && lineAccum.isNotEmpty()) {
                        audioCache.writeLinePcm(cacheKey, concatFloatArrays(lineAccum), activeSr)
                    } else if (status != 0) {
                        if (errMsg.isNotBlank()) {
                            _state.value = _state.value.copy(statusHint = "Reading stopped: $errMsg")
                        }
                        if (status == -4) {
                            finishedNormally = false
                            break
                        }
                    }
                    packetQueue.send(PlaybackPacket.LineEnded)
                }

                if (isActive && finishedNormally) {
                    packetQueue.send(PlaybackPacket.ChapterDone)
                }
            } finally {
                packetQueue.close()
            }

            consumerJob.join()

            if (isActive) {
                stopPlaybackFgs()
                if (finishedNormally) {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        isSynthesizing = false,
                        statusHint = "Chapter finished"
                    )
                    onChapterFinished()
                    scope.launch { goOnToNextChapter(bookId, chapterIndex) }
                } else {
                    _state.value = _state.value.copy(isPlaying = false, isSynthesizing = false)
                    focus.release()
                }
            }
        }
    }

    /**
     * 后台一键「缓存本章」：逐句预合成整章音频到本地 WAV 缓存（保留原生采样率），完成后 0 CPU / 0 耗电秒播。
     */
    fun startChapterPrecache(
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        scriptLines: List<ScriptLine>,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>
    ) {
        if (scriptLines.isEmpty()) return
        if (!modelManager.isTtsCoreReady()) {
            _state.value = _state.value.copy(statusHint = "Download a speech engine on the Models tab first.")
            return
        }
        val engineId = modelManager.resolveEffectiveTtsEngineId()
        val isCustomVits = engineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        val voiceMap = voices.associateBy { it.id }
        val charMap = characters.associateBy { it.characterId }
        val fallbackVoice = if (isCustomVits) {
            builtinCustomVoice
        } else {
            voices.firstOrNull { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile }
        }
        if (fallbackVoice == null) {
            _state.value = _state.value.copy(statusHint = "Add a voice on the Voices tab first.")
            return
        }

        stopPlaybackInternal(stopFgs = false)
        cancelPrecacheInternal(stopFgs = false)

        val tierTag = modelManager.activeTtsTierTag()
        val modelVersion = modelManager.activeModelVersionTag()
        val speedSnapshot = if (isCustomVits) _state.value.playbackSpeed else 1.0f
        val speedBucket = ChapterAudioCacheManager.formatSpeedBucket(speedSnapshot)
        val langOverride = _state.value.languageOverride
        val total = scriptLines.size

        startPlaybackFgs("Caching · $bookTitle")

        precacheJob = scope.launch {
            val keys = scriptLines.map { line ->
                val assigned = resolveVoiceForLine(isCustomVits, charMap[line.characterId], voiceMap, fallbackVoice)
                    ?: fallbackVoice
                buildLineKey(bookId, chapterIndex, tierTag, modelVersion, speedBucket, assigned.id, line, langOverride) to assigned
            }

            var done = keys.count { (k, _) -> audioCache.isCached(k) }
            if (done >= total) {
                stopPlaybackFgs()
                _state.value = _state.value.copy(
                    isPrecaching = false,
                    precacheBookId = bookId,
                    precacheChapterIndex = chapterIndex,
                    precacheDone = total,
                    precacheTotal = total,
                    statusHint = "Whole chapter cached ($total/$total lines). It will play instantly."
                )
                return@launch
            }

            _state.value = _state.value.copy(
                isPrecaching = true,
                precacheWholeBook = false,
                precacheBookId = bookId,
                precacheChapterIndex = chapterIndex,
                precacheDone = done,
                precacheTotal = total,
                statusHint = "Caching chapter ($done/$total)…"
            )

            val d = ensureDaemonBound()
            if (d == null) {
                stopPlaybackFgs()
                _state.value = _state.value.copy(isPrecaching = false, statusHint = "Can't connect to the speech engine")
                return@launch
            }
            val (ok, errHint, activeSr) = loadActiveEngineOnDaemon(d)
            if (!ok) {
                stopPlaybackFgs()
                _state.value = _state.value.copy(isPrecaching = false, statusHint = errHint)
                return@launch
            }

            val awake = CachingAwake(context)
            awake.hold()
            val run = try {
                cacheChapterLines(d, activeSr, isCustomVits, tierTag, speedSnapshot, scriptLines, keys) {
                    done++
                    _state.value = _state.value.copy(
                        precacheDone = done,
                        statusHint = "Caching chapter ($done/$total)…"
                    )
                }
            } finally {
                awake.release()
            }

            if (isActive) {
                stopPlaybackFgs()
                _state.value = _state.value.copy(
                    isPrecaching = false,
                    precacheDone = done,
                    statusHint = when {
                        run.problem.isNotBlank() -> "Caching stopped ($done/$total lines saved): ${run.problem}"
                        run.stopped -> "Caching paused ($done/$total lines saved)"
                        else -> "Chapter cached ($done/$total lines). It will play instantly."
                    }
                )
            }
        }
    }

    /** English fork: how caching one chapter ended. [problem] is set when it gave up because of an error. */
    private class CacheRun(val stopped: Boolean, val problem: String)

    /**
     * English fork: makes and saves every line of one chapter that is not cached yet. Shared by
     * "Cache chapter" and "Cache whole book". Gives up after three failed lines in a row, so a PC
     * companion that went away stops the job with a reason instead of skipping the rest of the book.
     */
    private suspend fun cacheChapterLines(
        d: ITtsDaemon,
        activeSr: Int,
        isCustomVits: Boolean,
        tierTag: String,
        speedSnapshot: Float,
        scriptLines: List<ScriptLine>,
        keys: List<Pair<LineAudioKey, VoiceProfileEntity>>,
        onLineCached: () -> Unit
    ): CacheRun {
        val job = currentCoroutineContext()[Job]
        val stillWanted = { job?.isActive != false }
        var failuresInARow = 0
        for (idx in scriptLines.indices) {
            if (!stillWanted()) return CacheRun(true, "")
            val line = scriptLines[idx]
            val nextLine = scriptLines.getOrNull(idx + 1)
            val isParagraphEnd = nextLine == null || nextLine.paragraphIndex != line.paragraphIndex
            val (key, assigned) = keys[idx]
            if (audioCache.isCached(key)) continue

            if (isCustomVits) {
                val (status, errMsg, rawLinePcm) = synthesizeCustomVitsLine(
                    d = d,
                    line = line,
                    isParagraphEnd = isParagraphEnd,
                    speed = speedSnapshot,
                    speakerId = speakerIdForVoiceId(assigned.id),
                    sampleRate = activeSr,
                    isJobActive = stillWanted
                )
                if (!stillWanted() || status == -5) return CacheRun(true, "")
                if (status == 0 && rawLinePcm.isNotEmpty()) {
                    audioCache.writeLinePcm(key, rawLinePcm, activeSr)
                    failuresInARow = 0
                    onLineCached()
                } else if (status == -4) {
                    daemon = null
                    return CacheRun(true, errMsg)
                } else if (status != 0 && ++failuresInARow >= 3) {
                    return CacheRun(true, errMsg.ifBlank { "the speech engine returned no audio" })
                }
                continue
            }

            val (spkPath, codesPath) = ensureVoiceEmbeddingReady(
                d = d,
                assigned = assigned,
                tierTag = tierTag,
                showHint = false
            )
            val maxTokens = SentenceSplitter.estimateMaxTokens(key.text)
            val useTranscript = com.voiceread.book.ShortLines.cloneWithWords(key.text, perfSettings.state.value.useTranscript)
            val refTextArg = if (useTranscript) assigned.refText else ""
            val codesArg = if (useTranscript) codesPath else ""
            val transcriptMode = refTextArg.isNotBlank() && (codesArg.isNotBlank() || tierTag == "pc")
            val repPenalty = if (transcriptMode) 1.5f else 1.25f
            val synthStartMs = SystemClock.elapsedRealtime()
            val firstChunkMs = AtomicLong(-1L)
            val chunks = ArrayList<FloatArray>(16)
            val lineDone = CompletableDeferred<Pair<Int, String>>()

            try {
                d.setExpression(Expression.temperature(_state.value.expression))
                d.synthesizeStream(
                    key.text,
                    key.lang,
                    spkPath,
                    codesArg,
                    refTextArg,
                    assigned.cleanWavPath,
                    maxTokens,
                    repPenalty,
                    object : ITtsStreamCallback.Stub() {
                        override fun onPcmChunk(pcm24k: FloatArray): Boolean {
                            if (!stillWanted()) return false
                            firstChunkMs.compareAndSet(-1L, SystemClock.elapsedRealtime() - synthStartMs)
                            chunks.add(pcm24k.copyOf())
                            return stillWanted()
                        }

                        override fun onComplete(statusCode: Int, errorMessage: String?) {
                            lineDone.complete(statusCode to errorMessage.orEmpty())
                        }
                    }
                )
            } catch (_: DeadObjectException) {
                daemon = null
                lineDone.complete(-4 to "The speech engine stopped unexpectedly")
            } catch (t: Throwable) {
                lineDone.complete(-3 to (t.message ?: "Caching error"))
            }

            val (status, errMsg) = lineDone.await()
            PerfLog.addLine(
                label = "Cache line ${line.lineOrder + 1}",
                chars = line.text.length,
                audioSamples = totalSamples(chunks),
                sampleRate = activeSr,
                engineMs = SystemClock.elapsedRealtime() - synthStartMs,
                firstChunkMs = firstChunkMs.get(),
                status = status,
                transcriptMode = transcriptMode
            )
            if (!stillWanted() || status == -5) return CacheRun(true, "")
            if (status == 0 && chunks.isNotEmpty()) {
                audioCache.writeLinePcm(key, concatFloatArrays(chunks), activeSr)
                failuresInARow = 0
                onLineCached()
            } else if (status == -4) {
                return CacheRun(true, errMsg)
            } else if (status != 0 && ++failuresInARow >= 3) {
                return CacheRun(true, errMsg.ifBlank { "the speech engine returned no audio" })
            }
        }
        return CacheRun(false, "")
    }

    /** English fork: one line of a chapter as "Hand the book to the PC" needs it. */
    class PcHandoffLine(
        /** Where the line's sound belongs in the audio cache. */
        val key: LineAudioKey,
        val voiceName: String,
        val voiceWav: File,
        val voiceTranscript: String,
        /** What a live line would ask of the PC. */
        val request: CompanionClient.JobLine
    )

    /**
     * English fork: the lines of one chapter the PC still has to make for "Hand the book to the PC"
     * (see [PcBookHandoff]): each with its place in the audio cache and the very request a live PC
     * line sends, so the sound the PC makes by itself is the sound it would have made live. Lines
     * already cached, empty lines and lines whose voice has no recording are left out. Null when
     * the PC companion is not the engine in use.
     */
    fun pcHandoffLines(
        bookId: String,
        chapterIndex: Int,
        lines: List<ScriptLine>,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>
    ): List<PcHandoffLine>? {
        if (modelManager.resolveEffectiveTtsEngineId() != ModelDownloadManager.PACK_TTS_PC) return null
        val voiceMap = voices.associateBy { it.id }
        val charMap = characters.associateBy { it.characterId }
        val fallbackVoice = voices.firstOrNull { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile } ?: return emptyList()
        val tierTag = modelManager.activeTtsTierTag()
        val modelVersion = modelManager.activeModelVersionTag()
        val speedBucket = ChapterAudioCacheManager.formatSpeedBucket(1.0f)
        val langOverride = _state.value.languageOverride
        val useTranscript = perfSettings.state.value.useTranscript
        val temperature = Expression.temperature(_state.value.expression)
        return lines.mapNotNull { line ->
            val assigned = resolveVoiceForLine(false, charMap[line.characterId], voiceMap, fallbackVoice) ?: fallbackVoice
            val key = buildLineKey(bookId, chapterIndex, tierTag, modelVersion, speedBucket, assigned.id, line, langOverride)
            if (key.text.isBlank() || key.text.length > MAX_HANDOFF_LINE_CHARS || audioCache.isCached(key)) return@mapNotNull null
            val wav = File(assigned.cleanWavPath).takeIf { assigned.cleanWavPath.isNotBlank() && it.isFile } ?: return@mapNotNull null
            val transcript = if (com.voiceread.book.ShortLines.cloneWithWords(key.text, useTranscript)) assigned.refText else ""
            val voiceName = CompanionClient.voiceName(wav.absolutePath, wav.length(), wav.lastModified(), transcript)
            PcHandoffLine(
                key = key,
                voiceName = voiceName,
                voiceWav = wav,
                voiceTranscript = transcript,
                request = CompanionClient.JobLine(
                    text = key.text,
                    voice = voiceName,
                    language = key.lang,
                    maxNewTokens = SentenceSplitter.estimateMaxTokens(key.text),
                    repetitionPenalty = if (transcript.isNotBlank()) 1.5f else 1.25f,
                    temperature = temperature
                )
            )
        }
    }

    /**
     * English fork: "Cache whole book". Makes every chapter's audio now, starting at [startChapter]
     * and wrapping round to the beginning, and keeps it on the phone for listening anywhere. Uses
     * whichever engine is selected (the PC companion when it is on). Lines already cached are
     * skipped, so it can be stopped and continued.
     */
    fun startBookPrecache(
        bookId: String,
        bookTitle: String,
        chapterCount: Int,
        startChapter: Int,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>,
        loadChapterLines: suspend (chapterIndex: Int) -> List<ScriptLine>
    ) {
        if (chapterCount <= 0) return
        if (!modelManager.isTtsCoreReady()) {
            _state.value = _state.value.copy(statusHint = "Download a speech engine on the Models tab first.")
            return
        }
        val engineId = modelManager.resolveEffectiveTtsEngineId()
        val isCustomVits = engineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS
        val voiceMap = voices.associateBy { it.id }
        val charMap = characters.associateBy { it.characterId }
        val fallbackVoice = if (isCustomVits) {
            builtinCustomVoice
        } else {
            voices.firstOrNull { it.cleanWavPath.isNotBlank() && File(it.cleanWavPath).isFile }
        }
        if (fallbackVoice == null) {
            _state.value = _state.value.copy(statusHint = "Add a voice on the Voices tab first.")
            return
        }

        stopPlaybackInternal(stopFgs = false)
        cancelPrecacheInternal(stopFgs = false)

        val tierTag = modelManager.activeTtsTierTag()
        val modelVersion = modelManager.activeModelVersionTag()
        val speedSnapshot = if (isCustomVits) _state.value.playbackSpeed else 1.0f
        val speedBucket = ChapterAudioCacheManager.formatSpeedBucket(speedSnapshot)
        val langOverride = _state.value.languageOverride
        val first = startChapter.coerceIn(0, chapterCount - 1)
        val order = (first until chapterCount) + (0 until first)

        startPlaybackFgs("Caching book · $bookTitle")

        precacheJob = scope.launch {
            audioCache.setBookKept(bookId, true)
            _state.value = _state.value.copy(
                isPrecaching = true,
                precacheWholeBook = true,
                precacheBookId = bookId,
                precacheChapterIndex = first,
                precacheDone = 0,
                precacheTotal = 0,
                precacheChaptersDone = 0,
                precacheChapterCount = chapterCount,
                statusHint = "Caching book…"
            )

            var daemonForBook: ITtsDaemon? = null
            var activeSr = DEFAULT_SAMPLE_RATE
            var chaptersDone = 0
            var linesMissed = 0
            var ending = ""          // why it stopped early, when it did
            var cancelled = false
            val awake = CachingAwake(context)
            try {
                for (chapterIndex in order) {
                    if (!isActive) { cancelled = true; break }
                    val lines = loadChapterLines(chapterIndex)
                    val keys = lines.map { line ->
                        val assigned = resolveVoiceForLine(isCustomVits, charMap[line.characterId], voiceMap, fallbackVoice)
                            ?: fallbackVoice
                        buildLineKey(bookId, chapterIndex, tierTag, modelVersion, speedBucket, assigned.id, line, langOverride) to assigned
                    }
                    val total = lines.size
                    var done = keys.count { (k, _) -> audioCache.isCached(k) }
                    val progress = "chapter ${chaptersDone + 1} of $chapterCount"
                    _state.value = _state.value.copy(
                        precacheChapterIndex = chapterIndex,
                        precacheDone = done,
                        precacheTotal = total,
                        precacheChaptersDone = chaptersDone,
                        statusHint = "Caching book: $progress ($done/$total)…"
                    )
                    if (done < total) {
                        if (audioCache.freeBytes() < ChapterAudioCacheManager.MIN_FREE_BYTES) {
                            ending = "the phone is almost out of storage"
                            break
                        }
                        // the engine is started on the first chapter that needs it, so a book that is
                        // already fully cached finishes without the PC or the engine
                        if (daemonForBook == null) {
                            val bound = ensureDaemonBound()
                            if (bound == null) {
                                ending = "can't connect to the speech engine"
                                break
                            }
                            val (ok, errHint, loadedSr) = loadActiveEngineOnDaemon(bound)
                            if (!ok) {
                                ending = errHint
                                break
                            }
                            activeSr = loadedSr
                            daemonForBook = bound
                        }
                        val d = daemonForBook ?: break
                        awake.hold()
                        val run = cacheChapterLines(d, activeSr, isCustomVits, tierTag, speedSnapshot, lines, keys) {
                            done++
                            _state.value = _state.value.copy(
                                precacheDone = done,
                                statusHint = "Caching book: $progress ($done/$total)…"
                            )
                        }
                        if (run.problem.isNotBlank()) {
                            ending = run.problem
                            break
                        }
                        if (run.stopped || !isActive) { cancelled = true; break }
                        linesMissed += total - done
                    }
                    chaptersDone++
                }
            } finally {
                awake.release()
            }

            if (isActive && !cancelled) {
                stopPlaybackFgs()
                val finished = chaptersDone >= chapterCount
                _state.value = _state.value.copy(
                    isPrecaching = false,
                    precacheWholeBook = false,
                    precacheChaptersDone = chaptersDone,
                    statusHint = when {
                        ending.isNotBlank() -> "Book caching stopped after $chaptersDone of $chapterCount chapters: $ending"
                        finished && linesMissed > 0 -> "Book cached, except $linesMissed lines that produced no audio."
                        else -> "Whole book cached. It will play anywhere."
                    }
                )
            }
        }
    }

    /**
     * English fork: keeps the processor and Wi-Fi awake while audio is being cached with the screen
     * off. Nothing is playing during caching, so without this the phone can go to sleep part way.
     * Each caching job has its own, so a job that is ending cannot release the next job's.
     */
    private class CachingAwake(context: Context) {
        private val wake: PowerManager.WakeLock? = runCatching {
            (context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceRead:caching")
                .apply { setReferenceCounted(false) }
        }.getOrNull()

        @Suppress("DEPRECATION")
        private val wifi: WifiManager.WifiLock? = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "VoiceRead:caching")
                .apply { setReferenceCounted(false) }
        }.getOrNull()

        /** Safe to call again for each chapter: it restarts the two-hour limit. */
        fun hold() {
            runCatching { wake?.acquire(2L * 60L * 60L * 1000L) }
            runCatching { wifi?.acquire() }
        }

        fun release() {
            runCatching { if (wake?.isHeld == true) wake.release() }
            runCatching { if (wifi?.isHeld == true) wifi.release() }
        }
    }

    /**
     * 单阶段定制 VITS 行合成：中文有声书规整 + 34 字短句切分 + 声学级变速 + 标点分级纯零停顿拼接。
     */
    private suspend fun synthesizeCustomVitsLine(
        d: ITtsDaemon,
        line: ScriptLine,
        isParagraphEnd: Boolean,
        speed: Float,
        speakerId: Int,
        sampleRate: Int,
        isJobActive: () -> Boolean
    ): Triple<Int, String, FloatArray> {
        val splitChunks = SentenceSplitter.splitForCustomVitsWithPauses(
            text = line.text,
            maxChars = SentenceSplitter.MAX_CHARS_CUSTOM_VITS,
            isParagraphEnd = isParagraphEnd,
            isDialogueEnd = line.isDialogue
        )
        if (splitChunks.isEmpty()) {
            return Triple(0, "", FloatArray(0))
        }

        val assembled = ArrayList<FloatArray>(splitChunks.size * 2)
        for (chunk in splitChunks) {
            if (!isJobActive()) return Triple(-5, "", FloatArray(0))
            val subPieces = ArrayList<FloatArray>(8)
            val done = CompletableDeferred<Pair<Int, String>>()
            try {
                d.synthesizeStreamWithSpeedAndSpeaker(
                    chunk.text,
                    "chinese",
                    "",
                    "",
                    "",
                    "",
                    0,
                    1.0f,
                    speed,
                    speakerId,
                    object : ITtsStreamCallback.Stub() {
                        override fun onPcmChunk(pcm: FloatArray): Boolean {
                            if (!isJobActive()) return false
                            subPieces.add(pcm.copyOf())
                            return isJobActive()
                        }

                        override fun onComplete(statusCode: Int, errorMessage: String?) {
                            done.complete(statusCode to errorMessage.orEmpty())
                        }
                    }
                )
            } catch (_: DeadObjectException) {
                done.complete(-4 to "The speech engine stopped unexpectedly. Try again.")
            } catch (t: Throwable) {
                done.complete(-3 to (t.message ?: "Synthesis error"))
            }
            val (status, errMsg) = done.await()
            if (status != 0) return Triple(status, errMsg, FloatArray(0))
            if (subPieces.isNotEmpty()) {
                assembled.addAll(subPieces)
                val pauseSamples = ((sampleRate.toLong() * chunk.pauseAfterMs) / 1000L).toInt().coerceAtLeast(0)
                if (pauseSamples > 0) {
                    assembled.add(FloatArray(pauseSamples))
                }
            }
        }
        return Triple(0, "", concatFloatArrays(assembled))
    }

    private fun applyPlaybackDspIfNeeded(
        pcm: FloatArray,
        sampleRate: Int,
        isCustomVits: Boolean
    ): FloatArray {
        val preset = currentDspPreset()
        if (!isCustomVits && preset == DspPreset.RAW_BYPASS) return pcm
        return AudioDspPostProcessor.process(pcm = pcm, sampleRate = sampleRate, preset = preset)
    }

    private suspend fun sendPcmInChunks(
        queue: Channel<PlaybackPacket>,
        pcm: FloatArray,
        sampleRate: Int
    ) {
        val step = (sampleRate / 2).coerceAtLeast(4096)
        var off = 0
        while (off < pcm.size) {
            val end = minOf(off + step, pcm.size)
            queue.send(PlaybackPacket.AudioChunk(pcm.copyOfRange(off, end), sampleRate))
            off = end
        }
    }

    fun cancelPrecache() {
        cancelPrecacheInternal(stopFgs = true)
    }

    private fun cancelPrecacheInternal(stopFgs: Boolean) {
        val wasPrecaching = precacheJob?.isActive == true
        precacheJob?.cancel()
        precacheJob = null
        if (wasPrecaching) {
            runCatching { daemon?.cancelCurrent() }
            if (stopFgs) stopPlaybackFgs()
            _state.value = _state.value.copy(
                isPrecaching = false,
                precacheWholeBook = false,
                statusHint = "Caching stopped (finished lines kept)"
            )
        }
    }

    private suspend fun ensureVoiceEmbeddingReady(
        d: ITtsDaemon,
        assigned: VoiceProfileEntity,
        tierTag: String,
        showHint: Boolean
    ): Pair<String, String> {
        // the PC companion builds its own voiceprint from the clip the phone uploads
        if (tierTag == "custom_vits" || tierTag == "pc") return "" to ""
        val tierSpkFile = if (tierTag == "fast") {
            File(assigned.dirPath, "openvoice_se.bin")
        } else {
            File(assigned.dirPath, "speaker_emb_$tierTag.bin")
        }
        val tierCodesFile = if (tierTag == "fast") {
            File(assigned.dirPath, "openvoice_codes_unused.bin")
        } else {
            File(assigned.dirPath, "ref_codes_$tierTag.bin")
        }

        var spkPath = if (tierSpkFile.isFile) tierSpkFile.absolutePath else ""
        var codesPath = if (tierTag != "fast" && tierCodesFile.isFile) tierCodesFile.absolutePath else ""

        if (spkPath.isBlank() && File(assigned.cleanWavPath).isFile) {
            if (showHint) {
                _state.value = _state.value.copy(
                    statusHint = "Building the voiceprint for “${assigned.customName}” (first time only)…"
                )
            }
            val extractStartMs = SystemClock.elapsedRealtime()
            val extractedOk = runCatching {
                d.extractVoiceLatents(
                    assigned.cleanWavPath,
                    tierSpkFile.absolutePath,
                    if (tierTag == "fast") "" else tierCodesFile.absolutePath
                )
            }.getOrDefault(false)
            PerfLog.add(
                "Voiceprint for “${assigned.customName}” built in " +
                    PerfLog.seconds(SystemClock.elapsedRealtime() - extractStartMs) +
                    if (extractedOk) "" else " (failed)"
            )
            if (extractedOk && tierSpkFile.isFile) {
                spkPath = tierSpkFile.absolutePath
                codesPath = if (tierTag != "fast" && tierCodesFile.isFile) tierCodesFile.absolutePath else ""
                if (tierTag != "fast") {
                    onLatentsExtracted(assigned.id, spkPath, codesPath)
                }
            }
        }
        return spkPath to codesPath
    }

    private fun totalSamples(chunks: List<FloatArray>): Long {
        var total = 0L
        for (c in chunks) total += c.size
        return total
    }

    private fun concatFloatArrays(chunks: List<FloatArray>): FloatArray {
        var total = 0
        for (c in chunks) total += c.size
        val out = FloatArray(total)
        var pos = 0
        for (c in chunks) {
            c.copyInto(out, pos)
            pos += c.size
        }
        return out
    }

    fun stopPlaybackOnly() {
        focus.release()
        stopPlaybackInternal(stopFgs = true)
    }

    /**
     * English fork: stops reading after [minutes], or with [SLEEP_AT_CHAPTER_END] when the chapter
     * being read ends; 0 turns the timer off.
     */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        _state.update { it.copy(sleepMinutesLeft = minutes.coerceAtLeast(0), sleepAtChapterEnd = minutes == SLEEP_AT_CHAPTER_END) }
        if (minutes <= 0) return
        sleepJob = scope.launch {
            val until = android.os.SystemClock.elapsedRealtime() + minutes * 60_000L
            while (true) {
                val left = until - android.os.SystemClock.elapsedRealtime()
                if (left <= 0) break
                _state.update { it.copy(sleepMinutesLeft = ((left + 59_999L) / 60_000L).toInt()) }
                delay(minOf(left, 15_000L))
            }
            sleepJob = null
            stopPlaybackOnly()
            _state.update { it.copy(sleepMinutesLeft = 0, statusHint = "Sleep timer: reading stopped") }
        }
    }

    /** English fork: the next or the previous chapter of the book being read, for the buttons on headphones and the lock screen. */
    fun skipChapter(by: Int) {
        val session = lastSession ?: return
        scope.launch {
            val target = session.chapterIndex + by
            if (target < 0) return@launch
            val chapter = runCatching { loadChapter(session.bookId, target) }.getOrNull() ?: return@launch
            if (chapter.lines.isEmpty() || lastSession !== session) return@launch
            startChapterPlayback(
                session.bookId, chapter.bookTitle, target, chapter.chapterTitle, chapter.lines, 0, chapter.characters, chapter.voices
            )
        }
    }

    /** After a chapter has been read to its end: the next one that has anything in it, unless the sleep timer says stop. */
    private suspend fun goOnToNextChapter(bookId: String, finished: Int) {
        fun stillThere() = lastSession?.let { it.bookId == bookId && it.chapterIndex == finished } == true && !_state.value.isPlaying
        if (_state.value.sleepAtChapterEnd) {
            focus.release()
            _state.update { it.copy(sleepAtChapterEnd = false, statusHint = "Sleep timer: stopped at the end of the chapter") }
            return
        }
        for (next in finished + 1..finished + 8) {
            val chapter = runCatching { loadChapter(bookId, next) }.getOrNull()
            // the listener has started something else in the meantime
            if (!stillThere()) return
            if (chapter == null) break
            if (chapter.lines.isEmpty()) continue
            startChapterPlayback(bookId, chapter.bookTitle, next, chapter.chapterTitle, chapter.lines, 0, chapter.characters, chapter.voices)
            return
        }
        focus.release()
        _state.update { it.copy(statusHint = "The end of the book") }
    }

    private fun stopPlaybackInternal(stopFgs: Boolean) {
        playbackJob?.cancel()
        playbackJob = null
        runCatching { daemon?.cancelCurrent() }
        releaseAudioTrack()
        if (stopFgs) {
            stopPlaybackFgs()
        }
        _state.value = _state.value.copy(isPlaying = false, isSynthesizing = false)
    }

    /** 主动销毁 :tts 独立子进程，立即向操作系统归还全部推理内存 */
    fun releaseTtsMemoryNow() {
        prewarmJob?.cancel()
        prewarmJob = null
        cancelPrecacheInternal(stopFgs = false)
        stopPlaybackOnly()
        runCatching { daemon?.releaseAndKill() }
        runCatching { context.unbindService(connection) }
        daemon = null
        fgsActive = false
        _state.value = _state.value.copy(
            ttsProcessAlive = false,
            statusHint = "Speech engine memory released"
        )
    }

    private fun startPlaybackFgs(bookTitle: String) {
        runCatching {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TtsDaemonService::class.java).apply {
                    action = TtsDaemonService.ACTION_START_PLAYBACK_FGS
                    putExtra(TtsDaemonService.EXTRA_BOOK_TITLE, bookTitle)
                }
            )
            fgsActive = true
        }
    }

    private fun ensurePersistentPlaybackBarRunning() {
        runCatching {
            ContextCompat.startForegroundService(
                context,
                Intent(context, PlaybackStatusBarService::class.java).apply {
                    action = PlaybackStatusBarService.ACTION_ENSURE_ACTIVE
                }
            )
        }
    }

    private fun stopPlaybackFgs() {
        if (!fgsActive) return
        fgsActive = false
        runCatching {
            context.startService(
                Intent(context, TtsDaemonService::class.java).setAction(TtsDaemonService.ACTION_STOP_PLAYBACK_FGS)
            )
        }
    }

    private fun trackRate(sampleRate: Int): Int = sampleRate.takeIf { it in 8000..96000 } ?: DEFAULT_SAMPLE_RATE

    /** What Android last said about the output, for [stampTrack] at [stampSpeed]. */
    private val stamp = AudioTimestamp()
    private var stampTrack: AudioTrack? = null
    private var stampSpeed = 1f
    private var stampKnown = false
    private var stampReadAt = 0L
    private var heardClock: HeardClock? = null

    /** English fork: the frame of the current track that is coming out of the speaker now. */
    private fun heardFrame(): Long = synchronized(stamp) {
        val track = audioTrack ?: return 0L
        runCatching {
            val taken = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            val now = System.nanoTime()
            // asking is not free, so a few times a second; in between the figure is carried forward
            if (track !== stampTrack || stampSpeed != trackSpeed || !stampKnown || now - stampReadAt > STAMP_AGE_NANOS) {
                if (track !== stampTrack || heardClock == null) heardClock = HeardClock(audioTrackSampleRate)
                stampKnown = track.getTimestamp(stamp)
                stampTrack = track
                stampSpeed = trackSpeed
                stampReadAt = now
            }
            val clock = heardClock ?: HeardClock(audioTrackSampleRate).also { heardClock = it }
            clock.heard(
                stampFrame = if (stampKnown) stamp.framePosition else -1L,
                stampNanos = stamp.nanoTime,
                nowNanos = now,
                speed = trackSpeed,
                taken = taken
            )
        }.getOrDefault(0L)
    }

    /** The output's delay as measured on the current track, or null when it has not been measured. */
    private fun outputDelayMs(): Long? = synchronized(stamp) { heardClock?.takeIf { it.measured }?.lagMs }

    private fun releaseAudioTrack() {
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        }
        synchronized(stamp) {
            stampTrack = null
            stampKnown = false
            heardClock = null
        }
        audioTrack = null
        audioTrackSampleRate = 0
    }

    /**
     * 原生采样率自适应 AudioTrack：24kHz 与 44.1kHz 自动无损直通，切换采样率时平滑重建。
     */
    private fun ensureAudioTrackStarted(sampleRate: Int) {
        val safeSr = trackRate(sampleRate)
        if (audioTrack != null && audioTrackSampleRate == safeSr) {
            applyTrackSpeed()
            return
        }
        releaseAudioTrack()
        val minBuf = AudioTrack.getMinBufferSize(
            safeSr,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(safeSr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 4, safeSr * 4 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply {
                // English fork: by default a track plays nothing until its whole queue (two seconds
                // here) has been filled, at its start and again after it has run dry for a second.
                // A one-word sentence then sits unheard until enough of the NEXT sentence has been
                // made, and the two come out together. Start as soon as there is sound instead.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { setStartThresholdInFrames((safeSr * START_AFTER_MS / 1000).coerceAtLeast(1)) }
                }
                play()
            }
        audioTrackSampleRate = safeSr
        applyTrackSpeed()
        Log.i(TAG, "Started native AudioTrack at ${safeSr}Hz (zero resampling)")
    }
}
