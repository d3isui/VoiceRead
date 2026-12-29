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

    /**
     * A stand-in PC on this machine. The first [drops] connections are cut without an answer, the way
     * a phone sees it when its Wi-Fi hops or Android closes the connection; the rest get [reply].
     */
    private class FlakyPc(private val drops: Int, private val reply: String) : AutoCloseable {
        private val server = java.net.ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address: String get() = "127.0.0.1:${server.localPort}"
        @Volatile var connections = 0
        private val thread = Thread {
            try {
                while (true) {
                    val socket = server.accept()
                    val n = ++connections
                    socket.use { s ->
                        val input = s.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) {
                            val b = input.read()
                            if (b < 0) break
                            head.append(b.toChar())
                        }
                        val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                        var read = 0
                        val buffer = ByteArray(4096)
                        while (read < length) {
                            val got = input.read(buffer, 0, minOf(buffer.size, length - read))
                            if (got < 0) break
                            read += got
                        }
                        if (n > drops) {
                            val body = reply.toByteArray(Charsets.UTF_8)
                            s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            s.getOutputStream().write(body)
                            s.getOutputStream().flush()
                        }
                    }
                }
            } catch (e: java.io.IOException) {
                // closed
            }
        }.apply { isDaemon = true; start() }

        override fun close() = server.close()
    }

    private val answer = """{"choices":[{"message":{"content":"{\"people\":[]}"}}]}"""

    @Test
    fun aQuestionToTheDirectorIsAskedAgainWhenTheConnectionIsCut() {
        CompanionClient.retryPauseScale = 0.01
        try {
            FlakyPc(drops = 3, reply = answer).use { pc ->
                assertEquals("{\"people\":[]}", CompanionClient(pc.address, "code").direct("s", "u", "root ::= \"x\"", 50))
                assertEquals(4, pc.connections)
            }
        } finally {
            CompanionClient.retryPauseScale = 1.0
        }
    }

    @Test
    fun aPcThatStaysAwayIsReportedAfterAFewTries() {
        CompanionClient.retryPauseScale = 0.001
        try {
            FlakyPc(drops = 100, reply = answer).use { pc ->
                val error = runCatching { CompanionClient(pc.address, "code").direct("s", "u", "root ::= \"x\"", 50) }.exceptionOrNull()
                assertTrue(error is CompanionClient.CompanionException)
                assertTrue(error!!.message!!.contains("Can't reach the PC companion"))
                assertEquals(9, pc.connections)
            }
        } finally {
            CompanionClient.retryPauseScale = 1.0
        }
    }

    @Test
    fun stoppingEndsTheWaitBetweenTries() {
        CompanionClient.retryPauseScale = 1.0
        FlakyPc(drops = 100, reply = answer).use { pc ->
            val client = CompanionClient(pc.address, "code")
            val started = System.nanoTime()
            Thread { Thread.sleep(400); client.cancelDirecting() }.start()
            val error = runCatching { client.direct("s", "u", "root ::= \"x\"", 50) }.exceptionOrNull()
            assertEquals("Stopped.", error?.message)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
        }
    }
}
