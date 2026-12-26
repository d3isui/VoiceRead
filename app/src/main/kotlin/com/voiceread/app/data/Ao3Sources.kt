package com.voiceread.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * English fork: remembers which AO3 work a book came from (book id to work number), so
 * "Check for new chapters" knows where to look. Kept apart from the book database so the
 * database needs no change.
 */
class Ao3Sources private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Map<String, String>> = _state.asStateFlow()

    private fun load(): Map<String, String> =
        prefs.all.mapNotNull { (bookId, workId) -> (workId as? String)?.takeIf { it.isNotBlank() }?.let { bookId to it } }.toMap()

    fun workIdFor(bookId: String): String? = _state.value[bookId]

    fun remember(bookId: String, workId: String) {
        if (workId.isBlank()) return
        prefs.edit().putString(bookId, workId).apply()
        _state.value = _state.value + (bookId to workId)
    }

    fun forget(bookId: String) {
        prefs.edit().remove(bookId).apply()
        _state.value = _state.value - bookId
    }

    companion object {
        private const val PREFS_NAME = "voiceread_ao3_sources"

        @Volatile
        private var instance: Ao3Sources? = null

        fun of(context: Context): Ao3Sources =
            instance ?: synchronized(this) {
                instance ?: Ao3Sources(context).also { instance = it }
            }
    }
}
