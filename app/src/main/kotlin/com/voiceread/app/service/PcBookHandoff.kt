package com.voiceread.app.service

import android.content.Context
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.VoiceProfileEntity
import com.voiceread.cast.ScriptLine
import com.voiceread.companion.CompanionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** English fork: what the reader shows about a book handed to the PC. */
data class PcJobUi(
    /** True while the PC holds a job for this book. */
    val exists: Boolean = false,
    val pcName: String = "",
    val total: Int = 0,
    val made: Int = 0,
    val failed: Int = 0,
    /** Lines whose sound is on this phone. */
    val collected: Int = 0,
    /** The PC's word for the job: "working", "finished", "stopped", "waiting"; empty when it has not been asked yet. */
    val state: String = "",
    /** "" when idle, "sending" while the book is being handed over, "collecting" while sound is coming in. */
    val busy: String = "",
    /** The last thing worth telling the reader, in words. */
    val note: String = ""
)

/**
 * English fork: "Hand the book to the PC".
 *
 * Caching a whole book with the PC used to need the phone for all of it: the phone asked for every
 * line and waited for its sound. Here the phone sends the PC the whole book once (the lines that are
 * not on the phone yet, and the voices they use), the PC makes it by itself, and the phone collects
 * the sound later, whenever it is next open on the same network. The sound lands in the audio cache
 * exactly where live PC audio would, so afterwards the book plays anywhere.
 *
 * The job is reached with the same address and pairing code as everything else on the PC, and only
 * by its id, which this phone keeps. The PC holds the book's words and sound until the job is
 * collected or cancelled here; both delete them there.
 */
