package com.voiceread.app.data

import android.content.Context
import android.net.Uri
import com.voiceread.book.ChapterIndexEntry
import com.voiceread.book.EncodingDetector
import com.voiceread.book.EpubChapterLoader
import com.voiceread.book.TxtChapterIndexer
import com.voiceread.cast.AutoCastMatcher
import com.voiceread.cast.CastScanReport
import com.voiceread.cast.CastingEntry
import com.voiceread.cast.CharacterProfile
import com.voiceread.cast.DirectorLabel
import com.voiceread.cast.FastCastScanner
import com.voiceread.cast.PcDirector
import com.voiceread.companion.CompanionClient
import com.voiceread.cast.ScriptLine
import com.voiceread.cast.VoiceCasting
import com.voiceread.cast.VoiceGender
import com.voiceread.cast.VoiceSlotInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.UUID
import kotlin.math.abs

class VoiceReadRepository(
    private val context: Context,
    private val db: AppDatabase
) {
    companion object {
        /** How a book's speakers are worked out: by the scanner on the phone, or by the director on the PC. */
        const val MODE_FAST = "FAST_ZERO_MODEL"
        const val MODE_PC_DIRECTOR = "PC_DIRECTOR"

        /** A voice the PC made for one character from the book's description of them. */
        const val SOURCE_BOOK = "BOOK"
    }

    val booksDir = File(context.filesDir, "books").apply { mkdirs() }
    val voicesDir = File(context.filesDir, "voices").apply { mkdirs() }

    private val directorStore = DirectorStore.of(context)

    val booksFlow = db.bookDao().observeAll()
    val voicesFlow = db.voiceProfileDao().observeAll()

    fun observeBook(bookId: String) = db.bookDao().observeById(bookId)
    fun observeCharacters(bookId: String) = db.bookDao().observeCharacters(bookId)

    suspend fun importBookFromUri(uri: Uri, displayName: String): BookEntity = withContext(Dispatchers.IO) {
        // English fork: the file is known by what is in it. EPUB and plain text go in as they are;
        // everything else (HTML, PDF, Kindle, FB2, Word, OpenDocument, RTF, Markdown) is first made
        // into a simple page of chapters, and that into an EPUB in the library.
        val bookId = "book_${UUID.randomUUID().toString().take(8)}"
        val fallbackTitle = displayName.substringBeforeLast('.')
        val incoming = File(context.cacheDir, "incoming_$bookId")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(incoming).use { output -> input.copyTo(output) }
            } ?: error("Can't read the selected book file")
            when (val kind = com.voiceread.book.BookFormats.kindOf(incoming, displayName)) {
                com.voiceread.book.BookFormats.Kind.EPUB, com.voiceread.book.BookFormats.Kind.TEXT -> {
                    val ending = if (kind == com.voiceread.book.BookFormats.Kind.EPUB) "epub" else "txt"
                    val dst = File(booksDir, "$bookId.$ending")
                    incoming.copyTo(dst, overwrite = true)
                    importBookFromLocalFile(dst, fallbackTitle)
                }
                com.voiceread.book.BookFormats.Kind.HTML -> importBookFromHtml(incoming.readBytes().toString(Charsets.UTF_8), fallbackTitle)
                com.voiceread.book.BookFormats.Kind.PDF -> importBookFromHtml(PdfBookReader.toHtml(context, incoming, fallbackTitle), fallbackTitle)
                else -> importBookFromHtml(com.voiceread.book.BookFormats.toHtml(kind, incoming, fallbackTitle), fallbackTitle)
            }
        } finally {
            incoming.delete()
        }
    }

    /** English fork: saves pasted text as a TXT book and imports it. */
    suspend fun importBookFromText(title: String, text: String): BookEntity = withContext(Dispatchers.IO) {
        val body = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        require(body.isNotEmpty()) { "There is no text to import." }
        val name = title.trim().ifBlank {
            // no title given: use the start of the first line
            body.lineSequence().first().trim().take(40).ifBlank { "Pasted text" }
        }
        val file = File(booksDir, "paste_${UUID.randomUUID().toString().take(8)}.txt")
        try {
            file.writeText(body + "\n", Charsets.UTF_8)
            importBookFromLocalFile(file, name)
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
    }

    /** English fork: converts a single-file HTML book to EPUB inside the library folder and imports it. */
    suspend fun importBookFromHtml(html: String, fallbackTitle: String): BookEntity = withContext(Dispatchers.IO) {
        val epub = File(booksDir, "html_${UUID.randomUUID().toString().take(8)}.epub")
        try {
            val converted = com.voiceread.book.HtmlBookConverter.convertToEpub(html, epub, fallbackTitle)
            val book = importBookFromLocalFile(epub, converted.title)
            rememberWorkDetails(book.id, converted.details)
            book
        } catch (t: Throwable) {
            epub.delete()
            throw t
        }
    }

    /**
     * English fork: keeps what an AO3 download says about the work (tags, series, counts) for the
     * bookshelf, and the work's number so "Check for new chapters" knows where it came from.
     */
    private fun rememberWorkDetails(bookId: String, details: com.voiceread.book.WorkDetails?) {
        if (details == null) return
        WorkDetailsStore.of(context).put(bookId, details)
        if (details.workId.isNotBlank()) Ao3Sources.of(context).remember(bookId, details.workId)
    }

    /**
     * English fork: updates a book from a newer download of the same work (a work in progress that
     * has gained chapters). The book keeps its identity, so the reading position, voices and
     * pronunciation fixes stay, and so does the saved audio of every chapter that did not change:
     * audio is filed by chapter position and by the words of each line.
     */
    suspend fun updateBookFromHtml(bookId: String, html: String): com.voiceread.book.BookUpdateSummary =
        withContext(Dispatchers.IO) {
            val book = db.bookDao().getById(bookId) ?: error("That book is no longer in your library.")
            require(book.format == "EPUB") { "Only books imported from AO3 or an HTML file can be updated this way." }
            val oldFile = File(book.filePath)
            val oldRows = db.bookDao().getChapters(bookId)
            val newFile = File(booksDir, "html_${UUID.randomUUID().toString().take(8)}.epub")
            var switched = false
            try {
                val converted = com.voiceread.book.HtmlBookConverter.convertToEpub(html, newFile, book.title)
                // tags, counts and "complete" can change even when no chapter did
                rememberWorkDetails(bookId, converted.details)
                val indexed = EpubChapterLoader.index(newFile, book.title)
                require(indexed.chapters.isNotEmpty()) { "The downloaded work has no chapters, so the book was left as it is." }
                val summary = com.voiceread.book.BookUpdateSummary.compare(
                    oldRows.size,
                    { i ->
                        if (oldFile.isFile) {
                            EpubChapterLoader.readChapterParagraphs(oldFile, oldRows[i].zipEntryPath).joinToString("\n")
                        } else ""
                    },
                    indexed.chapters.size,
                    { i -> EpubChapterLoader.readChapterParagraphs(newFile, indexed.chapters[i].zipEntryPath).joinToString("\n") }
                )
                if (!summary.changed) {
                    newFile.delete()
                    return@withContext summary
                }
                // new chapter rows replace the old ones position by position, then any left over are dropped
                db.bookDao().insertChapters(
                    indexed.chapters.map { BookChapterEntity(bookId, it.index, it.title, 0L, 0L, it.zipEntryPath) }
                )
                db.bookDao().deleteChaptersFrom(bookId, indexed.chapters.size)
                db.bookDao().updateBookFile(
                    bookId = bookId,
                    title = indexed.title,
                    author = indexed.author,
                    synopsis = indexed.synopsis,
                    filePath = newFile.absolutePath,
                    totalChapters = indexed.chapters.size
                )
                switched = true
                // the reader's place only moves if the chapter it was in no longer exists
                val latest = db.bookDao().getById(bookId)
                if (latest != null && latest.lastChapterIndex >= indexed.chapters.size) {
                    db.bookDao().updateProgress(bookId, indexed.chapters.size - 1, 0)
                }
                if (oldFile.absolutePath != newFile.absolutePath) oldFile.delete()
                summary
            } catch (t: Throwable) {
                if (!switched) newFile.delete()
                throw t
            }
        }

    suspend fun importBookFromLocalFile(file: File, fallbackTitle: String = file.nameWithoutExtension): BookEntity =
        withContext(Dispatchers.IO) {
            val bookId = "book_${UUID.randomUUID().toString().take(8)}"
            val ext = file.extension.lowercase().ifEmpty { "txt" }
            val storedFile = if (file.parentFile == booksDir) file else {
                File(booksDir, "$bookId.$ext").also { file.copyTo(it, overwrite = true) }
            }

            val bookEntity: BookEntity
            val chapterEntities: List<BookChapterEntity>
            val scanReport: CastScanReport

            if (ext == "epub") {
                val indexed = EpubChapterLoader.index(storedFile, fallbackTitle)
                bookEntity = BookEntity(
                    id = bookId,
                    title = indexed.title,
                    author = indexed.author,
                    synopsis = indexed.synopsis,
                    filePath = storedFile.absolutePath,
                    encodingName = "UTF-8",
                    format = "EPUB",
                    coverSeed = abs(indexed.title.hashCode()),
                    totalChapters = indexed.chapters.size
                )
                chapterEntities = indexed.chapters.map {
                    BookChapterEntity(bookId, it.index, it.title, 0L, 0L, it.zipEntryPath)
                }
                scanReport = FastCastScanner.scanChapters(indexed.chapters.size) { idx ->
                    EpubChapterLoader.readChapterParagraphs(storedFile, indexed.chapters[idx].zipEntryPath).joinToString("\n")
                }
            } else {
                val charset = EncodingDetector.detect(storedFile)
                val indexed = TxtChapterIndexer.index(storedFile, fallbackTitle)
                bookEntity = BookEntity(
                    id = bookId,
                    title = indexed.title,
                    author = indexed.author,
                    synopsis = indexed.synopsis,
                    filePath = storedFile.absolutePath,
                    encodingName = indexed.encodingName,
                    format = "TXT",
                    coverSeed = abs(indexed.title.hashCode()),
                    totalChapters = indexed.chapters.size
                )
                chapterEntities = indexed.chapters.map {
                    BookChapterEntity(bookId, it.index, it.title, it.byteStart, it.byteEnd, "")
                }
                scanReport = FastCastScanner.scanTxtBook(storedFile, indexed.chapters, charset)
            }

            db.bookDao().upsertBook(bookEntity)
            db.bookDao().insertChapters(chapterEntities)

            val allVoices = buildCastCandidateVoices()
            val autoMap = AutoCastMatcher.autoAssignVoices(scanReport.characters, bookEntity.castTopX, allVoices)
            val charEntities = scanReport.characters.map { cp ->
                BookCharacterEntity(
                    bookId = bookId,
                    characterId = cp.id,
                    rankOrder = cp.rankOrder,
                    canonicalName = cp.canonicalName,
                    roleSummary = cp.roleSummary,
                    gender = cp.gender.name,
                    dialogueCount = cp.dialogueCount,
                    chaptersAppeared = cp.chaptersAppeared,
                    sampleLine = cp.sampleLine,
                    assignedVoiceId = autoMap[cp.id].orEmpty(),
                    colorHex = cp.colorHex
                )
            }
            db.bookDao().insertCharacters(charEntities)
            bookEntity
        }

    suspend fun getChapters(bookId: String): List<BookChapterEntity> = withContext(Dispatchers.IO) {
        db.bookDao().getChapters(bookId)
    }

    private fun readChapterParagraphs(book: BookEntity, ch: BookChapterEntity): List<String> {
        val file = File(book.filePath)
        if (!file.isFile) return emptyList()
        return if (book.format == "EPUB") {
            EpubChapterLoader.readChapterParagraphs(file, ch.zipEntryPath)
        } else {
            val charset = runCatching { Charset.forName(book.encodingName) }.getOrDefault(Charsets.UTF_8)
            TxtChapterIndexer.readChapterParagraphs(
                file,
                ChapterIndexEntry(ch.chapterIndex, ch.title, ch.byteStart, ch.byteEnd),
                charset
            )
        }
    }

    /**
     * English fork: how many characters each chapter of a book has, for the listening-time estimate.
     * Worked out once by reading the book through, then kept in a small file until the book changes
     * (a work in progress that gains chapters, say).
     */
    suspend fun chapterLengths(book: BookEntity): List<Int> = withContext(Dispatchers.IO) {
        val file = File(book.filePath)
        if (!file.isFile) return@withContext emptyList()
        val chapters = db.bookDao().getChapters(book.id)
        val signature = "${chapters.size}|${file.length()}|${file.lastModified()}"
        val saved = File(File(context.filesDir, "book_lengths"), shortHash(book.id) + ".txt")
        runCatching { com.voiceread.book.ListeningTime.decodeLengths(saved.readText(), signature) }.getOrNull()?.let { return@withContext it }
        val lengths = chapters.map { ch ->
            runCatching { readChapterParagraphs(book, ch).sumOf { it.length + 1 } }.getOrDefault(0)
        }
        runCatching {
            saved.parentFile?.mkdirs()
            saved.writeText(com.voiceread.book.ListeningTime.encodeLengths(signature, lengths))
        }
        lengths
    }

    private fun shortHash(text: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).take(10).joinToString("") { "%02x".format(it) }

    suspend fun loadChapterScript(book: BookEntity, chapterIndex: Int): List<ScriptLine> = withContext(Dispatchers.IO) {
        val ch = db.bookDao().getChapter(book.id, chapterIndex) ?: return@withContext emptyList()
        if (!File(book.filePath).isFile) return@withContext emptyList()
        val paragraphs = readChapterParagraphs(book, ch)

        val chars = db.bookDao().getCharacters(book.id).map { it.toDomain() }
        val scanned = FastCastScanner.parseChapterScript(paragraphs, chars, book.castTopX)
        // English fork: in "PC director" mode the director's speakers replace the scanner's guesses.
        // The reader's own corrections, applied next, still win.
        val baseScript = if (book.castAnalysisMode == MODE_PC_DIRECTOR) {
            val direction = directorStore.load(book.id, chapterIndex)
            if (direction != null) PcDirector.apply(scanned, direction.labels, chars, book.castTopX) else scanned
        } else scanned
        val overrides = db.bookDao().getLineOverrides(book.id, chapterIndex).associateBy { it.lineOrder }
        val charById = chars.associateBy { it.id }
        baseScript.map { line ->
            val ov = overrides[line.lineOrder]
            if (ov != null) {
                val targetChar = charById[ov.characterId]
                line.copy(
                    characterId = ov.characterId,
                    characterName = targetChar?.canonicalName ?: line.characterName
                )
            } else line
        }
    }

    suspend fun autoAssignCastVoices(bookId: String, topX: Int) = withContext(Dispatchers.IO) {
        val entities = db.bookDao().getCharacters(bookId)
        val chars = entities.map { it.toDomain() }
        // English fork: a voice made for a character from the book stays with that character
        val sheet = directorStore.loadCasting(bookId)
        val keep = entities.filter { it.assignedVoiceId.isNotEmpty() && sheet[it.characterId]?.voiceId == it.assignedVoiceId }
            .associate { it.characterId to it.assignedVoiceId }
        val voices = buildCastCandidateVoices()
        val autoMap = AutoCastMatcher.autoAssignVoices(chars, topX, voices, keep)
        for ((charId, voiceId) in autoMap) {
            db.bookDao().assignVoice(bookId, charId, voiceId)
        }
    }

    /**
     * 剧本拆声候选声线池：始终包含预置双女声离线精调原声（清润女声 sid=0 / 温婉女声 sid=1）
     * 以及用户本地录制与本地导入的全部自定义声线。
     */
    private suspend fun buildCastCandidateVoices(): List<VoiceSlotInfo> {
        // English fork: the built-in voices belong to the Chinese-only engine, so casting
        // uses only the voices the user has recorded or imported.
        val builtInIds = com.voiceread.app.service.TtsPlaybackController.builtInBertVoices().map { it.id }.toSet()
        // a voice made for one character of a book is not handed round to others
        return db.voiceProfileDao().getAll()
            .filter { it.id !in builtInIds && it.sourceType != SOURCE_BOOK }
            .map { it.toSlotInfo() }
    }

    suspend fun updateBookTopX(bookId: String, topX: Int) = withContext(Dispatchers.IO) {
        db.bookDao().updateCastTopX(bookId, topX.coerceIn(1, 30))
        autoAssignCastVoices(bookId, topX.coerceIn(1, 30))
    }

    suspend fun updateCastMode(bookId: String, mode: String) = withContext(Dispatchers.IO) {
        db.bookDao().updateCastMode(bookId, mode)
    }

    // ------------------------------------------------------------------ English fork: PC director

    class DirectorOutcome(
        val chaptersTotal: Int,
        val chaptersWithLabels: Int,
        val quotationsAnswered: Int,
        val newCharacters: List<String>,
        val stopped: Boolean
    )

    /**
     * Has the PC's director read a book and say who speaks each quoted line. Chapters already read
     * (and unchanged since) are skipped unless [redo] is set, so a stopped run carries on where it
     * left off. Afterwards the cast gains the characters the scanner missed.
     */
    suspend fun directBook(
        bookId: String,
        client: CompanionClient,
        redo: Boolean,
        shouldStop: () -> Boolean,
        onProgress: (chapter: Int, total: Int) -> Unit
    ): DirectorOutcome = withContext(Dispatchers.IO) {
        val book = db.bookDao().getById(bookId) ?: throw IllegalStateException("That book is no longer on the shelf.")
        val chapters = db.bookDao().getChapters(bookId)
        val chars = db.bookDao().getCharacters(bookId).map { it.toDomain() }
        var answered = 0
        var stopped = false
        val soFar = ArrayList<List<DirectorLabel>>() // the chapters read so far, in order
        for ((i, ch) in chapters.withIndex()) {
            if (shouldStop()) { stopped = true; break }
            onProgress(i + 1, chapters.size)
            val paragraphs = readChapterParagraphs(book, ch)
            // the director labels the lines of the many-voices script; a one-voice script has no dialogue lines
            val script = FastCastScanner.parseChapterScript(paragraphs, chars, FastCastScanner.MAX_TOP_NAMED)
            val kept = directorStore.load(bookId, ch.chapterIndex)
            if (!redo && kept != null && kept.scriptKey == PcDirector.scriptKey(script) && kept.answered >= kept.asked) {
                soFar.add(kept.labels)
                continue
            }
            // people the director named in earlier chapters are told to it again, so it keeps one spelling for each
            val knownNames = chars + PcDirector.castUpdate(soFar, chars).added
            val direction = PcDirector.directChapter(script, knownNames, shouldStop) { request ->
                client.direct(request.system, request.user, request.grammar, request.maxTokens)
            }
            if (shouldStop()) { stopped = true; break } // a chapter cut short is read again next time
            directorStore.save(bookId, ch.chapterIndex, direction)
            soFar.add(direction.labels)
            answered += direction.answered
        }

        val labelled = chapters.mapNotNull { directorStore.load(bookId, it.chapterIndex)?.labels }
        val added = if (labelled.isEmpty()) emptyList() else applyDirectorCast(book, labelled, complete = labelled.size == chapters.size)
        DirectorOutcome(chapters.size, labelled.size, answered, added, stopped)
    }

    /** Adds the characters the director found, and once the whole book is read, ranks the cast by who speaks most. */
    private suspend fun applyDirectorCast(book: BookEntity, labelled: List<List<DirectorLabel>>, complete: Boolean): List<String> {
        val entities = db.bookDao().getCharacters(book.id)
        val update = PcDirector.castUpdate(labelled, entities.map { it.toDomain() })
        val changed = ArrayList<BookCharacterEntity>()
        var nextRank = (entities.filter { it.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED }.maxOfOrNull { it.rankOrder } ?: 0) + 1
        for (e in entities) {
            val rank = if (complete) update.ranks[e.characterId] ?: e.rankOrder else e.rankOrder
            val gender = update.genders[e.characterId]?.name ?: e.gender
            var now = e.copy(rankOrder = rank, gender = gender)
            // once the director has read the whole book, the numbers shown are its numbers: they are
            // the lines the character will really speak, not what the phone's quick scan guessed
            if (complete && e.rankOrder in 1..FastCastScanner.MAX_TOP_NAMED) {
                val lines = update.counts[e.characterId] ?: 0
                val chapters = update.chapters[e.characterId] ?: 0
                now = now.copy(dialogueCount = lines, chaptersAppeared = chapters, roleSummary = PcDirector.summary(rank, lines, chapters))
            }
            if (now != e) changed.add(now)
        }
        for (cp in update.added) {
            changed.add(
                BookCharacterEntity(
                    bookId = book.id,
                    characterId = cp.id,
                    rankOrder = if (complete) cp.rankOrder else nextRank++,
                    canonicalName = cp.canonicalName,
                    roleSummary = if (complete) PcDirector.summary(cp.rankOrder, cp.dialogueCount, cp.chaptersAppeared) else cp.roleSummary,
                    gender = cp.gender.name,
                    dialogueCount = cp.dialogueCount,
                    chaptersAppeared = cp.chaptersAppeared,
                    sampleLine = cp.sampleLine,
                    assignedVoiceId = "",
                    colorHex = cp.colorHex
                )
            )
        }
        if (changed.isNotEmpty()) db.bookDao().insertCharacters(changed)
        if (update.added.isNotEmpty()) {
            // voices for the newcomers only: everyone else keeps the voice they have
            val now = db.bookDao().getCharacters(book.id).map { it.toDomain() }
            val autoMap = AutoCastMatcher.autoAssignVoices(now, FastCastScanner.MAX_TOP_NAMED, buildCastCandidateVoices())
            for (cp in update.added) autoMap[cp.id]?.takeIf { it.isNotEmpty() }?.let { db.bookDao().assignVoice(book.id, cp.id, it) }
        }
        return update.added.map { it.canonicalName }
    }

    fun directorChaptersDone(bookId: String): Int = directorStore.chaptersDone(bookId)

    // ------------------------------------------------------------------ English fork: voices from the book

    class VoicesOutcome(val made: List<String>, val unclear: List<String>, val stopped: Boolean)

    /** What a book says about each named character, gathered over all its chapters. */
    private fun voiceNotes(book: BookEntity, chapters: List<BookChapterEntity>, chars: List<CharacterProfile>): Map<String, VoiceCasting.Notes> {
        val collector = VoiceCasting.Collector(chars)
        for (ch in chapters) {
            val paragraphs = readChapterParagraphs(book, ch)
            val scanned = FastCastScanner.parseChapterScript(paragraphs, chars, FastCastScanner.MAX_TOP_NAMED)
            val labels = directorStore.load(book.id, ch.chapterIndex)?.labels
            collector.add(if (labels != null) PcDirector.apply(scanned, labels, chars, FastCastScanner.MAX_TOP_NAMED) else scanned)
        }
        return collector.notes()
    }

    /** Asks the director how one character should sound and writes the answer on the book's casting sheet. */
    private suspend fun describeVoice(
        book: BookEntity,
        cp: CharacterProfile,
        notes: VoiceCasting.Notes?,
        client: CompanionClient,
        accent: VoiceCasting.DefaultAccent
    ): CastingEntry? {
        val shown = notes ?: VoiceCasting.Notes(cp, emptyList(), emptyList())
        val ask = VoiceCasting.ask(shown)
        val brief = VoiceCasting.parse(client.direct(ask.system, ask.user, ask.grammar, ask.maxTokens), shown) ?: return null
        if (cp.gender == VoiceGender.NEUTRAL && brief.gender != VoiceGender.NEUTRAL) {
            db.bookDao().updateCharacterGender(book.id, cp.id, brief.gender.name)
        }
        val sheet = directorStore.loadCasting(book.id)
        val entry = CastingEntry(cp.id, VoiceCasting.describe(brief, accent), brief.clues, sheet[cp.id]?.voiceId.orEmpty())
        directorStore.saveCasting(book.id, (sheet + (cp.id to entry)).values)
        return entry
    }

    /**
     * Has the PC make a voice from [description] and gives it to the character: the clip is saved in
     * this phone's voice library like any other voice, so it works with every engine. A voice made
     * earlier for the same character is removed unless someone still speaks with it.
     */
    private suspend fun makeBookVoice(book: BookEntity, characterId: String, description: String, client: CompanionClient) {
        val character = db.bookDao().getCharacters(book.id).firstOrNull { it.characterId == characterId }
            ?: throw IllegalStateException("That character is no longer in the book.")
        val wav = client.designVoice(description, com.voiceread.companion.VoicePresets.REFERENCE_TEXT)
        val voiceId = "v_${UUID.randomUUID().toString().take(8)}"
        val dir = File(voicesDir, voiceId).apply { mkdirs() }
        val clip = File(dir, "designed_24k.wav")
        clip.writeBytes(wav)
        val gender = character.gender.takeIf { it == "MALE" || it == "FEMALE" }
            ?: com.voiceread.companion.VoicePresets.guessGender(description)
        db.voiceProfileDao().upsert(
            VoiceProfileEntity(
                id = voiceId,
                customName = VoiceCasting.voiceName(character.canonicalName, book.title),
                gender = gender,
                f0MedianHz = 0f,
                isBuiltIn = false,
                isNarratorPreferred = false,
                sourceType = SOURCE_BOOK,
                dirPath = dir.absolutePath,
                cleanWavPath = clip.absolutePath,
                rawWavPath = clip.absolutePath,
                refText = com.voiceread.companion.VoicePresets.REFERENCE_TEXT,
                durationSec = com.voiceread.companion.WavInfo.read(wav)?.durationSec ?: 0f
            )
        )
        db.bookDao().assignVoice(book.id, characterId, voiceId)
        val sheet = directorStore.loadCasting(book.id)
        val before = sheet[characterId]
        directorStore.saveCasting(
            book.id,
            (sheet + (characterId to CastingEntry(characterId, description, before?.clues.orEmpty(), voiceId))).values
        )
        val old = before?.voiceId.orEmpty()
        if (old.isNotEmpty() && old != voiceId && db.bookDao().countAssigned(old) == 0) {
            db.voiceProfileDao().getById(old)?.takeIf { it.sourceType == SOURCE_BOOK }?.let { deleteVoiceProfile(it) }
        }
    }

    /**
     * "Voices from the book": for every character with a voice of their own (the Top-X), except those
     * in [skip], the director describes the voice from what the book says and the PC makes it.
     * All the descriptions come first, then all the voices, so the PC loads each model once.
     */
    suspend fun castVoices(
        bookId: String,
        client: CompanionClient,
        skip: Set<String>,
        accent: VoiceCasting.DefaultAccent,
        shouldStop: () -> Boolean,
        onProgress: (phase: String, who: String, step: Int, steps: Int) -> Unit
    ): VoicesOutcome = withContext(Dispatchers.IO) {
        val book = db.bookDao().getById(bookId) ?: throw IllegalStateException("That book is no longer on the shelf.")
        val chars = db.bookDao().getCharacters(bookId).map { it.toDomain() }
        val targets = VoiceCasting.castable(chars, book.castTopX).filter { it.id !in skip }
        if (targets.isEmpty()) return@withContext VoicesOutcome(emptyList(), emptyList(), false)
        onProgress("notes", "", 0, targets.size)
        val notes = voiceNotes(book, db.bookDao().getChapters(bookId), chars)

        val described = ArrayList<Pair<CharacterProfile, CastingEntry>>()
        val unclear = ArrayList<String>()
        for ((i, cp) in targets.withIndex()) {
            if (shouldStop()) return@withContext VoicesOutcome(emptyList(), unclear, true)
            onProgress("describe", cp.canonicalName, i + 1, targets.size)
            val entry = describeVoice(book, cp, notes[cp.id], client, accent)
            if (entry == null) unclear.add(cp.canonicalName) else described.add(cp to entry)
        }
        val made = ArrayList<String>()
        for ((i, pair) in described.withIndex()) {
            if (shouldStop()) return@withContext VoicesOutcome(made, unclear, true)
            val (cp, entry) = pair
            onProgress("voice", cp.canonicalName, i + 1, described.size)
            makeBookVoice(book, cp.id, entry.description, client)
            made.add(cp.canonicalName)
        }
        VoicesOutcome(made, unclear, false)
    }

    /**
     * One character again. With [description] the PC makes a voice from exactly those words; without,
     * the director is asked afresh first.
     */
    suspend fun recastVoice(
        bookId: String,
        characterId: String,
        description: String?,
        client: CompanionClient,
        accent: VoiceCasting.DefaultAccent,
        onProgress: (phase: String, who: String, step: Int, steps: Int) -> Unit
    ): VoicesOutcome = withContext(Dispatchers.IO) {
        val book = db.bookDao().getById(bookId) ?: throw IllegalStateException("That book is no longer on the shelf.")
        val chars = db.bookDao().getCharacters(bookId).map { it.toDomain() }
        val cp = chars.firstOrNull { it.id == characterId } ?: throw IllegalStateException("That character is no longer in the book.")
        val words = if (!description.isNullOrBlank()) description.trim() else {
            onProgress("describe", cp.canonicalName, 1, 1)
            val notes = voiceNotes(book, db.bookDao().getChapters(bookId), chars)
            describeVoice(book, cp, notes[cp.id], client, accent)?.description
                ?: return@withContext VoicesOutcome(emptyList(), listOf(cp.canonicalName), false)
        }
        onProgress("voice", cp.canonicalName, 1, 1)
        makeBookVoice(book, cp.id, words, client)
        VoicesOutcome(listOf(cp.canonicalName), emptyList(), false)
    }

    fun castingSheet(bookId: String): Map<String, CastingEntry> = directorStore.loadCasting(bookId)

    suspend fun assignVoiceToCharacter(bookId: String, characterId: String, voiceId: String) = withContext(Dispatchers.IO) {
        db.bookDao().assignVoice(bookId, characterId, voiceId)
    }

    suspend fun toggleCharacterGender(bookId: String, characterId: String, currentGender: String) = withContext(Dispatchers.IO) {
        val next = when (currentGender) {
            "MALE" -> "FEMALE"
            "FEMALE" -> "MALE"
            else -> "FEMALE"
        }
        db.bookDao().updateCharacterGender(bookId, characterId, next)
    }

    suspend fun overrideLineSpeaker(bookId: String, chapterIndex: Int, lineOrder: Int, characterId: String) =
        withContext(Dispatchers.IO) {
            db.bookDao().upsertLineOverride(LineSpeakerOverrideEntity(bookId, chapterIndex, lineOrder, characterId))
        }

    suspend fun updateProgress(bookId: String, chapterIdx: Int, lineOrder: Int) = withContext(Dispatchers.IO) {
        db.bookDao().updateProgress(bookId, chapterIdx, lineOrder)
    }

    suspend fun saveVoiceProfile(profile: VoiceProfileEntity) = withContext(Dispatchers.IO) {
        db.voiceProfileDao().upsert(profile)
    }

    suspend fun updateVoiceMeta(id: String, name: String, gender: String, refText: String) = withContext(Dispatchers.IO) {
        db.voiceProfileDao().updateMeta(id, name, gender, refText)
    }

    suspend fun updateVoiceLatents(id: String, spkPath: String, codesPath: String) = withContext(Dispatchers.IO) {
        db.voiceProfileDao().updateLatents(id, spkPath, codesPath)
    }

    suspend fun deleteVoiceProfile(profile: VoiceProfileEntity) = withContext(Dispatchers.IO) {
        db.voiceProfileDao().deleteById(profile.id)
        File(profile.dirPath).deleteRecursively()
    }

    suspend fun deleteBook(book: BookEntity) = withContext(Dispatchers.IO) {
        val bookVoices = directorStore.loadCasting(book.id).values.map { it.voiceId }.filter { it.isNotEmpty() }
        directorStore.removeBook(book.id)
        File(File(context.filesDir, "book_lengths"), shortHash(book.id) + ".txt").delete()
        db.bookDao().deleteChapters(book.id)
        db.bookDao().deleteCharacters(book.id)
        // English fork: voices that were made for this book's characters go with it, unless another book uses them
        for (voiceId in bookVoices) {
            if (db.bookDao().countAssigned(voiceId) > 0) continue
            db.voiceProfileDao().getById(voiceId)?.takeIf { it.sourceType == SOURCE_BOOK }?.let { deleteVoiceProfile(it) }
        }
        db.bookDao().deleteBook(book.id)
        File(book.filePath).delete()
    }

    private fun VoiceProfileEntity.toSlotInfo(): VoiceSlotInfo = VoiceSlotInfo(
        voiceId = id,
        customName = customName,
        gender = runCatching { VoiceGender.valueOf(gender) }.getOrDefault(VoiceGender.NEUTRAL),
        isNarratorPreferred = isNarratorPreferred
    )

    private fun BookCharacterEntity.toDomain(): CharacterProfile = CharacterProfile(
        id = characterId,
        rankOrder = rankOrder,
        canonicalName = canonicalName,
        roleSummary = roleSummary,
        gender = runCatching { VoiceGender.valueOf(gender) }.getOrDefault(VoiceGender.NEUTRAL),
        dialogueCount = dialogueCount,
        chaptersAppeared = chaptersAppeared,
        sampleLine = sampleLine,
        colorHex = colorHex
    )
}
