package com.voiceread.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.voiceread.app.data.BookChapterEntity
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.BookEntity
import com.voiceread.app.data.VoiceProfileEntity
import com.voiceread.app.service.Appearance
import com.voiceread.app.service.PlaybackUiState
import com.voiceread.app.service.RecorderUiState
import com.voiceread.app.ui.components.AppearanceContent
import com.voiceread.app.ui.screens.BookshelfScreen
import com.voiceread.app.ui.screens.CastMappingScreen
import com.voiceread.app.ui.screens.DirectorPanel
import com.voiceread.app.ui.screens.ReaderScreen
import com.voiceread.app.ui.screens.VoiceStudioScreen
import com.voiceread.app.ui.theme.AppTheme
import com.voiceread.app.ui.theme.DarkMode
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.VoiceReadTheme
import com.voiceread.app.ui.theme.themeBackdrop
import androidx.compose.ui.unit.dp
import com.voiceread.app.ui.screens.VoiceBriefContent
import com.voiceread.app.ui.screens.VoicesFromBookContent
import com.voiceread.cast.CastingEntry
import com.voiceread.cast.ScriptLine
import com.voiceread.cast.VoiceCasting
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/**
 * Opens the app's real screens in every theme, light and dark, and saves what they look like to
 * build/theme-shots. It fails when a screen cannot be drawn; how it looks is for people to judge.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class ThemeShotsTest {
    private val folder = File("build/theme-shots").apply { mkdirs() }

    private val books = listOf(
        BookEntity("b1", "The Quiet Orchard", "M. Hale", "", "", "UTF-8", "EPUB", coverSeed = 3, totalChapters = 12, castTopX = 3),
        BookEntity("b2", "Letters From Low Tide", "A. Verne", "", "", "UTF-8", "TXT", coverSeed = 5, totalChapters = 28)
    )
    private val people = listOf(
        BookCharacterEntity("b1", "n", 0, "Narrator", "", "NEUTRAL", 40, 1, "", colorHex = 0xFF64748B),
        BookCharacterEntity("b1", "a", 1, "Anna", "", "FEMALE", 12, 1, "", colorHex = 0xFFDB2777),
        BookCharacterEntity("b1", "t", 2, "Tobias", "", "MALE", 9, 1, "", colorHex = 0xFFCA8A04)
    )
    private val lines = listOf(
        Triple("n", "Narrator", "Rain had found the hole in the roof again, and the third lantern was hissing."),
        Triple("a", "Anna", "You came back, as if it were 1908 and nothing had burned."),
        Triple("n", "Narrator", "He looked at the door instead of at her, and at the 12 brass keys beside it."),
        Triple("t", "Tobias", "I said I would. I didn’t say when."),
        Triple("n", "Narrator", "Outside, the orchard went on dropping its apples into the dark, one after another, unhurried."),
        Triple("a", "Anna", "Sit down, then. The soup’s still warm.")
    ).mapIndexed { i, (id, name, text) -> ScriptLine(i, i, text, id != "n", id, name, "english") }

    private val playing = PlaybackUiState(
        isPlaying = true, bookId = "b1", bookTitle = "The Quiet Orchard", chapterIndex = 0, currentLineOrder = 1,
        currentLineText = lines[1].text, currentCharacterId = "a", currentCharacterName = "Anna",
        currentCharacterColor = 0xFFDB2777, statusHint = "Reading · Anna (Soft alto)"
    )

    private fun shoot(name: String, theme: AppTheme, dark: Boolean, content: @Composable () -> Unit) {
        // frames only come when the clock is moved: the theater's sound wave never comes to rest by itself
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            VoiceReadTheme(theme, dark) { Box(Modifier.fillMaxSize().themeBackdrop()) { content() } }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        val view = activity.findViewById<android.view.View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        // sheets and dialogs are windows of their own, drawn over the page
        for (root in android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            if (root === view.rootView || root.width == 0) continue
            val at = IntArray(2).also { root.getLocationOnScreen(it) }
            canvas.save()
            canvas.translate(at[0].toFloat(), at[1].toFloat())
            root.draw(canvas)
            canvas.restore()
        }
        assertTrue("$name was not drawn", (0 until 40).map { bitmap.getPixel(bitmap.width / 2, it * bitmap.height / 40) }.distinct().size > 1)
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        activity.setContent { }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        controller.pause().stop().destroy()
    }

    @Composable
    private fun Reader(
        theme: AppTheme, theater: Boolean, tune: Boolean = false, state: PlaybackUiState = playing,
        toc: Boolean = false, engine: String = "", pcJob: com.voiceread.app.service.PcJobUi? = null,
        listening: com.voiceread.book.ListeningTime.Estimate? = null
    ) = ReaderScreen(
        book = books[0],
        chapters = List(12) { BookChapterEntity("b1", it, "Chapter ${it + 1}: The Third Lantern", 0, 0) },
        currentChapterIndex = 0,
        scriptLines = lines,
        characters = people,
        playback = state,
        appearance = Appearance(theme, DarkMode.LIGHT),
        initialTuneSheet = tune,
        initialTocSheet = toc,
        listening = listening,
        chapterSeconds = if (listening == null) emptyList() else List(12) { 900L + it * 410L },
        pcJob = pcJob,
        bookAudioBytes = if (pcJob?.collected ?: 0 > 0) 412L * 1024 * 1024 else 0L,
        chapterCachedCount = 2,
        activeTtsEngineId = engine,
        downloadedEngines = emptyList(),
        onBack = {}, onSelectChapter = {}, onOpenCastMapping = {}, onPlayFromLine = {}, onTogglePlayPause = {},
        onTogglePrecacheChapter = {}, onSelectTtsEngine = {}, onOverrideLineSpeaker = { _, _ -> },
        onChangeAppearance = {}, onChangeLangOverride = {},
        initialTheaterMode = theater
    )

    private fun each(kind: String, content: @Composable (AppTheme) -> Unit) {
        for (theme in AppTheme.entries) for (dark in listOf(false, true)) {
            shoot("$kind-${theme.name.lowercase()}-${if (dark) "dark" else "light"}", theme, dark) { content(theme) }
        }
    }

    @Test
    fun reader() = each("reader") { Reader(it, theater = false) }

    @Test
    fun library() = each("library") {
        BookshelfScreen(
            books = books, isImporting = false, importStatus = "", onImportBookClick = {},
            onOpenBook = {}, onOpenCast = {}, onDeleteBook = {}
        )
    }

    @Test
    fun theater() {
        for (theme in AppTheme.entries) shoot("theater-${theme.name.lowercase()}", theme, true) { Reader(theme, theater = true) }
    }

    @Test
    fun picker() {
        for ((theme, dark) in listOf(AppTheme.MORNING_PAPER to false, AppTheme.MORNING_PAPER to true, AppTheme.TYPEWRITER to false, AppTheme.WARM_HUG to true)) {
            shoot("picker-${theme.name.lowercase()}-${if (dark) "dark" else "light"}", theme, dark) {
                Box(Modifier.fillMaxSize().background(LocalVoiceReadColors.current.surface)) {
                    AppearanceContent(Appearance(theme, if (dark) DarkMode.DARK else DarkMode.LIGHT), onChange = {})
                }
            }
        }
    }

    private val voices = listOf(
        VoiceProfileEntity("v1", "Soft alto", "FEMALE", 210f, sourceType = "MIC", dirPath = "", cleanWavPath = "/x.wav", rawWavPath = "", durationSec = 9f),
        VoiceProfileEntity("v2", "Old sailor", "MALE", 105f, sourceType = "DESIGN", dirPath = "", cleanWavPath = "/y.wav", rawWavPath = "", durationSec = 11f)
    )

    private val some = listOf(
        AppTheme.CYBERPUNK to false, AppTheme.BRUTALIST to false, AppTheme.TYPEWRITER to false,
        AppTheme.FRUTIGER_AERO to true, AppTheme.WARM_HUG to true, AppTheme.ELVEN to true
    )

    @Test
    fun voices() {
        for ((theme, dark) in some) shoot("voices-${theme.name.lowercase()}", theme, dark) {
            VoiceStudioScreen(
                voices = voices, recorderState = RecorderUiState(), isFloatingBallActive = false, defaultFullbandRaw = true,
                isPurifying = false, pendingDraft = null, playingPreviewPath = null,
                onStartInternalRecord = {}, onStartMicRecord = {}, onToggleFloatingBall = {}, onStopRecord = {},
                onImportAudioFile = {}, onTogglePreviewAudio = {}, onSaveDraftVoice = { _, _, _, _, _ -> },
                onDiscardDraft = {}, onEditVoiceMeta = { _, _, _, _ -> }, onDeleteVoice = {}
            )
        }
    }

    private val sheet = mapOf(
        "a" to CastingEntry("a", "A woman in her thirties with a General American accent. A mid-pitched, warm, steady voice. Speaks at a steady pace, dry and unhurried.", listOf("her low, even voice", "said Anna drily"), "v1"),
        "t" to CastingEntry("t", "A man in his fifties with a General American accent. A low-pitched, rough, tired voice. Speaks slowly, sparing with words.", emptyList(), "")
    )

    @Test
    fun voicesFromTheBook() {
        for ((theme, dark) in listOf(AppTheme.MORNING_PAPER to false, AppTheme.CYBERPUNK to true, AppTheme.WARM_HUG to false)) {
            shoot("bookvoices-${theme.name.lowercase()}", theme, dark) {
                Surface(color = LocalVoiceReadColors.current.surface, modifier = Modifier.fillMaxSize()) {
                  Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                    VoicesFromBookContent(
                        cast = people.filter { it.rankOrder in 1..30 }.map { if (it.characterId == "a") it.copy(assignedVoiceId = "v1") else it.copy(assignedVoiceId = "v2") },
                        voiceNames = voices.associate { it.id to it.customName }, casting = sheet, readsFirst = true,
                        skip = setOf("a"), onToggle = {}, accent = VoiceCasting.DefaultAccent.AMERICAN, onAccent = {}
                    )
                    VoiceBriefContent(name = "Anna", clues = sheet.getValue("a").clues, words = sheet.getValue("a").description, onWords = {}, canAsk = true, onAskAgain = {})
                  }
                }
            }
        }
    }

    /**
     * The screens as they are, for looking over the layout: once on an ordinary phone, and once on
     * a narrower one with large text, which is where rows stop lining up.
     */
    @Test
    fun audit() {
        val theme = AppTheme.entries.first()
        for ((tag, qualifiers, fontScale) in listOf(Triple("std", "w411dp-h891dp-xhdpi", 1f), Triple("big", "w360dp-h800dp-xhdpi", 1.3f))) {
            fun at(height: Int) {
                org.robolectric.RuntimeEnvironment.setQualifiers(qualifiers.replace(Regex("h\\d+dp"), "h${height}dp"))
                org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
            }
            at(if (tag == "std") 891 else 800)
            shoot("audit-1library-$tag", theme, false) {
                BookshelfScreen(
                    books = books, isImporting = false, importStatus = "", onImportBookClick = {},
                    onOpenBook = {}, onOpenCast = {}, onDeleteBook = {}
                )
            }
            shoot("audit-2empty-$tag", theme, false) {
                BookshelfScreen(
                    books = emptyList(), isImporting = false, importStatus = "", onImportBookClick = {},
                    onOpenBook = {}, onOpenCast = {}, onDeleteBook = {}
                )
            }
            shoot("audit-3reader-$tag", theme, false) { Reader(theme, theater = false) }
            val time = com.voiceread.book.ListeningTime.Estimate(9 * 3600L + 45 * 60, 3 * 3600L + 20 * 60)
            shoot("audit-4paused-$tag", theme, false) {
                Reader(theme, theater = false, state = playing.copy(isPlaying = false, statusHint = ""), listening = time)
            }
            // the contents sheet: listening time, and a book handed to the PC part way through
            shoot("audit-9acontents-$tag", theme, false) {
                Reader(
                    theme, theater = false, toc = true, engine = com.voiceread.app.service.ModelDownloadManager.PACK_TTS_PC,
                    state = playing.copy(isPlaying = false, statusHint = "", playbackSpeed = 1.25f), listening = time,
                    pcJob = com.voiceread.app.service.PcJobUi(exists = true, pcName = "Desk", total = 5280, made = 1240, collected = 800, state = "working")
                )
            }
            shoot("audit-9bhandover-$tag", theme, false) {
                Reader(
                    theme, theater = false, toc = true, engine = com.voiceread.app.service.ModelDownloadManager.PACK_TTS_PC,
                    state = playing.copy(isPlaying = false, statusHint = ""), listening = time
                )
            }
            shoot("audit-5theater-$tag", theme, true) { Reader(theme, theater = true) }
            shoot("audit-6cast-$tag", theme, false) {
                CastMappingScreen(
                    book = books[0].copy(castAnalysisMode = "PC_DIRECTOR"), characters = people.map { if (it.characterId == "a") it.copy(assignedVoiceId = "v1") else it }, voices = voices,
                    director = DirectorPanel(pcName = "Desk", chaptersDone = 12, chaptersTotal = 12), playingPreviewPath = null,
                    casting = sheet,
                    onBack = {}, onTopXChanged = {}, onModeChanged = {}, onRunDirector = {}, onStopDirector = {},
                    onAutoAssignClick = {}, onAssignVoice = { _, _ -> }, onToggleCharacterGender = { _, _ -> },
                    onTogglePreviewVoice = {}, onGoRecordNewVoice = {}, onStartMultiVoiceReading = {}
                )
            }
            shoot("audit-7voices-$tag", theme, false) {
                VoiceStudioScreen(
                    voices = voices, recorderState = RecorderUiState(), isFloatingBallActive = false, defaultFullbandRaw = true,
                    isPurifying = false, pendingDraft = null, playingPreviewPath = null,
                    onStartInternalRecord = {}, onStartMicRecord = {}, onToggleFloatingBall = {}, onStopRecord = {},
                    onImportAudioFile = {}, onTogglePreviewAudio = {}, onSaveDraftVoice = { _, _, _, _, _ -> },
                    onDiscardDraft = {}, onEditVoiceMeta = { _, _, _, _ -> }, onDeleteVoice = {}
                )
            }
            // the settings sheet, on a screen tall enough to show all of it
            at(1900)
            shoot("audit-8settings-$tag", theme, false) {
                Reader(theme, theater = false, tune = true, state = playing.copy(sleepMinutesLeft = 23, expression = 70, playbackSpeed = 1.15f))
            }
        }
        org.robolectric.RuntimeEnvironment.setQualifiers("w411dp-h891dp-xhdpi")
        org.robolectric.RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun cast() {
        for ((theme, dark) in some) shoot("cast-${theme.name.lowercase()}", theme, dark) {
            CastMappingScreen(
                book = books[0].copy(castAnalysisMode = "PC_DIRECTOR"), characters = people.map { if (it.characterId == "a") it.copy(assignedVoiceId = "v1") else it }, voices = voices,
                director = DirectorPanel(pcName = "Desk", chaptersDone = 12, chaptersTotal = 12), playingPreviewPath = null,
                casting = sheet,
                onBack = {}, onTopXChanged = {}, onModeChanged = {}, onRunDirector = {}, onStopDirector = {},
                onAutoAssignClick = {}, onAssignVoice = { _, _ -> }, onToggleCharacterGender = { _, _ -> },
                onTogglePreviewVoice = {}, onGoRecordNewVoice = {}, onStartMultiVoiceReading = {}
            )
        }
    }
}