class PcBookHandoff(
    context: Context,
    private val controller: TtsPlaybackController,
    private val audioCache: ChapterAudioCacheManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = PcJobStore(File(context.applicationContext.filesDir, "pc_jobs"))
    private val companion = CompanionSettings.of(context)
    private val running = ConcurrentHashMap<String, Job>()

    private val _jobs = MutableStateFlow<Map<String, PcJobUi>>(emptyMap())
    val jobs: StateFlow<Map<String, PcJobUi>> = _jobs.asStateFlow()

    private fun show(bookId: String, change: (PcJobUi) -> PcJobUi) {
        synchronized(this) { _jobs.value = _jobs.value + (bookId to change(_jobs.value[bookId] ?: PcJobUi())) }
    }

    private fun isBusy(bookId: String) = running[bookId]?.isActive == true

    /** The PC a job was handed to, if it is still among the saved PCs (its pairing code is kept there, not with the job). */
    private fun clientFor(header: PcJobStore.Header): CompanionClient? =
        companion.state.value.pcs.firstOrNull { it.address == header.pcAddress }?.let { CompanionClient(it.address, it.pairingCode) }

    /**
     * Sends the PC every line of the book that is not on the phone yet, and the voices those lines
     * use. An earlier job for the same book is replaced.
     */
    fun handOver(
        bookId: String,
        title: String,
        chapterCount: Int,
        characters: List<BookCharacterEntity>,
        voices: List<VoiceProfileEntity>,
        loadChapterLines: suspend (chapterIndex: Int) -> List<ScriptLine>
    ) {
        if (isBusy(bookId) || chapterCount <= 0) return
        val pc = companion.state.value.takeIf { it.isUsable }?.current
        if (pc == null) {
            show(bookId) { it.copy(note = "Switch on the PC companion on the Models tab first.") }
            return
        }
        running[bookId] = scope.launch {
            val client = CompanionClient(pc.address, pc.pairingCode)
            var jobId: String? = null
            var sent = 0
            try {
                store.load(bookId)?.let { old ->
                    runCatching { clientFor(old.header)?.deleteJob(old.header.jobId) }
                    store.delete(bookId)
                }
                show(bookId) { PcJobUi(pcName = pc.name, busy = "sending", note = "Reading the book…") }
                val voicesSent = HashSet<String>()
                for (chapter in 0 until chapterCount) {
                    ensureActive()
                    val todo = controller.pcHandoffLines(bookId, chapter, loadChapterLines(chapter), characters, voices)
                        ?: throw CompanionClient.CompanionException("Switch on the PC companion on the Models tab first.")
                    if (todo.isEmpty()) continue
                    val id = jobId ?: client.createJob(title).also { created ->
                        jobId = created
                        val first = todo.first().key
                        store.create(
                            PcJobStore.Header(created, pc.name, pc.address, bookId, title, first.tierTag, first.modelVersion, first.speedBucket)
                        )
                    }
                    for (line in todo) {
                        if (voicesSent.add(line.voiceName)) client.addJobVoice(id, line.voiceName, line.voiceWav.readBytes(), line.voiceTranscript)
                    }
                    for (batch in todo.chunked(LINES_PER_REQUEST)) {
                        ensureActive()
                        // written down before it is sent, so the PC never holds a line this phone cannot place
                        store.append(bookId, batch.map { PcJobStore.Entry(it.key.chapterIndex, it.key.lineOrder, it.key.speakerId, it.key.voiceId, it.key.lang, it.key.text) })
                        client.addJobLines(id, sent, batch.map { it.request }, last = false)
                        sent += batch.size
                    }
                    show(bookId) { it.copy(total = sent, note = "Sending the book to ${pc.name}: chapter ${chapter + 1} of $chapterCount") }
                }
                val id = jobId
                if (id == null) {
                    show(bookId) { PcJobUi(note = "Every line of this book is already on this phone.") }
                    return@launch
                }
                val status = client.addJobLines(id, sent, emptyList(), last = true)
                audioCache.setBookKept(bookId, true)
                show(bookId) {
                    PcJobUi(
                        exists = true, pcName = pc.name, total = status.total, made = status.made, failed = status.failed, state = status.state,
                        note = "${pc.name} has the book and is making it. You can close the app and collect the audio later."
                    )
                }
            } catch (e: CancellationException) {
                jobId?.let { runCatching { client.deleteJob(it) } }
                store.delete(bookId)
                show(bookId) { PcJobUi(note = "Handing over was stopped.") }
                throw e
            } catch (e: Exception) {
                jobId?.let { runCatching { client.deleteJob(it) } }
                store.delete(bookId)
                show(bookId) { PcJobUi(note = e.message ?: "The book could not be handed to the PC.") }
            }
        }
    }

    /**
     * Looks at the job for a book, if there is one: asks the PC how far it has got and collects
     * whatever is ready. Called when a book is opened, and by "Collect now". While the app stays
     * open and the PC is still working, it looks again every so often.
     */
    fun collect(bookId: String) {
        if (isBusy(bookId)) return
        val job = store.load(bookId)
        if (job == null) {
            if (_jobs.value[bookId]?.exists == true) show(bookId) { PcJobUi() }
            return
        }
        val client = clientFor(job.header)
        if (client == null) {
            show(bookId) {
                PcJobUi(exists = true, pcName = job.header.pcName, total = job.entries.size, collected = store.collected(bookId),
                    note = "The PC this book was handed to (${job.header.pcName}) is no longer in the list on the Models tab.")
            }
            return
        }
        running[bookId] = scope.launch {
            val pcName = job.header.pcName
            var cursor = store.collected(bookId).coerceAtMost(job.entries.size)
            show(bookId) { it.copy(exists = true, pcName = pcName, total = job.entries.size, collected = cursor) }
            try {
                while (isActive) {
                    val status = client.jobStatus(job.header.jobId)
                    show(bookId) {
                        it.copy(exists = true, pcName = pcName, total = status.total, made = status.made, failed = status.failed,
                            state = status.state, collected = cursor, busy = if (cursor < status.made) "collecting" else "", note = "")
                    }
                    while (isActive && cursor < status.made) {
                        if (audioCache.freeBytes() < ChapterAudioCacheManager.MIN_FREE_BYTES) {
                            show(bookId) { it.copy(busy = "", note = "This phone is almost out of storage, so collecting stopped.") }
                            return@launch
                        }
                        val came = client.jobAudio(job.header.jobId, cursor) { index, pcm ->
                            val key = job.keyOf(index)
                            if (key != null && pcm != null) audioCache.writeLinePcm(key, pcm, ChapterAudioCacheManager.DEFAULT_SAMPLE_RATE)
                        }
                        if (came == 0) break
                        cursor += came
                        store.setCollected(bookId, cursor)
                        show(bookId) { it.copy(collected = cursor) }
                    }
                    val missed = if (status.failed > 0) " ${status.failed} lines could not be made there; they will be made when you reach them." else ""
                    when {
                        status.finished && cursor >= status.total -> {
                            runCatching { client.deleteJob(job.header.jobId) }
                            store.delete(bookId)
                            show(bookId) { PcJobUi(note = "The whole book is on this phone now and plays anywhere.$missed The job was removed from $pcName.") }
                            return@launch
                        }
                        status.state == "stopped" -> {
                            show(bookId) { it.copy(busy = "", note = "$pcName stopped: ${status.problem.ifBlank { "no reason given" }}.") }
                            return@launch
                        }
                        status.state == "waiting" && !status.sealed && cursor >= status.made -> {
                            // the app was closed while the book was being handed over: the PC has part of it and waits for the rest
                            runCatching { client.deleteJob(job.header.jobId) }
                            store.delete(bookId)
                            show(bookId) { PcJobUi(note = "Only part of the book reached $pcName. That part is on this phone now; hand the book over again for the rest.") }
                            return@launch
                        }
                    }
                    show(bookId) { it.copy(busy = "") }
                    delay(LOOK_AGAIN_MS)
                }
            } catch (e: CancellationException) {
                show(bookId) { it.copy(busy = "") }
                throw e
            } catch (_: CompanionClient.UnknownJobException) {
                store.delete(bookId)
                show(bookId) { PcJobUi(note = "$pcName no longer has this book's job. What was collected is kept; hand the book over again for the rest.") }
            } catch (e: Exception) {
                show(bookId) { it.copy(busy = "", note = e.message ?: "The PC could not be reached.") }
            }
        }
    }

    /** Has a job that stopped over a problem carry on, then goes back to collecting. */
    fun resume(bookId: String) {
        val job = store.load(bookId) ?: return
        val client = clientFor(job.header) ?: return
        running.remove(bookId)?.cancel()
        scope.launch {
            runCatching { client.resumeJob(job.header.jobId) }
                .onFailure { e -> show(bookId) { it.copy(note = e.message ?: "The PC could not be reached.") } }
                .onSuccess { collect(bookId) }
        }
    }

    /** Stops whatever is happening for the book, deletes the job on the PC and forgets it here. Collected audio stays. */
    fun cancel(bookId: String) {
        running.remove(bookId)?.cancel()
        val job = store.load(bookId)
        store.delete(bookId)
        show(bookId) { PcJobUi(note = if (job != null) "The PC job was cancelled. Audio already collected is kept." else "") }
        if (job != null) {
            scope.launch {
                val deleted = runCatching { clientFor(job.header)?.deleteJob(job.header.jobId) }
                if (deleted.isFailure || deleted.getOrNull() == null) {
                    show(bookId) {
                        it.copy(note = "The job was forgotten here, but ${job.header.pcName} could not be reached to delete it there. " +
                            "It removes jobs by itself after 30 days.")
                    }
                }
            }
        }
    }

    companion object {
        private const val LINES_PER_REQUEST = 400
        private const val LOOK_AGAIN_MS = 20_000L
    }
}
