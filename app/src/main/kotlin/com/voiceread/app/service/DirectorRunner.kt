package com.voiceread.app.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.voiceread.app.data.VoiceReadRepository
import com.voiceread.companion.CompanionClient
import com.voiceread.companion.SavedPc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the PC director is doing right now, for the Characters screen. */
data class DirectorJobState(
    val bookId: String = "",
    val running: Boolean = false,
    val chapter: Int = 0,
    val total: Int = 0,
    /** The last thing to tell the reader about [bookId]: a result or a problem. */
    val message: String = "",
    val failed: Boolean = false
)

/**
 * English fork: runs the PC director over one book at a time. The phone only carries text to the PC
 * and answers back, but a long book takes a while, so the job outlives the screen that started it
 * and keeps the phone and its Wi-Fi awake until it ends.
 */
class DirectorRunner(private val context: Context, private val repository: VoiceReadRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(DirectorJobState())
    val state: StateFlow<DirectorJobState> = _state.asStateFlow()

    @Volatile
    private var stopRequested = false

    @Volatile
    private var client: CompanionClient? = null

    /** Starts reading [bookId] on [pc]. Does nothing while another book is being read. */
    @Synchronized
    fun start(bookId: String, pc: SavedPc, redo: Boolean) {
        if (_state.value.running) return
        stopRequested = false
        _state.value = DirectorJobState(bookId = bookId, running = true)
        scope.launch {
            val awake = Awake(context)
            awake.hold()
            try {
                val c = CompanionClient(pc.address, pc.pairingCode)
                client = c
                if (!c.canDirect()) {
                    finish(bookId, "${pc.name.ifBlank { "This PC" }} has no director. Update the PC companion, and start it without VOICEREAD_DIRECTOR=0.", failed = true)
                    return@launch
                }
                repository.updateCastMode(bookId, VoiceReadRepository.MODE_PC_DIRECTOR)
                val outcome = repository.directBook(bookId, c, redo, shouldStop = { stopRequested }) { chapter, total ->
                    awake.hold()
                    _state.value = _state.value.copy(chapter = chapter, total = total)
                }
                val newcomers = when (outcome.newCharacters.size) {
                    0 -> ""
                    1 -> " New character: ${outcome.newCharacters.single()}."
                    else -> " New characters: ${outcome.newCharacters.joinToString(", ")}."
                }
                finish(
                    bookId,
                    if (outcome.stopped) "Stopped. ${outcome.chaptersWithLabels} of ${outcome.chaptersTotal} chapters are done; run it again to carry on.$newcomers"
                    else "Done: all ${outcome.chaptersTotal} chapters read by the PC director.$newcomers",
                    failed = false
                )
            } catch (e: Exception) {
                val why = when {
                    stopRequested -> "Stopped. Chapters already done are kept; run it again to carry on."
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

        /** Called again for each chapter: it restarts the one-hour limit. */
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
