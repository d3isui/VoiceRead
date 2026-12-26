package com.voiceread.companion

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** English fork: a PC companion that answered a search of the local network. */
data class FoundPc(
    val name: String,
    /** "192.168.1.20:8765", ready to save. Always the address the answer really came from. */
    val address: String,
    val model: String,
    val canDesignVoices: Boolean,
    val needsPairingCode: Boolean
)

/**
 * English fork: finds PC companions on the local network, so only the pairing code has to be typed.
 *
 * The phone sends one small broadcast ("is a VoiceRead companion here?") and listens briefly for
 * answers. Nothing leaves the local network: a broadcast is not forwarded by routers, answers from
 * addresses that are not local are ignored, and the address that gets saved is the one the answer
 * came from, never one written inside the answer. The pairing code is not part of this exchange.
 */
object CompanionDiscovery {
    const val PROBE = "VOICEREAD-DISCOVER 1"
    private const val SERVICE = "voiceread-companion"

    private val SERVICE_FIELD = Regex(""""service"\s*:\s*"([^"\\]*)"""")
    private val NAME_FIELD = Regex(""""name"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val PORT_FIELD = Regex(""""port"\s*:\s*(\d{1,5})""")
    private val PAIRING_FIELD = Regex(""""pairing"\s*:\s*(true|false)""")
    private val MODELS_FIELD = Regex(""""models"\s*:\s*\[([^\]]*)]""")
    private val STRING = Regex(""""((?:[^"\\]|\\.)*)"""")

    /**
     * Searches for [waitMs] and returns what answered, sorted by name. [extraTargets] are asked as
     * well as the broadcast addresses (used by tests, which cannot rely on broadcast).
     */
    fun find(
        port: Int = CompanionClient.DEFAULT_PORT,
        waitMs: Int = 1500,
        extraTargets: List<InetAddress> = emptyList()
    ): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        val socket = try {
            DatagramSocket(null).apply {
                reuseAddress = false
                broadcast = true
                bind(InetSocketAddress(0))
            }
        } catch (e: Exception) {
            return emptyList()
        }
        socket.use { s ->
            val probe = PROBE.toByteArray(Charsets.US_ASCII)
            val targets = LinkedHashSet<InetAddress>()
            targets.addAll(extraTargets)
            runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
            targets.addAll(broadcastAddresses())
            val deadline = System.currentTimeMillis() + waitMs
            var nextSend = 0L
            var sends = 0
            val buffer = ByteArray(2048)
            while (true) {
                val now = System.currentTimeMillis()
                if (now >= deadline) break
                // UDP can drop a packet, so the question is asked three times, spread over the wait
                if (sends < 3 && now >= nextSend) {
                    for (target in targets) {
                        runCatching { s.send(DatagramPacket(probe, probe.size, target, port)) }
                    }
                    sends++
                    nextSend = now + (waitMs / 4).coerceAtLeast(100)
                }
                val waitUntil = if (sends < 3) minOf(deadline, nextSend) else deadline
                s.soTimeout = (waitUntil - now).toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    s.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                val from = packet.address ?: continue
                if (!CompanionClient.isLocalAddress(from)) continue
                val pc = parseReply(String(packet.data, packet.offset, packet.length, Charsets.UTF_8), from) ?: continue
                found.putIfAbsent(pc.address, pc)
            }
        }
        return found.values.sortedBy { it.name.lowercase() }
    }

    /** Turns one answer into a [FoundPc], or null when it is not from a VoiceRead companion. */
    internal fun parseReply(json: String, from: InetAddress): FoundPc? {
        if (SERVICE_FIELD.find(json)?.groupValues?.get(1) != SERVICE) return null
        val port = PORT_FIELD.find(json)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = from.hostAddress.substringBefore('%')
        val models = MODELS_FIELD.find(json)?.groupValues?.get(1)
            ?.let { list -> STRING.findAll(list).map { unescape(it.groupValues[1]) }.toList() }
            .orEmpty()
        val name = NAME_FIELD.find(json)?.groupValues?.get(1)?.let(::unescape)
            ?.filter { it.code >= 0x20 }?.trim()?.take(40).orEmpty()
        return FoundPc(
            name = name.ifBlank { "PC" },
            address = if (host.contains(':')) "[$host]:$port" else "$host:$port",
            model = models.firstOrNull().orEmpty(),
            canDesignVoices = CompanionClient.DESIGN_MODEL in models,
            needsPairingCode = PAIRING_FIELD.find(json)?.groupValues?.get(1) != "false"
        )
    }

    /** The broadcast address of every network the device is on (usually just the Wi-Fi). */
    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { it.broadcast }
            .filter { CompanionClient.isLocalAddress(it) }
    }.getOrDefault(emptyList())

    private fun unescape(text: String): String =
        text.replace("\\\"", "\"").replace("\\n", " ").replace("\\/", "/").replace("\\\\", "\\")
}
