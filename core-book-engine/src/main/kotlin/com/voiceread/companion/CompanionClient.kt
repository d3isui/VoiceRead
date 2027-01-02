package com.voiceread.companion

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.util.Base64

/**
 * English fork: talks to the VoiceRead PC companion, which is the engine's own `tts-server`
 * running on a computer in the same home network.
 *
 * Local network only, by construction: the address is resolved once, and the client refuses to be
 * created unless it resolves to a loopback, private or link-local address. Every request then goes
 * to that numeric address, so a later change in name resolution cannot redirect it elsewhere.
 * The pairing code is sent as a bearer token.
 *
 * The connection is plain HTTP. Book text and the voice clip are readable by other devices on the
 * same network, which is the usual trade-off for a home-network service with no certificates.
 */
class CompanionClient(address: String, private val pairingCode: String) {
    open class CompanionException(message: String) : Exception(message)

    /** The connection failed or was cut; the PC never answered. */
    class UnreachableException(message: String) : CompanionException(message)

    /** The server no longer knows this voice (it was restarted): register it again and retry. */
    class UnknownVoiceException(message: String) : Exception(message)

    /** The PC has no book job by that id: it was deleted there, or the PC's jobs folder was emptied. */
    class UnknownJobException(message: String) : CompanionException(message)

    /** One line of a book job: what the PC is to say and how, as a live request would ask it. */
    class JobLine(
        val text: String,
        val voice: String,
        val language: String,
        val maxNewTokens: Int,
        val repetitionPenalty: Float,
        val temperature: Float
    )

    /** How far a book job has got. Lines are made in order, so lines 0 until [made] are final. */
    class JobStatus(
        val total: Int,
        val made: Int,
        val failed: Int,
        /** True once the PC has been told it has every line. */
        val sealed: Boolean,
        /** "working", "waiting" (for more lines), "finished" or "stopped" (see [problem]). */
        val state: String,
        val problem: String
    ) {
        val finished: Boolean get() = state == "finished"
    }

    val host: String
    val port: Int
    val baseUrl: String

    @Volatile
    private var activeSpeech: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    @Volatile
    private var activeDirecting: HttpURLConnection? = null

    @Volatile
    private var directingCancelled = false

    init {
        val (h, p) = parseAddress(address)
        val resolved = try {
            InetAddress.getAllByName(h)
        } catch (e: Exception) {
            throw CompanionException("Can't find “$h” on the network. Use the address the PC companion shows, such as 192.168.1.20:$DEFAULT_PORT.")
        }
        val local = resolved.firstOrNull { isLocalAddress(it) }
            ?: throw CompanionException("“$h” is not an address on your local network. The PC companion only works over the local network.")
        host = local.hostAddress.substringBefore('%')
        port = p
        baseUrl = if (local is Inet6Address) "http://[$host]:$port" else "http://$host:$port"
    }

    /** True when something answers at the address. Needs no pairing code. */
    fun isReachable(): Boolean = try {
        val c = open("/health", "GET", 4_000, 4_000)
        try {
            c.responseCode == 200
        } finally {
            c.disconnect()
        }
    } catch (_: IOException) {
        false
    }

    /** Checks the pairing code and returns the name of the model the PC has loaded. */
    fun modelId(): String {
        val body = request("/v1/models", "GET", null, 6_000, 10_000)
        return MODEL_ID.find(body)?.groupValues?.get(1)?.let(::unescape) ?: "unknown model"
    }

    /** Every model the PC can serve: the loaded speech model first, then any it loads on request. */
    fun models(): List<String> {
        val body = request("/v1/models", "GET", null, 6_000, 10_000)
        return MODEL_ID.findAll(body).map { unescape(it.groupValues[1]) }.toList()
    }

    /** True when this PC was started with the voice-design model. */
    fun canDesignVoices(): Boolean = DESIGN_MODEL in models()

    /** True when this PC runs the director: a language model that works out who is speaking. */
    fun canDirect(): Boolean = DIRECTOR_MODEL in models()

