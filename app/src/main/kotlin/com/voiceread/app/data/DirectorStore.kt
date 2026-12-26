package com.voiceread.app.data

import android.content.Context
import com.voiceread.cast.ChapterDirection
import com.voiceread.cast.PcDirector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * English fork: what the PC director worked out for each book, one small text file per chapter
 * (who says every quoted line). Kept beside the book database so the database needs no change, and
 * kept on the phone so narration needs the PC only once, while the book is being read by it.
 */
class DirectorStore(private val root: File) {
    private val _changes = MutableStateFlow(0)

    /** Counts up whenever labels are saved or removed, so a screen showing them can refresh. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun load(bookId: String, chapterIndex: Int): ChapterDirection? {
        val file = fileFor(bookId, chapterIndex)
        if (!file.isFile) return null
        return runCatching { PcDirector.decode(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    @Synchronized
    fun save(bookId: String, chapterIndex: Int, direction: ChapterDirection) {
        runCatching {
            val file = fileFor(bookId, chapterIndex)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(PcDirector.encode(direction), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(PcDirector.encode(direction), Charsets.UTF_8)
                tmp.delete()
            }
        }
        _changes.value = _changes.value + 1
    }

    /** How many of a book's chapters have labels. */
    fun chaptersDone(bookId: String): Int =
        dirFor(bookId).listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.size ?: 0

    @Synchronized
    fun removeBook(bookId: String) {
        runCatching { dirFor(bookId).deleteRecursively() }
        _changes.value = _changes.value + 1
    }

    private fun dirFor(bookId: String) = File(root, bookId.replace(Regex("""[^A-Za-z0-9_-]"""), "_"))
    private fun fileFor(bookId: String, chapterIndex: Int) = File(dirFor(bookId), "$chapterIndex$SUFFIX")

    companion object {
        private const val SUFFIX = ".txt"

        @Volatile
        private var instance: DirectorStore? = null

        fun of(context: Context): DirectorStore =
            instance ?: synchronized(this) {
                instance ?: DirectorStore(File(context.applicationContext.filesDir, "director")).also { instance = it }
            }
    }
}
