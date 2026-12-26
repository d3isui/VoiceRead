package com.voiceread.app.ui.screens

import android.os.Debug
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.VoiceReadApp
import com.voiceread.app.service.ModelDownloadManager
import com.voiceread.app.service.OpusLineAudioCodec
import com.voiceread.app.service.ModelPackCategory
import com.voiceread.app.service.CompanionSettings
import com.voiceread.app.service.ModelPackUiState
import com.voiceread.app.service.PerfLog
import com.voiceread.app.service.PerfSettings
import com.voiceread.companion.CompanionClient
import com.voiceread.companion.CompanionDiscovery
import com.voiceread.companion.FoundPc
import com.voiceread.companion.SavedPcs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.voiceread.app.ui.theme.LocalVoiceReadColors

/**
 * 本地离线模型按需下载中心 + 四进程内存守护仪表盘。
 */
@Composable
fun ModelHubScreen(
    packs: List<ModelPackUiState>,
    activeTtsEngineId: String,
    ttsProcessAlive: Boolean,
    audioCacheBytes: Long,
    onToggleMirror: (Boolean) -> Unit,
    onSelectTtsEngine: (String) -> Unit,
    onDownloadPack: (String) -> Unit,
    onImportLocalPack: (String) -> Unit = {},
    onDeletePack: (String) -> Unit,
    onReleaseTtsMemory: () -> Unit,
    onClearAudioCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVoiceReadColors.current
    var useMirror by remember { mutableStateOf(false) }
    val mainPssMb = remember(ttsProcessAlive, packs) {
        runCatching {
            val mi = Debug.MemoryInfo()
            Debug.getMemoryInfo(mi)
            (mi.totalPss / 1024).takeIf { it > 0 } ?: 82
        }.getOrDefault(82)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text(
                    text = "Models & memory",
                    color = colors.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp
                )
                Text(
                    text = "Download a model once, then everything runs offline",
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
            }
        }

        // 四进程内存守护卡片
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.surface,
                border = BorderStroke(0.75.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Memory, null, tint = colors.accent, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Process memory", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(10.dp))
                    val activeTierLabel = ModelDownloadManager.displayNameForEngine(activeTtsEngineId)
                    val cacheLabel = if (audioCacheBytes < 1024L * 1024L) {
                        if (audioCacheBytes == 0L) "0 MB" else "${(audioCacheBytes / 1024L).coerceAtLeast(1L)} KB"
                    } else {
                        String.format("%.1f MB", audioCacheBytes / (1024.0 * 1024.0))
                    }
                    MemoryRow("Reader (:main)", "${mainPssMb} MB", Color(0xFF10B981))
                    MemoryRow("Active speech engine", activeTierLabel, colors.accent)
                    MemoryRow("Voice cleanup (:purify)", "0 MB (stopped after use)", Color(0xFF10B981))
                    MemoryRow(
                        "Speech engine (:tts)",
                        if (ttsProcessAlive) "Running (stops 60 s after pause)" else "0 MB (unloaded)",
                        if (ttsProcessAlive) Color(0xFFF59E0B) else Color(0xFF10B981)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Chapter audio cache", color = colors.textSecondary, fontSize = 12.5.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(cacheLabel, color = colors.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            if (audioCacheBytes > 0L) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.surfaceElevated,
                                    modifier = Modifier.clickable(onClick = onClearAudioCache)
                                ) {
                                    Text(
                                        text = "Clear",
                                        color = colors.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (ttsProcessAlive) {
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.accentSoft,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onReleaseTtsMemory)
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.CleaningServices, null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Stop the speech engine and free memory", color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // English fork: generate speech on a computer in the same home network
        item {
            PcCompanionCard(
                ttsProcessAlive = ttsProcessAlive,
                onRestartEngine = onReleaseTtsMemory
            )
        }

        // English fork: compressed storage for cached speech
        item {
            SavedAudioCard(audioCacheBytes = audioCacheBytes)
        }

        // English fork: speed options and timing log
        item {
            PerformanceCard(
                ttsProcessAlive = ttsProcessAlive,
                onRestartEngine = onReleaseTtsMemory
            )
        }

        // 国内加速镜像切换
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.surface,
                border = BorderStroke(0.75.dp, colors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Use China mirror", color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("Only useful on networks inside mainland China", color = colors.textSecondary, fontSize = 11.5.sp)
                    }
                    Switch(
                        checked = useMirror,
                        onCheckedChange = {
                            useMirror = it
                            onToggleMirror(it)
                        }
                    )
                }
            }
        }

        items(packs, key = { it.id }) { pack ->
            val isActiveEngine = pack.category == ModelPackCategory.TTS_CORE && pack.id == activeTtsEngineId && pack.isDownloaded
            ModelPackCard(
                pack = pack,
                isActiveEngine = isActiveEngine,
                onSelectEngine = { onSelectTtsEngine(pack.id) },
                onDownload = {
                    if (pack.isLocalImportOnly) onImportLocalPack(pack.id) else onDownloadPack(pack.id)
                },
                onDelete = { onDeletePack(pack.id) }
            )
        }
    }
}

