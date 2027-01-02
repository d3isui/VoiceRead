package com.voiceread.app.ui.screens

import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.voiceread.app.ui.ReadingPlace
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.data.BookChapterEntity
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.BookEntity
import com.voiceread.app.data.WorkDetailsStore
import com.voiceread.app.service.Appearance
import com.voiceread.app.service.ModelDownloadManager
import com.voiceread.app.service.PlaybackUiState
import com.voiceread.app.service.PronunciationStore
import com.voiceread.app.service.TtsPlaybackController
import com.voiceread.app.ui.components.AppearanceRow
import com.voiceread.app.ui.components.AppearanceSheet
import com.voiceread.app.ui.components.DarkModePicker
import com.voiceread.app.ui.components.FluidWaveformBars
import com.voiceread.app.ui.theme.LocalAppTheme
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.displaySize
import com.voiceread.app.ui.theme.readableOn
import com.voiceread.app.ui.theme.themeBorder
import com.voiceread.app.ui.theme.themeGloss
import com.voiceread.app.ui.theme.themeShape
import com.voiceread.app.ui.theme.themeStyle
import com.voiceread.book.PronunciationRule
import com.voiceread.book.PronunciationRules
import com.voiceread.book.SeriesShelf
import com.voiceread.cast.ScriptLine
import com.voiceread.tts.DspPreset

