package com.voiceread.app.data

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * English fork: imports one work from Archive of Our Own (AO3) from its link.
 *
 * AO3 offers every work as an EPUB through the Download button on the work's page. This asks for
 * that same file. It makes one request per import, on the user's tap, and never walks series,
 * bookmarks or listings: AO3 asks people not to bulk-download, and rate-limits those who do.
 *
 * Works that are restricted to logged-in AO3 users cannot be fetched, because the app has no
 * AO3 account. The error message tells the reader to download the EPUB in a browser instead.
 */
object Ao3Importer {
    class Ao3Exception(message: String) : Exception(message)

    data class Downloaded(val file: File, val title: String)

    private const val USER_AGENT =
        "VoiceRead-English/1.0 (Android; personal offline reader; one work per request)"
    private const val MAX_BYTES = 300L * 1024L * 1024L
    private const val MAX_REDIRECTS = 6

    private const val HOSTS = """(?:archiveofourown\.org|archiveofourown\.com|ao3\.org)"""

    /** .../works/123, .../works/123/chapters/456, .../collections/name/works/123 */
    private val WORK_LINK = Regex("""$HOSTS/(?:collections/[^/\s?#]+/)?works/(\d+)""", RegexOption.IGNORE_CASE)
    private val ANY_AO3_LINK = Regex("""$HOSTS/([a-z_]+)""", RegexOption.IGNORE_CASE)
    private val BARE_ID = Regex("""^\d{1,12}$""")

    /** Returns the numeric work ID from an AO3 work link (or a bare ID), or null. */
    fun parseWorkId(input: String): String? {
        val text = input.trim()
        if (BARE_ID.matches(text)) return text
        return WORK_LINK.find(text)?.groupValues?.get(1)
    }

    /** A message for a link that is not a single work. */
    fun explainBadLink(input: String): String {
        val section = ANY_AO3_LINK.find(input.trim())?.groupValues?.get(1)?.lowercase()
        return when (section) {
            "series" -> "That link is a series. Paste the link to one work at a time."
            "users", "tags", "collections", "bookmarks" ->
                "That link is a list of works. Paste the link to a single work."
            null -> "That doesn't look like an AO3 link. It should look like archiveofourown.org/works/12345."
            else -> "That AO3 link isn't a work. It should look like archiveofourown.org/works/12345."
        }
    }

    /**
     * Downloads the work's EPUB into [destDir]. Blocking: call it off the main thread.
     * @throws Ao3Exception with a message meant to be shown to the reader.
     */
    fun downloadEpub(workId: String, destDir: File): Downloaded {
        destDir.mkdirs()
        val dst = File(destDir, "ao3_$workId.epub")
        var url = URL("https://archiveofourown.org/downloads/$workId/work.epub")
        var conn: HttpURLConnection? = null
        try {
            var code = -1
            for (hop in 0..MAX_REDIRECTS) {
                val c = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/epub+zip, */*;q=0.5")
                }
                code = c.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = c.getHeaderField("Location").orEmpty()
                    c.disconnect()
                    if (location.isBlank()) throw Ao3Exception("AO3 sent a redirect with no address.")
                    if (looksLikeLogin(location)) throw Ao3Exception(RESTRICTED_MESSAGE)
                    url = URL(url, location)
                    continue
                }
                conn = c
                break
            }
            val active = conn ?: throw Ao3Exception("AO3 redirected too many times.")
            when {
                code == 404 -> throw Ao3Exception("AO3 has no work with the number $workId. It may have been deleted.")
                code == 429 -> throw Ao3Exception("AO3 is asking for fewer requests right now. Wait a few minutes and try again.")
                code == 401 -> throw Ao3Exception(RESTRICTED_MESSAGE)
                code == 403 || code in 500..599 -> throw Ao3Exception(
                    "AO3 didn't allow the automatic download (HTTP $code). It may be busy or checking for bots. " +
                        "Use the Download button on the work's page in your browser, then import the EPUB file."
                )
                code !in 200..299 -> throw Ao3Exception("AO3 answered with HTTP $code.")
            }

            var total = 0L
            active.inputStream.use { input ->
                FileOutputStream(dst).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_BYTES) throw Ao3Exception("That download is larger than 300 MB, so it was stopped.")
                        output.write(buf, 0, n)
                    }
                }
            }
            if (!isZip(dst)) {
                // AO3 answers some refusals with an ordinary web page and a 200 status
                val head = runCatching { dst.readText(Charsets.UTF_8).take(4000) }.getOrDefault("")
                dst.delete()
                throw Ao3Exception(
                    if (looksLikeLogin(head) || head.contains("only available to registered users", ignoreCase = true)) {
                        RESTRICTED_MESSAGE
                    } else {
                        "AO3 sent a web page instead of the EPUB. Use the Download button on the work's page " +
                            "in your browser, then import the EPUB file."
                    }
                )
            }
            val title = titleFromContentDisposition(active.getHeaderField("Content-Disposition"))
                ?: titleFromPath(url.path)
                ?: "AO3 work $workId"
            return Downloaded(dst, title)
        } catch (e: Ao3Exception) {
            dst.delete()
            throw e
        } catch (e: java.io.IOException) {
            dst.delete()
            throw Ao3Exception("Couldn't reach AO3 (${e.message ?: e.javaClass.simpleName}). Check your connection and try again.")
        } finally {
            conn?.disconnect()
        }
    }

    private const val RESTRICTED_MESSAGE =
        "This work is only visible to logged-in AO3 users, so the app can't fetch it. " +
            "Sign in to AO3 in your browser, use the work's Download button, then import the EPUB file."

    private fun looksLikeLogin(text: String): Boolean =
        text.contains("/users/login", ignoreCase = true) || text.contains("restricted=true", ignoreCase = true)

    private fun isZip(file: File): Boolean {
        if (file.length() < 4) return false
        file.inputStream().use { s ->
            val b = ByteArray(2)
            return s.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()
        }
    }

    private val FILENAME_STAR = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""")
    private val FILENAME_PLAIN = Regex("""filename\s*=\s*"?([^";]+)"?""")

    /** `attachment; filename="A Title.epub"; filename*=UTF-8''A%20Title.epub` -> "A Title" */
    internal fun titleFromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val raw = FILENAME_STAR.find(header)?.groupValues?.get(1)?.let { decode(it) }
            ?: FILENAME_PLAIN.find(header)?.groupValues?.get(1)
            ?: return null
        return cleanTitle(raw)
    }

    internal fun titleFromPath(path: String?): String? {
        val name = path?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: return null
        val title = cleanTitle(decode(name)) ?: return null
        // the placeholder name this importer asks for carries no information
        return title.takeIf { !it.equals("work", ignoreCase = true) }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

    private fun cleanTitle(raw: String): String? =
        raw.trim().trim('"').removeSuffix(".epub").removeSuffix(".EPUB").replace('_', ' ').trim().takeIf { it.isNotEmpty() }
}
