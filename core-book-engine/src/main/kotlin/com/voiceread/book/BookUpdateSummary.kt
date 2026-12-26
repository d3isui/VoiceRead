package com.voiceread.book

/**
 * English fork: what changed when a work in progress was downloaded again.
 * Chapters are compared by position: chapter 3 of the old copy against chapter 3 of the new one.
 */
data class BookUpdateSummary(val oldChapters: Int, val newChapters: Int, val editedChapters: Int) {
    val added: Int get() = (newChapters - oldChapters).coerceAtLeast(0)
    val removed: Int get() = (oldChapters - newChapters).coerceAtLeast(0)
    val changed: Boolean get() = added > 0 || removed > 0 || editedChapters > 0

    /** One sentence for the reader. */
    fun describe(title: String): String {
        if (!changed) return "“$title” is up to date ($newChapters ${plural(newChapters, "chapter")})."
        val parts = ArrayList<String>()
        if (added > 0) parts.add("$added new ${plural(added, "chapter")}")
        if (removed > 0) parts.add("$removed ${plural(removed, "chapter")} fewer")
        if (editedChapters > 0) parts.add("$editedChapters earlier ${plural(editedChapters, "chapter")} edited by the author")
        return "Updated “$title”: " + parts.joinToString(", ") + ". Your place and saved audio are kept."
    }

    companion object {
        private fun plural(n: Int, word: String) = if (n == 1) word else word + "s"

        /**
         * Compares two copies of a book. [oldText] and [newText] give a chapter's text by position.
         * Differences in spacing alone do not count as an edit.
         */
        fun compare(oldCount: Int, oldText: (Int) -> String, newCount: Int, newText: (Int) -> String): BookUpdateSummary {
            var edited = 0
            for (i in 0 until minOf(oldCount, newCount)) {
                if (normalise(oldText(i)) != normalise(newText(i))) edited++
            }
            return BookUpdateSummary(oldCount, newCount, edited)
        }

        private fun normalise(text: String): String = text.trim().replace(Regex("\\s+"), " ")
    }
}