    /**
     * Asks the PC's director one question and returns its answer, whose shape is fixed by [grammar]
     * (llama.cpp's GBNF). The PC may need a minute to load the model first, and minutes to answer
     * when it has no graphics card, so this waits a long time. [cancelDirecting] ends the wait.
     */
    fun direct(system: String, user: String, grammar: String, maxTokens: Int): String {
        val body = buildString {
            append("{\"model\":\"").append(DIRECTOR_MODEL).append("\",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(MiniJson.quote(system)).append("},")
            append("{\"role\":\"user\",\"content\":").append(MiniJson.quote(user)).append("}],")
            // the same answer for the same passage, every time; no thinking aloud before the answer
            append("\"temperature\":0,\"seed\":1,\"stream\":false,\"max_tokens\":").append(maxTokens.coerceIn(16, 4096)).append(',')
            append("\"chat_template_kwargs\":{\"enable_thinking\":false},")
            append("\"grammar\":").append(MiniJson.quote(grammar)).append('}')
        }
        directingCancelled = false
        val deadline = System.nanoTime() + DIRECTOR_LOADING_WAIT_MS * 1_000_000L
        var dropped = 0
        while (true) {
            if (directingCancelled) throw CompanionException("Stopped.")
            val conn = try {
                open("/v1/chat/completions", "POST", 6_000, DIRECTOR_READ_MS)
            } catch (e: IOException) {
                throw CompanionException(unreachableMessage(e))
            }
            activeDirecting = conn
            try {
                val payload = body.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                if (code == 503 && System.nanoTime() < deadline) {
                    // the director is still loading its model (or was just started): wait and ask again
                    val detail = readError(conn)
                    if (detail.contains("not running", ignoreCase = true)) throw CompanionException(detail)
                    conn.disconnect()
                    Thread.sleep(3_000)
                    continue
                }
                if (code == 404) throw CompanionException("This PC companion has no director. Update the companion on the PC, or start it without VOICEREAD_DIRECTOR=0.")
                if (code !in 200..299) throw failure(code, readError(conn))
                val raw = conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                return directorAnswer(raw)
            } catch (e: java.net.SocketTimeoutException) {
                if (directingCancelled) throw CompanionException("Stopped.")
                throw CompanionException("The PC took too long to answer. Check on the PC that the companion is still running.")
            } catch (e: IOException) {
                if (directingCancelled) throw CompanionException("Stopped.")
                // A long wait for an answer is easily cut: the phone's Wi-Fi hops to another access
                // point, or Android closes the connection. The question is the same every time, so
                // it is simply asked again, a few times over a few minutes.
                if (dropped >= RETRY_PAUSES_S.size) throw CompanionException(unreachableMessage(e))
                conn.disconnect()
                pauseBeforeRetry(RETRY_PAUSES_S[dropped++]) { directingCancelled }
                continue
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CompanionException("Stopped.")
            } finally {
                activeDirecting = null
                conn.disconnect()
            }
        }
    }

    /** Ends a [direct] call that is waiting for the PC. */
    fun cancelDirecting() {
        directingCancelled = true
        runCatching { activeDirecting?.disconnect() }
    }

    /**
     * Asks the PC to invent a voice from [description] and speak [text] with it. Returns a 24 kHz
     * mono WAV file, which is then used as the reference clip for an ordinary cloned voice.
     * The PC loads the voice-design model for this one request, so it can take a minute.
     */
    fun designVoice(description: String, text: String, language: String = "english"): ByteArray {
        if (description.isBlank()) throw CompanionException("Describe the voice first.")
        val json = "{\"model\":\"$DESIGN_MODEL\"" +
            ",\"input\":\"${escape(text.trim())}\"" +
            ",\"instructions\":\"${escape(description.trim())}\"" +
            ",\"language\":\"${escape(language)}\"" +
            ",\"response_format\":\"wav\"" +
            ",\"max_new_tokens\":${(text.length * 3).coerceIn(200, 900)}}"
        val wav = try {
            var attempt = 0
            var got: ByteArray? = null
            while (got == null) {
                try {
                    got = requestBytes("/v1/audio/speech", "POST", json, 8_000, 900_000)
                } catch (e: UnreachableException) {
                    // a dropped connection: ask again, as the director does
                    if (attempt >= 2) throw e
                    pauseBeforeRetry(RETRY_PAUSES_S[attempt++]) { false }
                }
            }
            got
        } catch (e: CompanionException) {
            if (e.message.orEmpty().contains("voice-design model")) {
                throw CompanionException(
                    "This PC companion has no voice-design model. Download the latest companion and start it again; " +
                        "it fetches the model on first start."
                )
            }
            throw e
        }
        if (WavInfo.read(wav) == null) throw CompanionException("The PC companion sent something that is not audio.")
        return wav
    }

