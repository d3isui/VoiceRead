package com.voiceread.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.media.MediaPlayer
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.voiceread.app.data.BookChapterEntity
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.BookEntity
import com.voiceread.app.data.VoiceProfileEntity
import com.voiceread.app.service.Appearance
import com.voiceread.app.service.AppearanceSettings
import com.voiceread.app.service.FloatingRecorderService
import com.voiceread.app.service.VoiceRecorderService
import com.voiceread.app.ui.screens.BookshelfScreen
import com.voiceread.app.ui.screens.CastMappingScreen
import com.voiceread.app.ui.screens.ModelHubScreen
import com.voiceread.app.ui.screens.PendingPurifiedDraft
import com.voiceread.app.ui.screens.ReaderScreen
import com.voiceread.app.ui.screens.VoiceStudioScreen
import com.voiceread.app.ui.theme.DarkMode
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.VoiceReadTheme
import com.voiceread.app.ui.theme.themeBackdrop
import com.voiceread.app.ui.theme.themeBorder
import com.voiceread.app.ui.theme.themeGloss
import com.voiceread.app.ui.theme.themeShape
import com.voiceread.cast.ScriptLine
import com.voiceread.purify.PurifySubprocessService
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MainTab(val label: String, val icon: ImageVector) {
    BOOKSHELF("Library", Icons.Rounded.AutoStories),
    STUDIO("Voices", Icons.Rounded.GraphicEq),
    MODELS("Models", Icons.Rounded.Memory)
}

private sealed interface SubRoute {
    data object None : SubRoute
    data class Reader(val bookId: String) : SubRoute
    data class CastMapping(val bookId: String, val returnToReader: Boolean) : SubRoute
}

private enum class PendingPermissionTarget { INTERNAL_RECORD, MIC_RECORD, FLOATING_BALL }

private data class PendingCharacterBind(
    val bookId: String,
    val characterId: String,
    val characterName: String,
    val returnToReader: Boolean
)

class MainActivity : ComponentActivity() {

    private val appInstance: VoiceReadApp get() = application as VoiceReadApp

    private val activeTabState = MutableStateFlow(MainTab.BOOKSHELF)
    private val subRouteState = MutableStateFlow<SubRoute>(SubRoute.None)

