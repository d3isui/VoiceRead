package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MiniJsonTest {
    @Test
    fun `reads objects, lists, strings, numbers, booleans and null`() {
        val v = MiniJson.parse(""" { "a" : [1, -2.5, 3e2, true, false, null], "b": {"c": "d"}, "e": "", "f": [] , "g": {} } """) as Map<*, *>
        assertEquals(listOf(1.0, -2.5, 300.0, true, false, null), v["a"])
        assertEquals(mapOf("c" to "d"), v["b"])
        assertEquals("", v["e"])
        assertEquals(emptyList<Any?>(), v["f"])
        assertEquals(emptyMap<String, Any?>(), v["g"])
        assertNull(MiniJson.parse("null"))
        assertEquals("x", MiniJson.parse("\"x\""))
    }

    @Test
    fun `reads escapes, and what it quotes it reads back unchanged`() {
        assertEquals("a\"b\\c/d\ne\tf\u00e9\u201c", MiniJson.parse(""""a\"b\\c\/d\ne\tf\u00e9\u201c""""))
        for (text in listOf("plain", "“It's the damp,” said Anna.\n\tNext line \\ and \"quoted\"", "\u0001\u001f\u2028 end", "naïve — café 你好 🙂", "")) {
            assertEquals(text, MiniJson.parse(MiniJson.quote(text)))
        }
        assertTrue(MiniJson.quote("a\u2028b").contains("\\u2028"))
    }

    @Test
    fun `refuses what is not JSON instead of guessing`() {
        for (bad in listOf("", "{", "[1,", "{\"a\":}", "{\"a\" 1}", "[1 2]", "\"open", "tru", "{\"a\":1} extra", "'single'", "[".repeat(100) + "]".repeat(100), "\"bad \\q escape\"", "01x")) {
            try {
                MiniJson.parse(bad)
                fail("accepted: $bad")
            } catch (e: MiniJson.JsonException) {
                // expected
            }
        }
    }

    @Test
    fun `the director's reply is taken out of the chat answer`() {
        val raw = """{"choices":[{"index":0,"message":{"role":"assistant","content":"{\"speakers\":[{\"n\":1,\"name\":\"Anna\",\"gender\":\"f\"}]}"},"finish_reason":"stop"}],"usage":{"total_tokens":12}}"""
        assertEquals("""{"speakers":[{"n":1,"name":"Anna","gender":"f"}]}""", CompanionClient.directorAnswer(raw))
        for (bad in listOf("not json", "{}", """{"choices":[]}""", """{"choices":[{"message":{"content":""}}]}""", """{"choices":[{"message":{}}]}""")) {
            try {
                CompanionClient.directorAnswer(bad)
                fail("accepted: $bad")
            } catch (e: CompanionClient.CompanionException) {
                // expected
            }
        }
    }
}
