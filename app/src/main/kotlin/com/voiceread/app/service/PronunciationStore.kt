package com.voiceread.app.service

import android.content.Context
import com.voiceread.book.PronunciationRule
import com.voiceread.book.PronunciationRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * English fork: pronunciation fixes, kept as small text files. There is one list for all books and
 * one per book; a book's own fix for a word wins over the one for all books.
 *
 * The speech engine is given the fixed text and the audio cache is keyed by it, so changing a fix
 * re-makes exactly the lines that contain the word and leaves the rest of the saved audio alone.
 */
class PronunciationStore(private val dir: File) {
    private val merged = ConcurrentHashMap<String, PronunciationRules>()
    private val _revision = MutableStateFlow(0)

    /** Changes whenever a fix is added or removed, so screens can refresh. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    init {
        dir.mkdirs()
    }

    fun bookRules(bookId: String): List<PronunciationRule> = read(fileFor(bookId))

    fun allBooksRules(): List<PronunciationRule> = read(fileFor(null))

    /** Everything that applies to [bookId], ready to use. Cheap to call for every line. */
    fun rulesFor(bookId: String): PronunciationRules =
        merged.getOrPut(bookId) { PronunciationRules.merged(bookRules(bookId), allBooksRules()) }

    /** Adds or replaces a fix. [bookId] null means all books. */
    @Synchronized
    fun add(bookId: String?, word: String, sayAs: String) {
        val file = fileFor(bookId)
        write(file, PronunciationRules.withRule(read(file), word, sayAs))
    }

    @Synchronized
    fun remove(bookId: String?, word: String) {
        val file = fileFor(bookId)
        write(file, PronunciationRules.without(read(file), word))
    }

    @Synchronized
    fun deleteBook(bookId: String) {
        fileFor(bookId).delete()
        changed()
    }

    private fun fileFor(bookId: String?): File =
        if (bookId == null) File(dir, "all-books.txt") else File(dir, "book-" + bookId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt")

    private fun read(file: File): List<PronunciationRule> =
        runCatching { if (file.isFile) PronunciationRules.decode(file.readText(Charsets.UTF_8)) else emptyList() }
            .getOrDefault(emptyList())

    private fun write(file: File, rules: List<PronunciationRule>) {
        runCatching {
            if (rules.isEmpty()) {
                file.delete()
            } else {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(PronunciationRules.encode(rules), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(PronunciationRules.encode(rules), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
        changed()
    }

    private fun changed() {
        merged.clear()
        _revision.value = _revision.value + 1
    }

    companion object {
        @Volatile
        private var instance: PronunciationStore? = null

        fun of(context: Context): PronunciationStore =
            instance ?: synchronized(this) {
                instance ?: PronunciationStore(File(context.applicationContext.filesDir, "pronunciation")).also { instance = it }
            }
    }
}