    /** Uploads a 24 kHz reference clip. With [refText] the PC clones from the clip and its words. */
    fun registerVoice(name: String, wavBytes: ByteArray, refText: String) {
        request("/v1/audio/voices", "POST", voiceJson(name, wavBytes, refText), 8_000, 180_000)
    }

    private fun voiceJson(name: String, wavBytes: ByteArray, refText: String): String {
        val json = StringBuilder(wavBytes.size * 4 / 3 + 256)
        json.append("{\"name\":\"").append(escape(name)).append('"')
        if (refText.isNotBlank()) json.append(",\"ref_text\":\"").append(escape(refText.trim())).append('"')
        json.append(",\"wav_b64\":\"").append(Base64.getEncoder().encodeToString(wavBytes)).append("\"}")
        return json.toString()
    }

    // ---- Book jobs: a whole book handed to the PC to make by itself, collected later ----

    /** Starts an empty book job on the PC and returns its id. Only someone holding the id can use the job. */
    fun createJob(title: String): String {
        val raw = try {
            request("/v1/jobs", "POST", "{\"title\":\"${escape(title.take(200))}\"}", 8_000, 20_000)
        } catch (e: UnreachableException) {
            throw e
        } catch (e: CompanionException) {
            // a companion from before book jobs has no such address (404), and one started without a jobs folder says so (501)
            if (e.message.orEmpty().contains("(404)") || e.message.orEmpty().contains("(501)")) {
                throw CompanionException("This PC companion does not take book jobs yet. Update the companion on the PC.")
            }
            throw e
        }
        val answer = MiniJson.parse(raw)
        val id = (answer as? Map<*, *>)?.get("id") as? String
        if (id == null || !JOB_ID.matches(id)) throw CompanionException("The PC companion did not start a book job. It may need updating.")
        return id
    }

    /** Gives the job a voice its lines use. The PC keeps it with the job, so a restarted PC still has it. */
    fun addJobVoice(jobId: String, name: String, wavBytes: ByteArray, refText: String) {
        request("/v1/jobs/${jobPath(jobId)}/voices", "POST", voiceJson(name, wavBytes, refText), 8_000, 180_000)
    }

    /**
     * Adds lines to the job. [at] is how many lines the job holds before these: sending the same
     * batch twice is harmless, and a batch out of step is refused, so line numbers cannot drift.
     * [last] tells the PC it now has every line.
     */
    fun addJobLines(jobId: String, at: Int, lines: List<JobLine>, last: Boolean): JobStatus {
        val json = StringBuilder(lines.sumOf { it.text.length + 160 } + 64)
        json.append("{\"at\":").append(at).append(",\"last\":").append(last).append(",\"lines\":[")
        lines.forEachIndexed { i, line ->
            if (i > 0) json.append(',')
            json.append("{\"input\":\"").append(escape(line.text)).append("\",\"voice\":\"").append(escape(line.voice)).append('"')
            if (line.language.isNotBlank() && line.language != "auto") json.append(",\"language\":\"").append(escape(line.language)).append('"')
            if (line.maxNewTokens > 0) json.append(",\"max_new_tokens\":").append(line.maxNewTokens)
            if (line.repetitionPenalty > 0f) json.append(",\"repetition_penalty\":").append(line.repetitionPenalty.toString())
            if (line.temperature > 0f) json.append(",\"temperature\":").append(line.temperature.toString())
            json.append('}')
        }
        json.append("]}")
        return jobStatusFrom(request("/v1/jobs/${jobPath(jobId)}/lines", "POST", json.toString(), 8_000, 60_000))
    }

    fun jobStatus(jobId: String): JobStatus = jobStatusFrom(request("/v1/jobs/${jobPath(jobId)}", "GET", null, 5_000, 20_000))

    /** Tells the PC to carry on with a job that stopped over a problem. */
    fun resumeJob(jobId: String): JobStatus = jobStatusFrom(request("/v1/jobs/${jobPath(jobId)}/resume", "POST", "{}", 5_000, 20_000))

    /** Deletes the job and everything the PC kept for it. A job that is already gone counts as deleted. */
    fun deleteJob(jobId: String) {
        try {
            request("/v1/jobs/${jobPath(jobId)}", "DELETE", null, 5_000, 20_000)
        } catch (_: UnknownJobException) {
        }
    }

