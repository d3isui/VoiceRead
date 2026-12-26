package com.voiceread.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/** English fork: finding PC companions on the local network. */
class CompanionDiscoveryTest {
    private val pc = InetAddress.getByName("192.168.1.20")

    @Test
    fun readsACompanionsAnswer() {
        val found = CompanionDiscovery.parseReply(
            """{"service":"voiceread-companion","version":1,"name":"den-pc","port":8765,"pairing":true,"models":["qwen-talker-1.7b-base-Q8_0.gguf","voice-design"]}""",
            pc
        )!!
        assertEquals("den-pc", found.name)
        assertEquals("192.168.1.20:8765", found.address)
        assertEquals("qwen-talker-1.7b-base-Q8_0.gguf", found.model)
        assertTrue(found.canDesignVoices)
        assertTrue(found.needsPairingCode)
    }

    @Test
    fun theSavedAddressIsWhereTheAnswerCameFromNotWhatItClaims() {
        // an answer that tries to point the phone somewhere else is taken at its real address
        val found = CompanionDiscovery.parseReply(
            """{"service":"voiceread-companion","name":"x","port":9000,"address":"8.8.8.8","host":"evil.example","models":[]}""",
            pc
        )!!
        assertEquals("192.168.1.20:9000", found.address)
        assertFalse(found.canDesignVoices)
        assertEquals("", found.model)
    }

    @Test
    fun ignoresAnswersFromOtherThings() {
        assertNull(CompanionDiscovery.parseReply("""{"service":"printer","port":8765}""", pc))
        assertNull(CompanionDiscovery.parseReply("hello", pc))
        assertNull(CompanionDiscovery.parseReply("""{"service":"voiceread-companion","port":0}""", pc))
        assertNull(CompanionDiscovery.parseReply("""{"service":"voiceread-companion","port":70000}""", pc))
        assertNull(CompanionDiscovery.parseReply("""{"service":"voiceread-companion"}""", pc))
    }

    @Test
    fun oddNamesAreTidied() {
        val longName = "n".repeat(200)
        val found = CompanionDiscovery.parseReply("""{"service":"voiceread-companion","name":"$longName","port":1}""", pc)!!
        assertEquals(40, found.name.length)
        assertEquals("PC", CompanionDiscovery.parseReply("""{"service":"voiceread-companion","name":"","port":1}""", pc)!!.name)
        assertEquals("[fd00:0:0:0:0:0:0:2]:8765", CompanionDiscovery.parseReply("""{"service":"voiceread-companion","port":8765}""", InetAddress.getByName("fd00::2"))!!.address)
    }

    @Test
    fun findsAnAnsweringCompanionAndNothingElse() {
        // a stand-in companion on this machine: answers the probe once per question
        val server = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val port = server.localPort
        val worker = thread(isDaemon = true) {
            val buf = ByteArray(256)
            runCatching {
                while (true) {
                    val p = DatagramPacket(buf, buf.size)
                    server.receive(p)
                    val text = String(p.data, 0, p.length, Charsets.US_ASCII)
                    if (!text.startsWith(CompanionDiscovery.PROBE)) continue
                    val reply = """{"service":"voiceread-companion","version":1,"name":"test-pc","port":$port,"pairing":true,"models":["m.gguf"]}""".toByteArray()
                    server.send(DatagramPacket(reply, reply.size, p.address, p.port))
                }
            }
        }
        try {
            val found = CompanionDiscovery.find(port = port, waitMs = 600, extraTargets = listOf(InetAddress.getByName("127.0.0.1")))
            assertEquals(1, found.size)   // asked three times, listed once
            assertEquals("test-pc", found[0].name)
            assertEquals("127.0.0.1:$port", found[0].address)
        } finally {
            server.close()
            worker.join(500)
        }
        // nothing listening: an empty list, after about the wait time, and no exception
        val started = System.currentTimeMillis()
        assertTrue(CompanionDiscovery.find(port = port, waitMs = 300, extraTargets = listOf(InetAddress.getByName("127.0.0.1"))).isEmpty())
        assertTrue(System.currentTimeMillis() - started < 2500)
    }

    /** Against the real server, when the companion build starts one (see CompanionClientLiveTest). */
    @Test
    fun findsTheRealCompanion() {
        val address = System.getenv("VOICEREAD_COMPANION_ADDRESS")
        assumeTrue(!address.isNullOrBlank() && System.getenv("VOICEREAD_COMPANION_DISCOVERY") == "1")
        val (host, port) = CompanionClient.parseAddress(address!!)
        val found = CompanionDiscovery.find(port = port, waitMs = 1500, extraTargets = listOf(InetAddress.getByName(host)))
        println("discovery found: $found")
        assertTrue("nothing answered", found.isNotEmpty())
        val pcFound = found.first()
        assertTrue(pcFound.needsPairingCode)
        assertTrue(pcFound.model.isNotBlank())
        // what was found can be used as it is, once the pairing code is added
        val code = System.getenv("VOICEREAD_COMPANION_CODE").orEmpty()
        assertTrue(CompanionClient(pcFound.address, code).modelId().isNotBlank())
    }
}