    private val isImportingBookState = MutableStateFlow(false)
    private val importBookStatusState = MutableStateFlow("")
    private val isPurifyingState = MutableStateFlow(false)
    private val pendingDraftState = MutableStateFlow<PendingPurifiedDraft?>(null)
    private val playingPreviewPathState = MutableStateFlow<String?>(null)
    private val pendingBindState = MutableStateFlow<PendingCharacterBind?>(null)
    // English fork: a stream of messages. The previous version kept the message in a state that the
    // display effect was keyed on and cleared, which cancelled each snackbar as it appeared.
    private val toastMessageFlow = kotlinx.coroutines.flow.MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )

    /** A problem the reader has to act on. Shown in a dialog until dismissed. */
    private val importErrorState = MutableStateFlow<String?>(null)

    private var pendingPermTarget: PendingPermissionTarget? = null
    private var returnToPrevAppAfterProjection: Boolean = false
    private var previewPlayer: MediaPlayer? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val target = pendingPermTarget
        pendingPermTarget = null
        if (!micGranted) {
            emitMessage("Microphone permission is needed to record. Please allow it in the prompt.")
            return@registerForActivityResult
        }
        when (target) {
            PendingPermissionTarget.INTERNAL_RECORD -> requestMediaProjectionConsent()
            PendingPermissionTarget.MIC_RECORD -> startMicRecorderService()
            PendingPermissionTarget.FLOATING_BALL -> ensureOverlayAndShowFloatingBall()
            null -> Unit
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val shouldMoveBack = returnToPrevAppAfterProjection
        returnToPrevAppAfterProjection = false
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, VoiceRecorderService::class.java).apply {
                action = VoiceRecorderService.ACTION_START_INTERNAL
                putExtra(VoiceRecorderService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(VoiceRecorderService.EXTRA_RESULT_DATA, result.data)
                putExtra(VoiceRecorderService.EXTRA_OPEN_APP_ON_FINISH, shouldMoveBack)
            }
            ContextCompat.startForegroundService(this, intent)
            if (shouldMoveBack) {
                moveTaskToBack(true)
            }
        } else {
            emitMessage("Internal capture cancelled. Swipe to “Microphone” or “Import file” instead.")
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            startFloatingBallService()
        } else {
            emitMessage("Overlay permission is off. You can still record with the on-screen button.")
        }
    }

    private val bookPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleImportBookUri(uri)
        }
    }

    private val audioPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleImportAudioUri(uri)
        }
    }

    private val customModelZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleImportCustomVitsZipUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        // 仅在界面回到前台 RESUMED 时拉起独立 :purify 子进程，彻底规避 Android 14/16 后台启服务限制
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                VoiceRecorderService.state.collect { recState ->
                    val rawPath = recState.lastCapturedFilePath
                    if (!rawPath.isNullOrBlank() && !isPurifyingState.value) {
                        val srcType = recState.lastCapturedSource ?: "MIC"
                        VoiceRecorderService.consumeCapturedResult("Cleaning the recording and detecting the voice type…")
                        launchPurifySubprocess(File(rawPath), srcType)
                    }
                }
            }
        }

        setContent {
            val appearance by AppearanceSettings.of(this).state.collectAsState()
            val isDark = when (appearance.darkMode) {
                DarkMode.SYSTEM -> isSystemInDarkTheme()
                DarkMode.LIGHT -> false
                DarkMode.DARK -> true
            }

            SideEffect {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                )
            }

            VoiceReadTheme(theme = appearance.theme, dark = isDark) {
                VoiceReadRootHost()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        appInstance.modelManager.refreshStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        stopPreviewAudio()
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val openBookId = intent.getStringExtra("open_reader_book_id")
        if (!openBookId.isNullOrBlank()) {
            intent.removeExtra("open_reader_book_id")
            subRouteState.value = SubRoute.Reader(openBookId)
        }
        when (intent.getStringExtra("open_tab")) {
            "studio" -> {
                subRouteState.value = SubRoute.None
                activeTabState.value = MainTab.STUDIO
            }
            "models" -> {
                subRouteState.value = SubRoute.None
                activeTabState.value = MainTab.MODELS
            }
            "bookshelf" -> {
                subRouteState.value = SubRoute.None
                activeTabState.value = MainTab.BOOKSHELF
            }
        }
        if (intent.getBooleanExtra("auto_trigger_internal", false)) {
            intent.removeExtra("auto_trigger_internal")
            returnToPrevAppAfterProjection = intent.getBooleanExtra("return_to_previous_app", false)
            intent.removeExtra("return_to_previous_app")
            requestMicAndRun(PendingPermissionTarget.INTERNAL_RECORD)
        }
        if (intent.getBooleanExtra("auto_trigger_floating", false)) {
            intent.removeExtra("auto_trigger_floating")
            toggleFloatingBall(preferInternal = VoiceRecorderService.isPreferInternalCapture(this))
        }
        if (intent.getBooleanExtra("auto_trigger_mic", false)) {
            intent.removeExtra("auto_trigger_mic")
            requestMicAndRun(PendingPermissionTarget.MIC_RECORD)
        }
        if (intent.getBooleanExtra("auto_trigger_import_audio", false)) {
            intent.removeExtra("auto_trigger_import_audio")
            audioPickerLauncher.launch(arrayOf("audio/*", "video/*"))
        }
    }

    private fun emitMessage(msg: String) {
        toastMessageFlow.tryEmit(msg)
    }

    private fun requestMicAndRun(target: PendingPermissionTarget) {
        stopPreviewAudio()
        appInstance.playbackController.stopPlaybackOnly()

        val needed = buildList {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            pendingPermTarget = target
            permissionLauncher.launch(needed.toTypedArray())
            return
        }
        when (target) {
            PendingPermissionTarget.INTERNAL_RECORD -> requestMediaProjectionConsent()
            PendingPermissionTarget.MIC_RECORD -> startMicRecorderService()
            PendingPermissionTarget.FLOATING_BALL -> ensureOverlayAndShowFloatingBall()
        }
    }

    private fun requestMediaProjectionConsent() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(captureIntent)
    }

    private fun toggleFloatingBall(preferInternal: Boolean) {
        if (FloatingRecorderService.isOverlayRunning.value) {
            startService(Intent(this, FloatingRecorderService::class.java).setAction(FloatingRecorderService.ACTION_HIDE))
            emitMessage("Floating recorder hidden")
            return
        }
        VoiceRecorderService.setPreferInternalCapture(this, preferInternal)
        requestMicAndRun(PendingPermissionTarget.FLOATING_BALL)
    }

    private fun ensureOverlayAndShowFloatingBall() {
        if (!Settings.canDrawOverlays(this)) {
            emitMessage("Enable “Display over other apps” to use the floating recorder")
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }
        startFloatingBallService()
    }

    private fun startFloatingBallService() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, FloatingRecorderService::class.java).setAction(FloatingRecorderService.ACTION_SHOW)
        )
        emitMessage("Floating recorder on. Switch to any app and tap the red dot to record.")
    }

    private fun startMicRecorderService() {
        val intent = Intent(this, VoiceRecorderService::class.java).apply {
            action = VoiceRecorderService.ACTION_START_MIC
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopRecordingNow() {
        startService(Intent(this, VoiceRecorderService::class.java).apply {
            action = VoiceRecorderService.ACTION_STOP_FINISH
        })
    }

    /** English fork: fetch one AO3 work's own HTML download from its link, convert and import it. */
    private fun handleImportAo3Link(link: String) {
        val workId = com.voiceread.app.data.Ao3Importer.parseWorkId(link)
        if (workId == null) {
            importErrorState.value = com.voiceread.app.data.Ao3Importer.explainBadLink(link)
            return
        }
        lifecycleScope.launch {
            isImportingBookState.value = true
            importBookStatusState.value = "Downloading work $workId from AO3…"
            try {
                val downloaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.voiceread.app.data.Ao3Importer.downloadHtml(workId, java.io.File(cacheDir, "ao3"))
                }
                importBookStatusState.value = "Indexing chapters and scanning characters in “${downloaded.title}”…"
                val book = try {
                    val html = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        downloaded.file.readText(Charsets.UTF_8)
                    }
                    appInstance.repository.importBookFromHtml(html, downloaded.title)
                } finally {
                    downloaded.file.delete()
                }
                // remembered so "Check for new chapters" knows where this book came from
                com.voiceread.app.data.Ao3Sources.of(this@MainActivity).remember(book.id, workId)
                emitMessage("Imported “${book.title}” (${book.totalChapters} chapters) from AO3.")
            } catch (t: Throwable) {
                val reason = t.message ?: t.javaClass.simpleName
                com.voiceread.app.service.PerfLog.add("AO3 import of work $workId failed: $reason")
                importErrorState.value = reason
            } finally {
                isImportingBookState.value = false
                importBookStatusState.value = ""
            }
        }
    }

    /**
     * English fork: "Check for new chapters". Downloads the work again (one request, on the
     * reader's tap, same rules as an import) and updates the book in place. [link] is only needed
     * the first time for a book that was imported before the app remembered where books came from.
     */
    private fun handleUpdateFromAo3(book: BookEntity, link: String?) {
        val sources = com.voiceread.app.data.Ao3Sources.of(this)
        val workId = if (link != null) {
            com.voiceread.app.data.Ao3Importer.parseWorkId(link)
        } else {
            sources.workIdFor(book.id)
        }
        if (workId == null) {
            importErrorState.value = if (link != null) {
                com.voiceread.app.data.Ao3Importer.explainBadLink(link)
            } else {
                "This book has no AO3 link saved yet."
            }
            return
        }
        lifecycleScope.launch {
            isImportingBookState.value = true
            importBookStatusState.value = "Checking AO3 for new chapters of “${book.title}”…"
            try {
                // nothing may be reading or caching this book while its file is replaced
                val playing = appInstance.playbackController.state.value
                if (playing.bookId == book.id && (playing.isPlaying || playing.isSynthesizing)) {
                    appInstance.playbackController.stopPlaybackOnly()
                }
                if (playing.isPrecaching && playing.precacheBookId == book.id) {
                    appInstance.playbackController.cancelPrecache()
                }
                val downloaded = withContext(Dispatchers.IO) {
                    com.voiceread.app.data.Ao3Importer.downloadHtml(workId, java.io.File(cacheDir, "ao3"))
                }
                val summary = try {
                    val html = withContext(Dispatchers.IO) { downloaded.file.readText(Charsets.UTF_8) }
                    appInstance.repository.updateBookFromHtml(book.id, html)
                } finally {
                    downloaded.file.delete()
                }
                sources.remember(book.id, workId)
                emitMessage(summary.describe(book.title))
            } catch (t: Throwable) {
                val reason = t.message ?: t.javaClass.simpleName
                com.voiceread.app.service.PerfLog.add("AO3 update of work $workId failed: $reason")
                importErrorState.value = reason
            } finally {
                isImportingBookState.value = false
                importBookStatusState.value = ""
            }
        }
    }

    /** English fork: import text the reader pasted in. */
    private fun handleImportPastedText(title: String, text: String) {
        lifecycleScope.launch {
            isImportingBookState.value = true
            importBookStatusState.value = "Importing pasted text…"
            try {
                val book = appInstance.repository.importBookFromText(title, text)
                emitMessage("Imported “${book.title}”.")
            } catch (t: Throwable) {
                importErrorState.value = "Import failed: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                isImportingBookState.value = false
                importBookStatusState.value = ""
            }
        }
    }

    private fun handleImportBookUri(uri: Uri) {
        val displayName = resolveDisplayName(uri) ?: "Untitled book.txt"
        // English fork: the file is judged by what is in it, and one the app can't open says why
        lifecycleScope.launch {
            isImportingBookState.value = true
            importBookStatusState.value = "Reading “${displayName.substringBeforeLast('.')}”, finding its chapters and characters…"
            try {
                val book = appInstance.repository.importBookFromUri(uri, displayName)
                emitMessage("Imported “${book.title}” (${book.totalChapters} chapters). Cast is ready.")
            } catch (t: Throwable) {
                importErrorState.value = "Import failed: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                isImportingBookState.value = false
                importBookStatusState.value = ""
            }
        }
    }

    private fun handleImportAudioUri(uri: Uri) {
        val displayName = resolveDisplayName(uri) ?: "imported_audio.wav"
        val ext = displayName.substringAfterLast('.', "mp4").lowercase().take(6)
        lifecycleScope.launch {
            isPurifyingState.value = true
            try {
                val tempFile = withContext(Dispatchers.IO) {
                    val dir = File(cacheDir, "imported_audio").apply { mkdirs() }
                    val dst = File(dir, "imp_${System.currentTimeMillis()}.$ext")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dst).use { output -> input.copyTo(output) }
                    } ?: error("Can't read that audio/video file")
                    dst
                }
                launchPurifySubprocess(tempFile, "IMPORT")
            } catch (t: Throwable) {
                isPurifyingState.value = false
                emitMessage("Audio/video import failed: ${t.message}")
            }
        }
    }

    private fun handleImportCustomVitsZipUri(uri: Uri) {
        lifecycleScope.launch {
            emitMessage("Importing and verifying the model pack…")
            val result = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { input ->
                    appInstance.modelManager.importCustomVitsZip(input)
                } ?: Result.failure(IllegalStateException("Can't read the selected zip file"))
            }
            if (result.isSuccess) {
                appInstance.playbackController.releaseTtsMemoryNow()
                emitMessage("Model pack imported and enabled")
            } else {
                emitMessage("Model pack import failed: ${result.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }
    }

    /**
     * English fork: a voice the PC companion made from a description arrives as a finished 24 kHz
     * clip of known words. It skips the clean-up step (there is no noise to remove) and goes
     * straight to the same preview-name-save card a recording gets.
     */
    private fun adoptDesignedVoice(wav: ByteArray, gender: String, suggestedName: String) {
        lifecycleScope.launch {
            stopPreviewAudio()
            val previous = pendingDraftState.value
            val voiceId = "v_${UUID.randomUUID().toString().take(8)}"
            val draft = withContext(Dispatchers.IO) {
                // an earlier take that was never saved is replaced by this one
                previous?.let { File(it.dirPath).deleteRecursively() }
                val dir = File(appInstance.repository.voicesDir, voiceId).apply { mkdirs() }
                val clip = File(dir, "designed_24k.wav")
                clip.writeBytes(wav)
                PendingPurifiedDraft(
                    voiceId = voiceId,
                    dirPath = dir.absolutePath,
                    cleanWavPath = clip.absolutePath,
                    rawWavPath = clip.absolutePath,
                    refText = com.voiceread.companion.VoicePresets.REFERENCE_TEXT,
                    detectedGender = gender,
                    f0MedianHz = 0f,
                    durationSec = com.voiceread.companion.WavInfo.read(wav)?.durationSec ?: 0f,
                    sourceType = "DESIGN",
                    suggestedName = suggestedName
                )
            }
            pendingDraftState.value = draft
            emitMessage("Voice created. Preview it, then name and save.")
        }
    }

    /**
     * 拉起独立短命进程 `:purify` 执行 GTCRN 去噪 + Silero VAD 优选黄金干声 + F0 性别检测，
     * 完成后 `:purify` 自动调用 `Process.killProcess()` 彻底释放全部 ONNX 内存。
     */
    private fun launchPurifySubprocess(inputFile: File, sourceType: String) {
        stopPreviewAudio()
        isPurifyingState.value = true
        val voiceId = "v_${UUID.randomUUID().toString().take(8)}"
        val outDir = File(appInstance.repository.voicesDir, voiceId).apply { mkdirs() }
        val models = appInstance.modelManager

        val rawReceiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                isPurifyingState.value = false
                if (inputFile.absolutePath.startsWith(cacheDir.absolutePath)) {
                    inputFile.delete()
                }
                if (resultCode == PurifySubprocessService.RESULT_OK && resultData != null) {
                    val cleanWav = resultData.getString(PurifySubprocessService.KEY_CLEAN_WAV).orEmpty()
                    val rawWav = resultData.getString(PurifySubprocessService.KEY_RAW_WAV).orEmpty()
                    val refText = resultData.getString(PurifySubprocessService.KEY_REF_TEXT).orEmpty()
                    val gender = resultData.getString(PurifySubprocessService.KEY_GENDER) ?: "NEUTRAL"
                    val f0Hz = resultData.getFloat(PurifySubprocessService.KEY_F0_HZ, 0f)
                    val durationSec = resultData.getFloat(PurifySubprocessService.KEY_DURATION_SEC, 0f)
                    val elapsedMs = resultData.getLong(PurifySubprocessService.KEY_ELAPSED_MS, 0L)

                    pendingDraftState.value = PendingPurifiedDraft(
                        voiceId = voiceId,
                        dirPath = outDir.absolutePath,
                        cleanWavPath = cleanWav,
                        rawWavPath = rawWav,
                        refText = refText,
                        detectedGender = gender,
                        f0MedianHz = f0Hz,
                        durationSec = durationSec,
                        sourceType = sourceType
                    )
                    emitMessage("Voice extracted (${elapsedMs} ms). Preview it, then name and save.")
                    VoiceRecorderService.consumeCapturedResult("Done. Preview and save below.")
                } else {
                    outDir.deleteRecursively()
                    val err = resultData?.getString(PurifySubprocessService.KEY_ERROR_MSG) ?: "Voice cleanup failed"
                    emitMessage("Cleanup failed: $err")
                    VoiceRecorderService.consumeCapturedResult("Tap the button to capture a voice")
                }
            }
        }

        val intent = Intent(this, PurifySubprocessService::class.java).apply {
            putExtra(PurifySubprocessService.EXTRA_INPUT_FILE, inputFile.absolutePath)
            putExtra(PurifySubprocessService.EXTRA_OUTPUT_DIR, outDir.absolutePath)
            models.gtcrnFile().takeIf { it.isFile }?.let {
                putExtra(PurifySubprocessService.EXTRA_GTCRN_PATH, it.absolutePath)
            }
            models.sileroVadFile().takeIf { it.isFile }?.let {
                putExtra(PurifySubprocessService.EXTRA_VAD_PATH, it.absolutePath)
            }
            if (models.senseVoiceModelFile().isFile && models.senseVoiceTokensFile().isFile) {
                putExtra(PurifySubprocessService.EXTRA_SV_MODEL_PATH, models.senseVoiceModelFile().absolutePath)
                putExtra(PurifySubprocessService.EXTRA_SV_TOKENS_PATH, models.senseVoiceTokensFile().absolutePath)
            }
            putExtra(PurifySubprocessService.EXTRA_RECEIVER, rawReceiver.toIpcReceiver())
        }
        runCatching {
            startService(intent)
        }.onFailure { t ->
            isPurifyingState.value = false
            outDir.deleteRecursively()
            VoiceRecorderService.consumeCapturedResult("Return to VoiceRead and try again")
            emitMessage("Couldn't start cleanup: ${t.message}")
        }
    }

    private fun togglePreviewAudio(path: String) {
        if (path.isBlank() || !File(path).isFile) {
            emitMessage("Audio file not found")
            return
        }
        if (playingPreviewPathState.value == path) {
            stopPreviewAudio()
            return
        }
        stopPreviewAudio()
        appInstance.playbackController.stopPlaybackOnly()
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener { stopPreviewAudio() }
                setOnErrorListener { _, _, _ ->
                    stopPreviewAudio()
                    true
                }
                prepare()
                start()
            }
            previewPlayer = mp
            playingPreviewPathState.value = path
        }.onFailure {
            stopPreviewAudio()
            emitMessage("Can't preview this audio: ${it.message}")
        }
    }

    private fun stopPreviewAudio() {
        runCatching {
            previewPlayer?.stop()
            previewPlayer?.release()
        }
        previewPlayer = null
        playingPreviewPathState.value = null
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    @Composable
    private fun VoiceReadRootHost() {
        val colors = LocalVoiceReadColors.current
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }

        val activeTab by activeTabState.collectAsState()
        val subRoute by subRouteState.collectAsState()
        val appearance by AppearanceSettings.of(this).state.collectAsState()

        val books by appInstance.repository.booksFlow.collectAsState(initial = emptyList())
        val voices by appInstance.repository.voicesFlow.collectAsState(initial = emptyList())
        val recorderState by VoiceRecorderService.state.collectAsState()
        val isFloatingBallActive by FloatingRecorderService.isOverlayRunning.collectAsState()
        val playbackState by appInstance.playbackController.state.collectAsState()
        val modelPacks by appInstance.modelManager.packs.collectAsState()
        val activeTtsEngineId by appInstance.modelManager.activeTtsEngineId.collectAsState()

        val isImporting by isImportingBookState.collectAsState()
        val importStatus by importBookStatusState.collectAsState()
        val isPurifying by isPurifyingState.collectAsState()
        val pendingDraft by pendingDraftState.collectAsState()
        val playingPreviewPath by playingPreviewPathState.collectAsState()
        val pendingBind by pendingBindState.collectAsState()
        val importError by importErrorState.collectAsState()
        val audioCacheRevision by appInstance.audioCache.revision.collectAsState()
        var audioCacheBytes by remember { mutableStateOf(0L) }

        LaunchedEffect(audioCacheRevision, activeTab) {
            audioCacheBytes = kotlinx.coroutines.withContext(Dispatchers.IO) {
                appInstance.audioCache.totalCacheBytes()
            }
        }

        LaunchedEffect(Unit) {
            toastMessageFlow.collectLatest { m ->
                if (m.isNotBlank()) {
                    snackbarHostState.showSnackbar(
                        message = m,
                        duration = if (m.length > 60) {
                            androidx.compose.material3.SnackbarDuration.Long
                        } else {
                            androidx.compose.material3.SnackbarDuration.Short
                        }
                    )
                }
            }
        }

        BackHandler(enabled = subRoute != SubRoute.None || activeTab != MainTab.BOOKSHELF) {
            when (val r = subRoute) {
                is SubRoute.CastMapping -> {
                    subRouteState.value = if (r.returnToReader) SubRoute.Reader(r.bookId) else SubRoute.None
                }
                is SubRoute.Reader -> {
                    subRouteState.value = SubRoute.None
                }
                SubRoute.None -> {
                    activeTabState.value = MainTab.BOOKSHELF
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .themeBackdrop()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            AnimatedContent(
                targetState = subRoute,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "rootRoute",
                modifier = Modifier.fillMaxSize()
            ) { route ->
                when (route) {
                    SubRoute.None -> {
                        MainTabsContainer(
                            activeTab = activeTab,
                            books = books,
                            voices = voices,
                            recorderState = recorderState,
                            isFloatingBallActive = isFloatingBallActive,
                            playbackState = playbackState,
                            modelPacks = modelPacks,
                            activeTtsEngineId = activeTtsEngineId,
                            audioCacheBytes = audioCacheBytes,
                            isImporting = isImporting,
                            importStatus = importStatus,
                            isPurifying = isPurifying,
                            pendingDraft = pendingDraft,
                            playingPreviewPath = playingPreviewPath,
                            pendingBind = pendingBind,
                            onSelectTab = { tab ->
                                activeTabState.value = tab
                                if (tab == MainTab.MODELS) appInstance.modelManager.refreshStatus()
                            },
                            onDismissPendingBind = { pendingBindState.value = null },
                            onImportBook = {
                                bookPickerLauncher.launch(
                                    arrayOf("text/plain", "text/html", "application/epub+zip", "application/octet-stream", "*/*")
                                )
                            },
                            onImportAo3Link = { link -> handleImportAo3Link(link) },
                            onImportPastedText = { title, text -> handleImportPastedText(title, text) },
                            onUpdateFromAo3 = { book, link -> handleUpdateFromAo3(book, link) },
                            importError = importError,
                            onDismissImportError = { importErrorState.value = null },
                            onOpenBook = { book -> subRouteState.value = SubRoute.Reader(book.id) },
                            onOpenCast = { book -> subRouteState.value = SubRoute.CastMapping(book.id, returnToReader = false) },
                            onDeleteBook = { book ->
                                scope.launch {
                                    if (playbackState.bookId == book.id) {
                                        appInstance.playbackController.stopPlaybackOnly()
                                    }
                                    // English fork: a book handed to the PC is taken back from it
                                    appInstance.pcHandoff.cancel(book.id)
                                    appInstance.repository.deleteBook(book)
                                    // English fork: saved audio goes with the book (kept books are never cleaned up automatically)
                                    if (playbackState.isPrecaching && playbackState.precacheBookId == book.id) {
                                        appInstance.playbackController.cancelPrecache()
                                    }
                                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                                        appInstance.audioCache.deleteBookAudio(book.id)
                                        com.voiceread.app.service.PronunciationStore.of(this@MainActivity).deleteBook(book.id)
                                    }
                                    com.voiceread.app.data.Ao3Sources.of(this@MainActivity).forget(book.id)
                                    com.voiceread.app.data.WorkDetailsStore.of(this@MainActivity).remove(book.id)
                                    emitMessage("Removed “${book.title}” from your library")
                                }
                            },
                            onStartInternal = {
                                returnToPrevAppAfterProjection = false
                                requestMicAndRun(PendingPermissionTarget.INTERNAL_RECORD)
                            },
                            onStartMic = { requestMicAndRun(PendingPermissionTarget.MIC_RECORD) },
                            onToggleFloatingBall = { preferInternal -> toggleFloatingBall(preferInternal) },
                            onStopRecord = { stopRecordingNow() },
                            onImportAudio = { audioPickerLauncher.launch(arrayOf("audio/*", "video/*")) },
                            onTogglePreview = { togglePreviewAudio(it) },
                            onSaveDraft = { draft, name, gender, refText, useFullbandRaw ->
                                scope.launch {
                                    stopPreviewAudio()
                                    val chosenWav = if (useFullbandRaw && File(draft.rawWavPath).isFile) {
                                        draft.rawWavPath
                                    } else {
                                        draft.cleanWavPath
                                    }
                                    val altWav = if (chosenWav == draft.rawWavPath) draft.cleanWavPath else draft.rawWavPath
                                    val profile = VoiceProfileEntity(
                                        id = draft.voiceId,
                                        customName = name,
                                        gender = gender,
                                        f0MedianHz = draft.f0MedianHz,
                                        isBuiltIn = false,
                                        isNarratorPreferred = (gender == "NEUTRAL"),
                                        sourceType = draft.sourceType,
                                        dirPath = draft.dirPath,
                                        cleanWavPath = chosenWav,
                                        rawWavPath = altWav,
                                        refText = refText,
                                        durationSec = draft.durationSec
                                    )
                                    appInstance.repository.saveVoiceProfile(profile)
                                    pendingDraftState.value = null

                                    val bind = pendingBindState.value
                                    if (bind != null) {
                                        appInstance.repository.assignVoiceToCharacter(
                                            bind.bookId, bind.characterId, profile.id
                                        )
                                        pendingBindState.value = null
                                        subRouteState.value = SubRoute.CastMapping(bind.bookId, bind.returnToReader)
                                        emitMessage("Saved “$name” and assigned it to “${bind.characterName}”")
                                    } else {
                                        val modeTag = if (useFullbandRaw) "24 kHz original" else "Denoised"
                                        if (draft.sourceType == "DESIGN") {
                                            emitMessage("Voice “$name” saved to your library")
                                        } else {
                                            emitMessage("Voice “$name” ($modeTag) saved to your library")
                                        }
                                    }
                                }
                            },
                            onVoiceDesigned = { wav, gender, suggestedName -> adoptDesignedVoice(wav, gender, suggestedName) },
                            onDiscardDraft = {
                                stopPreviewAudio()
                                pendingDraftState.value?.let { File(it.dirPath).deleteRecursively() }
                                pendingDraftState.value = null
                            },
                            onEditVoiceMeta = { id, name, gender, refText ->
                                scope.launch {
                                    appInstance.repository.updateVoiceMeta(id, name, gender, refText)
                                    emitMessage("Updated voice “$name”")
                                }
                            },
                            onDeleteVoice = { voice ->
                                scope.launch {
                                    if (playingPreviewPathState.value == voice.cleanWavPath) stopPreviewAudio()
                                    appInstance.repository.deleteVoiceProfile(voice)
                                    emitMessage("Deleted voice “${voice.customName}”")
                                }
                            },
                            onToggleMirror = { appInstance.modelManager.setUseMirror(it) },
                            onSelectTtsEngine = { packId ->
                                appInstance.modelManager.selectActiveTtsEngine(packId)
                                appInstance.playbackController.releaseTtsMemoryNow()
                                val label = com.voiceread.app.service.ModelDownloadManager.displayNameForEngine(packId)
                                emitMessage("Switched to $label. Applies the next time you press play.")
                            },
                            onDownloadPack = { packId ->
                                scope.launch { appInstance.modelManager.downloadPack(packId) }
                            },
                            onImportLocalPack = { packId ->
                                if (packId == com.voiceread.app.service.ModelDownloadManager.PACK_TTS_CUSTOM_VITS) {
                                    customModelZipLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                }
                            },
                            onDeletePack = { packId ->
                                appInstance.modelManager.deletePack(packId)
                                emitMessage("Model files deleted")
                            },
                            onReleaseTtsMemory = {
                                appInstance.playbackController.releaseTtsMemoryNow()
                                emitMessage("Speech engine stopped and its memory released")
                            },
                            onClearAudioCache = {
                                scope.launch(Dispatchers.IO) {
                                    appInstance.audioCache.clearAllCache()
                                }
                                emitMessage("Chapter audio cache cleared")
                            },
                            onOpenPlayingReader = { bid -> subRouteState.value = SubRoute.Reader(bid) },
                            onToggleMiniPause = {
                                if (playbackState.isPlaying) {
                                    appInstance.playbackController.stopPlaybackOnly()
                                } else {
                                    playbackState.bookId?.let { bid -> subRouteState.value = SubRoute.Reader(bid) }
                                }
                            }
                        )
                    }

                    is SubRoute.Reader -> {
                        ReaderRouteHost(
                            bookId = route.bookId,
                            voices = voices,
                            playbackState = playbackState,
                            modelPacks = modelPacks,
                            activeTtsEngineId = activeTtsEngineId,
                            appearance = appearance,
                            onBack = { subRouteState.value = SubRoute.None },
                            onOpenCast = { subRouteState.value = SubRoute.CastMapping(route.bookId, returnToReader = true) },
                            onSelectTtsEngine = { packId ->
                                appInstance.modelManager.selectActiveTtsEngine(packId)
                                appInstance.playbackController.releaseTtsMemoryNow()
                                val label = com.voiceread.app.service.ModelDownloadManager.displayNameForEngine(packId)
                                emitMessage("Switched to $label")
                            },
                            onChangeAppearance = { AppearanceSettings.of(this@MainActivity).set(it) },
                            onChangeLang = { appInstance.playbackController.setLanguageOverride(it) },
                            onChangeSpeed = { spd ->
                                appInstance.playbackController.setPlaybackSpeed(spd)
                                emitMessage("Reading speed set to ${spd}x")
                            },
                            onChangeDspPreset = { presetId ->
                                appInstance.playbackController.setDspPreset(presetId)
                                val label = com.voiceread.tts.DspPreset.fromId(presetId).displayName
                                emitMessage("Sound profile set to “$label”")
                            },
                            onChangeCustomVoiceMode = { mode ->
                                appInstance.playbackController.setCustomVoiceMode(mode)
                                val label = when (mode) {
                                    0 -> "Built-in female voice 1 (Chinese)"
                                    1 -> "Built-in female voice 2 (Chinese)"
                                    else -> "Per-character casting"
                                }
                                emitMessage("Voice mode: $label")
                            }
                        )
                    }

                    is SubRoute.CastMapping -> {
                        CastMappingRouteHost(
                            bookId = route.bookId,
                            returnToReader = route.returnToReader,
                            voices = voices,
                            playingPreviewPath = playingPreviewPath,
                            onBack = {
                                stopPreviewAudio()
                                subRouteState.value = if (route.returnToReader) {
                                    SubRoute.Reader(route.bookId)
                                } else SubRoute.None
                            },
                            onTogglePreview = { togglePreviewAudio(it) },
                            onGoRecordNewVoice = { charId, charName ->
                                stopPreviewAudio()
                                pendingBindState.value = PendingCharacterBind(
                                    bookId = route.bookId,
                                    characterId = charId,
                                    characterName = charName,
                                    returnToReader = route.returnToReader
                                )
                                subRouteState.value = SubRoute.None
                                activeTabState.value = MainTab.STUDIO
                            },
                            onStartReading = {
                                stopPreviewAudio()
                                subRouteState.value = SubRoute.Reader(route.bookId)
                            }
                        )
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp)
            )
        }
    }

    @Composable
    private fun MainTabsContainer(
        activeTab: MainTab,
        books: List<BookEntity>,
        voices: List<VoiceProfileEntity>,
        recorderState: com.voiceread.app.service.RecorderUiState,
        isFloatingBallActive: Boolean,
        playbackState: com.voiceread.app.service.PlaybackUiState,
        modelPacks: List<com.voiceread.app.service.ModelPackUiState>,
        activeTtsEngineId: String,
        audioCacheBytes: Long,
        isImporting: Boolean,
        importStatus: String,
        isPurifying: Boolean,
        pendingDraft: PendingPurifiedDraft?,
        playingPreviewPath: String?,
        pendingBind: PendingCharacterBind?,
        onSelectTab: (MainTab) -> Unit,
        onDismissPendingBind: () -> Unit,
        onImportBook: () -> Unit,
        onImportAo3Link: (String) -> Unit,
        onImportPastedText: (String, String) -> Unit,
        onUpdateFromAo3: (BookEntity, String?) -> Unit,
        importError: String?,
        onDismissImportError: () -> Unit,
        onOpenBook: (BookEntity) -> Unit,
        onOpenCast: (BookEntity) -> Unit,
        onDeleteBook: (BookEntity) -> Unit,
        onStartInternal: () -> Unit,
        onStartMic: () -> Unit,
        onToggleFloatingBall: (Boolean) -> Unit,
        onStopRecord: () -> Unit,
        onImportAudio: () -> Unit,
        onTogglePreview: (String) -> Unit,
        onSaveDraft: (PendingPurifiedDraft, String, String, String, Boolean) -> Unit,
        onDiscardDraft: () -> Unit,
        onVoiceDesigned: (ByteArray, String, String) -> Unit,
        onEditVoiceMeta: (String, String, String, String) -> Unit,
        onDeleteVoice: (VoiceProfileEntity) -> Unit,
        onToggleMirror: (Boolean) -> Unit,
        onSelectTtsEngine: (String) -> Unit,
        onDownloadPack: (String) -> Unit,
        onImportLocalPack: (String) -> Unit,
        onDeletePack: (String) -> Unit,
        onReleaseTtsMemory: () -> Unit,
        onClearAudioCache: () -> Unit,
        onOpenPlayingReader: (String) -> Unit,
        onToggleMiniPause: () -> Unit
    ) {
        val colors = LocalVoiceReadColors.current

        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 当从「角色配音台」跳过来现场录声时，顶部展示清晰的自动绑定提醒条
                AnimatedVisibility(visible = pendingBind != null && activeTab == MainTab.STUDIO) {
                    pendingBind?.let { pb ->
                        Surface(
                            color = colors.accentSoft,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "After you save, this voice will be assigned to “${pb.characterName}”",
                                    color = colors.accent,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = onDismissPendingBind, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Rounded.Close, "Cancel auto-assign", tint = colors.accent, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "mainTab",
                    modifier = Modifier.weight(1f)
                ) { tab ->
                    when (tab) {
                        MainTab.BOOKSHELF -> BookshelfScreen(
                            books = books,
                            isImporting = isImporting,
                            importStatus = importStatus,
                            onImportBookClick = onImportBook,
                            appearance = AppearanceSettings.of(this@MainActivity).state.collectAsState().value,
                            onChangeAppearance = { AppearanceSettings.of(this@MainActivity).set(it) },
                            onImportAo3Link = onImportAo3Link,
                            onImportPastedText = onImportPastedText,
                            onUpdateFromAo3 = onUpdateFromAo3,
                            importError = importError,
                            onDismissImportError = onDismissImportError,
                            onOpenBook = onOpenBook,
                            onOpenCast = onOpenCast,
                            onDeleteBook = onDeleteBook
                        )
                        MainTab.STUDIO -> VoiceStudioScreen(
                            voices = voices,
                            builtInVoices = if (appInstance.modelManager.isBertCustomVitsReady()) {
                                com.voiceread.app.service.TtsPlaybackController.builtInBertVoices()
                            } else emptyList(),
                            recorderState = recorderState,
                            isFloatingBallActive = isFloatingBallActive,
                            defaultFullbandRaw = VoiceRecorderService.isDefaultFullband(this@MainActivity),
                            isPurifying = isPurifying,
                            pendingDraft = pendingDraft,
                            playingPreviewPath = playingPreviewPath,
                            onStartInternalRecord = onStartInternal,
                            onStartMicRecord = onStartMic,
                            onToggleFloatingBall = onToggleFloatingBall,
                            onStopRecord = onStopRecord,
                            onImportAudioFile = onImportAudio,
                            onTogglePreviewAudio = onTogglePreview,
                            onSaveDraftVoice = onSaveDraft,
                            onDiscardDraft = onDiscardDraft,
                            onVoiceDesigned = onVoiceDesigned,
                            onEditVoiceMeta = onEditVoiceMeta,
                            onDeleteVoice = onDeleteVoice
                        )
                        MainTab.MODELS -> ModelHubScreen(
                            packs = modelPacks,
                            activeTtsEngineId = activeTtsEngineId,
                            ttsProcessAlive = playbackState.ttsProcessAlive,
                            audioCacheBytes = audioCacheBytes,
                            onToggleMirror = onToggleMirror,
                            onSelectTtsEngine = onSelectTtsEngine,
                            onDownloadPack = onDownloadPack,
                            onImportLocalPack = onImportLocalPack,
                            onDeletePack = onDeletePack,
                            onReleaseTtsMemory = onReleaseTtsMemory,
                            onClearAudioCache = onClearAudioCache
                        )
                    }
                }
            }

            // 底部极简暖色磨砂三标签导航胶囊（播放状态已移至手机最顶行摄像头同排，零遮挡页面操作）
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                FloatingPillNavBar(
                    activeTab = activeTab,
                    onSelect = onSelectTab
                )
            }
        }
    }

    @Composable
    private fun ReaderRouteHost(
        bookId: String,
        voices: List<VoiceProfileEntity>,
        playbackState: com.voiceread.app.service.PlaybackUiState,
        modelPacks: List<com.voiceread.app.service.ModelPackUiState>,
        activeTtsEngineId: String,
        appearance: Appearance,
        onBack: () -> Unit,
        onOpenCast: () -> Unit,
        onSelectTtsEngine: (String) -> Unit,
        onChangeAppearance: (Appearance) -> Unit,
        onChangeLang: (String) -> Unit,
        onChangeSpeed: (Float) -> Unit,
        onChangeDspPreset: (String) -> Unit,
        onChangeCustomVoiceMode: (Int) -> Unit
    ) {
        val scope = rememberCoroutineScope()
        val bookFlow = remember(bookId) { appInstance.repository.observeBook(bookId) }
        val charsFlow = remember(bookId) { appInstance.repository.observeCharacters(bookId) }

        val book by bookFlow.collectAsState(initial = null)
        val characters by charsFlow.collectAsState(initial = emptyList())
        val audioCacheRevision by appInstance.audioCache.revision.collectAsState()
        // English fork: a changed pronunciation fix changes which lines count as cached
        val pronunciationRevision by remember { com.voiceread.app.service.PronunciationStore.of(this@MainActivity) }.revision.collectAsState()

        var chapters by remember(bookId) { mutableStateOf<List<BookChapterEntity>>(emptyList()) }
        var currentChapterIdx by remember(bookId) { mutableIntStateOf(-1) }
        var scriptLines by remember(bookId) { mutableStateOf<List<ScriptLine>>(emptyList()) }
        // English fork: the chapter [scriptLines] belong to, and the place (chapter, line) the book was left at
        var linesChapterIdx by remember(bookId) { mutableIntStateOf(-1) }
        var leftAt by remember(bookId) { mutableStateOf<Pair<Int, Int>?>(null) }
        var scriptReloadToken by remember { mutableIntStateOf(0) }
        var chapterCachedCount by remember(bookId) { mutableIntStateOf(0) }
        // English fork: how much audio is saved for this book (whole-book caching)
        var bookAudioBytes by remember(bookId) { mutableStateOf(0L) }
        var bookAudioToken by remember { mutableIntStateOf(0) }
        // English fork: the book handed to the PC, if it was: looked at once when the book is opened,
        // which also collects whatever the PC has finished since
        val pcJobs by appInstance.pcHandoff.jobs.collectAsState()
        val pcJob = pcJobs[bookId]
        LaunchedEffect(bookId) { appInstance.pcHandoff.collect(bookId) }
        LaunchedEffect(bookId, pcJob?.collected, pcJob?.exists) { bookAudioToken++ }

        val companionState by com.voiceread.app.service.CompanionSettings.of(appInstance).state.collectAsState()

        val downloadedEngines = remember(modelPacks) {
            modelPacks
                .filter { it.category == com.voiceread.app.service.ModelPackCategory.TTS_CORE && it.isDownloaded }
                .map { it.id to com.voiceread.app.service.ModelDownloadManager.shortLabelForEngine(it.id) }
        }

        LaunchedEffect(bookId) {
            chapters = appInstance.repository.getChapters(bookId)
            // 打开书即静默预热本地 TTS 引擎，大幅缩短首次点击播放的等待时间
            appInstance.playbackController.prewarmEngine()
        }

        LaunchedEffect(book?.id) {
            val b = book
            if (b != null && currentChapterIdx < 0) {
                currentChapterIdx = b.lastChapterIndex.coerceIn(0, (b.totalChapters - 1).coerceAtLeast(0))
                if (currentChapterIdx == b.lastChapterIndex) leftAt = currentChapterIdx to b.lastLineOrder
            }
        }

        // English fork: the player goes on to the next chapter by itself (and changes chapter for
        // the buttons on headphones); the page follows it
        LaunchedEffect(playbackState.bookId, playbackState.chapterIndex, playbackState.isPlaying) {
            if (playbackState.bookId == bookId && playbackState.isPlaying && currentChapterIdx >= 0 &&
                playbackState.chapterIndex != currentChapterIdx
            ) {
                leftAt = null
                currentChapterIdx = playbackState.chapterIndex
            }
        }

        val activeChapterIdx = currentChapterIdx.coerceAtLeast(0)

        LaunchedEffect(book?.id, book?.castTopX, activeChapterIdx, scriptReloadToken, characters.size) {
            val b = book ?: return@LaunchedEffect
            val loaded = appInstance.repository.loadChapterScript(b, activeChapterIdx)
            scriptLines = loaded
            linesChapterIdx = activeChapterIdx
        }

        LaunchedEffect(
            book?.id,
            activeChapterIdx,
            scriptLines,
            characters,
            voices,
            activeTtsEngineId,
            playbackState.languageOverride,
            playbackState.playbackSpeed,
            audioCacheRevision,
            pronunciationRevision
        ) {
            val b = book ?: return@LaunchedEffect
            if (scriptLines.isEmpty()) {
                chapterCachedCount = 0
                return@LaunchedEffect
            }
            chapterCachedCount = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val keys = appInstance.playbackController.buildChapterCacheKeys(
                    bookId = b.id,
                    chapterIndex = activeChapterIdx,
                    scriptLines = scriptLines,
                    characters = characters,
                    voices = voices
                )
                appInstance.audioCache.countCached(keys)
            }
        }

        // recounted when caching starts, stops or finishes a chapter, not on every saved line
        LaunchedEffect(bookId, playbackState.isPrecaching, playbackState.precacheChaptersDone, bookAudioToken) {
            bookAudioBytes = kotlinx.coroutines.withContext(Dispatchers.IO) { appInstance.audioCache.bookBytes(bookId) }
        }

        fun launchPlaybackForChapter(targetBook: BookEntity, chIdx: Int, startOrder: Int) {
            scope.launch {
                val lines = if (chIdx == activeChapterIdx && scriptLines.isNotEmpty()) {
                    scriptLines
                } else {
                    appInstance.repository.loadChapterScript(targetBook, chIdx)
                }
                val chTitle = chapters.getOrNull(chIdx)?.title ?: "Chapter ${chIdx + 1}"
                appInstance.playbackController.startChapterPlayback(
                    bookId = targetBook.id,
                    bookTitle = targetBook.title,
                    chapterIndex = chIdx,
                    chapterTitle = chTitle,
                    scriptLines = lines,
                    startFromOrder = startOrder,
                    characters = characters,
                    voices = voices
                )
            }
        }

        val currentBook = book ?: return

        // English fork: about how long the book is to listen to, and how much is left from here.
        // The chapter lengths are read once per book; the place is the line being heard, or else
        // the line the reader last stopped at.
        var chapterLengths by remember(bookId) { mutableStateOf<List<Int>>(emptyList()) }
        LaunchedEffect(bookId, chapters.size) {
            if (chapters.isNotEmpty()) chapterLengths = appInstance.repository.chapterLengths(currentBook)
        }
        val speechRate by com.voiceread.app.service.SpeechRate.rate.collectAsState()
        val lineNow = when {
            playbackState.bookId == currentBook.id && playbackState.chapterIndex == activeChapterIdx && playbackState.currentLineOrder >= 0 ->
                playbackState.currentLineOrder
            currentBook.lastChapterIndex == activeChapterIdx -> currentBook.lastLineOrder
            else -> 0
        }
        val listening = remember(chapterLengths, activeChapterIdx, lineNow, scriptLines, linesChapterIdx, speechRate, playbackState.playbackSpeed) {
            val into = if (linesChapterIdx == activeChapterIdx) scriptLines.filter { it.lineOrder < lineNow }.sumOf { it.text.length + 1 } else 0
            com.voiceread.book.ListeningTime.estimate(chapterLengths, activeChapterIdx, into, speechRate, playbackState.playbackSpeed)
        }
        val chapterSeconds = remember(chapterLengths, speechRate, playbackState.playbackSpeed) {
            chapterLengths.map { com.voiceread.book.ListeningTime.seconds(it.toLong(), speechRate, playbackState.playbackSpeed) }
        }

        ReaderScreen(
            book = currentBook,
            chapters = chapters,
            currentChapterIndex = activeChapterIdx,
            scriptLines = scriptLines,
            characters = characters,
            playback = playbackState,
            appearance = appearance,
            chapterCachedCount = chapterCachedCount,
            activeTtsEngineId = if (companionState.isUsable) {
                com.voiceread.app.service.ModelDownloadManager.PACK_TTS_PC
            } else {
                activeTtsEngineId
            },
            downloadedEngines = downloadedEngines,
            onBack = onBack,
            onSelectChapter = { idx ->
                leftAt = null
                currentChapterIdx = idx
                scope.launch { appInstance.repository.updateProgress(currentBook.id, idx, 0) }
                if (playbackState.isPlaying && playbackState.bookId == currentBook.id) {
                    launchPlaybackForChapter(currentBook, idx, 0)
                }
            },
            onOpenCastMapping = onOpenCast,
            onPlayFromLine = { lineOrder ->
                launchPlaybackForChapter(currentBook, activeChapterIdx, lineOrder)
            },
            onTogglePlayPause = {
                if (playbackState.isPlaying) {
                    appInstance.playbackController.stopPlaybackOnly()
                } else {
                    // the line last heard, if it was heard in this chapter of this book
                    val heardHere = playbackState.bookId == currentBook.id && playbackState.chapterIndex == activeChapterIdx
                    val resumeFrom = playbackState.currentLineOrder.takeIf { heardHere && it >= 0 }
                        ?: leftAt?.takeIf { it.first == activeChapterIdx }?.second ?: 0
                    launchPlaybackForChapter(currentBook, activeChapterIdx, resumeFrom)
                }
            },
            onTogglePrecacheChapter = {
                val isPrecachingThis = playbackState.isPrecaching &&
                    playbackState.precacheBookId == currentBook.id &&
                    playbackState.precacheChapterIndex == activeChapterIdx
                if (isPrecachingThis) {
                    appInstance.playbackController.cancelPrecache()
                } else {
                    appInstance.playbackController.startChapterPrecache(
                        bookId = currentBook.id,
                        bookTitle = currentBook.title,
                        chapterIndex = activeChapterIdx,
                        scriptLines = scriptLines,
                        characters = characters,
                        voices = voices
                    )
                }
            },
            onOpenBook = { nextBookId -> subRouteState.value = SubRoute.Reader(nextBookId) },
            linesChapterIndex = linesChapterIdx,
            openAtLine = leftAt?.takeIf { it.first == activeChapterIdx }?.second ?: -1,
            onSetSleepTimer = { minutes -> appInstance.playbackController.setSleepTimer(minutes) },
            onChangeExpression = { level -> appInstance.playbackController.setExpression(level) },
            onReadTo = { lineOrder ->
                scope.launch { appInstance.repository.updateProgress(currentBook.id, activeChapterIdx, lineOrder) }
            },
            bookAudioBytes = bookAudioBytes,
            onToggleBookCache = {
                val cachingThisBook = playbackState.isPrecaching && playbackState.precacheWholeBook &&
                    playbackState.precacheBookId == currentBook.id
                if (cachingThisBook) {
                    appInstance.playbackController.cancelPrecache()
                } else {
                    appInstance.playbackController.startBookPrecache(
                        bookId = currentBook.id,
                        bookTitle = currentBook.title,
                        chapterCount = chapters.size,
                        startChapter = activeChapterIdx,
                        characters = characters,
                        voices = voices,
                        loadChapterLines = { idx -> appInstance.repository.loadChapterScript(currentBook, idx) }
                    )
                }
            },
            onDeleteBookAudio = {
                if (playbackState.isPrecaching && playbackState.precacheBookId == currentBook.id) {
                    appInstance.playbackController.cancelPrecache()
                }
                scope.launch {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { appInstance.audioCache.deleteBookAudio(currentBook.id) }
                    bookAudioToken++
                    emitMessage("Deleted the saved audio for this book")
                }
            },
            listening = listening,
            chapterSeconds = chapterSeconds,
            pcJob = pcJob,
            onHandBookToPc = {
                appInstance.pcHandoff.handOver(
                    bookId = currentBook.id,
                    title = currentBook.title,
                    chapterCount = chapters.size,
                    characters = characters,
                    voices = voices,
                    loadChapterLines = { idx -> appInstance.repository.loadChapterScript(currentBook, idx) }
                )
            },
            onCollectFromPc = { appInstance.pcHandoff.collect(currentBook.id) },
            onResumePcJob = { appInstance.pcHandoff.resume(currentBook.id) },
            onCancelPcJob = { appInstance.pcHandoff.cancel(currentBook.id) },
            onSelectTtsEngine = onSelectTtsEngine,
            onOverrideLineSpeaker = { lineOrder, charId ->
                scope.launch {
                    appInstance.repository.overrideLineSpeaker(currentBook.id, activeChapterIdx, lineOrder, charId)
                    scriptReloadToken++
                    emitMessage("Speaker updated for this line")
                }
            },
            onChangeAppearance = onChangeAppearance,
            onChangeLangOverride = onChangeLang,
            onChangeSpeed = onChangeSpeed,
            onChangeDspPreset = onChangeDspPreset,
            onChangeCustomVoiceMode = onChangeCustomVoiceMode
        )
    }

    @Composable
    private fun CastMappingRouteHost(
        bookId: String,
        returnToReader: Boolean,
        voices: List<VoiceProfileEntity>,
        playingPreviewPath: String?,
        onBack: () -> Unit,
        onTogglePreview: (String) -> Unit,
        onGoRecordNewVoice: (characterId: String, characterName: String) -> Unit,
        onStartReading: () -> Unit
    ) {
        val scope = rememberCoroutineScope()
        val bookFlow = remember(bookId) { appInstance.repository.observeBook(bookId) }
        val charsFlow = remember(bookId) { appInstance.repository.observeCharacters(bookId) }

        val book by bookFlow.collectAsState(initial = null)
        val characters by charsFlow.collectAsState(initial = emptyList())
        val currentBook = book ?: return

        // English fork: the PC director for this book
        val companionState by remember { com.voiceread.app.service.CompanionSettings.of(this@MainActivity).state }.collectAsState()
        val selectedPc = companionState.current?.takeIf { it.address.isNotBlank() }
        val directorJob by appInstance.directorRunner.state.collectAsState()
        val directorChanges by remember { com.voiceread.app.data.DirectorStore.of(this@MainActivity).changes }.collectAsState()
        val directorChaptersDone = remember(bookId, directorChanges, directorJob.running) { appInstance.repository.directorChaptersDone(bookId) }
        val directorPanel = com.voiceread.app.ui.screens.DirectorPanel(
            pcName = selectedPc?.let { it.name.ifBlank { it.address } },
            running = directorJob.running && directorJob.bookId == bookId,
            busyElsewhere = directorJob.running && directorJob.bookId != bookId,
            chapter = directorJob.chapter,
            total = directorJob.total,
            chaptersDone = directorChaptersDone.coerceAtMost(currentBook.totalChapters),
            chaptersTotal = currentBook.totalChapters,
            message = if (directorJob.bookId == bookId && !directorJob.running) directorJob.message else "",
            failed = directorJob.bookId == bookId && directorJob.failed,
            progress = if (directorJob.bookId == bookId) directorJob.progressLine() else ""
        )
        // English fork: voices from the book
        val directorStore = remember { com.voiceread.app.data.DirectorStore.of(this@MainActivity) }
        val casting = remember(bookId, directorChanges) { directorStore.loadCasting(bookId) }
        val effectiveVoices = remember(voices) {
            if (appInstance.modelManager.isBertCustomVitsReady()) {
                val builtIns = com.voiceread.app.service.TtsPlaybackController.builtInBertVoices()
                val existingIds = voices.map { it.id }.toSet()
                builtIns.filter { it.id !in existingIds } + voices
            } else {
                voices
            }
        }

        CastMappingScreen(
            book = currentBook,
            characters = characters,
            voices = effectiveVoices,
            director = directorPanel,
            playingPreviewPath = playingPreviewPath,
            onBack = onBack,
            onTopXChanged = { topX ->
                scope.launch { appInstance.repository.updateBookTopX(currentBook.id, topX) }
            },
            onModeChanged = { mode ->
                scope.launch {
                    appInstance.repository.updateCastMode(currentBook.id, mode)
                    if (mode == "FAST_ZERO_MODEL") emitMessage("Speakers now come from the fast scan on the phone")
                }
            },
            onRunDirector = { redo ->
                val target = selectedPc
                if (target == null) {
                    emitMessage("Add your PC under Models → PC companion first")
                } else {
                    appInstance.directorRunner.start(currentBook.id, target, redo)
                }
            },
            onStopDirector = { appInstance.directorRunner.stop() },
            onAutoAssignClick = {
                scope.launch {
                    if (effectiveVoices.isEmpty()) {
                        emitMessage("No voices yet. Record one on the Voices tab first.")
                    } else {
                        appInstance.repository.autoAssignCastVoices(currentBook.id, currentBook.castTopX)
                        emitMessage("Voices auto-assigned to the top ${currentBook.castTopX} roles")
                    }
                }
            },
            onAssignVoice = { charId, voiceId ->
                scope.launch { appInstance.repository.assignVoiceToCharacter(currentBook.id, charId, voiceId) }
            },
            onToggleCharacterGender = { charId, currentGender ->
                scope.launch { appInstance.repository.toggleCharacterGender(currentBook.id, charId, currentGender) }
            },
            onTogglePreviewVoice = onTogglePreview,
            onGoRecordNewVoice = { charId ->
                val charName = characters.firstOrNull { it.characterId == charId }?.canonicalName ?: "Character"
                onGoRecordNewVoice(charId, charName)
            },
            onStartMultiVoiceReading = onStartReading,
            casting = casting,
            defaultAccent = directorStore.defaultAccent,
            onMakeVoices = { skip, accent ->
                val target = selectedPc
                if (target == null) {
                    emitMessage("Add your PC under Models → PC companion first")
                } else {
                    directorStore.defaultAccent = accent
                    appInstance.directorRunner.start(
                        currentBook.id, target, redo = false,
                        voices = com.voiceread.app.service.VoicePlan(skip, accent)
                    )
                }
            },
            onRecastVoice = { charId, words ->
                val target = selectedPc
                if (target == null) {
                    emitMessage("Add your PC under Models → PC companion first")
                } else {
                    appInstance.directorRunner.recast(currentBook.id, target, charId, words, directorStore.defaultAccent)
                }
            }
        )
    }

    @Composable
    private fun FloatingPillNavBar(
        activeTab: MainTab,
        onSelect: (MainTab) -> Unit
    ) {
        val colors = LocalVoiceReadColors.current
        val haptics = LocalHapticFeedback.current
        val tabs = MainTab.entries
        val activeIndex = tabs.indexOf(activeTab).coerceAtLeast(0)

        var pillWidthPx by remember { mutableIntStateOf(0) }
        var dragTotalX by remember { mutableStateOf(0f) }
        var dragChangedTab by remember { mutableStateOf(false) }

        Surface(
            shape = themeShape(30.dp),
            color = colors.chromeSurface.copy(alpha = 0.96f),
            border = themeBorder(0.8.dp),
            shadowElevation = 6.dp,
            modifier = Modifier
                .width(304.dp)
                .height(54.dp)
                .onSizeChanged { pillWidthPx = it.width }
                .pointerInput(activeTab) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragTotalX = 0f
                            dragChangedTab = false
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragTotalX += dragAmount
                            if (pillWidthPx > 0) {
                                val x = change.position.x.coerceIn(0f, pillWidthPx - 1f)
                                val hoveredIdx = ((x / pillWidthPx) * tabs.size).toInt().coerceIn(0, tabs.lastIndex)
                                val targetTab = tabs[hoveredIdx]
                                if (targetTab != activeTab) {
                                    dragChangedTab = true
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(targetTab)
                                }
                            }
                        },
                        onDragEnd = {
                            if (!dragChangedTab && kotlin.math.abs(dragTotalX) > 32f) {
                                val nextIdx = if (dragTotalX > 0f) {
                                    (activeIndex + 1).coerceAtMost(tabs.lastIndex)
                                } else {
                                    (activeIndex - 1).coerceAtLeast(0)
                                }
                                if (nextIdx != activeIndex) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(tabs[nextIdx])
                                }
                            }
                        }
                    )
                }
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .themeGloss()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                val slotWidth = maxWidth / tabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = slotWidth * activeIndex,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "pillNavOffset"
                )

                // 丝滑跟手滑动指示胶囊
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(slotWidth)
                        .fillMaxHeight()
                        .background(colors.accentSoft, themeShape(22.dp))
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEach { tab ->
                        val selected = tab == activeTab
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (!selected) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelect(tab)
                                    }
                                },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = if (selected) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = tab.label,
                                color = if (selected) colors.accent else colors.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 将本地 ResultReceiver 子类转为可跨进程 (:main -> :purify) 传递的框架层 Binder Proxy，
 * 避免远端进程反序列化自定义匿名子类时抛出 BadParcelableException。
 */
private fun ResultReceiver.toIpcReceiver(): ResultReceiver {
    val parcel = Parcel.obtain()
    return try {
        this.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        ResultReceiver.CREATOR.createFromParcel(parcel)
    } finally {
        parcel.recycle()
    }
}