/**
 * English fork: settings for the PC companion. When it is on and filled in, the PC generates the
 * speech and the phone plays and caches it. Only local-network addresses are accepted.
 */
@Composable
private fun PcCompanionCard(
    ttsProcessAlive: Boolean,
    onRestartEngine: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    val context = LocalContext.current
    val settings = remember { CompanionSettings.of(context) }
    val state by settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    // which saved PC the form below is showing: EDITOR_CLOSED, EDITOR_NEW, or its place in the list
    var editing by remember { mutableStateOf(if (state.pcs.isEmpty()) EDITOR_NEW else EDITOR_CLOSED) }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // what "Check all" found, by address
    var found by remember { mutableStateOf(mapOf<String, String>()) }
    // what "Find PCs" found on the network; null until a search has run
    var discovered by remember { mutableStateOf<List<FoundPc>?>(null) }
    var searching by remember { mutableStateOf(false) }

    val restartEngine = { if (ttsProcessAlive) onRestartEngine() }
    val openEditor = { index: Int ->
        val pc = state.pcs.getOrNull(index)
        name = pc?.name.orEmpty()
        address = pc?.address.orEmpty()
        code = pc?.pairingCode.orEmpty()
        result = ""
        editing = index
    }
    val choose = { index: Int ->
        if (index != state.selected) {
            settings.select(index)
            result = ""
            restartEngine()
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.75.dp, colors.hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("PC companion", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Let a computer on your home network generate the speech. Local network only.",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.enabled,
                    onCheckedChange = { on ->
                        settings.setEnabled(on)
                        restartEngine()
                    }
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = !searching,
                    onClick = {
                        searching = true
                        result = ""
                        scope.launch {
                            discovered = withContext(Dispatchers.IO) { CompanionDiscovery.find() }
                            searching = false
                        }
                    }
                ) { Text(if (searching) "Searching…" else "Find PCs") }
                Text(
                    "Looks for running companions on this Wi-Fi",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
            discovered?.let { list ->
                if (list.isEmpty()) {
                    Text(
                        "No PC answered. Check that the companion is running, that the phone is on the same " +
                            "network, and that the PC's firewall allows it. You can still add it by address.",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
                list.forEach { pc ->
                    val savedAt = state.pcs.indexOfFirst { it.address == pc.address }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(pc.name, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                pc.address + (if (pc.canDesignVoices) " · can describe voices" else ""),
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        if (savedAt >= 0) {
                            Text("Saved", color = colors.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(end = 12.dp))
                        } else {
                            TextButton(
                                enabled = state.pcs.size < SavedPcs.MAX,
                                onClick = {
                                    // only the pairing code is left to type, and not even that when the PC has it switched off
                                    name = pc.name
                                    address = pc.address
                                    code = ""
                                    result = if (pc.needsPairingCode) "Type the pairing code shown on ${pc.name}, then tap Save and test."
                                    else "${pc.name} asks for no pairing code. Tap Save and test."
                                    editing = EDITOR_NEW
                                }
                            ) { Text("Add") }
                        }
                    }
                }
            }

            if (state.pcs.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                state.pcs.forEachIndexed { index, pc ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { choose(index) }
                    ) {
                        RadioButton(selected = index == state.selected, onClick = { choose(index) })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(pc.name, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            val note = found[pc.address]
                            Text(
                                if (note == null) pc.address else pc.address + " · " + note,
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        TextButton(onClick = { openEditor(index) }) { Text("Edit") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.pcs.size < SavedPcs.MAX) {
                        TextButton(enabled = editing != EDITOR_NEW, onClick = { openEditor(EDITOR_NEW) }) { Text("Add a PC") }
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val list = state.pcs
                            busy = true
                            result = "Checking…"
                            scope.launch {
                                found = withContext(Dispatchers.IO) {
                                    list.associate { pc ->
                                        pc.address to runCatching {
                                            "ready, " + CompanionClient(pc.address, pc.pairingCode).modelId()
                                        }.getOrElse { e ->
                                            if (e.message.orEmpty().contains("pairing code")) "wrong pairing code" else "not answering"
                                        }
                                    }
                                }
                                result = ""
                                busy = false
                            }
                        }
                    ) { Text("Check all") }
                }
            }

            if (editing != EDITOR_CLOSED) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (editing == EDITOR_NEW) "Add a PC" else "Edit PC",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name (optional)") },
                    placeholder = { Text("Gaming PC") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    singleLine = true,
                    label = { Text("Address shown on the PC") },
                    placeholder = { Text("192.168.1.20:8765") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    singleLine = true,
                    label = { Text("Pairing code shown on that PC (empty if it is switched off there)") },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !busy && address.isNotBlank(),
                        onClick = {
                            val a = address
                            val c = code
                            val saved = settings.save(editing, name, a, c)
                            if (saved < 0) {
                                result = "The list is full. Remove a PC first."
                            } else {
                                restartEngine()
                                editing = EDITOR_CLOSED
                                found = found - a
                                busy = true
                                result = "Connecting…"
                                scope.launch {
                                    val answer = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val client = CompanionClient(a, c)
                                            "Connected to ${client.host}. The PC has ${client.modelId()} loaded."
                                        }
                                    }
                                    result = answer.getOrElse { it.message ?: "Couldn't connect." }
                                    // it is saved either way; on a failure show the form again so it can be corrected
                                    if (answer.isFailure && editing == EDITOR_CLOSED) editing = saved
                                    busy = false
                                }
                            }
                        }
                    ) { Text("Save and test") }
                    if (state.pcs.isNotEmpty()) {
                        TextButton(onClick = { editing = EDITOR_CLOSED; result = "" }) { Text("Cancel") }
                    }
                    if (editing >= 0) {
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                val left = settings.remove(editing)
                                restartEngine()
                                result = ""
                                if (left == 0) openEditor(EDITOR_NEW) else editing = EDITOR_CLOSED
                            }
                        ) { Text("Remove") }
                    }
                }
            }

            if (result.isNotBlank()) {
                Text(result, color = colors.textPrimary, fontSize = 12.5.sp)
            }
            if (state.enabled && !state.isUsable) {
                Text(
                    "Add a PC with its address, and its pairing code if it asks for one, then tap Save and test. Until then the phone's own engine is used.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            } else if (state.enabled && state.pcs.size > 1) {
                Text("Speech comes from ${state.name}.", color = colors.textSecondary, fontSize = 11.5.sp)
            }
        }
    }
}