    /**
     * Fetches finished lines of a job, starting at line [from]: one answer holds several lines (about
     * 8 MB of sound at most), so call again from the next number until it returns 0. [onLine] gets
     * each line's number and its sound (mono float, 24 kHz), or null for a line the PC could not make.
     * Returns how many lines came.
     */
    fun jobAudio(jobId: String, from: Int, onLine: (index: Int, pcm: FloatArray?) -> Unit): Int {
        val blob = requestBytes("/v1/jobs/${jobPath(jobId)}/audio?from=$from", "GET", null, 8_000, 120_000)
        var pos = 0
        var count = 0
        fun u32(at: Int): Long =
            (blob[at].toLong() and 0xFF) or ((blob[at + 1].toLong() and 0xFF) shl 8) or
                ((blob[at + 2].toLong() and 0xFF) shl 16) or ((blob[at + 3].toLong() and 0xFF) shl 24)
        while (pos + 12 <= blob.size) {
            val index = u32(pos)
            val flag = u32(pos + 4)
            val bytes = u32(pos + 8)
            pos += 12
            if (index != (from + count).toLong() || bytes > (blob.size - pos).toLong() || bytes % 2L != 0L) {
                throw CompanionException("The PC companion sent book audio this app cannot read. It may need updating.")
            }
            val n = bytes.toInt()
            if (flag == 1L && n > 0) {
                val samples = FloatArray(n / 2)
                var i = 0
                while (i < n) {
                    val v = (blob[pos + i].toInt() and 0xFF) or (blob[pos + i + 1].toInt() shl 8)
                    samples[i / 2] = v.toShort() / 32768f
                    i += 2
                }
                onLine(index.toInt(), samples)
            } else {
                onLine(index.toInt(), null)
            }
            pos += n
            count++
        }
        if (pos != blob.size) throw CompanionException("The PC companion sent book audio that was cut short.")
        return count
    }

    private fun jobPath(jobId: String): String {
        // the id goes into the address, so it has to be exactly what the PC hands out
        if (!JOB_ID.matches(jobId)) throw UnknownJobException("That is not a book job of this PC.")
        return jobId
    }

    private fun jobStatusFrom(json: String): JobStatus {
        val o = MiniJson.parse(json) as? Map<*, *> ?: throw CompanionException("The PC companion gave an answer this app cannot read.")
        fun int(key: String) = (o[key] as? Number)?.toInt() ?: 0
        return JobStatus(
            total = int("total"),
            made = int("made"),
            failed = int("failed"),
            sealed = o["sealed"] == true,
            state = o["state"] as? String ?: "",
            problem = o["problem"] as? String ?: ""
        )
    }

