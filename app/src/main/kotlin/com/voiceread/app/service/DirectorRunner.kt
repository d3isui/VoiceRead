package com.voiceread.app.service

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.voiceread.app.data.VoiceReadRepository
import com.voiceread.cast.VoiceCasting
import com.voiceread.companion.CompanionClient
import com.voiceread.companion.SavedPc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the PC director is doing right now, for the Characters screen and the notification. */
data class DirectorJobState(
    val bookId: String = "",
    val running: Boolean = false,
    /** [PHASE_READ]: [chapter] of [total]. The voice phases: [step] of [steps], about [who]. */
    val phase: String = PHASE_READ,
    val chapter: Int = 0,
    val total: Int = 0,
    val who: String = "",
    val step: Int = 0,
    val steps: Int = 0,
    val pcName: String = "",
    /** The last thing to tell the reader about [bookId]: a result or a problem. */
    val message: String = "",
    val failed: Boolean = false
) {
    /** One line saying what is going on, or "" when nothing is. */
    fun progressLine(): String = when {
        !running -> ""
        phase == PHASE_NOTES -> "Gathering what the book says about each character"
        phase == PHASE_DESCRIBE -> "Working out how $who sounds ($step of $steps)"
        phase == PHASE_VOICE -> "Making ${who}’s voice ($step of $steps)"
        else -> "Reading chapter ${chapter.coerceAtLeast(1)} of ${total.coerceAtLeast(1)}"
    }

    companion object {
        const val PHASE_READ = "read"
        const val PHASE_NOTES = "notes"
        const val PHASE_DESCRIBE = "describe"
        const val PHASE_VOICE = "voice"
    }
}

/** Which characters "voices from the book" leaves alone, and the accent for books that name none. */
class VoicePlan(val skip: Set<String>, val accent: VoiceCasting.DefaultAccent)

/**
 * English fork: runs the PC director over one book at a time: who speaks each line and, when asked,
 * a voice for each character made from the book's description of them. The phone only carries text
 * to the PC and answers back, but a long book takes a while, so the job outlives the screen that
 * started it. While it runs, [DirectorJobService] shows a notification, which is what lets Android
 * leave the connection alone when the screen is off or another app is in front.
 */
