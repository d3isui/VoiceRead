package com.voiceread.cast

import com.voiceread.companion.CompanionClient
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How often the right speaker is named, measured on whole novels marked up by people (see
 * [NovelCorpus]). The novels are fetched when the tests are run and are not part of this project;
 * without them (VOICEREAD_NOVEL_CORPUS not set) these tests do nothing.
 *
 * Run in the "Build PC companion" workflow (the fast scan, on everything) and in "Measure the
 * director on novels" (the real director, on samples).
 *
 * "Right" means the right person by name. Minor characters still share the two "other" voices, and
 * what the teller of a story says aloud counts as right in the narrator's voice.
 */
class NovelCorpusTest {
    private class Tally(var right: Int = 0, var total: Int = 0) {
        fun add(heard: List<NovelCorpus.Heard>) {
            right += heard.count { it.right }
            total += heard.size
        }
        override fun toString(): String = "$right/$total (${if (total == 0) 0 else right * 1000L / total / 10.0}%)"
    }

    @Test
    fun `the fast scan on whole novels`() {
        val root = NovelCorpus.folder() ?: return println("    novels: not here, nothing measured")
        val worked = Tally()
        val held = Tally()
        for (name in NovelCorpus.names(root)) {
            val novel = NovelCorpus.load(root, name)
            val cast = FastCastScanner.scanChapters(novel.chapters.size) { novel.chapterText(it) }.characters
            val tally = if (name in NovelCorpus.WORKED_ON) worked else held
            for (c in novel.chapters.indices) {
                tally.add(NovelCorpus.hear(novel, c, FastCastScanner.parseChapterScript(novel.paragraphs(c), cast, FastCastScanner.MAX_TOP_NAMED)))
            }
        }
        println("    novels, fast scan: $worked on the ${NovelCorpus.WORKED_ON.size} novels the rules were written with, $held on the others")
        assertTrue("more than 30 000 quotations were measured", worked.total + held.total > 30_000)
        // the scan before these rules scored 51.7% and 47.3%; well above that, or something has broken
        assertTrue("the fast scan on the novels it was written with: $worked", worked.right * 100 >= worked.total * 66)
        assertTrue("the fast scan on the other novels: $held", held.right * 100 >= held.total * 54)
    }

    /**
     * The real director on a sample: the first quotations of a middle chapter of each novel named in
     * VOICEREAD_NOVEL_SAMPLE ("OliverTwist,WinniethePooh"), [SAMPLE] quotations from each. Reported
     * as it comes, with and without the fast scan's sure lines taken as given, against the fast scan alone.
     */
    @Test
    fun `the real director on a sample of novels`() {
        val root = NovelCorpus.folder() ?: return
        val names = System.getenv("VOICEREAD_NOVEL_SAMPLE")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return
        val address = System.getenv("VOICEREAD_COMPANION_ADDRESS") ?: return
        val client = CompanionClient(address, System.getenv("VOICEREAD_COMPANION_CODE").orEmpty())
        assertTrue("the director is there", client.canDirect())
        val given = System.getenv("VOICEREAD_DIRECTOR_GIVEN") == "1"
        PcDirector.takeGiven = given
        try {
            val fast = Tally()
            val directed = Tally()
            val kept = Tally()        // the director's answers, except where the fast scan was sure
            val sureScan = Tally()    // on the lines the fast scan was sure of: the scan...
            val sureDirector = Tally() // ...and the director
            var asked = 0
            val started = System.nanoTime()
            for (name in names) {
                val novel = NovelCorpus.load(root, name)
                val cast = FastCastScanner.scanChapters(novel.chapters.size) { novel.chapterText(it) }.characters
                // the chapter nearest the middle of the book with enough talk in it
                val middle = novel.chapters.size / 2
                val c = novel.chapters.indices.filter { novel.quotesIn(it).size >= SAMPLE }.minByOrNull { kotlin.math.abs(it - middle) }
                    ?: novel.chapters.indices.maxByOrNull { novel.quotesIn(it).size } ?: continue
                // that chapter up to the paragraph that holds its SAMPLE-th marked quotation
                val lastStart = novel.quotesIn(c).take(SAMPLE).lastOrNull()?.start ?: continue
                val paragraphs = novel.chapters[c].takeWhile { it.start <= lastStart }.map { it.text }
                val script = FastCastScanner.parseChapterScript(paragraphs, cast, FastCastScanner.MAX_TOP_NAMED)
                val direction = PcDirector.directChapter(script, cast) { request ->
                    client.direct(request.system, request.user, request.grammar, request.maxTokens)
                }
                asked += direction.asked
                val fullCast = cast + PcDirector.castUpdate(listOf(direction.labels), cast).added
                val after = PcDirector.apply(script, direction.labels, fullCast, FastCastScanner.MAX_TOP_NAMED)
                val sure = script.filter { it.isDialogue && it.confidence >= PcDirector.GIVEN }.map { it.lineOrder }.toSet()
                val mixed = PcDirector.apply(script, direction.labels.filter { it.lineOrder !in sure }, fullCast, FastCastScanner.MAX_TOP_NAMED)
                val heardFast = NovelCorpus.hear(novel, c, script, paragraphs.size)
                val heardAfter = NovelCorpus.hear(novel, c, after, paragraphs.size)
                val f = Tally().also { it.add(heardFast) }
                val d = Tally().also { it.add(heardAfter) }
                kept.add(NovelCorpus.hear(novel, c, mixed, paragraphs.size))
                sureScan.add(heardFast.filter { it.line?.lineOrder in sure })
                sureDirector.add(heardAfter.filter { it.line?.lineOrder in sure })
                println("    novels, director on $name: fast scan $f, director $d")
                var shown = 0
                for (h in heardAfter) {
                    if (h.right || shown++ >= 6) continue
                    val word = direction.labels.firstOrNull { it.lineOrder == h.line?.lineOrder }?.speaker ?: "(not asked)"
                    println("        novels, missed (${h.quote.type}): ${h.quote.text.length} letters said by ${h.quote.speaker}, heard as ${h.heardAs}; the director's word: ${word.ifEmpty { "(could not tell)" }}")
                }
                fast.right += f.right; fast.total += f.total
                directed.right += d.right; directed.total += d.total
            }
            val seconds = (System.nanoTime() - started) / 1_000_000_000
            println("    novels, director total (${if (given) "sure lines given" else "every line asked"}): fast scan $fast, director $directed; asked about $asked lines in $seconds s")
            if (!given) {
                println("    novels, director total, the fast scan's sure lines kept: $kept")
                println("    novels, on the lines the fast scan was sure of: fast scan $sureScan, director $sureDirector")
            }
            assertTrue("something was measured", directed.total > 0)
        } finally {
            PcDirector.takeGiven = false
        }
    }

    private companion object {
        const val SAMPLE = 60
    }
}