    /**
     * Asks the PC to speak [text] and hands the audio to [onChunk] as it arrives (mono float,
     * 24 kHz). [onChunk] returns false to stop. Returns 0 when finished, -5 when stopped.
     */
    fun synthesize(
        text: String,
        voice: String,
        language: String,
        maxNewTokens: Int,
        repetitionPenalty: Float,
        /** How freely the voice is sampled; 0 leaves the PC's own setting. See [com.voiceread.book.Expression]. */
        temperature: Float = 0f,
        /**
         * The fewest frames (80 ms each) the line may have. Left at -1 the PC chooses from the text,
         * which is what every caller wants; 0 asks for no minimum and exists for measuring.
         */
        minNewTokens: Int = -1,
        onChunk: (FloatArray) -> Boolean
    ): Int {
        cancelled = false
        val json = StringBuilder(text.length + 200)
        json.append("{\"input\":\"").append(escape(text)).append("\",\"voice\":\"").append(escape(voice)).append('"')
        if (language.isNotBlank() && language != "auto") json.append(",\"language\":\"").append(escape(language)).append('"')
        json.append(",\"response_format\":\"pcm\"")
        if (maxNewTokens > 0) json.append(",\"max_new_tokens\":").append(maxNewTokens)
        if (repetitionPenalty > 0f) json.append(",\"repetition_penalty\":").append(repetitionPenalty.toString())
        if (temperature > 0f) json.append(",\"temperature\":").append(temperature.toString())
        if (minNewTokens >= 0) json.append(",\"min_new_tokens\":").append(minNewTokens)
        json.append('}')

        val conn = open("/v1/audio/speech", "POST", 8_000, 120_000)
        activeSpeech = conn
        try {
            val payload = json.toString().toByteArray(Charsets.UTF_8)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) throw failure(code, readError(conn))

            conn.inputStream.use { input ->
                val buf = ByteArray(CHUNK_BYTES)
                var held = 0  // bytes waiting in buf: a read can end on half a sample
                while (true) {
                    if (cancelled) return STATUS_CANCELLED
                    val n = input.read(buf, held, buf.size - held)
                    if (n < 0) break
                    held += n
                    val whole = held and 1.inv()
                    if (whole >= MIN_EMIT_BYTES || (whole > 0 && held == buf.size)) {
                        val samples = FloatArray(whole / 2)
                        var i = 0
                        while (i < whole) {
                            val v = (buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)
                            samples[i / 2] = v.toShort() / 32768f
                            i += 2
                        }
                        if (held > whole) buf[0] = buf[whole]
                        held -= whole
                        if (!onChunk(samples)) return STATUS_CANCELLED
                    }
                }
                val whole = held and 1.inv()
                if (whole > 0) {
                    val samples = FloatArray(whole / 2)
                    var i = 0
                    while (i < whole) {
                        val v = (buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)
                        samples[i / 2] = v.toShort() / 32768f
                        i += 2
                    }
                    if (!onChunk(samples)) return STATUS_CANCELLED
                }
            }
            return 0
        } catch (e: IOException) {
            if (cancelled) return STATUS_CANCELLED
            throw CompanionException(unreachableMessage(e))
        } finally {
            activeSpeech = null
            conn.disconnect()
        }
    }

    /** Stops the speech request in progress, if any. Safe to call from another thread. */
    fun cancel() {
        cancelled = true
        runCatching { activeSpeech?.disconnect() }
    }

    private fun request(path: String, method: String, jsonBody: String?, connectMs: Int, readMs: Int): String =
        requestBytes(path, method, jsonBody, connectMs, readMs).toString(Charsets.UTF_8)

    private fun requestBytes(path: String, method: String, jsonBody: String?, connectMs: Int, readMs: Int): ByteArray {
        val conn = try {
            open(path, method, connectMs, readMs)
        } catch (e: IOException) {
            throw CompanionException(unreachableMessage(e))
        }
        try {
            if (jsonBody != null) {
                val payload = jsonBody.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw failure(code, readError(conn))
            return conn.inputStream.use { it.readBytes() }
        } catch (e: java.net.SocketTimeoutException) {
            throw CompanionException("The PC took too long to answer. Check on the PC that the companion is still running.")
        } catch (e: IOException) {
            throw UnreachableException(unreachableMessage(e))
        } finally {
            conn.disconnect()
        }
    }

    private fun open(path: String, method: String, connectMs: Int, readMs: Int): HttpURLConnection {
        val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        conn.instanceFollowRedirects = false  // a redirect could point somewhere off the local network
        conn.useCaches = false
        if (pairingCode.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer ${pairingCode.trim()}")
        return conn
    }

    private fun readError(conn: HttpURLConnection): String {
        val raw = runCatching { conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
        return ERROR_MESSAGE.find(raw)?.groupValues?.get(1)?.let(::unescape) ?: raw.take(200)
    }

    private fun failure(code: Int, detail: String): Exception = when {
        code == 401 && pairingCode.isBlank() -> CompanionException("This PC companion asks for a pairing code. Type the pairing code shown on the PC.")
        code == 401 -> CompanionException("The PC companion didn't accept the pairing code. Check it against the code shown on the PC.")
        code == 403 -> CompanionException("The PC companion refused this phone. It only answers devices on its own local network.")
        detail.contains("unknown voice", ignoreCase = true) -> UnknownVoiceException(detail)
        code == 404 && detail.contains("no such book job") -> UnknownJobException("The PC no longer has this book job.")
        code == 429 -> CompanionException("The PC already holds as many book jobs as it takes. Collect or cancel one first.")
        else -> CompanionException("The PC companion answered with an error ($code): ${detail.ifBlank { "no details" }}")
    }

    private fun unreachableMessage(e: IOException): String =
        "Can't reach the PC companion at $host:$port (${e.message ?: e.javaClass.simpleName}). " +
            "Check that it is running and that the phone is on the same network."

    companion object {
        const val DEFAULT_PORT = 8765
        private val JOB_ID = Regex("[0-9a-f]{32}")
        const val STATUS_CANCELLED = -5

        /** The model id that asks the PC to create a voice from a description. */
        const val DESIGN_MODEL = "voice-design"

        /** The model id a PC lists when it runs the director. */
        const val DIRECTOR_MODEL = "director"
        private const val DIRECTOR_READ_MS = 30 * 60 * 1000
        private const val DIRECTOR_LOADING_WAIT_MS = 5 * 60 * 1000L

        /** Seconds to wait before asking again after a connection was cut: about three minutes in all. */
        private val RETRY_PAUSES_S = intArrayOf(3, 6, 12, 20, 30, 30, 40, 40)

        /** Shortened by tests. */
        @Volatile
        internal var retryPauseScale = 1.0

        private fun pauseBeforeRetry(seconds: Int, stop: () -> Boolean) {
            val until = System.nanoTime() + (seconds * retryPauseScale * 1e9).toLong()
            try {
                while (System.nanoTime() < until) {
                    if (stop()) throw CompanionException("Stopped.")
                    Thread.sleep(minOf(200L, ((until - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)))
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CompanionException("Stopped.")
            }
        }

        /** The text of the director's reply, taken out of the chat answer that carries it. */
        internal fun directorAnswer(raw: String): String {
            val root = try {
                MiniJson.parse(raw) as? Map<*, *>
            } catch (e: MiniJson.JsonException) {
                null
            } ?: throw CompanionException("The PC director sent an answer that could not be read.")
            val first = (root["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>
            val content = (first?.get("message") as? Map<*, *>)?.get("content") as? String
            return content?.takeIf { it.isNotBlank() } ?: throw CompanionException("The PC director sent an empty answer.")
        }
        private const val CHUNK_BYTES = 19_200       // 0.4 s of 24 kHz 16-bit mono
        private const val MIN_EMIT_BYTES = 4_800     // hand audio on in pieces of at least 0.1 s

        private val MODEL_ID = Regex(""""id"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        private val ERROR_MESSAGE = Regex(""""message"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        private val HOST_PORT = Regex("""^(.*):(\d{1,5})$""")

        /** "192.168.1.20", "192.168.1.20:8765", "http://pc.local:8765/", "[fd00::2]:8765" */
        fun parseAddress(input: String): Pair<String, Int> {
            var s = input.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
            if (s.isEmpty()) throw CompanionException("Enter the address the PC companion shows, such as 192.168.1.20:$DEFAULT_PORT.")
            var port = DEFAULT_PORT
            if (s.startsWith("[")) {
                val end = s.indexOf(']')
                if (end < 0) throw CompanionException("That address has an opening bracket with no closing one.")
                val rest = s.substring(end + 1)
                if (rest.startsWith(":")) port = rest.substring(1).toIntOrNull() ?: -1
                s = s.substring(1, end)
            } else if (s.count { it == ':' } == 1) {
                val m = HOST_PORT.find(s) ?: throw CompanionException("The part after the colon should be a port number, such as $DEFAULT_PORT.")
                s = m.groupValues[1]
                port = m.groupValues[2].toInt()
            }
            if (port !in 1..65535) throw CompanionException("The port should be a number between 1 and 65535.")
            if (s.isEmpty() || s.any { it.isWhitespace() || it == '/' }) throw CompanionException("That doesn't look like a network address.")
            return s to port
        }

        /** Loopback, private (10/8, 172.16/12, 192.168/16, fc00::/7) and link-local addresses. */
        fun isLocalAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isLinkLocalAddress) return true
            val b = addr.address
            return when (addr) {
                is Inet4Address -> {
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168)
                }
                is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC
                else -> false
            }
        }

        /** A stable server-side name for a voice clip: changes when the clip or its transcript does. */
        fun voiceName(wavPath: String, wavLength: Long, wavModified: Long, refText: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$wavPath|$wavLength|$wavModified|$refText".toByteArray(Charsets.UTF_8))
            return "vr_" + digest.take(10).joinToString("") { "%02x".format(it) }
        }

        internal fun escape(text: String): String {
            val sb = StringBuilder(text.length + 16)
            for (ch in text) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun unescape(text: String): String =
            text.replace("\\\"", "\"").replace("\\n", " ").replace("\\/", "/").replace("\\\\", "\\")
    }
}