class DirectorRunner(private val context: Context, private val repository: VoiceReadRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(DirectorJobState())
    val state: StateFlow<DirectorJobState> = _state.asStateFlow()

    @Volatile
    private var stopRequested = false

    @Volatile
    private var client: CompanionClient? = null

    /**
     * Starts reading [bookId] on [pc]; with [voices] it goes on to make the characters' voices.
     * Does nothing while another job is running.
     */
    fun start(bookId: String, pc: SavedPc, redo: Boolean, voices: VoicePlan? = null) = launch(bookId, pc) { c, awake ->
        if (!c.canDirect()) {
            return@launch Result("${pc.name.ifBlank { "This PC" }} has no director. Update the PC companion, and switch the director on in its control page.", failed = true)
        }
        if (voices != null && !c.canDesignVoices()) {
            return@launch Result("${pc.name.ifBlank { "This PC" }} can't make voices. Switch on “Describe a voice” in the PC companion's control page.", failed = true)
        }
        repository.updateCastMode(bookId, VoiceReadRepository.MODE_PC_DIRECTOR)
        val read = repository.directBook(bookId, c, redo, shouldStop = { stopRequested }) { chapter, total ->
            awake.hold()
            _state.value = _state.value.copy(phase = DirectorJobState.PHASE_READ, chapter = chapter, total = total)
        }
        val newcomers = when (read.newCharacters.size) {
            0 -> ""
            1 -> " New character: ${read.newCharacters.single()}."
            else -> " New characters: ${read.newCharacters.joinToString(", ")}."
        }
        if (read.stopped) {
            return@launch Result("Stopped. ${read.chaptersWithLabels} of ${read.chaptersTotal} chapters are done; run it again to carry on.$newcomers", failed = false)
        }
        if (voices == null) {
            return@launch Result("Done: all ${read.chaptersTotal} chapters read by the PC director.$newcomers", failed = false)
        }
        val cast = repository.castVoices(bookId, c, voices.skip, voices.accent, shouldStop = { stopRequested }) { phase, who, step, steps ->
            awake.hold()
            _state.value = _state.value.copy(phase = phase, who = who, step = step, steps = steps)
        }
        Result(voicesMessage(cast) + newcomers, failed = false)
    }

    /** One character's voice again: from [description] as written, or from a fresh look at the book. */
    fun recast(bookId: String, pc: SavedPc, characterId: String, description: String?, accent: VoiceCasting.DefaultAccent) = launch(bookId, pc) { c, awake ->
        if (!c.canDesignVoices()) {
            return@launch Result("${pc.name.ifBlank { "This PC" }} can't make voices. Switch on “Describe a voice” in the PC companion's control page.", failed = true)
        }
        if (description.isNullOrBlank() && !c.canDirect()) {
            return@launch Result("${pc.name.ifBlank { "This PC" }} has no director. Switch the director on in the PC companion's control page.", failed = true)
        }
        val cast = repository.recastVoice(bookId, characterId, description, c, accent) { phase, who, step, steps ->
            awake.hold()
            _state.value = _state.value.copy(phase = phase, who = who, step = step, steps = steps)
        }
        Result(voicesMessage(cast), failed = false)
    }

    private fun voicesMessage(cast: VoiceReadRepository.VoicesOutcome): String {
        val made = when (cast.made.size) {
            0 -> if (cast.stopped) "Stopped before any voice was made." else "No voices were made."
            1 -> "A voice was made for ${cast.made.single()} and saved on this phone."
            else -> "Voices were made for ${cast.made.joinToString(", ")} and saved on this phone."
        }
        val unclear = if (cast.unclear.isEmpty()) "" else " The director gave no usable answer for ${cast.unclear.joinToString(", ")}."
        val stopped = if (cast.stopped && cast.made.isNotEmpty()) " Stopped before the rest." else ""
        return made + unclear + stopped
    }

    private class Result(val message: String, val failed: Boolean)

    @Synchronized
    private fun launch(bookId: String, pc: SavedPc, work: suspend (CompanionClient, Awake) -> Result) {
        if (_state.value.running) return
        stopRequested = false
        _state.value = DirectorJobState(bookId = bookId, running = true, pcName = pc.name.ifBlank { pc.address })
        // the notification that keeps Android from closing the connection with the screen off
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DirectorJobService::class.java)) }
        scope.launch {
            val awake = Awake(context)
            awake.hold()
            try {
                val c = CompanionClient(pc.address, pc.pairingCode)
                client = c
                val result = work(c, awake)
                finish(bookId, result.message, result.failed)
            } catch (e: Exception) {
                val why = when {
                    stopRequested -> "Stopped. What was already done is kept; run it again to carry on."
                    e is CompanionClient.CompanionException -> e.message ?: "The PC companion could not be reached."
                    else -> "The PC director stopped: ${e.message ?: e.javaClass.simpleName}"
                }
                finish(bookId, why, failed = !stopRequested)
            } finally {
                client = null
                awake.release()
            }
        }
    }

    fun stop() {
        stopRequested = true
        client?.cancelDirecting()
    }

    /** Clears a finished job's message once the reader has seen it. */
    fun acknowledge() {
        val now = _state.value
        if (!now.running) _state.value = DirectorJobState()
    }

    private fun finish(bookId: String, message: String, failed: Boolean) {
        _state.value = DirectorJobState(bookId = bookId, running = false, message = message, failed = failed)
    }

    private class Awake(context: Context) {
        private val wake: PowerManager.WakeLock? = runCatching {
            (context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceRead:director")
                .apply { setReferenceCounted(false) }
        }.getOrNull()

        @Suppress("DEPRECATION")
        private val wifi: WifiManager.WifiLock? = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "VoiceRead:director")
                .apply { setReferenceCounted(false) }
        }.getOrNull()

        /** Called again for each step: it restarts the one-hour limit. */
        fun hold() {
            runCatching { wake?.acquire(60L * 60L * 1000L) }
            runCatching { wifi?.acquire() }
        }

        fun release() {
            runCatching { if (wake?.isHeld == true) wake.release() }
            runCatching { if (wifi?.isHeld == true) wifi.release() }
        }
    }
}