/**
 * 纯原生 Jetpack Compose 双态阅读器（零 WebView · 60/120fps 丝滑）：
 *  - 纸质伴读态：大留白纸感排印 + 柔和当前句胶囊高亮 + 左侧角色色条 + 点击任意句弹「从此句听 | 换说话人」
 *  - 沉浸剧场态：深邃氛围视图 + 顶部出场角色头像呼吸光环 + 居中聚焦大字台词流
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    book: BookEntity,
    chapters: List<BookChapterEntity>,
    currentChapterIndex: Int,
    scriptLines: List<ScriptLine>,
    characters: List<BookCharacterEntity>,
    playback: PlaybackUiState,
    appearance: Appearance,
    chapterCachedCount: Int,
    activeTtsEngineId: String,
    downloadedEngines: List<Pair<String, String>>,
    onBack: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onOpenCastMapping: () -> Unit,
    onPlayFromLine: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onTogglePrecacheChapter: () -> Unit,
    onSelectTtsEngine: (String) -> Unit,
    onOverrideLineSpeaker: (lineOrder: Int, characterId: String) -> Unit,
    onChangeAppearance: (Appearance) -> Unit,
    onChangeLangOverride: (String) -> Unit,
    onChangeSpeed: (Float) -> Unit = {},
    onChangeDspPreset: (String) -> Unit = {},
    onChangeCustomVoiceMode: (Int) -> Unit = {},
    initialTheaterMode: Boolean = false,
    // English fork: whole-book caching for offline listening
    bookAudioBytes: Long = 0L,
    onToggleBookCache: () -> Unit = {},
    onDeleteBookAudio: () -> Unit = {},
    // English fork: about how long the book is to listen to and how much is left, and each chapter's share (seconds)
    listening: com.voiceread.book.ListeningTime.Estimate? = null,
    chapterSeconds: List<Long> = emptyList(),
    // English fork: the book handed to the PC to make by itself (see PcBookHandoff)
    pcJob: com.voiceread.app.service.PcJobUi? = null,
    onHandBookToPc: () -> Unit = {},
    onCollectFromPc: () -> Unit = {},
    onResumePcJob: () -> Unit = {},
    onCancelPcJob: () -> Unit = {},
    // English fork: opens another book of the library (the next part of a series)
    onOpenBook: (bookId: String) -> Unit = {},
    // English fork: the reader's place. Which chapter [scriptLines] belong to (they arrive a moment
    // after the chapter changes), the line saved for this chapter (-1: none), and a call for when
    // the reader scrolls to another line by hand.
    linesChapterIndex: Int = currentChapterIndex,
    openAtLine: Int = -1,
    onReadTo: (lineOrder: Int) -> Unit = {},
    // English fork: sleep timer. Minutes, 0 for off, TtsPlaybackController.SLEEP_AT_CHAPTER_END for the end of the chapter.
    onSetSleepTimer: (minutes: Int) -> Unit = {},
    // English fork: how much feeling the voices read with, 0 to 100 (com.voiceread.book.Expression)
    onChangeExpression: (level: Int) -> Unit = {},
    // for drawing the settings sheet in tests
    initialTuneSheet: Boolean = false,
    /** For drawing the contents sheet in tests. */
    initialTocSheet: Boolean = false
) {
    val colors = LocalVoiceReadColors.current
    val style = themeStyle
    val haptics = LocalHapticFeedback.current
    val charColorMap = remember(characters) { characters.associate { it.characterId to Color(it.colorHex) } }

    var theaterMode by remember { mutableStateOf(initialTheaterMode) }
    // the bars around the story: the theater view is dark in every theme
    val page = if (theaterMode) LocalAppTheme.current.theater else colors
    var showTocSheet by remember { mutableStateOf(initialTocSheet) }
    var showTuneSheet by remember { mutableStateOf(initialTuneSheet) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var selectedLineForAction by remember { mutableStateOf<ScriptLine?>(null) }
    var pickingSpeakerForLine by remember { mutableStateOf<ScriptLine?>(null) }
    // English fork: pronunciation fixes sheet. null = closed, otherwise the line it was opened from ("" for none)
    var pronunciationFromLine by remember { mutableStateOf<String?>(null) }
    // English fork: the chosen text size is kept between visits (it used to go back to 18 every
    // time a book was opened), and the book's text follows the phone's text size in full
    val readerContext = LocalContext.current
    val readerPrefs = remember { readerContext.getSharedPreferences("reader_view", android.content.Context.MODE_PRIVATE) }
    var fontSizeSp by remember { mutableFloatStateOf(readerPrefs.getFloat("text_size_sp", 18f).coerceIn(14f, 26f)) }
    LaunchedEffect(fontSizeSp) { readerPrefs.edit().putFloat("text_size_sp", fontSizeSp).apply() }
    val readingScale = com.voiceread.app.ui.theme.LocalReadingScale.current

    val listState = rememberLazyListState()
    val isCurrentBookPlaying = playback.bookId == book.id && playback.chapterIndex == currentChapterIndex

    // English fork: the reader's place in this chapter. It starts at the saved line, follows the
    // line being read aloud, and moves when the reader scrolls by hand. Play begins there.
    var placeOrder by remember(book.id, currentChapterIndex) { mutableIntStateOf(-1) }
    var placed by remember(book.id, currentChapterIndex) { mutableStateOf(false) }
    val linesNow by rememberUpdatedState(scriptLines)
    val titleAboveNow by rememberUpdatedState(!theaterMode)
    val playbackNow by rememberUpdatedState(playback)
    val readingHereNow by rememberUpdatedState(isCurrentBookPlaying)

    LaunchedEffect(book.id, currentChapterIndex, linesChapterIndex, scriptLines.isEmpty()) {
        if (placed || scriptLines.isEmpty() || linesChapterIndex != currentChapterIndex) return@LaunchedEffect
        val beingRead = isCurrentBookPlaying && playback.currentLineOrder >= 0
        val line = ReadingPlace.lineToOpen(scriptLines.map { it.lineOrder }, if (beingRead) playback.currentLineOrder else openAtLine)
        listState.scrollToItem(ReadingPlace.rowOf(line, titleAbove = !theaterMode))
        placeOrder = scriptLines[line].lineOrder
        placed = true
    }

    // The reader scrolls somewhere else: that is the place now, and it is saved. Not while this
    // book is being read aloud (the voice's place is saved then), and not for the list's own move
    // to the line being read.
    LaunchedEffect(book.id, currentChapterIndex, placed) {
        if (!placed) return@LaunchedEffect
        snapshotFlow { if (listState.isScrollInProgress) -1 else listState.firstVisibleItemIndex }
            .filter { it >= 0 }
            .distinctUntilChanged()
            .drop(1)
            .collect { row ->
                val lines = linesNow
                val now = playbackNow
                if (lines.isEmpty()) return@collect
                if (readingHereNow && now.currentLineOrder >= 0) {
                    val read = lines.indexOfFirst { it.lineOrder == now.currentLineOrder }
                    if (now.isPlaying || row == ReadingPlace.rowWhileReading(read)) return@collect
                }
                val order = lines[ReadingPlace.lineAt(row, titleAboveNow, lines.size)].lineOrder
                placeOrder = order
                if (!(now.isPlaying && now.bookId == book.id)) onReadTo(order)
            }
    }

    // 朗读时平滑跟随当前句滚动
    LaunchedEffect(playback.currentLineOrder, isCurrentBookPlaying, theaterMode) {
        if (isCurrentBookPlaying && playback.currentLineOrder >= 0) {
            placeOrder = playback.currentLineOrder
            val targetIdx = scriptLines.indexOfFirst { it.lineOrder == playback.currentLineOrder }
            if (targetIdx >= 0) {
                listState.animateScrollToItem((targetIdx - 1).coerceAtLeast(0))
            }
        }
    }

    val currentChapterTitle = chapters.getOrNull(currentChapterIndex)?.title ?: "Chapter ${currentChapterIndex + 1}"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (theaterMode) page.background else Color.Transparent)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部极简浮栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        "Back to library",
                        tint = page.textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentChapterTitle,
                        color = page.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${book.title} · cast of ${book.castTopX}",
                        color = page.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 伴读 ↔ 剧场 一键切换胶囊
                Surface(
                    shape = themeShape(18.dp),
                    color = page.accentSoft,
                    modifier = Modifier.clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        theaterMode = !theaterMode
                    }
                ) {
                    Row(
                        modifier = Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (theaterMode) Icons.AutoMirrored.Rounded.MenuBook else Icons.Rounded.Headphones,
                            null,
                            tint = page.accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (theaterMode) "Read" else "Theater",
                            color = page.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                IconButton(onClick = onOpenCastMapping) {
                    Icon(
                        Icons.Rounded.Groups,
                        "Cast",
                        tint = page.textPrimary
                    )
                }
            }

            // 中间内容区：伴读态 vs 沉浸剧场态平滑过渡
            AnimatedContent(
                targetState = theaterMode,
                label = "readerMode",
                modifier = Modifier.weight(1f)
            ) { isTheater ->
                if (isTheater) {
                    TheaterViewBody(
                        scriptLines = scriptLines,
                        characters = characters,
                        playback = playback,
                        isCurrentBookPlaying = isCurrentBookPlaying,
                        listState = listState,
                        onLineClick = { onPlayFromLine(it.lineOrder) }
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            Text(
                                text = currentChapterTitle,
                                color = colors.textPrimary,
                                fontFamily = style.display,
                                fontSize = displaySize(((fontSizeSp + 4f) * readingScale).sp),
                                lineHeight = displaySize(((fontSizeSp + 4f) * readingScale).sp) * 1.25f,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(bottom = 12.dp)
                            )
                        }

                        items(scriptLines, key = { it.lineOrder }) { line ->
                            val isActive = isCurrentBookPlaying && playback.currentLineOrder == line.lineOrder
                            val lineGround by animateColorAsState(
                                targetValue = if (isActive) colors.activeHighlightBg else colors.activeHighlightBg.copy(alpha = 0f),
                                animationSpec = tween(140),
                                label = "lineHighlight"
                            )
                            val roleColor = (charColorMap[line.characterId] ?: colors.accent)
                                .readableOn(if (isActive) colors.activeHighlightBg else colors.background)
                            val isSelectedForMenu = selectedLineForAction?.lineOrder == line.lineOrder

                            Column {
                                Surface(
                                    shape = themeShape(12.dp),
                                    color = lineGround,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selectedLineForAction = if (isSelectedForMenu) null else line
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        // 角色台词左侧纤细色标（视觉极克制，一眼分清谁在说话）
                                        if (line.isDialogue) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(top = 6.dp, end = 8.dp)
                                                    .width(3.dp)
                                                    .height(18.dp)
                                                    .clip(themeShape(2.dp))
                                                    .background(roleColor)
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (line.isDialogue) {
                                                Text(
                                                    text = line.characterName,
                                                    color = roleColor,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                            Text(
                                                text = if (line.isDialogue && !line.unquoted) "“${line.text}”" else line.text,
                                                color = if (isActive) colors.onHighlight else colors.textPrimary,
                                                fontFamily = style.reader,
                                                letterSpacing = 0.sp,
                                                fontSize = (fontSizeSp * readingScale * style.readerScale).sp,
                                                lineHeight = (fontSizeSp * readingScale * style.readerScale * style.readerLineHeight).sp
                                            )
                                        }
                                    }
                                }

                                // 轻点任意句弹出的极简双键浮窗：从此句听 | 换说话人
                                AnimatedVisibility(
                                    visible = isSelectedForMenu,
                                    enter = fadeIn(),
                                    exit = fadeOut()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .horizontalScroll(rememberScrollState())
                                            .padding(start = 10.dp, top = 4.dp, bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            shape = themeShape(16.dp),
                                            color = colors.accent,
                                            modifier = Modifier.clickable {
                                                selectedLineForAction = null
                                                onPlayFromLine(line.lineOrder)
                                            }
                                        ) {
                                            Text(
                                                text = "▶ Play from here",
                                                color = colors.onAccent,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                        Surface(
                                            shape = themeShape(16.dp),
                                            color = colors.surfaceElevated,
                                            modifier = Modifier.clickable {
                                                selectedLineForAction = null
                                                pickingSpeakerForLine = line
                                            }
                                        ) {
                                            Text(
                                                text = "🎭 Change speaker (${line.characterName})",
                                                color = colors.textPrimary,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                        Surface(
                                            shape = themeShape(16.dp),
                                            color = colors.surfaceElevated,
                                            modifier = Modifier.clickable {
                                                selectedLineForAction = null
                                                pronunciationFromLine = line.text
                                            }
                                        ) {
                                            Text(
                                                text = "Fix pronunciation",
                                                color = colors.textPrimary,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 章节末尾下一章引导
                        item {
                            Spacer(Modifier.height(24.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                if (currentChapterIndex > 0) {
                                    Surface(
                                        shape = themeShape(18.dp),
                                        color = colors.surfaceElevated,
                                        modifier = Modifier.clickable { onSelectChapter(currentChapterIndex - 1) }
                                    ) {
                                        Text("← Previous", color = colors.textPrimary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                                    }
                                } else Spacer(Modifier.width(1.dp))
                                if (currentChapterIndex + 1 < chapters.size) {
                                    Surface(
                                        shape = themeShape(18.dp),
                                        color = colors.accentSoft,
                                        modifier = Modifier.clickable { onSelectChapter(currentChapterIndex + 1) }
                                    ) {
                                        Text("Next →", color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                                    }
                                }
                            }
                            // English fork: at the end of the last chapter, what comes next in the series
                            if (currentChapterIndex + 1 >= chapters.size) {
                                NextInSeriesCard(bookId = book.id, onOpenBook = onOpenBook)
                            }
                            Spacer(Modifier.height(28.dp))
                        }
                    }
                }
            }

            // 底部极简精致播控条
            val isPrecachingThisChapter = playback.isPrecaching &&
                playback.precacheBookId == book.id &&
                playback.precacheChapterIndex == currentChapterIndex
            val isChapterFullyCached = scriptLines.isNotEmpty() && chapterCachedCount >= scriptLines.size
            Surface(
                color = page.chromeSurface,
                border = themeBorder(0.5.dp, page.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            // English fork: this line also says how much of the book is left: with the
                            // total when there is nothing else to report, and in front of who is
                            // reading while a line is being read. Any other message is shown as it is.
                            text = playerBarLine(
                                playback.statusHint, listening,
                                "Engine · ${ModelDownloadManager.shortLabelForEngine(activeTtsEngineId)}"
                            ),
                            color = page.accent,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        // English fork: speed is one tap away. Each tap goes to the next usual speed
                        // and round again; the slider for anything in between is in the settings sheet.
                        Surface(
                            shape = themeShape(14.dp),
                            color = page.surfaceElevated,
                            modifier = Modifier.clickable(onClickLabel = "Change reading speed") {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val speeds = TtsPlaybackController.SUPPORTED_SPEEDS
                                onChangeSpeed(speeds.firstOrNull { it > playback.playbackSpeed + 0.03f } ?: speeds.first())
                            }
                        ) {
                            Box(Modifier.heightIn(min = 32.dp).widthIn(min = 48.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    text = String.format(java.util.Locale.US, "%.2f", playback.playbackSpeed).trimEnd('0').trimEnd('.') + "x",
                                    color = page.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        if (playback.sleepMinutesLeft > 0 || playback.sleepAtChapterEnd) {
                            Spacer(Modifier.width(6.dp))
                            Surface(shape = themeShape(14.dp), color = page.surfaceElevated, modifier = Modifier.clickable { showTuneSheet = true }) {
                                Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Bedtime, "Sleep timer", tint = page.textPrimary, modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (playback.sleepAtChapterEnd) "chapter" else "${playback.sleepMinutesLeft} min",
                                        color = page.textPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        val pillBg = when {
                            isPrecachingThisChapter -> page.accent
                            isChapterFullyCached -> page.surfaceElevated
                            else -> page.accentSoft
                        }
                        val pillFg = when {
                            isPrecachingThisChapter -> page.onAccent
                            isChapterFullyCached -> page.success.readableOn(page.surfaceElevated)
                            else -> page.accent
                        }
                        val pillText = when {
                            isPrecachingThisChapter -> "Caching ${playback.precacheDone}/${playback.precacheTotal}"
                            isChapterFullyCached -> "Cached"
                            chapterCachedCount > 0 -> "Cached $chapterCachedCount/${scriptLines.size}"
                            else -> "Cache chapter"
                        }
                        Surface(
                            shape = themeShape(14.dp),
                            color = pillBg,
                            modifier = Modifier.clickable(enabled = !isChapterFullyCached || isPrecachingThisChapter) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTogglePrecacheChapter()
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = when {
                                        isPrecachingThisChapter -> Icons.Rounded.StopCircle
                                        isChapterFullyCached -> Icons.Rounded.CheckCircle
                                        else -> Icons.Rounded.DownloadForOffline
                                    },
                                    contentDescription = null,
                                    tint = pillFg,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = pillText,
                                    color = pillFg,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { showTocSheet = true }) {
                            Icon(Icons.AutoMirrored.Rounded.List, "Contents", tint = page.textPrimary)
                        }
                        IconButton(
                            enabled = currentChapterIndex > 0,
                            onClick = { onSelectChapter(currentChapterIndex - 1) }
                        ) {
                            Icon(Icons.Rounded.SkipPrevious, "Previous chapter", tint = page.textPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(themeShape(25.dp))
                                .background(page.accent)
                                .themeGloss()
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (isCurrentBookPlaying && playback.isPlaying) {
                                        onTogglePlayPause()
                                    } else {
                                        // from the reader's place: the line last heard, or where they have scrolled to since
                                        val startOrder = when {
                                            placeOrder >= 0 -> placeOrder
                                            isCurrentBookPlaying && playback.currentLineOrder >= 0 -> playback.currentLineOrder
                                            else -> 0
                                        }
                                        onPlayFromLine(startOrder)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isCurrentBookPlaying && playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = page.onAccent,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        IconButton(
                            enabled = currentChapterIndex + 1 < chapters.size,
                            onClick = { onSelectChapter(currentChapterIndex + 1) }
                        ) {
                            Icon(Icons.Rounded.SkipNext, "Next chapter", tint = page.textPrimary)
                        }
                        IconButton(onClick = { showTuneSheet = true }) {
                            Icon(Icons.Rounded.Tune, "Display & language", tint = page.textPrimary)
                        }
                    }
                }
            }
        }
    }

    // 章节目录抽屉（支持 2020 章流畅秒滑）
    if (showTocSheet) {
        SheetOrInPlace(inPlace = initialTocSheet, onDismiss = { showTocSheet = false }) {
            Column(modifier = Modifier.fillMaxHeight(if (initialTocSheet) 1f else 0.75f).padding(horizontal = 20.dp)) {
                Text("Contents (${chapters.size} chapters)", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(17.sp), fontWeight = FontWeight.Bold)
                if (listening != null) {
                    val at = com.voiceread.book.ListeningTime.speedLabel(playback.playbackSpeed)
                    Text(
                        text = "About ${com.voiceread.book.ListeningTime.long(listening.totalSeconds)} to listen" +
                            (if (at.isNotEmpty()) " at $at" else "") +
                            ", ${com.voiceread.book.ListeningTime.long(listening.leftSeconds)} left.",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                OfflineBookCard(
                    cachingThisBook = playback.isPrecaching && playback.precacheWholeBook && playback.precacheBookId == book.id,
                    playback = playback,
                    engineLabel = ModelDownloadManager.shortLabelForEngine(activeTtsEngineId),
                    bookAudioBytes = bookAudioBytes,
                    onToggleBookCache = onToggleBookCache,
                    onDeleteBookAudio = onDeleteBookAudio,
                    pcInUse = activeTtsEngineId == ModelDownloadManager.PACK_TTS_PC,
                    pcJob = pcJob,
                    onHandBookToPc = onHandBookToPc,
                    onCollectFromPc = onCollectFromPc,
                    onResumePcJob = onResumePcJob,
                    onCancelPcJob = onCancelPcJob
                )
                Spacer(Modifier.height(10.dp))
                val tocState = rememberLazyListState(initialFirstVisibleItemIndex = currentChapterIndex.coerceAtLeast(0))
                LazyColumn(state = tocState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(chapters, key = { it.chapterIndex }) { ch ->
                        val active = ch.chapterIndex == currentChapterIndex
                        Surface(
                            shape = themeShape(10.dp),
                            color = if (active) colors.accentSoft else Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showTocSheet = false
                                    onSelectChapter(ch.chapterIndex)
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)
                            ) {
                                Text(
                                    text = ch.title,
                                    color = if (active) colors.accent else colors.textPrimary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                // English fork: about how long this chapter takes to listen to
                                chapterSeconds.getOrNull(ch.chapterIndex)?.takeIf { it > 0 }?.let { secs ->
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = com.voiceread.book.ListeningTime.short(secs),
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 排版、纸感主题、语速与 DSP 听感抽屉
    if (showTuneSheet) {
        SheetOrInPlace(inPlace = initialTuneSheet, onDismiss = { showTuneSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // English fork: what is changed most while listening comes first
                Text("Listening", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(17.sp), fontWeight = FontWeight.Bold)
                // English fork: any speed by slider, the usual ones by a tap
                val sliderColors = SliderDefaults.colors(
                    thumbColor = colors.accent,
                    activeTrackColor = colors.accent,
                    inactiveTrackColor = colors.surfaceElevated,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent
                )
                Text(
                    "Reading speed · ${String.format(java.util.Locale.US, "%.2f", playback.playbackSpeed).trimEnd('0').trimEnd('.')}x",
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
                Slider(
                    value = playback.playbackSpeed.coerceIn(TtsPlaybackController.MIN_SPEED, TtsPlaybackController.MAX_SPEED),
                    onValueChange = { v -> onChangeSpeed(kotlin.math.round(v * 20f) / 20f) },
                    valueRange = TtsPlaybackController.MIN_SPEED..TtsPlaybackController.MAX_SPEED,
                    steps = 39,
                    colors = sliderColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    TtsPlaybackController.SUPPORTED_SPEEDS.forEach { spd ->
                        val sel = kotlin.math.abs(playback.playbackSpeed - spd) < 0.03f
                        val spdLabel = if (spd == 1.0f) "1.0x" else if (spd == 2.0f) "2.0x" else "${spd}x"
                        Surface(
                            shape = themeShape(14.dp),
                            color = if (sel) colors.accent else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onChangeSpeed(spd) }
                        ) {
                            Text(
                                text = spdLabel,
                                color = if (sel) colors.onAccent else colors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.padding(vertical = 9.dp)
                            )
                        }
                    }
                }
                // English fork: sleep timer
                Text(
                    text = when {
                        playback.sleepAtChapterEnd -> "Sleep timer · stops at the end of this chapter"
                        playback.sleepMinutesLeft > 0 -> "Sleep timer · stops in ${playback.sleepMinutesLeft} min"
                        else -> "Sleep timer · stop reading after"
                    },
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    val sleepChoices = listOf(
                        0 to "Off", 15 to "15m", 30 to "30m", 60 to "1h",
                        TtsPlaybackController.SLEEP_AT_CHAPTER_END to "Chapter"
                    )
                    // while it counts down, the shortest choice that still covers the time left is the lit one
                    val lit = when {
                        playback.sleepAtChapterEnd -> TtsPlaybackController.SLEEP_AT_CHAPTER_END
                        playback.sleepMinutesLeft <= 0 -> 0
                        else -> sleepChoices.map { it.first }.filter { it >= playback.sleepMinutesLeft }.minOrNull() ?: 60
                    }
                    sleepChoices.forEach { (minutes, label) ->
                        val sel = minutes == lit
                        Surface(
                            shape = themeShape(14.dp),
                            color = if (sel) colors.accent else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onSetSleepTimer(minutes) }
                        ) {
                            Text(
                                text = label,
                                color = if (sel) colors.onAccent else colors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.padding(vertical = 9.dp)
                            )
                        }
                    }
                }
                // English fork: expression. The setting is sent when the finger lifts, because the
                // line being read is made again at the new setting.
                var expressionShown by remember(playback.expression) { mutableFloatStateOf(playback.expression.toFloat()) }
                Text(
                    "Expression · ${com.voiceread.book.Expression.label(expressionShown.toInt())}",
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
                Slider(
                    value = expressionShown,
                    onValueChange = { expressionShown = it },
                    onValueChangeFinished = { onChangeExpression(com.voiceread.book.Expression.level(expressionShown.toInt())) },
                    valueRange = 0f..100f,
                    steps = 9,
                    colors = sliderColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Calmer and steadier to the left, livelier to the right; at the far right a voice can stumble. " +
                        "It changes lines made from now on, by the Qwen engine on the phone or by the PC.",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                Text("Sound profile (applies immediately)", color = colors.textSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DspPreset.entries.forEach { preset ->
                        val sel = playback.dspPresetId == preset.id
                        Surface(
                            shape = themeShape(14.dp),
                            color = if (sel) colors.accent else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onChangeDspPreset(preset.id) }
                        ) {
                            Text(
                                text = preset.displayName,
                                color = if (sel) colors.onAccent else colors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 9.dp)
                            )
                        }
                    }
                }
                if (downloadedEngines.isNotEmpty()) {
                    Text("Speech engine", color = colors.textSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        downloadedEngines.forEach { (engineId, label) ->
                            val sel = engineId == activeTtsEngineId
                            Surface(
                                shape = themeShape(14.dp),
                                color = if (sel) colors.accent else colors.surfaceElevated,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSelectTtsEngine(engineId) }
                            ) {
                                Text(
                                    text = label,
                                    color = if (sel) colors.onAccent else colors.textPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
                if (activeTtsEngineId == ModelDownloadManager.PACK_TTS_CUSTOM_VITS) {
                    Text("Built-in voice (Chinese engine only)", color = colors.textSecondary, fontSize = 12.sp)
                    val voiceModes = listOf(
                        -1 to "Per character",
                        0 to "Female 1",
                        1 to "Female 2"
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        voiceModes.forEach { (mode, label) ->
                            val sel = playback.customVoiceMode == mode
                            Surface(
                                shape = themeShape(14.dp),
                                color = if (sel) colors.accent else colors.surfaceElevated,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onChangeCustomVoiceMode(mode) }
                            ) {
                                Text(
                                    text = label,
                                    color = if (sel) colors.onAccent else colors.textPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
                Text("Display", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(17.sp), fontWeight = FontWeight.Bold)
                AppearanceRow(appearance) {
                    showTuneSheet = false
                    showAppearanceSheet = true
                }
                DarkModePicker(appearance.darkMode) { onChangeAppearance(appearance.copy(darkMode = it)) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Text size (${fontSizeSp.toInt()}sp)", color = colors.textPrimary, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(
                            shape = themeShape(12.dp),
                            color = colors.surfaceElevated,
                            modifier = Modifier.clickable { fontSizeSp = (fontSizeSp - 1.5f).coerceAtLeast(14f) }
                        ) { Text(" A- ", modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp), color = colors.textPrimary) }
                        Surface(
                            shape = themeShape(12.dp),
                            color = colors.surfaceElevated,
                            modifier = Modifier.clickable { fontSizeSp = (fontSizeSp + 1.5f).coerceAtMost(26f) }
                        ) { Text(" A+ ", modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp), color = colors.textPrimary) }
                    }
                }
                Text("Language and pronunciation", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(17.sp), fontWeight = FontWeight.Bold)
                Text("Reading language", color = colors.textSecondary, fontSize = 12.sp)
                val langs = listOf(
                    "auto" to "Auto", "chinese" to "Chinese", "english" to "English",
                    "italian" to "Italiano", "japanese" to "日本語", "korean" to "한국어",
                    "french" to "Français", "german" to "Deutsch", "spanish" to "Español"
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(langs) { (code, label) ->
                        val sel = playback.languageOverride == code
                        Surface(
                            shape = themeShape(16.dp),
                            color = if (sel) colors.accent else colors.surfaceElevated,
                            modifier = Modifier.clickable { onChangeLangOverride(code) }
                        ) {
                            Text(
                                text = label,
                                color = if (sel) colors.onAccent else colors.textPrimary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Surface(
                    shape = themeShape(14.dp),
                    color = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            showTuneSheet = false
                            pronunciationFromLine = ""
                        }
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text("Pronunciation fixes", color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Tell the voice how to say a name or word", color = colors.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (showAppearanceSheet) {
        AppearanceSheet(appearance, onChange = onChangeAppearance, onDismiss = { showAppearanceSheet = false })
    }

    pronunciationFromLine?.let { fromLine ->
        PronunciationSheet(bookId = book.id, fromLine = fromLine, onDismiss = { pronunciationFromLine = null })
    }

    // 随手纠错某句说话人抽屉
    pickingSpeakerForLine?.let { line ->
        ModalBottomSheet(onDismissRequest = { pickingSpeakerForLine = null }, containerColor = colors.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Text("Change who speaks this line", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(16.sp), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("“${line.text}”", color = colors.textSecondary, fontSize = 13.sp, maxLines = 2)
                Spacer(Modifier.height(12.dp))
                val choices = characters.filter { it.rankOrder == 0 || it.rankOrder in 1 until book.castTopX || it.rankOrder >= 998 }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(260.dp)) {
                    items(choices, key = { it.characterId }) { ch ->
                        Surface(
                            shape = themeShape(14.dp),
                            color = if (ch.characterId == line.characterId) colors.accentSoft else colors.surfaceElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onOverrideLineSpeaker(line.lineOrder, ch.characterId)
                                    pickingSpeakerForLine = null
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color(ch.colorHex).copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(ch.canonicalName.take(1), color = Color(ch.colorHex).readableOn(colors.surfaceElevated), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(ch.canonicalName, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * English fork: shown under the last chapter of a work that belongs to an AO3 series. When the
 * next part is already in the library it opens that book; otherwise it opens the series on AO3 in
 * the browser, where the reader can see whether the part exists and download it. The app does not
 * fetch it.
 */
@Composable
private fun NextInSeriesCard(bookId: String, onOpenBook: (String) -> Unit) {
    val colors = LocalVoiceReadColors.current
    val context = LocalContext.current
    val allDetails by remember { WorkDetailsStore.of(context) }.state.collectAsState()
    val next = remember(allDetails, bookId) { SeriesShelf.next(allDetails, bookId) } ?: return
    val uriHandler = LocalUriHandler.current
    val nextBookId = next.bookId

    Spacer(Modifier.height(18.dp))
    Surface(
        shape = themeShape(16.dp),
        color = colors.surfaceElevated,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                text = "Next in “${next.seriesName}”",
                color = colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (nextBookId != null) {
                Text(
                    text = "Part ${next.part}: ${next.title}",
                    color = colors.textSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(onClick = { onOpenBook(nextBookId) }) { Text("Continue with part ${next.part}") }
            } else {
                Text(
                    text = "Part ${next.part} isn't in your library. The series page on AO3 shows whether it has been posted.",
                    color = colors.textSecondary,
                    fontSize = 12.5.sp
                )
                TextButton(onClick = { runCatching { uriHandler.openUri(next.url) } }) { Text("Open series on AO3") }
            }
        }
    }
}

/**
 * English fork: pronunciation fixes. "Wherever the book writes this, say that instead", for this
 * book or for all books. Opened from a line, it offers that line's names and longer words to tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PronunciationSheet(bookId: String, fromLine: String, onDismiss: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    val context = LocalContext.current
    val store = remember { PronunciationStore.of(context) }
    val revision by store.revision.collectAsState()
    val bookRules = remember(revision, bookId) { store.bookRules(bookId) }
    val allRules = remember(revision) { store.allBooksRules() }
    val suggestions = remember(fromLine) { PronunciationRules.candidateWords(fromLine) }
    var word by remember { mutableStateOf("") }
    var sayAs by remember { mutableStateOf("") }
    var everyBook by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = colors.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Pronunciation fixes", color = colors.textPrimary, fontFamily = themeStyle.display, fontSize = displaySize(17.sp), fontWeight = FontWeight.Bold)
            Text(
                "Tell the voice how to say a name or word. The page keeps the book's spelling. " +
                    "Lines with that word are made again the next time they play.",
                color = colors.textSecondary,
                fontSize = 12.sp
            )
            if (suggestions.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    suggestions.forEach { candidate ->
                        val chosen = word == candidate
                        Surface(
                            shape = themeShape(14.dp),
                            color = if (chosen) colors.accent else colors.surfaceElevated,
                            modifier = Modifier.clickable { word = candidate }
                        ) {
                            Text(
                                text = candidate,
                                color = if (chosen) colors.onAccent else colors.textPrimary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = word,
                onValueChange = { word = it.take(PronunciationRules.MAX_LENGTH) },
                singleLine = true,
                label = { Text("Word or name, as the book writes it") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = sayAs,
                onValueChange = { sayAs = it.take(PronunciationRules.MAX_LENGTH) },
                singleLine = true,
                label = { Text("Say it like") },
                placeholder = { Text("her-MY-oh-nee") },
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "This book", true to "All books").forEach { (all, label) ->
                    val sel = everyBook == all
                    Surface(
                        shape = themeShape(14.dp),
                        color = if (sel) colors.accent else colors.surfaceElevated,
                        modifier = Modifier.clickable { everyBook = all }
                    ) {
                        Text(
                            text = label,
                            color = if (sel) colors.onAccent else colors.textPrimary,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
                TextButton(
                    enabled = word.isNotBlank() && sayAs.isNotBlank(),
                    onClick = {
                        store.add(if (everyBook) null else bookId, word, sayAs)
                        word = ""
                        sayAs = ""
                    }
                ) { Text("Add fix") }
            }
            Text(
                "A word typed in ALL CAPITALS only matches in capitals (US, but not us).",
                color = colors.textSecondary,
                fontSize = 11.5.sp
            )
            PronunciationList("This book", bookRules) { store.remove(bookId, it.word) }
            PronunciationList("All books", allRules) { store.remove(null, it.word) }
        }
    }
}

@Composable
private fun PronunciationList(title: String, rules: List<PronunciationRule>, onRemove: (PronunciationRule) -> Unit) {
    if (rules.isEmpty()) return
    val colors = LocalVoiceReadColors.current
    Text("$title (${rules.size})", color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    rules.forEach { rule ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = rule.word + "  →  " + rule.sayAs,
                color = colors.textPrimary,
                fontSize = 13.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { onRemove(rule) }) { Text("Remove") }
        }
    }
}

/**
 * English fork: "Cache whole book". Makes the audio for every chapter now (with the PC companion when
 * it is switched on) and keeps it on the phone, so the book plays anywhere afterwards.
 */
@Composable
private fun OfflineBookCard(
    cachingThisBook: Boolean,
    playback: PlaybackUiState,
    engineLabel: String,
    bookAudioBytes: Long,
    onToggleBookCache: () -> Unit,
    onDeleteBookAudio: () -> Unit,
    pcInUse: Boolean = false,
    pcJob: com.voiceread.app.service.PcJobUi? = null,
    onHandBookToPc: () -> Unit = {},
    onCollectFromPc: () -> Unit = {},
    onResumePcJob: () -> Unit = {},
    onCancelPcJob: () -> Unit = {}
) {
    val colors = LocalVoiceReadColors.current
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmCancelPc by remember { mutableStateOf(false) }
    Surface(
        shape = themeShape(14.dp),
        color = colors.surfaceElevated,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp)) {
            Text("Offline listening", color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (cachingThisBook) {
                    "Caching chapter ${(playback.precacheChaptersDone + 1).coerceAtMost(playback.precacheChapterCount)} of " +
                        "${playback.precacheChapterCount} (line ${playback.precacheDone}/${playback.precacheTotal}). " +
                        "You can leave this screen. Pressing play pauses it."
                } else {
                    "Makes the audio for every chapter now (engine: $engineLabel) and keeps it on this phone. " +
                        "About 170 MB per hour of audio."
                },
                color = colors.textSecondary,
                fontSize = 12.sp
            )
            if (bookAudioBytes > 0L) {
                Text(
                    text = "Saved for this book: ${formatAudioSize(bookAudioBytes)}",
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { confirmDelete = false; onToggleBookCache() }) {
                    Text(if (cachingThisBook) "Stop" else "Cache whole book")
                }
                if (bookAudioBytes > 0L && !cachingThisBook) {
                    TextButton(
                        onClick = {
                            if (confirmDelete) {
                                confirmDelete = false
                                onDeleteBookAudio()
                            } else {
                                confirmDelete = true
                            }
                        }
                    ) { Text(if (confirmDelete) "Tap again to delete" else "Delete saved audio") }
                }
            }
            // English fork: the PC makes the book by itself and the phone collects it later
            val job = pcJob
            val jobHeld = job?.exists == true
            val sending = job?.busy == "sending"
            if (pcInUse || jobHeld || sending || !job?.note.isNullOrBlank()) {
                Text(
                    text = pcJobSummary(job),
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        sending -> TextButton(onClick = onCancelPcJob) { Text("Stop") }
                        jobHeld -> {
                            if (job?.state == "stopped") {
                                TextButton(onClick = { confirmCancelPc = false; onResumePcJob() }) { Text("Try again") }
                            } else {
                                TextButton(onClick = { confirmCancelPc = false; onCollectFromPc() }, enabled = job?.busy != "collecting") {
                                    Text(if (job?.busy == "collecting") "Collecting…" else "Collect now")
                                }
                            }
                            TextButton(
                                onClick = {
                                    if (confirmCancelPc) {
                                        confirmCancelPc = false
                                        onCancelPcJob()
                                    } else {
                                        confirmCancelPc = true
                                    }
                                }
                            ) { Text(if (confirmCancelPc) "Tap again to cancel" else "Cancel PC job") }
                        }
                        pcInUse && !cachingThisBook -> TextButton(onClick = onHandBookToPc) { Text("Hand the book to the PC") }
                    }
                }
            }
        }
    }
}

/** English fork: the small line on the player bar. See where it is used. */
internal fun playerBarLine(hint: String, listening: com.voiceread.book.ListeningTime.Estimate?, idle: String): String {
    if (listening == null) return hint.ifBlank { idle }
    val left = com.voiceread.book.ListeningTime.short(listening.leftSeconds) + " left"
    return when {
        hint.isBlank() -> "$left of ${com.voiceread.book.ListeningTime.short(listening.totalSeconds)}"
        hint.startsWith(READING_PREFIX) -> left + " · " + hint.removePrefix(READING_PREFIX)
        else -> hint
    }
}

private const val READING_PREFIX = "Reading · "

private fun count(n: Int): String = String.format(java.util.Locale.US, "%,d", n)

/** English fork: the state of a book handed to the PC, in a sentence or two. */
internal fun pcJobSummary(job: com.voiceread.app.service.PcJobUi?): String {
    if (job == null || (!job.exists && job.busy.isEmpty())) {
        return job?.note?.takeIf { it.isNotBlank() }
            ?: "Or hand the book to the PC: it makes the whole book by itself, with the app closed, and you collect the audio when it is done."
    }
    if (job.busy == "sending") return job.note.ifBlank { "Sending the book to the PC…" }
    val pc = job.pcName.ifBlank { "The PC" }
    val progress = when {
        job.state.isEmpty() -> "$pc holds this book's job (${count(job.total)} lines)."
        job.made >= job.total && job.total > 0 -> "$pc has made all ${count(job.total)} lines."
        else -> "$pc has made ${count(job.made)} of ${count(job.total)} lines."
    }
    val here = if (job.collected > 0) " ${count(job.collected)} are on this phone." else ""
    val note = if (job.note.isNotBlank()) " ${job.note}" else ""
    return progress + here + note
}

private fun formatAudioSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0) else String.format(java.util.Locale.US, "%.0f MB", mb)
}

@Composable
private fun TheaterViewBody(
    scriptLines: List<ScriptLine>,
    characters: List<BookCharacterEntity>,
    playback: PlaybackUiState,
    isCurrentBookPlaying: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onLineClick: (ScriptLine) -> Unit
) {
    val c = LocalAppTheme.current.theater
    val style = themeStyle
    val activeChars = remember(scriptLines, characters) {
        val ids = scriptLines.map { it.characterId }.toSet()
        characters.filter { it.characterId in ids }.take(10)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部角色演播圈（当前说话人亮起光环与声波）
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(activeChars, key = { it.characterId }) { ch ->
                val speaking = isCurrentBookPlaying && playback.isPlaying && playback.currentCharacterId == ch.characterId
                val role = Color(ch.colorHex)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(if (speaking) role.copy(alpha = 0.30f) else c.surface)
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(if (speaking) role else c.surfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = ch.canonicalName.take(1),
                            color = if (speaking) Color.White.readableOn(role) else c.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = ch.canonicalName.take(4),
                        color = if (speaking) c.textPrimary else c.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = if (speaking) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        FluidWaveformBars(
            level = if (isCurrentBookPlaying && playback.isPlaying) 0.72f else 0f,
            isActive = isCurrentBookPlaying && playback.isPlaying,
            barColor = Color(playback.currentCharacterColor).readableOn(c.background, 3f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 42.dp, vertical = 6.dp)
                .height(34.dp)
        )

        // 居中聚焦歌词风台词流
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(scriptLines, key = { it.lineOrder }) { line ->
                val active = isCurrentBookPlaying && playback.currentLineOrder == line.lineOrder
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onLineClick(line) }
                ) {
                    if (line.isDialogue) {
                        Text(
                            text = line.characterName,
                            color = if (active) Color(playback.currentCharacterColor).readableOn(c.background) else c.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = if (line.isDialogue && !line.unquoted) "“${line.text}”" else line.text,
                        color = if (active) c.textPrimary else c.textSecondary,
                        fontFamily = style.reader,
                        letterSpacing = 0.sp,
                        fontSize = (if (active) 22.sp else 17.sp) * style.readerScale,
                        lineHeight = (if (active) 34.sp else 27.sp) * style.readerScale,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}


/** A bottom sheet; or, for drawing it in tests, the same content straight on the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetOrInPlace(inPlace: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalVoiceReadColors.current
    if (inPlace) Surface(color = colors.surface, modifier = Modifier.fillMaxSize()) { Column(content = content) }
    else ModalBottomSheet(onDismissRequest = onDismiss, containerColor = colors.surface, content = content)
}
