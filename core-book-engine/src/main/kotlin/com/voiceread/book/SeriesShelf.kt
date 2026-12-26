package com.voiceread.book

/** English fork: one book of the library inside a series. */
data class SeriesEntry(val bookId: String, val part: Int, val title: String)

/** English fork: the books of the library that belong to one AO3 series, in reading order. */
data class SeriesGroup(val seriesId: String, val name: String, val entries: List<SeriesEntry>) {
    /** Parts below the highest one in the library that are not in the library. */
    val missingParts: List<Int>
        get() {
            val have = entries.map { it.part }.toSet()
            val last = have.maxOrNull() ?: return emptyList()
            return (1 until last).filter { it !in have }
        }

    /**
     * The series' page on AO3. Built from the series number alone, so it can only ever point at
     * archiveofourown.org, whatever the downloaded file contained.
     */
    val url: String get() = SeriesShelf.seriesUrl(seriesId)
}

/** English fork: what comes after a book in its series. */
data class NextInSeries(
    val seriesId: String,
    val seriesName: String,
    val part: Int,
    /** The book holding that part, when it is already in the library. */
    val bookId: String?,
    val title: String
) {
    val url: String get() = SeriesShelf.seriesUrl(seriesId)
}

/**
 * English fork: groups the library by AO3 series and by fandom, from the details saved with each
 * book. Nothing is fetched: a part that is not in the library is only known as a gap in the numbers.
 */
object SeriesShelf {
    fun seriesUrl(seriesId: String): String = "https://archiveofourown.org/series/" + seriesId.filter { it.isDigit() }

    /** Every series that has at least one book in the library, by name. A book in two series appears in both. */
    fun groups(details: Map<String, WorkDetails>): List<SeriesGroup> {
        val bySeries = LinkedHashMap<String, MutableList<Pair<SeriesPart, SeriesEntry>>>()
        for ((bookId, d) in details) {
            for (s in d.series) {
                if (s.seriesId.isEmpty() || !s.seriesId.all { it.isDigit() } || s.part <= 0) continue
                bySeries.getOrPut(s.seriesId) { ArrayList() }.add(s to SeriesEntry(bookId, s.part, d.title))
            }
        }
        return bySeries.map { (id, items) ->
            val sorted = items.sortedWith(compareBy({ it.second.part }, { it.second.title.lowercase() }, { it.second.bookId }))
            // the name as written in the latest part: series do get renamed
            SeriesGroup(id, sorted.last().first.name, sorted.map { it.second })
        }.sortedWith(compareBy({ it.name.lowercase() }, { it.seriesId }))
    }

    /**
     * What follows [bookId] in its series: the next part number, and the book that holds it when
     * it is in the library. For a book in several series, a series whose next part is already in
     * the library comes first. Null when the book is in no series.
     */
    fun next(details: Map<String, WorkDetails>, bookId: String): NextInSeries? {
        val own = details[bookId]?.series.orEmpty().filter { it.seriesId.isNotEmpty() && it.part > 0 }
        if (own.isEmpty()) return null
        val candidates = own.map { s ->
            val wanted = s.part + 1
            val holder = details.entries
                .filter { (id, d) -> id != bookId && d.series.any { it.seriesId == s.seriesId && it.part == wanted } }
                .minByOrNull { it.key }
            NextInSeries(s.seriesId, s.name, wanted, holder?.key, holder?.value?.title.orEmpty())
        }
        return candidates.firstOrNull { it.bookId != null } ?: candidates.first()
    }

    /** Fandoms with how many of [bookIds] carry them, most common first. */
    fun fandomCounts(details: Map<String, WorkDetails>, bookIds: Collection<String>): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        for (id in bookIds) {
            for (f in details[id]?.fandoms.orEmpty().distinct()) counts[f] = (counts[f] ?: 0) + 1
        }
        return counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key to it.value }
    }
}
