package com.voiceread.app.data

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * English fork: imports one work from Archive of Our Own (AO3) from its link.
 *
 * AO3 offers every work as a file through the Download button on the work's page. This asks for
 * the HTML version of that file, which the app then converts (see HtmlBookConverter). HTML is used
 * because, since AO3 reopened on 15 November 2026 after a security incident, it is the only
 * download format switched on; EPUB, PDF, MOBI and AZW3 are disabled until further notice.
 *
 * It makes one request per import, on the user's tap, with an honest User-Agent, and never walks
 * series, bookmarks or listings: AO3 asks people not to bulk-download, and rate-limits those who
 * do. If AO3 answers with a bot check, the import stops and says so. It does not try to get past it.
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
     * Downloads the work's HTML file into [destDir]. Blocking: call it off the main thread.
     * @throws Ao3Exception with a message meant to be shown to the reader.
     */
    fun downloadHtml(workId: String, destDir: File): Downloaded {
        destDir.mkdirs()
        val dst = File(destDir, "ao3_$workId.html")
        var url = URL("https://archiveofourown.org/downloads/$workId/work.html")
        var conn: HttpURLConnection? = null
        try {
            var code = -1
            for (hop in 0..MAX_REDIRECTS) {
                val c = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html, */*;q=0.5")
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
                        BROWSER_ROUTE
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
            val head = runCatching {
                dst.inputStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    val n = input.read(buf)
                    if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                }
            }.getOrDefault("")
            val problem = when {
                looksLikeLogin(head) || head.contains("only available to registered users", ignoreCase = true) ->
                    RESTRICTED_MESSAGE
                // a bot check page: stop here, do not try to get past it
                head.contains("challenge-platform", ignoreCase = true) ||
                    head.contains("cf-chl", ignoreCase = true) ||
                    head.contains("Just a moment", ignoreCase = true) ->
                    "AO3 is checking that requests come from a person, and the app can't answer that. $BROWSER_ROUTE"
                !head.contains("<html", ignoreCase = true) && !head.contains("<!doctype", ignoreCase = true) ->
                    "AO3 sent something that isn't the work's HTML file. $BROWSER_ROUTE"
                // the work's own file carries its chapters block; an error page does not
                total < 64 * 1024 && !dst.readText(Charsets.UTF_8).contains("id=\"chapters\"") ->
                    "AO3 answered with a page that isn't the work itself (it may be an error or maintenance notice). $BROWSER_ROUTE"
                else -> null
            }
            if (problem != null) {
                dst.delete()
                throw Ao3Exception(problem)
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

    private const val BROWSER_ROUTE =
        "Open the work in your browser, tap Download, choose HTML, then use Import book here and pick that file."

    private const val RESTRICTED_MESSAGE =
        "This work is only visible to logged-in AO3 users, so the app can't fetch it. " +
            "Sign in to AO3 in your browser, tap Download on the work, choose HTML, then use Import book here and pick that file."

    private fun looksLikeLogin(text: String): Boolean =
        text.contains("/users/login", ignoreCase = true) || text.contains("restricted=true", ignoreCase = true)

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
        raw.trim().trim('"').replace(Regex("""\.(?:html?|epub)$""", RegexOption.IGNORE_CASE), "")
            .replace('_', ' ').trim().takeIf { it.isNotEmpty() }
}
