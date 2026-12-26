package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** English fork: grouping the library by AO3 series and by fandom. */
class SeriesShelfTest {
    private fun work(title: String, vararg series: SeriesPart, fandoms: List<String> = emptyList()) =
        WorkDetails(title = title, series = series.toList(), fandoms = fandoms)

    private val roads = "31415"
    private val trains = "27182"
    private val library = linkedMapOf(
        "book_c" to work("Third Road", SeriesPart(roads, "Roads & Rivers", 4), fandoms = listOf("Example Fandom")),
        "book_a" to work("First Road", SeriesPart(roads, "Roads and Rivers", 1), fandoms = listOf("Example Fandom", "Other Fandom")),
        "book_b" to work("Second Road", SeriesPart(roads, "Roads and Rivers", 2), SeriesPart(trains, "Fics I wrote on trains", 14), fandoms = listOf("Example Fandom")),
        "book_x" to work("Stand-alone", fandoms = listOf("Other Fandom")),
        "book_y" to work("No details at all")
    )

    @Test
    fun groupsBooksBySeriesInPartOrder() {
        val groups = SeriesShelf.groups(library)
        assertEquals(listOf("Fics I wrote on trains", "Roads & Rivers"), groups.map { it.name })   // by name; newest spelling of a renamed series
        val road = groups[1]
        assertEquals(listOf("book_a" to 1, "book_b" to 2, "book_c" to 4), road.entries.map { it.bookId to it.part })
        assertEquals(listOf("First Road", "Second Road", "Third Road"), road.entries.map { it.title })
        assertEquals(listOf(3), road.missingParts)
        assertEquals("https://archiveofourown.org/series/31415", road.url)
        // a book in two series appears in both; the first thirteen train fics are not in the library
        assertEquals(listOf("book_b"), groups[0].entries.map { it.bookId })
        assertEquals((1..13).toList(), groups[0].missingParts)
    }

    @Test
    fun nextPartIsFoundInTheLibraryOrLeftForTheBrowser() {
        val afterFirst = SeriesShelf.next(library, "book_a")!!
        assertEquals(2, afterFirst.part)
        assertEquals("book_b", afterFirst.bookId)
        assertEquals("Second Road", afterFirst.title)

        // part 3 is not in the library: no book, and the series page is where to look
        val afterSecond = SeriesShelf.next(library, "book_b")!!
        assertEquals(3, afterSecond.part)
        assertNull(afterSecond.bookId)
        assertEquals("Roads and Rivers", afterSecond.seriesName)
        assertEquals("https://archiveofourown.org/series/31415", afterSecond.url)

        assertNull(SeriesShelf.next(library, "book_x"))
        assertNull(SeriesShelf.next(library, "not_a_book"))
    }

    @Test
    fun aSeriesWithItsNextPartInTheLibraryIsPreferred() {
        val both = linkedMapOf(
            "one" to work("One", SeriesPart("1", "Alpha", 5), SeriesPart("2", "Beta", 1)),
            "two" to work("Two", SeriesPart("2", "Beta", 2))
        )
        val next = SeriesShelf.next(both, "one")!!
        assertEquals("Beta", next.seriesName)
        assertEquals("two", next.bookId)
    }

    @Test
    fun theLinkCanOnlyPointAtTheArchive() {
        assertEquals("https://archiveofourown.org/series/123", SeriesShelf.seriesUrl("123"))
        assertEquals("https://archiveofourown.org/series/123", SeriesShelf.seriesUrl("1/2?x=evil.example#3"))
        // a saved entry with a broken number is left out of the shelf altogether
        val odd = mapOf("b" to work("B", SeriesPart("12x", "Bad", 1), SeriesPart("", "Empty", 1), SeriesPart("7", "Zero", 0)))
        assertEquals(emptyList<SeriesGroup>(), SeriesShelf.groups(odd))
    }

    @Test
    fun fandomsAreCountedMostCommonFirst() {
        assertEquals(
            listOf("Example Fandom" to 3, "Other Fandom" to 2),
            SeriesShelf.fandomCounts(library, library.keys)
        )
        // only the books asked about are counted (a deleted book's leftover details do not show up)
        assertEquals(listOf("Other Fandom" to 1), SeriesShelf.fandomCounts(library, listOf("book_x", "book_y", "gone")))
    }
}
