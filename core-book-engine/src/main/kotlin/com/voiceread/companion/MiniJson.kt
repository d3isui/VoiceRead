package com.voiceread.companion

/**
 * English fork: a small JSON reader and string quoter. The shared modules use no JSON library, and
 * the PC director's answers are too structured for the regular expressions the rest of the client
 * gets by with.
 *
 * [parse] returns maps (objects), lists (arrays), strings, doubles, booleans and null.
 */
object MiniJson {
    class JsonException(message: String) : Exception(message)

    private const val MAX_DEPTH = 40

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipSpace()
        val value = reader.value(0)
        reader.skipSpace()
        if (reader.pos != text.length) throw JsonException("unexpected text after the end at ${reader.pos}")
        return value
    }

    /** [text] as a JSON string, quotes included. */
    fun quote(text: String): String {
        val sb = StringBuilder(text.length + 2).append('"')
        for (ch in text) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch < ' ' || ch == '\u2028' || ch == '\u2029' -> sb.append("\\u").append(String.format("%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    private class Reader(val s: String) {
        var pos = 0

        fun skipSpace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\n' || s[pos] == '\r' || s[pos] == '\t')) pos++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw JsonException("nested too deeply")
            if (pos >= s.length) throw JsonException("ended early")
            return when (val ch = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (ch == '-' || ch in '0'..'9') num() else throw JsonException("unexpected '$ch' at $pos")
            }
        }

        private fun word(text: String, result: Any?): Any? {
            if (!s.startsWith(text, pos)) throw JsonException("unexpected text at $pos")
            pos += text.length
            return result
        }

        private fun num(): Double {
            val start = pos
            while (pos < s.length && (s[pos] in '0'..'9' || s[pos] == '-' || s[pos] == '+' || s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')) pos++
            return s.substring(start, pos).toDoubleOrNull() ?: throw JsonException("bad number at $start")
        }

        private fun str(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) throw JsonException("a string never ends")
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw JsonException("a string never ends")
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonException("bad \\u escape")
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: throw JsonException("bad \\u escape")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonException("bad escape \\$e")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            pos++
            val out = ArrayList<Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == ']') { pos++; return out }
            while (true) {
                skipSpace()
                out.add(value(depth + 1))
                skipSpace()
                if (pos >= s.length) throw JsonException("a list never ends")
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> throw JsonException("expected , or ] at ${pos - 1}")
                }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            pos++
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == '}') { pos++; return out }
            while (true) {
                skipSpace()
                if (pos >= s.length || s[pos] != '"') throw JsonException("expected a name at $pos")
                val key = str()
                skipSpace()
                if (pos >= s.length || s[pos] != ':') throw JsonException("expected : at $pos")
                pos++
                skipSpace()
                out[key] = value(depth + 1)
                skipSpace()
                if (pos >= s.length) throw JsonException("an object never ends")
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw JsonException("expected , or } at ${pos - 1}")
                }
            }
        }
    }
}
