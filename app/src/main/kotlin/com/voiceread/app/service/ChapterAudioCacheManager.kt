package com.voiceread.app.service

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

data class LineAudioKey(
    val bookId: String,
    val chapterIndex: Int,
    val tierTag: String,
    val voiceId: String,
    val lineOrder: Int,
    val text: String,
    val lang: String,
    val modelVersion: String = "v1",
    val speedBucket: String = "1.00",
    val speakerId: Int = 0
)

/**
 * English fork: turns one line of speech into a compressed file and back (Opus, see OpusCodec).
 * The cache works without one, and falls back to plain WAV whenever [encode] gives null.
 */
interface LineAudioCodec {
    /** False when compression cannot be used on this device. */
    val available: Boolean
    fun encode(pcm: FloatArray, sampleRate: Int): ByteArray?
    /** The audio and its sample rate, or null when [bytes] is not a complete compressed line. */
    fun decode(bytes: ByteArray): Pair<FloatArray, Int>?
}

data class CachedLineAudio(
    val pcm: FloatArray,
    val sampleRate: Int
)

/**
 * 本地章节有声音频缓存管理器（原生采样率 24kHz / 44.1kHz 单声道 16-bit PCM WAV，原子落盘 + 600MB LRU 自动淘汰）：
 *  - 存放于 files/audio_cache/，覆盖安装自动保留；
 *  - 缓存键隔离「书籍 + 章节 + 引擎档位 + 模型版本 + 语速档位 + 角色声线 + 文本语种」，切模型、升级权重或改语速绝不串音；
 *  - 读写自动保留原生 WAV 采样率头，定制 VITS 44.1kHz 全链路零重采样损毁；
 *  - 命中缓存毫秒级直读播放（0% TTS CPU / 0 内存），未命中边播边自动缓存。
 */
