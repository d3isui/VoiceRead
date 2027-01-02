package com.voiceread.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PcJobStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun header(book: String = "book-1") = PcJobStore.Header(
        jobId = "0123456789abcdef0123456789abcdef", pcName = "Desk\tPC", pcAddress = "192.168.1.20:8765", bookId = book,
        title = "A title\nwith a second line", tierTag = "pc", modelVersion = "pc_v1_x50", speedBucket = "1.00"
    )

    private val awkward = "She said \"no\".\tThen\\n a real\nnew line, a back\\slash and ünïcode ☂"

    @Test
    fun `what is written comes back, line for line`() {
        val store = PcJobStore(File(tmp.root, "jobs"))
        assertFalse(store.exists("book-1"))
        assertNull(store.load("book-1"))
        store.create(header())
        store.append("book-1", listOf(PcJobStore.Entry(0, 0, 0, "voice-a", "english", "First."), PcJobStore.Entry(0, 1, 3, "voice\tb", "auto", awkward)))
        store.append("book-1", listOf(PcJobStore.Entry(7, 42, 0, "voice-a", "english", "")))
        val job = store.load("book-1")!!
        assertEquals("0123456789abcdef0123456789abcdef", job.header.jobId)
        assertEquals("Desk\tPC", job.header.pcName)
        assertEquals("A title\nwith a second line", job.header.title)
        assertEquals(3, job.entries.size)
        assertEquals(awkward, job.entries[1].text)
        assertEquals("voice\tb", job.entries[1].voiceId)
        val key = job.keyOf(2)!!
        assertEquals(LineAudioKey("book-1", 7, "pc", "voice-a", 42, "", "english", "pc_v1_x50", "1.00", 0), key)
        assertNull(job.keyOf(3))
    }

    @Test
    fun `a last entry cut short is left out and the rest still reads`() {
        val store = PcJobStore(File(tmp.root, "jobs"))
        store.create(header())
        store.append("book-1", listOf(PcJobStore.Entry(0, 0, 0, "v", "english", "Whole.")))
        File(tmp.root, "jobs").listFiles()!!.first { it.name.endsWith(".job") }.appendText("1\t5\t0\tv\tengl")
        assertEquals(1, store.load("book-1")!!.entries.size)
    }

    @Test
    fun `how far collecting has got is kept per book, and deleting forgets everything`() {
        val store = PcJobStore(File(tmp.root, "jobs"))
        store.create(header("a"))
        store.create(header("b"))
        assertEquals(0, store.collected("a"))
        store.setCollected("a", 120)
        store.setCollected("a", 340)
        assertEquals(340, store.collected("a"))
        assertEquals(0, store.collected("b"))
        store.create(header("a"))
        assertEquals("a new hand-over starts collecting from the beginning", 0, store.collected("a"))
        store.delete("a")
        assertFalse(store.exists("a"))
        assertTrue(store.exists("b"))
    }
}
