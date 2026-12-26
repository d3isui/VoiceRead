package com.voiceread.app.data

import android.content.Context
import com.voiceread.book.WorkDetails
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * English fork: the AO3 details of each book (tags, series, word and chapter counts), one small
 * text file per book. They are read from the work's downloaded file at import and whenever the
 * work is checked for new chapters. Kept beside the book database so the database needs no change.
 */
class WorkDetailsStore(private val dir: File) {
    private val _state = MutableStateFlow(loadAll())

    /** Book id to details, for every book that has them. */
    val state: StateFlow<Map<String, WorkDetails>> = _state.asStateFlow()

    fun get(bookId: String): WorkDetails? = _state.value[bookId]

    @Synchronized
    fun put(bookId: String, details: WorkDetails) {
        runCatching {
            dir.mkdirs()
            val file = fileFor(bookId)
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(WorkDetails.encode(details), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(WorkDetails.encode(details), Charsets.UTF_8)
                tmp.delete()
            }
        }
        _state.value = _state.value + (bookId to details)
    }

    @Synchronized
    fun remove(bookId: String) {
        runCatching { fileFor(bookId).delete() }
        _state.value = _state.value - bookId
    }

    // book ids are plain ("book_1a2b3c4d"), so the file name is the id
    private fun fileFor(bookId: String): File = File(dir, safe(bookId) + SUFFIX)

    private fun safe(bookId: String) = bookId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun loadAll(): Map<String, WorkDetails> {
        val out = HashMap<String, WorkDetails>()
        runCatching {
            dir.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.forEach { f ->
                val details = runCatching { WorkDetails.decode(f.readText(Charsets.UTF_8)) }.getOrNull()
                if (details != null) out[f.name.removeSuffix(SUFFIX)] = details
            }
        }
        return out
    }

    companion object {
        private const val SUFFIX = ".txt"

        @Volatile
        private var instance: WorkDetailsStore? = null

        fun of(context: Context): WorkDetailsStore =
            instance ?: synchronized(this) {
                instance ?: WorkDetailsStore(File(context.applicationContext.filesDir, "work_details")).also { instance = it }
            }
    }
}