class ChapterAudioCacheManager(
    val cacheRoot: File,
    private val maxCacheBytes: Long = MAX_CACHE_BYTES,
    private val evictTargetBytes: Long = EVICT_TARGET_BYTES
) {
    constructor(context: Context) : this(File(context.filesDir, "audio_cache").apply { mkdirs() })

    /** English fork: set once at start-up. Without it every line is saved as WAV. */
    @Volatile
    var codec: LineAudioCodec? = null

    /** English fork: the "Compress saved audio" setting. */
    @Volatile
    var compressNewAudio: () -> Boolean = { true }

    companion object {
        private const val TAG = "VoiceReadAudioCache"
        const val DEFAULT_SAMPLE_RATE = 24000
        const val SAMPLE_RATE = DEFAULT_SAMPLE_RATE
        private const val MAX_CACHE_BYTES = 600L * 1024L * 1024L
        private const val EVICT_TARGET_BYTES = 510L * 1024L * 1024L

        fun formatSpeedBucket(speed: Float): String = String.format(java.util.Locale.US, "%.2f", speed)

        // English fork: audio made by the PC companion, and the phone engines it can stand in for
        const val PC_TIER = "pc"
        const val PC_MODEL_VERSION = "pc_v1"
        private val PHONE_QWEN_TIERS = setOf("17b", "06b")

        /** English fork: marks a book whose audio was saved on purpose and must not be cleaned up automatically. */
        private const val KEEP_MARKER = ".keep"

        /** English fork: stop saving whole books when the phone has less free space than this. */
        const val MIN_FREE_BYTES = 300L * 1024L * 1024L

        // English fork: a line is saved either as WAV or, compressed, under the same name with this ending
        private const val WAV_SUFFIX = ".wav"
        private const val PACKED_SUFFIX = ".vro"
        private const val PACKED_HEADER_BYTES = 20L

        private fun isAudioFile(name: String) = name.endsWith(WAV_SUFFIX) || name.endsWith(PACKED_SUFFIX)
    }

    init {
        cacheRoot.mkdirs()
    }

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    @Volatile
    private var writesSinceLruCheck = 0

    fun fileFor(key: LineAudioKey): File {
        val bookDir = File(cacheRoot, sha1Short(key.bookId, 12))
        val chDir = File(bookDir, "ch_${key.chapterIndex}")
        val profileDir = File(chDir, "${key.tierTag}_${sha1Short(key.voiceId, 10)}")
        val hash = sha1Short(
            "${key.lang}|${key.modelVersion}|sid${key.speakerId}|${key.speedBucket}|${key.text}",
            12
        )
        return File(profileDir, "L${key.lineOrder}_$hash.wav")
    }

    /**
     * English fork: the same line as made by the PC companion. A line the PC already made is used
     * when the phone's own Qwen3 engine is selected, so a book cached at home plays anywhere
     * whether or not the PC companion switch is still on.
     */
    private fun pcTwin(key: LineAudioKey): LineAudioKey? =
        if (key.tierTag in PHONE_QWEN_TIERS) {
            // made by the PC at the same expression setting, not at any
            key.copy(tierTag = PC_TIER, modelVersion = PC_MODEL_VERSION + com.voiceread.book.Expression.tagIn(key.modelVersion))
        } else null

    /** English fork: where the compressed form of a line lives: beside the WAV, same name, other ending. */
    private fun packedFileFor(wav: File): File = File(wav.parentFile, wav.name.removeSuffix(WAV_SUFFIX) + PACKED_SUFFIX)

    /** The saved file for exactly this key, compressed or not. */
    private fun storedFileFor(key: LineAudioKey): File? {
        val wav = fileFor(key)
        val packed = packedFileFor(wav)
        if (packed.isFile && packed.length() > PACKED_HEADER_BYTES) return packed
        return if (wav.isFile && wav.length() > 44L) wav else null
    }

    private fun cachedFileFor(key: LineAudioKey): File? =
        storedFileFor(key) ?: pcTwin(key)?.let { storedFileFor(it) }

    fun isCached(key: LineAudioKey): Boolean = cachedFileFor(key) != null

    // ---- English fork: whole books kept for offline listening ----

    fun bookDir(bookId: String): File = File(cacheRoot, sha1Short(bookId, 12))

    fun isBookKept(bookId: String): Boolean = File(bookDir(bookId), KEEP_MARKER).isFile

    /** A kept book's audio is never removed by the automatic clean-up, only by the user. */
    fun setBookKept(bookId: String, keep: Boolean) {
        runCatching {
            val marker = File(bookDir(bookId), KEEP_MARKER)
            if (keep) {
                marker.parentFile?.mkdirs()
                if (!marker.isFile) marker.writeText("kept for offline listening\n")
            } else {
                marker.delete()
            }
        }
    }

    fun bookBytes(bookId: String): Long {
        val dir = bookDir(bookId)
        if (!dir.isDirectory) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f -> if (f.isFile && isAudioFile(f.name)) total += f.length() }
        return total
    }

    fun deleteBookAudio(bookId: String) {
        runCatching { bookDir(bookId).deleteRecursively() }
        _revision.value = _revision.value + 1
    }

    fun freeBytes(): Long = runCatching { cacheRoot.usableSpace }.getOrDefault(Long.MAX_VALUE)

    fun countCached(keys: List<LineAudioKey>): Int {
        var count = 0
        for (k in keys) {
            if (isCached(k)) count++
        }
        return count
    }

    fun readLineAudio(key: LineAudioKey): CachedLineAudio? {
        val f = cachedFileFor(key) ?: return null
        val audio = readStored(f) ?: return null
        // English fork: a saved line too short to be its text (a one word line that came back as a
        // frame or two, from before the engine was kept from ending lines at once) is dropped, so
        // the line is made again. Only for the cloning engines at normal speed: a preset voice
        // saved at double speed is honestly short.
        if ((key.tierTag in PHONE_QWEN_TIERS || key.tierTag == PC_TIER) && key.speedBucket == formatSpeedBucket(1.0f) &&
            com.voiceread.book.ShortLines.tooShortToBe(key.text, audio.pcm.size.toDouble() / audio.sampleRate.coerceAtLeast(1))
        ) {
            f.delete()
            return null
        }
        return audio
    }

    private fun readStored(f: File): CachedLineAudio? {
        return runCatching {
            val now = System.currentTimeMillis()
            if (now - f.lastModified() > 60_000L) {
                f.setLastModified(now)
            }
            val bytes = BufferedInputStream(FileInputStream(f)).use { it.readBytes() }
            if (f.name.endsWith(PACKED_SUFFIX)) {
                val c = codec
                val decoded = c?.decode(bytes)
                if (decoded == null) {
                    // a damaged file is removed so the line is simply made again; if compression has
                    // stopped working on this device the files are left alone
                    if (c != null && c.available) f.delete()
                    return null
                }
                return CachedLineAudio(pcm = decoded.first, sampleRate = decoded.second)
            }
            parseWav(bytes)
        }.getOrNull()
    }

    private fun parseWav(bytes: ByteArray): CachedLineAudio? {
        if (bytes.size <= 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        var sampleRate = DEFAULT_SAMPLE_RATE
        var dataOff = 44
        var dataLen = bytes.size - 44

        // 标准 RIFF/WAVE 解析，提取真实采样率与 data 块偏移
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
        ) {
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val sz = bb.getInt(pos + 4).coerceAtLeast(0)
                val body = pos + 8
                if (id == "fmt " && body + 16 <= bytes.size) {
                    val parsedSr = bb.getInt(body + 4)
                    if (parsedSr in 8000..96000) {
                        sampleRate = parsedSr
                    }
                } else if (id == "data") {
                    dataOff = body
                    dataLen = minOf(sz, bytes.size - body).coerceAtLeast(0)
                    break
                }
                pos = body + sz + (sz and 1)
            }
        }

        val sampleCount = dataLen / 2
        if (sampleCount <= 0) return null
        val out = FloatArray(sampleCount)
        var p = dataOff
        for (i in 0 until sampleCount) {
            val lo = bytes[p].toInt() and 0xFF
            val hi = bytes[p + 1].toInt()
            val s = ((hi shl 8) or lo).toShort()
            out[i] = s / 32768f
            p += 2
        }
        return CachedLineAudio(pcm = out, sampleRate = sampleRate)
    }

    fun readLinePcm(key: LineAudioKey): FloatArray? = readLineAudio(key)?.pcm

    fun writeLinePcm(key: LineAudioKey, pcm: FloatArray, sampleRate: Int = DEFAULT_SAMPLE_RATE) {
        if (pcm.isEmpty()) return
        val safeSr = sampleRate.takeIf { it in 8000..96000 } ?: DEFAULT_SAMPLE_RATE
        val wavFile = fileFor(key)
        wavFile.parentFile?.mkdirs()
        // English fork: compressed when the setting is on and the codec works here, otherwise WAV as before
        val packed = if (compressNewAudio()) runCatching { codec?.encode(pcm, safeSr) }.getOrNull() else null
        val dst = if (packed != null) packedFileFor(wavFile) else wavFile
        val other = if (packed != null) wavFile else packedFileFor(wavFile)
        val tmp = File(dst.parentFile, dst.name + ".tmp")
        try {
            if (packed != null) {
                FileOutputStream(tmp).use { it.write(packed) }
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) {
                    tmp.delete()
                    return
                }
                other.delete()
                afterWrite()
                return
            }
            val dataBytes = pcm.size * 2
            val header = buildWavHeader16Mono(dataBytes, safeSr)
            val payload = ByteArray(dataBytes)
            var p = 0
            for (v in pcm) {
                val clamped = v.coerceIn(-1f, 1f)
                val s = (clamped * 32767f).toInt().coerceIn(-32768, 32767)
                payload[p] = (s and 0xFF).toByte()
                payload[p + 1] = ((s shr 8) and 0xFF).toByte()
                p += 2
            }
            BufferedOutputStream(FileOutputStream(tmp)).use { bos ->
                bos.write(header)
                bos.write(payload)
                bos.flush()
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.delete()
                return
            }
            other.delete()
            afterWrite()
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "writeLinePcm failed: ${t.message}") }
            runCatching { tmp.delete() }
        }
    }

    private fun afterWrite() {
        _revision.value = _revision.value + 1
        writesSinceLruCheck++
        if (writesSinceLruCheck >= 16) {
            writesSinceLruCheck = 0
            evictLruIfNeeded()
        }
    }

    /** English fork: how much saved audio is still uncompressed WAV. */
    fun uncompressedBytes(): Long {
        if (!cacheRoot.isDirectory) return 0L
        var total = 0L
        cacheRoot.walkTopDown().forEach { f -> if (f.isFile && f.name.endsWith(WAV_SUFFIX)) total += f.length() }
        return total
    }

    /**
     * English fork: compresses the audio that was saved as WAV. Each line is checked by decoding it
     * again before its WAV is removed, so a line is never left without a playable file. Returns the
     * bytes freed. [keepGoing] is asked before every line; [onProgress] gets (lines done, lines in all).
     */
    fun compressExisting(keepGoing: () -> Boolean, onProgress: (Int, Int) -> Unit): Long {
        val c = codec ?: return 0L
        if (!c.available || !cacheRoot.isDirectory) return 0L
        val wavs = cacheRoot.walkTopDown().filter { it.isFile && it.name.endsWith(WAV_SUFFIX) }.toList()
        var freed = 0L
        var done = 0
        for (wav in wavs) {
            if (!keepGoing()) break
            runCatching {
                val before = wav.length()
                val stamp = wav.lastModified()
                val audio = readWavFile(wav) ?: return@runCatching
                val packed = c.encode(audio.pcm, audio.sampleRate) ?: return@runCatching
                val check = c.decode(packed)
                if (check == null || check.first.size != audio.pcm.size || check.second != audio.sampleRate) return@runCatching
                val dst = packedFileFor(wav)
                val tmp = File(dst.parentFile, dst.name + ".tmp")
                FileOutputStream(tmp).use { it.write(packed) }
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) {
                    tmp.delete()
                    return@runCatching
                }
                dst.setLastModified(stamp)   // keeps its place in the oldest-first clean-up
                if (wav.delete()) freed += before - dst.length()
            }
            done++
            if (done % 10 == 0 || done == wavs.size) onProgress(done, wavs.size)
        }
        if (freed != 0L) _revision.value = _revision.value + 1
        return freed
    }

    private fun readWavFile(f: File): CachedLineAudio? = runCatching {
        parseWav(BufferedInputStream(FileInputStream(f)).use { it.readBytes() })
    }.getOrNull()

    fun totalCacheBytes(): Long {
        if (!cacheRoot.exists()) return 0L
        var total = 0L
        cacheRoot.walkTopDown().forEach { f ->
            if (f.isFile && isAudioFile(f.name)) {
                total += f.length()
            }
        }
        return total
    }

    fun clearAllCache() {
        runCatching {
            cacheRoot.deleteRecursively()
            cacheRoot.mkdirs()
        }
        _revision.value = _revision.value + 1
    }

    private fun evictLruIfNeeded() {
        runCatching {
            val files = ArrayList<File>()
            var total = 0L
            // English fork: books kept for offline listening are left alone and do not count towards the limit
            val keptDirs = cacheRoot.listFiles { d -> d.isDirectory && File(d, KEEP_MARKER).isFile }?.toSet().orEmpty()
            cacheRoot.walkTopDown().onEnter { it !in keptDirs }.forEach { f ->
                if (f.isFile) {
                    if (f.name.endsWith(".tmp")) {
                        f.delete()
                    } else if (isAudioFile(f.name)) {
                        files.add(f)
                        total += f.length()
                    }
                }
            }
            if (total <= maxCacheBytes) return
            files.sortBy { it.lastModified() }
            var removed = 0
            for (f in files) {
                if (total <= evictTargetBytes) break
                val len = f.length()
                if (f.delete()) {
                    total -= len
                    removed++
                }
            }
            runCatching { Log.i(TAG, "LRU evicted $removed cached audio lines, remaining=${total / (1024 * 1024)} MB") }
        }
    }

    private fun buildWavHeader16Mono(dataSize: Int, sampleRate: Int): ByteArray {
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataSize)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1) // PCM
        bb.putShort(1) // Mono
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2)
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataSize)
        return bb.array()
    }

    private fun sha1Short(input: String, hexLen: Int): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(hexLen)
        for (b in digest) {
            sb.append(String.format("%02x", b))
            if (sb.length >= hexLen) break
        }
        return sb.substring(0, minOf(hexLen, sb.length))
    }
}
