package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Test

/** English fork: the remembered list of PC companions. */
class SavedPcsTest {
    private val linux = SavedPc("Linux box", "192.168.1.20:8765", "K7PX9M2QWD")
    private val windows = SavedPc("Gaming PC", "192.168.1.31:8765", "AB3DE6GH9J")

    @Test
    fun theListSurvivesBeingSavedAndLoaded() {
        assertEquals(listOf(linux, windows), SavedPcs.decode(SavedPcs.encode(listOf(linux, windows))))
        assertEquals(emptyList<SavedPc>(), SavedPcs.decode(""))
        // a PC saved before its code was typed in is kept
        val noCode = SavedPc("PC 1", "10.0.0.5", "")
        assertEquals(listOf(noCode), SavedPcs.decode(SavedPcs.encode(listOf(noCode))))
    }

    @Test
    fun oddCharactersCannotBreakTheSavedForm() {
        val (list, at) = SavedPcs.save(emptyList(), -1, "My\tPC\nupstairs", " 192.168.1.20 ", " CODE\r\n")
        assertEquals(0, at)
        assertEquals(listOf(SavedPc("My PC upstairs", "192.168.1.20", "CODE")), SavedPcs.decode(SavedPcs.encode(list)))
        assertEquals(listOf(linux), SavedPcs.decode("garbage line\n" + SavedPcs.encode(listOf(linux)) + "\n\t\t"))
    }

    @Test
    fun addingAndEditing() {
        val (one, a) = SavedPcs.save(emptyList(), -1, "", linux.address, linux.pairingCode)
        assertEquals(0, a)
        assertEquals("PC 1", one[0].name)
        val (two, b) = SavedPcs.save(one, -1, "", windows.address, windows.pairingCode)
        assertEquals(1, b)
        assertEquals("PC 2", two[1].name)
        // editing keeps the place, and a blank name keeps the old name
        val (edited, c) = SavedPcs.save(two, 0, "", "192.168.1.99", "NEWCODE")
        assertEquals(0, c)
        assertEquals(SavedPc("PC 1", "192.168.1.99", "NEWCODE"), edited[0])
        assertEquals(two[1], edited[1])
        // an entry that does not exist is not invented
        assertEquals(-1, SavedPcs.save(two, 5, "x", "10.0.0.1", "c").second)
    }

    @Test
    fun theListHasALimitAndNamesDoNotRepeat() {
        var list = emptyList<SavedPc>()
        repeat(SavedPcs.MAX) { list = SavedPcs.save(list, -1, "", "10.0.0.${it + 1}", "c").first }
        assertEquals(SavedPcs.MAX, list.size)
        assertEquals(-1, SavedPcs.save(list, -1, "", "10.0.0.99", "c").second)
        assertEquals("PC 2", SavedPcs.defaultName(listOf(SavedPc("PC 1", "a", ""), SavedPc("pc 3", "b", ""))))
    }

    @Test
    fun removingKeepsTheSameComputerSelected() {
        assertEquals(-1, SavedPcs.selectionAfterRemove(0, 0, 0))   // the only one went
        assertEquals(0, SavedPcs.selectionAfterRemove(1, 0, 1))    // one above the selected went
        assertEquals(0, SavedPcs.selectionAfterRemove(0, 1, 1))    // one below went
        assertEquals(1, SavedPcs.selectionAfterRemove(2, 2, 2))    // the selected last one went
        assertEquals(1, SavedPcs.selectionAfterRemove(1, 1, 3))    // the selected middle one went
    }
}
