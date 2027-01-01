package com.voiceread.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.data.BookCharacterEntity
import com.voiceread.app.data.BookEntity
import com.voiceread.app.data.VoiceProfileEntity
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.displaySize
import com.voiceread.app.ui.theme.readableOn
import com.voiceread.app.ui.theme.themeBorder
import com.voiceread.app.ui.theme.themeShape
import com.voiceread.app.ui.theme.themeStyle
import com.voiceread.cast.CastingEntry
import com.voiceread.cast.FastCastScanner
import com.voiceread.cast.VoiceCasting
import kotlin.math.roundToInt

/**
 * 参考行业顶流（剪映多角色配音 / 喜马拉雅演播台 / ElevenLabs）的极简「角色 ↔ 音色」配对工作台：
 *  - 顶部双拆解引擎切换（⚡极速零模型 / 🎬本地 AI 导演按需下载）
 *  - Top-X (1..30) 丝滑滑杆：3 = 旁白 + 台词最多主角 + 第二多主角 + 其他男/女兜底
 *  - 左角色（实名 + 剧情简介 + 点击改性别 + 展开看台词）↔ 右自定义声线胶囊（▶ 试听）
 *  - 点击右侧胶囊弹起「同性别置顶」底部声线抽屉 + 现场新录闭环
 */
