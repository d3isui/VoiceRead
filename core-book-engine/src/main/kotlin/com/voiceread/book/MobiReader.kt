package com.voiceread.book

import java.nio.charset.Charset

/**
 * English fork: reads the text of a Kindle or Mobipocket book (.mobi, .azw, .azw3, .prc) that has
 * no copy protection, as the HTML it holds.
 *
 * A protected book is refused, with a message that says so: the app does not remove protection.
 */
object MobiReader {
    class Book(val title: String, val author: String, val html: String)

    class ProtectedBookException : Exception(
        "This book is copy-protected (DRM), so the app can't open it. Books bought from Kindle usually are; ones you made or downloaded free usually are not."
    )

    fun looksLikeMobi(head: ByteArray): Boolean {
        if (head.size < 68) return false
        val type = String(head, 60, 8, Charsets.ISO_8859_1)
        return type == "BOOKMOBI" || type == "TEXtREAd"
    }

    fun read(bytes: ByteArray, fallbackTitle: String): Book {
        require(looksLikeMobi(bytes)) { "That is not a Kindle or Mobipocket book." }
        val count = u16(bytes, 76)
        require(count >= 2 && 78 + count * 8 <= bytes.size) { "That Kindle book is damaged: its list of parts is cut short." }
        val offsets = IntArray(count + 1)
        for (i in 0 until count) offsets[i] = u32(bytes, 78 + i * 8).toInt()
        offsets[count] = bytes.size
        fun record(i: Int): ByteArray {
            require(i in 0 until count) { "That Kindle book is damaged: a part is missing." }
            val from = offsets[i]
            val to = offsets[i + 1]
            require(from in 0..to && to <= bytes.size) { "That Kindle book is damaged: a part runs past its end." }
            return bytes.copyOfRange(from, to)
        }

        val head = record(0)
        require(head.size >= 16) { "That Kindle book is damaged: its header is cut short." }
        val compression = u16(head, 0)
        val textLength = u32(head, 4)
        val textRecords = u16(head, 8)
        if (u16(head, 12) != 0) throw ProtectedBookException()

        val isMobi = head.size >= 24 && String(head, 16, 4, Charsets.ISO_8859_1) == "MOBI"
        val headerLength = if (isMobi) u32(head, 20).toInt() else 0
        val utf8 = isMobi && u32(head, 28) == 65001L
        val charset: Charset = if (utf8) Charsets.UTF_8 else Charset.forName("windows-1252")
        val version = if (isMobi && headerLength >= 24) u32(head, 36).toInt() else 1
        val trailing = if (isMobi && headerLength >= 0xE4 && head.size >= 0xF4) u16(head, 0xF2) else 0

        var title = ""
        var author = ""
        if (isMobi && headerLength >= 0x4C && head.size >= 0x5C) {
            val at = u32(head, 0x54).toInt()
            val len = u32(head, 0x58).toInt()
            if (at > 0 && len in 1..1024 && at + len <= head.size) title = String(head, at, len, charset).trim()
        }
        if (isMobi && head.size >= 0x84 && u32(head, 0x80) and 0x40L != 0L) {
            var at = 16 + headerLength
            if (at + 12 <= head.size && String(head, at, 4, Charsets.ISO_8859_1) == "EXTH") {
                val n = u32(head, at + 8).toInt()
                at += 12
                for (i in 0 until n.coerceAtMost(4096)) {
                    if (at + 8 > head.size) break
                    val type = u32(head, at).toInt()
                    val len = u32(head, at + 4).toInt()
                    if (len < 8 || at + len > head.size) break
                    val value = String(head, at + 8, len - 8, charset).trim()
                    when (type) {
                        100 -> if (author.isEmpty()) author = value
                        503 -> if (value.isNotEmpty()) title = value
                    }
                    at += len
                }
            }
        }
        if (!isMobi) title = String(bytes, 0, 32, Charsets.ISO_8859_1).substringBefore('\u0000').replace('_', ' ').trim()

        val huff = if (compression == 17480) {
            require(isMobi && head.size >= 0x78) { "That Kindle book is damaged: its dictionary is missing." }
            val first = u32(head, 0x70).toInt()
            val n = u32(head, 0x74).toInt()
            require(n >= 2) { "That Kindle book is damaged: its dictionary is missing." }
            Huff(record(first), (1 until n).map { record(first + it) })
        } else null

        val out = java.io.ByteArrayOutputStream(textLength.toInt().coerceIn(1024, 64 shl 20))
        for (i in 1..textRecords) {
            if (i >= count) break
            val rec = record(i)
            val size = textSize(rec, trailing)
            when (compression) {
                1 -> out.write(rec, 0, size)
                2 -> palmDoc(rec, size, out)
                17480 -> out.write(huff!!.unpack(rec.copyOf(size), 0))
                else -> throw IllegalArgumentException("That Kindle book is packed in a way the app doesn't know (type $compression).")
            }
        }
        var raw = out.toByteArray()

        // Kindle's newer form (KF8) keeps the pages first and style sheets after them; a table says where the pages end
        if (version >= 8 && headerLength >= 0xB4 && head.size >= 0xC4) {
            val fdst = u32(head, 0xC0).toInt()
            if (fdst in 1 until count) {
                val table = record(fdst)
                if (table.size >= 20 && String(table, 0, 4, Charsets.ISO_8859_1) == "FDST") {
                    val start = u32(table, 12).toInt()
                    val end = u32(table, 16).toInt()
                    if (start in 0 until end && end <= raw.size) raw = raw.copyOfRange(start, end)
                }
            }
        }
        return Book(title.ifBlank { fallbackTitle }, author, String(raw, charset))
    }

