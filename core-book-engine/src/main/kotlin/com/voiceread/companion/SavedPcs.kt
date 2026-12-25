package com.voiceread.companion

/** English fork: one PC companion the phone remembers. Each PC has its own pairing code. */
data class SavedPc(val name: String, val address: String, val pairingCode: String)

/** English fork: the list of remembered PC companions, and how it is written to settings. */
object SavedPcs {
    const val MAX = 8

    /** One PC per line, fields separated by tabs. */
    fun encode(pcs: List<SavedPc>): String =
        pcs.joinToString("\n") { clean(it.name) + "\t" + clean(it.address) + "\t" + clean(it.pairingCode) }

    fun decode(text: String): List<SavedPc> =
        text.split('\n').mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 3 || parts[1].isBlank()) null else SavedPc(parts[0].trim(), parts[1].trim(), parts[2].trim())
        }.take(MAX)

    /** Tabs and line breaks would break the saved form, so they become spaces. */
    fun clean(field: String): String = field.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    /** "PC 1", "PC 2", ... the first one not in use. */
    fun defaultName(pcs: List<SavedPc>): String {
        var n = pcs.size + 1
        for (i in 1..pcs.size + 1) if (pcs.none { it.name.equals("PC $i", ignoreCase = true) }) { n = i; break }
        return "PC $n"
    }

    /**
     * Adds a PC ([index] < 0) or replaces the one at [index]. Returns the new list and the position of
     * the saved entry, or -1 when the list is full or [index] does not exist.
     */
    fun save(pcs: List<SavedPc>, index: Int, name: String, address: String, pairingCode: String): Pair<List<SavedPc>, Int> {
        val entry = SavedPc(clean(name).ifBlank { if (index in pcs.indices) pcs[index].name else defaultName(pcs) }, clean(address), clean(pairingCode))
        return when {
            index in pcs.indices -> pcs.toMutableList().also { it[index] = entry } to index
            index >= 0 || pcs.size >= MAX -> pcs to -1
            else -> (pcs + entry) to pcs.size
        }
    }

    /** Which entry is selected after the one at [removed] is taken out of a list that then has [sizeAfter] entries. */
    fun selectionAfterRemove(selected: Int, removed: Int, sizeAfter: Int): Int = when {
        sizeAfter <= 0 -> -1
        removed < selected -> selected - 1
        removed == selected -> minOf(selected, sizeAfter - 1)
        else -> selected
    }
}