/** English fork: what the Characters screen shows about the PC director for this book. */
data class DirectorPanel(
    /** The PC that would be asked, or null when no PC is saved in the app. */
    val pcName: String? = null,
    val running: Boolean = false,
    /** The director is busy with a different book. */
    val busyElsewhere: Boolean = false,
    val chapter: Int = 0,
    val total: Int = 0,
    val chaptersDone: Int = 0,
    val chaptersTotal: Int = 0,
    val message: String = "",
    val failed: Boolean = false,
    /** What the job is doing right now, in words; "" when it is reading chapters or idle. */
    val progress: String = ""
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastMappingScreen(
    book: BookEntity,
    characters: List<BookCharacterEntity>,
    voices: List<VoiceProfileEntity>,
    director: DirectorPanel,
    playingPreviewPath: String?,
    onBack: () -> Unit,
    onTopXChanged: (Int) -> Unit,
    onModeChanged: (String) -> Unit,
    onRunDirector: (redo: Boolean) -> Unit,
    onStopDirector: () -> Unit,
    onAutoAssignClick: () -> Unit,
    onAssignVoice: (characterId: String, voiceId: String) -> Unit,
    onToggleCharacterGender: (characterId: String, currentGender: String) -> Unit,
    onTogglePreviewVoice: (String) -> Unit,
    onGoRecordNewVoice: (characterId: String) -> Unit,
    onStartMultiVoiceReading: () -> Unit,
    // English fork: voices from the book. What the director said about each character's voice, by character id.
    casting: Map<String, CastingEntry> = emptyMap(),
    defaultAccent: VoiceCasting.DefaultAccent = VoiceCasting.DefaultAccent.AMERICAN,
    onMakeVoices: (skip: Set<String>, accent: VoiceCasting.DefaultAccent) -> Unit = { _, _ -> },
    /** One character again: from [description] as written, or (null) from a fresh look at the book. */
    onRecastVoice: (characterId: String, description: String?) -> Unit = { _, _ -> }
) {
    val colors = LocalVoiceReadColors.current
    val haptics = LocalHapticFeedback.current
    val voiceById = remember(voices) { voices.associateBy { it.id } }
    var showVoicesDialog by remember { mutableStateOf(false) }
    var briefFor by remember { mutableStateOf<BookCharacterEntity?>(null) }
    val canAskPc = director.pcName != null && !director.running && !director.busyElsewhere

    var sliderTopX by remember(book.castTopX) { mutableIntStateOf(book.castTopX.coerceIn(1, 30)) }
    var pickingForChar by remember { mutableStateOf<BookCharacterEntity?>(null) }
    var expandedCharId by remember { mutableStateOf<String?>(null) }

    val narrator = characters.firstOrNull { it.characterId == FastCastScanner.ID_NARRATOR }
    val allNamed = characters.filter { it.rankOrder in 1..30 }.sortedBy { it.rankOrder }
    val activeNamed = allNamed.take((sliderTopX - 1).coerceAtLeast(0))
    val others = characters.filter { it.rankOrder >= 998 }.sortedBy { it.rankOrder }

    Box(
        modifier = Modifier
            .fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 顶部导航栏
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = colors.textPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cast",
                            color = colors.textPrimary,
                            fontFamily = themeStyle.display,
                            fontSize = displaySize(18.sp),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "“${book.title}” · ${allNamed.size} named characters found",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = themeShape(18.dp),
                        color = colors.accentSoft,
                        modifier = Modifier.clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onAutoAssignClick()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, null, tint = colors.accent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Auto-assign", color = colors.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // 角色拆解双模式切换胶囊（0 模型保底 vs 本地 AI 导演按需拉取）
            item {
                Surface(
                    shape = themeShape(18.dp),
                    color = colors.surface,
                    border = themeBorder(0.75.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Character detection",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // English fork: the director runs on the PC companion; any older value reads as the fast scan
                            val directorSelected = book.castAnalysisMode == "PC_DIRECTOR"
                            ModeTogglePill(
                                title = "⚡ Fast scan",
                                subtitle = "On the phone · instant",
                                selected = !directorSelected,
                                modifier = Modifier.weight(1f),
                                onClick = { onModeChanged("FAST_ZERO_MODEL") }
                            )
                            ModeTogglePill(
                                title = "🎬 PC director",
                                subtitle = when {
                                    director.pcName == null -> "Needs the PC companion"
                                    director.chaptersDone > 0 -> "${director.chaptersDone} of ${director.chaptersTotal} chapters read"
                                    else -> "Reads each scene on your PC"
                                },
                                selected = directorSelected,
                                modifier = Modifier.weight(1f),
                                onClick = { onModeChanged("PC_DIRECTOR") }
                            )
                        }
                        if (book.castAnalysisMode == "PC_DIRECTOR") {
                            Spacer(Modifier.height(10.dp))
                            val pc = director.pcName
                            val allRead = director.chaptersTotal > 0 && director.chaptersDone >= director.chaptersTotal
                            Text(
                                text = when {
                                    director.running && director.progress.isNotEmpty() -> "${director.progress} on $pc. You can leave this screen or lock the phone; it carries on."
                                    director.running -> "Reading chapter ${director.chapter.coerceAtLeast(1)} of ${director.total.coerceAtLeast(1)} on $pc. You can leave this screen or lock the phone; it carries on."
                                    director.message.isNotEmpty() -> director.message
                                    pc == null -> "Add your PC under Models → PC companion, then come back here."
                                    director.busyElsewhere -> "The director is busy with another book."
                                    allRead -> "The director has read every chapter. Its speakers are used when you listen."
                                    director.chaptersDone > 0 -> "${director.chaptersDone} of ${director.chaptersTotal} chapters read. The rest use the fast scan until they are read."
                                    else -> "The director on $pc reads the book once and works out who says each line. Until then the fast scan is used."
                                },
                                color = if (director.failed && !director.running) colors.danger else colors.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp
                            )
                            if (book.castTopX <= 1) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Voices is set to 1, so one voice reads everything. Raise it below to hear the characters.",
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            if (director.running || (pc != null && !director.busyElsewhere)) {
                                Spacer(Modifier.height(10.dp))
                                Surface(
                                    shape = themeShape(12.dp),
                                    color = if (director.running) colors.surfaceElevated else colors.accent,
                                    modifier = Modifier.clickable {
                                        if (director.running) onStopDirector() else onRunDirector(allRead)
                                    }
                                ) {
                                    Text(
                                        text = when {
                                            director.running -> "Stop"
                                            allRead -> "Read the book again"
                                            director.chaptersDone > 0 -> "Carry on reading"
                                            else -> "Read this book on $pc"
                                        },
                                        color = if (director.running) colors.textPrimary else colors.onAccent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                    )
                                }
                            }
                            if (canAskPc) {
                                Spacer(Modifier.height(8.dp))
                                Surface(
                                    shape = themeShape(12.dp),
                                    color = colors.accentSoft,
                                    modifier = Modifier.clickable { showVoicesDialog = true }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.AutoAwesome, null, tint = colors.accent, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Voices from the book", color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Top-X (1..30) 丝滑滑杆卡片
            item {
                Surface(
                    shape = themeShape(18.dp),
                    color = colors.surface,
                    border = themeBorder(0.75.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Number of separate voices",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Surface(
                                shape = themeShape(12.dp),
                                color = colors.accentSoft
                            ) {
                                Text(
                                    text = "Top-$sliderTopX",
                                    color = colors.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }
                        }
                        val explain = when (sliderTopX) {
                            1 -> "Single voice: the narrator reads everything"
                            else -> "Narrator + top ${sliderTopX - 1} named characters + shared male/female voices for the rest"
                        }
                        Text(explain, color = colors.textSecondary, fontSize = 12.sp)
                        Slider(
                            value = sliderTopX.toFloat(),
                            onValueChange = { sliderTopX = it.roundToInt().coerceIn(1, 30) },
                            onValueChangeFinished = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTopXChanged(sliderTopX)
                            },
                            valueRange = 1f..30f,
                            steps = 28,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent
                            )
                        )
                    }
                }
            }

            // 旁白卡片
            narrator?.let { narr ->
                item(key = narr.characterId) {
                    CharacterVoiceRowCard(
                        character = narr,
                        assignedVoice = voiceById[narr.assignedVoiceId],
                        expanded = expandedCharId == narr.characterId,
                        playingPreviewPath = playingPreviewPath,
                        onExpandToggle = {
                            expandedCharId = if (expandedCharId == narr.characterId) null else narr.characterId
                        },
                        onToggleGender = {},
                        onPickVoiceClick = { pickingForChar = narr },
                        onPlayAssignedVoice = { voiceById[narr.assignedVoiceId]?.cleanWavPath?.let(onTogglePreviewVoice) }
                    )
                }
            }

            // Top-(X-1) 实名主角卡片
            items(activeNamed, key = { it.characterId }) { cp ->
                CharacterVoiceRowCard(
                    character = cp,
                    assignedVoice = voiceById[cp.assignedVoiceId],
                    expanded = expandedCharId == cp.characterId,
                    playingPreviewPath = playingPreviewPath,
                    onExpandToggle = {
                        expandedCharId = if (expandedCharId == cp.characterId) null else cp.characterId
                    },
                    onToggleGender = { onToggleCharacterGender(cp.characterId, cp.gender) },
                    onPickVoiceClick = { pickingForChar = cp },
                    onPlayAssignedVoice = { voiceById[cp.assignedVoiceId]?.cleanWavPath?.let(onTogglePreviewVoice) },
                    casting = casting[cp.characterId],
                    onOpenBrief = { briefFor = cp }
                )
            }

            // 其他次要角色兜底区（当 Top-X > 1 时显示）
            if (sliderTopX > 1 && others.isNotEmpty()) {
                item {
                    val restCount = (allNamed.size - activeNamed.size).coerceAtLeast(0)
                    Text(
                        text = "Minor characters (about $restCount) share a voice by gender",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                    )
                }
                items(others, key = { it.characterId }) { oth ->
                    CharacterVoiceRowCard(
                        character = oth,
                        assignedVoice = voiceById[oth.assignedVoiceId],
                        expanded = false,
                        playingPreviewPath = playingPreviewPath,
                        onExpandToggle = {},
                        onToggleGender = {},
                        onPickVoiceClick = { pickingForChar = oth },
                        onPlayAssignedVoice = { voiceById[oth.assignedVoiceId]?.cleanWavPath?.let(onTogglePreviewVoice) }
                    )
                }
            }
        }

        // 底部悬浮「开始多人听书」主行动胶囊
        Surface(
            shape = themeShape(28.dp),
            color = colors.accent,
            shadowElevation = 10.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 18.dp)
                .fillMaxWidth()
                .clickable(onClick = onStartMultiVoiceReading)
        ) {
            Row(
                modifier = Modifier.padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = colors.onAccent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Apply and start listening",
                    color = colors.onAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (showVoicesDialog) {
        val allRead = director.chaptersTotal > 0 && director.chaptersDone >= director.chaptersTotal
        // characters who already speak with a voice made from the book start unticked
        var skip by remember {
            mutableStateOf(
                activeNamed.filter { c -> c.assignedVoiceId.isNotEmpty() && casting[c.characterId]?.voiceId == c.assignedVoiceId }
                    .map { it.characterId }.toSet()
            )
        }
        var accent by remember { mutableStateOf(defaultAccent) }
        val count = activeNamed.count { it.characterId !in skip }
        AlertDialog(
            onDismissRequest = { showVoicesDialog = false },
            title = { Text("Voices from the book") },
            text = {
                VoicesFromBookContent(
                    cast = activeNamed,
                    voiceNames = voiceById.mapValues { it.value.customName },
                    casting = casting,
                    readsFirst = !allRead,
                    skip = skip,
                    onToggle = { id -> skip = if (id in skip) skip - id else skip + id },
                    accent = accent,
                    onAccent = { accent = it }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = count > 0,
                    onClick = {
                        showVoicesDialog = false
                        onMakeVoices(skip, accent)
                    }
                ) { Text(if (count == 1) "Make 1 voice" else "Make $count voices") }
            },
            dismissButton = { TextButton(onClick = { showVoicesDialog = false }) { Text("Cancel") } }
        )
    }

    briefFor?.let { target ->
        val entry = casting[target.characterId]
        var words by remember(target.characterId, entry?.description) { mutableStateOf(entry?.description.orEmpty()) }
        AlertDialog(
            onDismissRequest = { briefFor = null },
            title = { Text("${target.canonicalName}’s voice") },
            text = {
                VoiceBriefContent(
                    name = target.canonicalName,
                    clues = entry?.clues.orEmpty(),
                    words = words,
                    onWords = { words = it.take(400) },
                    canAsk = canAskPc,
                    onAskAgain = {
                        briefFor = null
                        onRecastVoice(target.characterId, null)
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = canAskPc && words.isNotBlank(),
                    onClick = {
                        briefFor = null
                        onRecastVoice(target.characterId, words)
                    }
                ) { Text("Make this voice") }
            },
            dismissButton = { TextButton(onClick = { briefFor = null }) { Text("Close") } }
        )
    }

    // 底部「同性别置顶」声线选择抽屉
    pickingForChar?.let { targetChar ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { pickingForChar = null },
            sheetState = sheetState,
            containerColor = colors.surface
        ) {
            VoicePickerBottomSheetContent(
                targetCharacter = targetChar,
                voices = voices,
                playingPreviewPath = playingPreviewPath,
                onSelectVoice = { voiceId ->
                    onAssignVoice(targetChar.characterId, voiceId)
                    pickingForChar = null
                },
                onTogglePreview = onTogglePreviewVoice,
                onGoRecordNewVoice = {
                    val cid = targetChar.characterId
                    pickingForChar = null
                    onGoRecordNewVoice(cid)
                }
            )
        }
    }
}

@Composable
private fun ModeTogglePill(
    title: String,
    subtitle: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    Surface(
        shape = themeShape(14.dp),
        color = if (selected) colors.accentSoft else colors.surfaceElevated,
        border = if (selected) themeBorder(1.2.dp, colors.accent) else null,
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = title,
                color = if (selected) colors.accent else colors.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = colors.textSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun CharacterVoiceRowCard(
    character: BookCharacterEntity,
    assignedVoice: VoiceProfileEntity?,
    expanded: Boolean,
    playingPreviewPath: String?,
    onExpandToggle: () -> Unit,
    onToggleGender: () -> Unit,
    onPickVoiceClick: () -> Unit,
    onPlayAssignedVoice: () -> Unit,
    casting: CastingEntry? = null,
    onOpenBrief: () -> Unit = {}
) {
    val colors = LocalVoiceReadColors.current
    val avatarColor = Color(character.colorHex).readableOn(colors.surface)
    val isNamed = character.rankOrder in 1..30
    val genderBadgeColor = when (character.gender) {
        "FEMALE" -> colors.femaleBadge
        "MALE" -> colors.maleBadge
        else -> colors.textSecondary
    }
    val genderSymbol = when (character.gender) {
        "FEMALE" -> "♀ F"
        "MALE" -> "♂ M"
        else -> "◎ Narr."
    }

    Surface(
        shape = themeShape(18.dp),
        color = colors.surface,
        border = themeBorder(0.75.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onExpandToggle)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 左侧角色首字圆标
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(avatarColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = character.canonicalName.take(1),
                        color = avatarColor,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = character.canonicalName,
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = themeShape(8.dp),
                            color = genderBadgeColor.copy(alpha = 0.12f),
                            modifier = Modifier.clickable(enabled = isNamed, onClick = onToggleGender)
                        ) {
                            Text(
                                text = genderSymbol,
                                color = genderBadgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    val sub = if (isNamed) {
                        "#${character.rankOrder} · ${character.dialogueCount} lines · ${character.roleSummary}"
                    } else {
                        character.roleSummary
                    }
                    Text(
                        text = sub,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.width(8.dp))
                // 右侧自定义声线胶囊（一键点选换声线）
                Surface(
                    shape = themeShape(16.dp),
                    color = if (assignedVoice != null) colors.accentSoft else colors.surfaceElevated,
                    modifier = Modifier.clickable(onClick = onPickVoiceClick)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = assignedVoice?.customName ?: "Choose voice",
                            color = if (assignedVoice != null) colors.accent else colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(74.dp)
                        )
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            null,
                            tint = if (assignedVoice != null) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (assignedVoice != null) {
                    val isPlaying = playingPreviewPath == assignedVoice.cleanWavPath
                    IconButton(onClick = onPlayAssignedVoice, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = "Preview this voice",
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // English fork: how the director says this character sounds, going by the book
            if (casting != null && casting.description.isNotBlank()) {
                Spacer(Modifier.height(9.dp))
                Surface(
                    shape = themeShape(10.dp),
                    color = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenBrief)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = if (casting.voiceId.isNotEmpty() && casting.voiceId == assignedVoice?.id) "Voice from the book · tap to change" else "From the book · tap to make this voice",
                            color = colors.textSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = casting.description,
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded && character.sampleLine.isNotBlank()) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    Surface(
                        shape = themeShape(12.dp),
                        color = colors.surfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "About: ${character.roleSummary}",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Sample line: ${character.sampleLine}",
                                color = colors.textPrimary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/** English fork: what "Voices from the book" will do, and for whom. The inside of its dialog. */
@Composable
internal fun VoicesFromBookContent(
    cast: List<BookCharacterEntity>,
    voiceNames: Map<String, String>,
    casting: Map<String, CastingEntry>,
    readsFirst: Boolean,
    skip: Set<String>,
    onToggle: (characterId: String) -> Unit,
    accent: VoiceCasting.DefaultAccent,
    onAccent: (VoiceCasting.DefaultAccent) -> Unit
) {
    val colors = LocalVoiceReadColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "The director looks at how the book describes each character. Your PC then makes a voice to match, " +
                "and it is saved on this phone for that character.",
            fontSize = 13.5.sp,
            lineHeight = 19.sp
        )
        if (readsFirst) {
            Text("The director reads the rest of the book first.", color = colors.textSecondary, fontSize = 12.5.sp)
        }
        if (cast.isEmpty()) {
            Text(
                "Only characters with a voice of their own get one made. Raise “Number of separate voices” first.",
                color = colors.danger,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        } else {
            Column(
                modifier = Modifier
                    .heightIn(max = 250.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                cast.forEach { c ->
                    val fromBook = c.assignedVoiceId.isNotEmpty() && casting[c.characterId]?.voiceId == c.assignedVoiceId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(c.characterId) }
                    ) {
                        Checkbox(checked = c.characterId !in skip, onCheckedChange = { onToggle(c.characterId) })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(c.canonicalName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = when {
                                    fromBook -> "Has a voice from the book"
                                    voiceNames[c.assignedVoiceId] != null -> "Now: ${voiceNames[c.assignedVoiceId]}"
                                    else -> "No voice yet"
                                },
                                color = colors.textSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            Text("Characters you untick keep the voice they have.", color = colors.textSecondary, fontSize = 12.sp)
        }
        Text("When the book names no accent", color = colors.textSecondary, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceCasting.DefaultAccent.entries.forEach { choice ->
                val selected = choice == accent
                Surface(
                    shape = themeShape(14.dp),
                    color = if (selected) colors.accent else colors.surfaceElevated,
                    modifier = Modifier.clickable { onAccent(choice) }
                ) {
                    Text(
                        text = choice.label,
                        color = if (selected) colors.onAccent else colors.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

/** English fork: one character's voice description, with the words of the book behind it. The inside of its dialog. */
@Composable
internal fun VoiceBriefContent(
    name: String,
    clues: List<String>,
    words: String,
    onWords: (String) -> Unit,
    canAsk: Boolean,
    onAskAgain: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.verticalScroll(rememberScrollState())
    ) {
        if (clues.isNotEmpty()) {
            Text("The book says", color = colors.textSecondary, fontSize = 12.sp)
            Text(clues.joinToString("   ") { "“$it”" }, fontSize = 13.5.sp, lineHeight = 19.sp)
        } else {
            Text(
                "The director found nothing in the book about how $name sounds, so this goes by their age and the way they talk.",
                color = colors.textSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp
            )
        }
        OutlinedTextField(
            value = words,
            onValueChange = onWords,
            label = { Text("Voice description") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            "Change the words if they are wrong. Each take sounds a little different, even from the same words.",
            color = colors.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        TextButton(enabled = canAsk, onClick = onAskAgain) { Text("Ask the director again") }
    }
}

@Composable
private fun VoicePickerBottomSheetContent(
    targetCharacter: BookCharacterEntity,
    voices: List<VoiceProfileEntity>,
    playingPreviewPath: String?,
    onSelectVoice: (String) -> Unit,
    onTogglePreview: (String) -> Unit,
    onGoRecordNewVoice: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    var filter by remember { mutableStateOf("RECOMMEND") } // RECOMMEND | ALL | FEMALE | MALE

    val displayedVoices = remember(voices, filter, targetCharacter.gender) {
        val base = when (filter) {
            "FEMALE" -> voices.filter { it.gender == "FEMALE" }
            "MALE" -> voices.filter { it.gender == "MALE" }
            "BUILTIN" -> voices.filter { it.isBuiltIn || it.sourceType == "BUILTIN" }
            else -> voices
        }
        if (filter == "RECOMMEND") {
            base.sortedWith(
                compareByDescending<VoiceProfileEntity> { it.gender == targetCharacter.gender }
                    .thenByDescending { it.isBuiltIn || it.sourceType == "BUILTIN" }
            )
        } else {
            base.sortedByDescending { it.isBuiltIn || it.sourceType == "BUILTIN" }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp)
    ) {
        Text(
            text = "Choose a voice for “${targetCharacter.canonicalName}”",
            color = colors.textPrimary,
            fontFamily = themeStyle.display,
            fontSize = displaySize(17.sp),
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Matching voices are listed first · tap to assign",
            color = colors.textSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("RECOMMEND" to "✨ Suggested", "BUILTIN" to "Built-in", "ALL" to "All", "FEMALE" to "♀ Female", "MALE" to "♂ Male").forEach { (k, label) ->
                val sel = filter == k
                Surface(
                    shape = themeShape(16.dp),
                    color = if (sel) colors.accent else colors.surfaceElevated,
                    modifier = Modifier.clickable { filter = k }
                ) {
                    Text(
                        text = label,
                        color = if (sel) colors.onAccent else colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (displayedVoices.isEmpty()) {
            Text(
                text = "No voices here yet. Record one below to assign it right away.",
                color = colors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 18.dp)
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(260.dp)
            ) {
                items(displayedVoices, key = { it.id }) { v ->
                    val selected = v.id == targetCharacter.assignedVoiceId
                    val recommended = v.gender == targetCharacter.gender && targetCharacter.gender != "NEUTRAL"
                    Surface(
                        shape = themeShape(14.dp),
                        color = if (selected) colors.accentSoft else colors.surfaceElevated,
                        border = if (selected) themeBorder(1.dp, colors.accent) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectVoice(v.id) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isBuiltInVoice = v.isBuiltIn || v.sourceType == "BUILTIN"
                            if (isBuiltInVoice) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("B", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                IconButton(
                                    onClick = { onTogglePreview(v.cleanWavPath) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        if (playingPreviewPath == v.cleanWavPath) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                        "Preview",
                                        tint = colors.accent
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = v.customName,
                                        color = colors.textPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    val srcTag = when {
                                        isBuiltInVoice -> "Built-in"
                                        v.sourceType == "IMPORT" -> "Imported"
                                        v.sourceType == "DESIGN" -> "Described"
                                        v.sourceType == "BOOK" -> "From a book"
                                        else -> "Recorded"
                                    }
                                    Surface(
                                        shape = themeShape(6.dp),
                                        color = if (isBuiltInVoice) colors.accent.copy(alpha = 0.15f) else colors.surface
                                    ) {
                                        Text(
                                            text = srcTag,
                                            color = if (isBuiltInVoice) colors.accent else colors.textSecondary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (recommended) {
                                        Spacer(Modifier.width(5.dp))
                                        Text("Match", color = colors.accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                val g = when (v.gender) {
                                    "FEMALE" -> "♀ Female"
                                    "MALE" -> "♂ Male"
                                    else -> "◎ Narrator / neutral"
                                }
                                val sub = if (isBuiltInVoice) "$g · Chinese only" else "$g · ${String.format("%.1fs", v.durationSec)}"
                                Text(sub, color = colors.textSecondary, fontSize = 11.5.sp)
                            }
                            if (selected) {
                                Icon(Icons.Rounded.Check, "Selected", tint = colors.accent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Surface(
            shape = themeShape(16.dp),
            color = colors.accentSoft,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onGoRecordNewVoice)
        ) {
            Row(
                modifier = Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Add, null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Record a new voice and assign it", color = colors.accent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