private const val EDITOR_CLOSED = -2
private const val EDITOR_NEW = -1

/**
 * English fork: how cached speech is stored. New audio is compressed (Opus) when the switch is on;
 * audio saved before that, or while it was off, can be compressed in one go.
 */
@Composable
private fun SavedAudioCard(audioCacheBytes: Long) {
    val colors = LocalVoiceReadColors.current
    val context = LocalContext.current
    val settings = remember { PerfSettings.of(context) }
    val state by settings.state.collectAsState()
    val cache = remember { (context.applicationContext as VoiceReadApp).audioCache }
    val scope = rememberCoroutineScope()
    val codecWorks = remember { OpusLineAudioCodec.available }
    var plainBytes by remember { mutableStateOf(0L) }
    var working by remember { mutableStateOf(false) }
    var keepGoing by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf("") }

    // recounted when the amount of saved audio changes, and after a compression run
    LaunchedEffect(audioCacheBytes, working) {
        if (!working) plainBytes = withContext(Dispatchers.IO) { cache.uncompressedBytes() }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.75.dp, colors.hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Saved audio", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (!codecWorks) {
                Text(
                    "Compression is not available on this device, so audio is saved as plain WAV (about 170 MB per hour).",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            } else {
                PerfSwitchRow(
                    title = "Compress saved audio",
                    detail = "About 15 MB per hour instead of 170 MB. Applies to audio made from now on.",
                    checked = state.compressAudio,
                    onChange = { settings.setCompressAudio(it) }
                )
                if (plainBytes > 0L || working) {
                    Text(
                        if (working) "Compressing… $progress" else "${formatMegabytes(plainBytes)} of saved audio is not compressed yet.",
                        color = colors.textPrimary,
                        fontSize = 12.5.sp
                    )
                    TextButton(
                        onClick = {
                            if (working) {
                                keepGoing = false
                            } else {
                                working = true
                                keepGoing = true
                                progress = ""
                                outcome = ""
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        cache.compressExisting({ keepGoing }) { done, total -> progress = "$done of $total lines" }
                                    }
                                    outcome = "Freed ${formatMegabytes(freed)}."
                                    working = false
                                }
                            }
                        }
                    ) { Text(if (working) "Stop" else "Compress it now") }
                }
                if (outcome.isNotBlank() && !working) {
                    Text(outcome, color = colors.textSecondary, fontSize = 12.sp)
                }
            }
        }
    }
}

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0) else String.format(java.util.Locale.US, "%.0f MB", mb)
}

