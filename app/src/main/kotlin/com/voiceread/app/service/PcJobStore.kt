package com.voiceread.app.service

import java.io.File
import java.security.MessageDigest

/**
 * English fork: what the phone remembers about a book it handed to the PC to make by itself.
 *
 * The PC numbers the lines of a job in the order they were sent and says nothing else about them.
 * So the phone keeps, in the same order, which place in its own audio cache each line belongs to:
 * line 0 of the job is the first entry here, and so on. When the sound is collected later, each
 * line goes into the cache exactly where live PC audio for that line would have gone, whatever has
 * changed in the app since (a voice given to another character simply leaves the old line unused).
 *
 * One file per book, written before the lines are sent, so the PC never holds a line this list
 * lacks. How far collecting has got is kept beside it.
 */
class PcJobStore(private val dir: File) {

    class Header(
        val jobId: String,
        val pcName: String,
        val pcAddress: String,
        val bookId: String,
        val title: String,
        val tierTag: String,
        val modelVersion: String,
        val speedBucket: String
    )

    class Entry(
        val chapterIndex: Int,
        val lineOrder: Int,
        val speakerId: Int,
        val voiceId: String,
        val lang: String,
        val text: String
    )

    class Job(val header: Header, val entries: List<Entry>) {
        fun keyOf(index: Int): LineAudioKey? = entries.getOrNull(index)?.let { e ->
            LineAudioKey(
                bookId = header.bookId,
                chapterIndex = e.chapterIndex,
                tierTag = header.tierTag,
                voiceId = e.voiceId,
                lineOrder = e.lineOrder,
                text = e.text,
                lang = e.lang,
                modelVersion = header.modelVersion,
                speedBucket = header.speedBucket,
                speakerId = e.speakerId
            )
        }
    }

    private fun file(bookId: String) = File(dir, name(bookId) + ".job")
    private fun posFile(bookId: String) = File(dir, name(bookId) + ".pos")

    fun exists(bookId: String): Boolean = file(bookId).isFile

    /** Starts the record for a book, replacing any earlier one. */
    fun create(header: Header) {
        dir.mkdirs()
        posFile(header.bookId).delete()
        file(header.bookId).writeText(
            buildString {
                append(MAGIC).append('\n')
                for ((k, v) in fields(header)) append(k).append('\t').append(escape(v)).append('\n')
                append(END_OF_HEADER).append('\n')
            },
            Charsets.UTF_8
        )
    }

    /** Adds the entries for lines about to be sent, in the order they will be sent. */
    fun append(bookId: String, entries: List<Entry>) {
        if (entries.isEmpty()) return
        file(bookId).appendText(
            buildString {
                for (e in entries) {
                    append(e.chapterIndex).append('\t').append(e.lineOrder).append('\t').append(e.speakerId).append('\t')
                        .append(escape(e.voiceId)).append('\t').append(escape(e.lang)).append('\t').append(escape(e.text)).append('\n')
                }
            },
            Charsets.UTF_8
        )
    }

    fun load(bookId: String): Job? {
        val f = file(bookId)
        if (!f.isFile) return null
        return runCatching {
            val lines = f.readText(Charsets.UTF_8).split('\n')
            if (lines.firstOrNull() != MAGIC) return null
            val end = lines.indexOf(END_OF_HEADER)
            if (end < 0) return null
            val head = lines.subList(1, end).mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab < 0) null else line.substring(0, tab) to unescape(line.substring(tab + 1))
            }.toMap()
            val header = Header(
                jobId = head["job"] ?: return null,
                pcName = head["pc"].orEmpty(),
                pcAddress = head["address"] ?: return null,
                bookId = head["book"] ?: return null,
                title = head["title"].orEmpty(),
                tierTag = head["tier"] ?: return null,
                modelVersion = head["model"] ?: return null,
                speedBucket = head["speed"] ?: return null
            )
            val entries = ArrayList<Entry>(lines.size - end)
            for (i in end + 1 until lines.size) {
                val parts = lines[i].split('\t')
                // a last line cut short by the app being closed is not an entry; nothing after it can be either
                if (parts.size != 6) break
                entries += Entry(
                    chapterIndex = parts[0].toIntOrNull() ?: break,
                    lineOrder = parts[1].toIntOrNull() ?: break,
                    speakerId = parts[2].toIntOrNull() ?: break,
                    voiceId = unescape(parts[3]),
                    lang = unescape(parts[4]),
                    text = unescape(parts[5])
                )
            }
            Job(header, entries)
        }.getOrNull()
    }

    /** How many of the job's lines, counted from the first, have been collected. */
    fun collected(bookId: String): Int =
        runCatching { posFile(bookId).readText().trim().toInt() }.getOrDefault(0).coerceAtLeast(0)

    fun setCollected(bookId: String, count: Int) {
        runCatching {
            val tmp = File(dir, name(bookId) + ".pos.new")
            tmp.writeText(count.toString())
            if (!tmp.renameTo(posFile(bookId))) posFile(bookId).writeText(count.toString())
        }
    }

    fun delete(bookId: String) {
        file(bookId).delete()
        posFile(bookId).delete()
    }

    private fun fields(h: Header) = listOf(
        "job" to h.jobId, "pc" to h.pcName, "address" to h.pcAddress, "book" to h.bookId, "title" to h.title,
        "tier" to h.tierTag, "model" to h.modelVersion, "speed" to h.speedBucket
    )

    companion object {
        private const val MAGIC = "VRJOB1"
        private const val END_OF_HEADER = "--"

        internal fun name(bookId: String): String =
            MessageDigest.getInstance("SHA-1").digest(bookId.toByteArray(Charsets.UTF_8)).take(10).joinToString("") { "%02x".format(it) }

        /** Keeps a field on one line and free of tabs. */
        internal fun escape(text: String): String {
            if (text.none { it == '\\' || it == '\t' || it == '\n' || it == '\r' }) return text
            val sb = StringBuilder(text.length + 8)
            for (c in text) when (c) {
                '\\' -> sb.append("\\\\")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                else -> sb.append(c)
            }
            return sb.toString()
        }

        internal fun unescape(text: String): String {
            if ('\\' !in text) return text
            val sb = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length) {
                    when (text[i + 1]) {
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        else -> sb.append(text[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
