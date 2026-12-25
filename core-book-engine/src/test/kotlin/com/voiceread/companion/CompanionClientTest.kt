package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** English fork: address handling and the local-network rule of the PC companion client. */
class CompanionClientTest {
    @Test
    fun parsesTheFormsPeopleType() {
        assertEquals("192.168.1.20" to 8765, CompanionClient.parseAddress("192.168.1.20"))
        assertEquals("192.168.1.20" to 9000, CompanionClient.parseAddress(" http://192.168.1.20:9000/ "))
        assertEquals("fd00::2" to 8765, CompanionClient.parseAddress("[fd00::2]:8765"))
        assertEquals("pc.local" to 1, CompanionClient.parseAddress("pc.local:1"))
    }

    @Test
    fun refusesMalformedAddresses() {
        for (bad in listOf("", "192.168.1.20:99999", "192.168.1.20:abc", "[fd00::2", "has space:80")) {
            assertTrue("accepted '$bad'", runCatching { CompanionClient.parseAddress(bad) }.isFailure)
        }
    }

    @Test
    fun onlyHomeNetworkAddressesCountAsLocal() {
        fun local(ip: String) = CompanionClient.isLocalAddress(InetAddress.getByName(ip))
        for (ip in listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.0.9", "169.254.3.4", "::1", "fe80::1", "fd12:3456::1")) {
            assertTrue("$ip should be local", local(ip))
        }
        for (ip in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "100.64.0.1", "203.0.113.5", "2001:db8::1")) {
            assertFalse("$ip should not be local", local(ip))
        }
    }

    @Test
    fun aClientCannotBeMadeForAnAddressOutsideTheLocalNetwork() {
        val error = runCatching { CompanionClient("8.8.8.8:8765", "code") }.exceptionOrNull()
        assertTrue(error is CompanionClient.CompanionException)
        assertTrue(error!!.message!!.contains("local network"))
        assertEquals("http://192.168.1.20:8765", CompanionClient("192.168.1.20", "code").baseUrl)
    }

    @Test
    fun voiceNamesFollowTheClipAndItsTranscript() {
        val a = CompanionClient.voiceName("/v/a.wav", 100, 5, "hello")
        assertEquals(a, CompanionClient.voiceName("/v/a.wav", 100, 5, "hello"))
        assertNotEquals(a, CompanionClient.voiceName("/v/a.wav", 100, 5, ""))
        assertNotEquals(a, CompanionClient.voiceName("/v/a.wav", 101, 5, "hello"))
        assertTrue(a.matches(Regex("vr_[0-9a-f]{20}")))
    }

    @Test
    fun textIsEscapedForJson() {
        assertEquals("She said \\\"go\\\"\\n\\tnow \\\\ \\u0001", CompanionClient.escape("She said \"go\"\n\tnow \\ \u0001"))
    }
}