    /** How much of a text record is text: the bytes tacked on after it are counted off from the end. */
    private fun textSize(rec: ByteArray, flags: Int): Int {
        var end = rec.size
        for (bit in 15 downTo 1) {
            if (flags and (1 shl bit) == 0 || end <= 0) continue
            var n = 0
            for (i in (end - 4).coerceAtLeast(0) until end) {
                val b = rec[i].toInt() and 0xFF
                if (b and 0x80 != 0) n = 0
                n = (n shl 7) or (b and 0x7F)
            }
            end -= n
        }
        if (flags and 1 != 0 && end > 0) end -= (rec[end - 1].toInt() and 3) + 1
        return end.coerceIn(0, rec.size)
    }

    private fun palmDoc(src: ByteArray, size: Int, out: java.io.ByteArrayOutputStream) {
        val buf = ByteArray(size * 8 + 16)
        var n = 0
        fun put(b: Int) {
            if (n < buf.size) buf[n++] = b.toByte()
        }
        var i = 0
        while (i < size) {
            val c = src[i++].toInt() and 0xFF
            when {
                c in 1..8 -> repeat(c) { if (i < size) put(src[i++].toInt()) }
                c < 0x80 -> put(c)
                c >= 0xC0 -> {
                    put(' '.code)
                    put(c xor 0x80)
                }
                else -> {
                    if (i >= size) break
                    val pair = ((c shl 8) or (src[i++].toInt() and 0xFF)) and 0x3FFF
                    val back = pair shr 3
                    val len = (pair and 7) + 3
                    if (back == 0 || back > n) continue
                    repeat(len) { put(buf[n - back].toInt()) }
                }
            }
        }
        out.write(buf, 0, n)
    }

    /** Kindle's dictionary packing: codes of varying length stand for phrases, which can themselves be packed. */
    private class Huff(huff: ByteArray, cdics: List<ByteArray>) {
        private val codeLen = IntArray(256)
        private val terminal = BooleanArray(256)
        private val maxCode1 = LongArray(256)
        private val minCode = LongArray(33)
        private val maxCode = LongArray(33)
        private val phrases = ArrayList<ByteArray?>()
        private val unpacked = ArrayList<Boolean>()

        init {
            require(huff.size >= 24 && String(huff, 0, 4, Charsets.ISO_8859_1) == "HUFF") { "That Kindle book is damaged: its dictionary is unreadable." }
            val off1 = u32(huff, 8).toInt()
            val off2 = u32(huff, 12).toInt()
            require(off1 + 256 * 4 <= huff.size && off2 + 64 * 4 <= huff.size) { "That Kindle book is damaged: its dictionary is cut short." }
            for (i in 0 until 256) {
                val v = u32(huff, off1 + i * 4)
                val len = (v and 0x1F).toInt()
                require(len != 0) { "That Kindle book is damaged: its dictionary is unreadable." }
                codeLen[i] = len
                terminal[i] = v and 0x80L != 0L
                val max = v ushr 8
                maxCode1[i] = ((max + 1) shl (32 - len)) - 1
            }
            for (len in 1..32) {
                minCode[len] = u32(huff, off2 + (len - 1) * 8) shl (32 - len)
                maxCode[len] = ((u32(huff, off2 + (len - 1) * 8 + 4) + 1) shl (32 - len)) - 1
            }
            for (cdic in cdics) {
                require(cdic.size >= 16 && String(cdic, 0, 4, Charsets.ISO_8859_1) == "CDIC") { "That Kindle book is damaged: its dictionary is unreadable." }
                val total = u32(cdic, 8).toInt()
                val bits = u32(cdic, 12).toInt()
                val n = minOf(1 shl bits.coerceIn(0, 20), total - phrases.size)
                for (i in 0 until n) {
                    val off = u16(cdic, 16 + i * 2)
                    val len = u16(cdic, 16 + off)
                    val from = 18 + off
                    val to = (from + (len and 0x7FFF)).coerceAtMost(cdic.size)
                    phrases.add(cdic.copyOfRange(from.coerceAtMost(to), to))
                    unpacked.add(len and 0x8000 != 0)
                }
            }
        }

        fun unpack(data: ByteArray, depth: Int): ByteArray {
            require(depth < 32) { "That Kindle book is damaged: its dictionary goes round in circles." }
            val out = java.io.ByteArrayOutputStream(data.size * 3)
            val padded = data.copyOf(data.size + 8)
            var bitsLeft = data.size * 8L
            var pos = 0
            var x = u64(padded, 0)
            var n = 32
            while (true) {
                if (n <= 0) {
                    pos += 4
                    if (pos + 8 > padded.size) break
                    x = u64(padded, pos)
                    n += 32
                }
                val code = (x ushr n) and 0xFFFFFFFFL
                val first = (code ushr 24).toInt()
                var len = codeLen[first]
                var max = maxCode1[first]
                if (!terminal[first]) {
                    while (len < 32 && code < minCode[len]) len++
                    max = maxCode[len]
                }
                n -= len
                bitsLeft -= len
                if (bitsLeft < 0) break
                val r = ((max - code) ushr (32 - len)).toInt()
                if (r !in phrases.indices) break
                var phrase = phrases[r] ?: ByteArray(0)
                if (!unpacked[r]) {
                    phrases[r] = null
                    phrase = unpack(phrase, depth + 1)
                    phrases[r] = phrase
                    unpacked[r] = true
                }
                out.write(phrase)
            }
            return out.toByteArray()
        }
    }

    private fun u16(b: ByteArray, at: Int): Int =
        if (at + 2 > b.size) 0 else ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, at: Int): Long =
        if (at + 4 > b.size) 0L else ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, at: Int): Long = (u32(b, at) shl 32) or u32(b, at + 4)
}