/**
 * English fork: speed options for the Qwen3 engine and a log of how long each line took.
 * Thread and SME changes need the engine to restart, so it is stopped if it is running.
 */
@Composable
private fun PerformanceCard(
    ttsProcessAlive: Boolean,
    onRestartEngine: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    val context = LocalContext.current
    val settings = remember { PerfSettings.of(context) }
    val state by settings.state.collectAsState()
    val logLines by PerfLog.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.75.dp, colors.hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Performance", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Thread and SME changes restart the speech engine.",
                color = colors.textSecondary,
                fontSize = 11.5.sp
            )

            Spacer(Modifier.height(12.dp))
            Text("CPU threads", color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PerfSettings.THREAD_CHOICES.forEach { n ->
                    val selected = state.threads == n
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) colors.accent else colors.accentSoft,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                if (!selected) {
                                    settings.setThreads(n)
                                    if (ttsProcessAlive) onRestartEngine()
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = if (n == 0) "Auto" else n.toString(),
                                color = if (selected) Color.White else colors.accent,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            PerfSwitchRow(
                title = "Clone with transcript",
                detail = "Closer to the recorded voice, but slower. Only matters for voices saved with a transcript.",
                checked = state.useTranscript,
                onChange = { settings.setUseTranscript(it) }
            )
            PerfSwitchRow(
                title = "SME kernels",
                detail = "Try turning this off if the log says “SME present” and generation is slow.",
                checked = state.smeEnabled,
                onChange = {
                    settings.setSmeEnabled(it)
                    if (ttsProcessAlive) onRestartEngine()
                }
            )

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Speed log",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (copied) "Copied" else "Copy",
                    color = colors.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable {
                            clipboard.setText(AnnotatedString(logLines.joinToString("\n")))
                            copied = true
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Text(
                    text = "Clear",
                    color = colors.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable {
                            PerfLog.clear()
                            copied = false
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
            Text(
                "RTF is time taken divided by audio length. Below 1.0 is faster than real time.",
                color = colors.textSecondary,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(6.dp))
            if (logLines.isEmpty()) {
                Text(
                    "Play or cache a chapter, then come back here to see the timings.",
                    color = colors.textSecondary,
                    fontSize = 12.sp
                )
            } else {
                logLines.takeLast(16).forEach { line ->
                    Text(
                        text = line,
                        color = colors.textPrimary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun PerfSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    val colors = LocalVoiceReadColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = colors.textSecondary, fontSize = 11.5.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun MemoryRow(name: String, value: String, valueColor: Color) {
    val colors = LocalVoiceReadColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(name, color = colors.textSecondary, fontSize = 12.5.sp)
        Text(value, color = valueColor, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ModelPackCard(
    pack: ModelPackUiState,
    isActiveEngine: Boolean,
    onSelectEngine: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalVoiceReadColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(if (isActiveEngine) 1.2.dp else 0.75.dp, if (isActiveEngine) colors.accent else colors.hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(pack.title, color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (pack.isRequired) colors.accentSoft else colors.surfaceElevated
                        ) {
                            Text(
                                text = if (pack.isRequired) "Core" else "Optional",
                                color = if (pack.isRequired) colors.accent else colors.textSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(pack.subtitle, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }

            Spacer(Modifier.height(10.dp))

            if (pack.isDownloading) {
                LinearProgressIndicator(
                    progress = { pack.progress },
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Downloading ${(pack.progress * 100).toInt()}% (${pack.sizeLabel})",
                    color = colors.accent,
                    fontSize = 11.5.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = pack.error ?: "Size ${pack.sizeLabel}",
                        color = if (pack.error != null) Color(0xFFDC2626) else colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (pack.isDownloaded) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (pack.category == ModelPackCategory.TTS_CORE) {
                                if (isActiveEngine) {
                                    Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Active", color = Color(0xFF10B981), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                } else {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = colors.accentSoft,
                                        modifier = Modifier.clickable(onClick = onSelectEngine)
                                    ) {
                                        Text(
                                            text = "Use",
                                            color = colors.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            } else {
                                Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Ready offline", color = Color(0xFF10B981), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, "Delete", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.accent,
                            modifier = Modifier.clickable(onClick = onDownload)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (pack.isLocalImportOnly) Icons.Rounded.FolderOpen else Icons.Rounded.Download,
                                    null,
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (pack.isLocalImportOnly) "Import ZIP" else "Download",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
