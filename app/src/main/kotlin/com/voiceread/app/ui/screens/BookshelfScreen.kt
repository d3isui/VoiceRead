package com.voiceread.app.ui.screens

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.data.Ao3Sources
import com.voiceread.app.data.BookEntity
import com.voiceread.app.data.WorkDetailsStore
import com.voiceread.app.service.Appearance
import com.voiceread.app.ui.components.AppearanceSheet
import com.voiceread.app.ui.components.EditorialBookCover
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.displaySize
import com.voiceread.app.ui.theme.themeBorder
import com.voiceread.app.ui.theme.themeGloss
import com.voiceread.app.ui.theme.themeShape
import com.voiceread.app.ui.theme.themeStyle
import com.voiceread.book.SeriesGroup
import com.voiceread.book.SeriesShelf
import com.voiceread.book.WorkDetails

@Composable
fun BookshelfScreen(
    books: List<BookEntity>,
    isImporting: Boolean,
    importStatus: String,
    onImportBookClick: () -> Unit,
    onImportAo3Link: (String) -> Unit = {},
    onImportPastedText: (title: String, text: String) -> Unit = { _, _ -> },
    // English fork: "Check for new chapters". The link is null when the book's AO3 work is already known.
    onUpdateFromAo3: (book: BookEntity, link: String?) -> Unit = { _, _ -> },
    importError: String? = null,
    onDismissImportError: () -> Unit = {},
    onOpenBook: (BookEntity) -> Unit,
    onOpenCast: (BookEntity) -> Unit,
    onDeleteBook: (BookEntity) -> Unit,
    // English fork: theme and dark mode
    appearance: Appearance = Appearance(),
    onChangeAppearance: (Appearance) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalVoiceReadColors.current
    var showAppearance by remember { mutableStateOf(false) }
    var showAo3Dialog by remember { mutableStateOf(false) }
    var ao3Link by remember { mutableStateOf("") }
    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteTitle by remember { mutableStateOf("") }
    var pasteText by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    // English fork: which AO3 work each book came from, and the book being asked about when it is not known
    val context = LocalContext.current
    val ao3Sources by remember { Ao3Sources.of(context) }.state.collectAsState()
    var askLinkFor by remember { mutableStateOf<BookEntity?>(null) }
    var updateLink by remember { mutableStateOf("") }

    // English fork: AO3 details of each book (tags, series, counts), the fandom filter and the series shelf
    val allDetails by remember { WorkDetailsStore.of(context) }.state.collectAsState()
    val details = remember(allDetails, books) { allDetails.filterKeys { id -> books.any { it.id == id } } }
    val fandomCounts = remember(details) { SeriesShelf.fandomCounts(details, details.keys) }
    val seriesGroups = remember(details) { SeriesShelf.groups(details) }
    var chosenFandom by remember { mutableStateOf<String?>(null) }
    var seriesChosen by remember { mutableStateOf(false) }
    // a choice that no longer matches anything (its last book was deleted) falls back to "All"
    val activeFandom = chosenFandom?.takeIf { f -> fandomCounts.any { it.first == f } }
    val showSeries = seriesChosen && seriesGroups.isNotEmpty()
    var detailsFor by remember { mutableStateOf<BookEntity?>(null) }
    // English fork: deleting a book asks first. One tap on the small bin used to remove the book
    // and every line of audio saved for it, with no way back.
    var deleting by remember { mutableStateOf<BookEntity?>(null) }
    deleting?.let { book ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = colors.surface,
            title = { Text("Delete “${book.title}”?", maxLines = 3, overflow = TextOverflow.Ellipsis) },
            text = { Text("The book goes, with the audio saved for it and the voices made from it. This can't be undone.", fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { deleting = null; onDeleteBook(book) }) { Text("Delete", color = colors.danger, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep", color = colors.textPrimary) } }
        )
    }
    val uriHandler = LocalUriHandler.current
    val openOnAo3: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    detailsFor?.let { book ->
        details[book.id]?.let { d ->
            WorkDetailsDialog(title = book.title, details = d, onOpenSeries = openOnAo3, onDismiss = { detailsFor = null })
        }
    }

    askLinkFor?.let { book ->
        AlertDialog(
            onDismissRequest = { askLinkFor = null },
            title = { Text("Where is this work on AO3?") },
            text = {
                Column {
                    Text(
                        "Paste the link to “${book.title}” once. The app remembers it and checks that work for new chapters.",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = updateLink,
                        onValueChange = { updateLink = it },
                        singleLine = true,
                        label = { Text("archiveofourown.org/works/…") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = updateLink.isNotBlank(),
                    onClick = {
                        val link = updateLink
                        askLinkFor = null
                        updateLink = ""
                        onUpdateFromAo3(book, link)
                    }
                ) { Text("Check") }
            },
            dismissButton = { TextButton(onClick = { askLinkFor = null }) { Text("Cancel") } }
        )
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Paste text") },
            text = {
                Column {
                    OutlinedTextField(
                        value = pasteTitle,
                        onValueChange = { pasteTitle = it },
                        singleLine = true,
                        label = { Text("Title (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        label = { Text("Text") },
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 220.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { clipboard.getText()?.text?.let { pasteText = it } }
                        ) { Text("Paste from clipboard") }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (pasteText.isEmpty()) "" else "${pasteText.length} characters",
                            color = colors.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pasteText.isNotBlank(),
                    onClick = {
                        showPasteDialog = false
                        onImportPastedText(pasteTitle.trim(), pasteText)
                        pasteTitle = ""
                        pasteText = ""
                    }
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showAo3Dialog) {
        AlertDialog(
            onDismissRequest = { showAo3Dialog = false },
            title = { Text("Import from AO3") },
            text = {
                Column {
                    Text(
                        "Paste the link to one work on Archive of Our Own. The app asks AO3 for that work's " +
                            "HTML download and converts it. If AO3 refuses, download the HTML in your browser " +
                            "and use Import book instead.",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = ao3Link,
                        onValueChange = { ao3Link = it },
                        singleLine = true,
                        placeholder = { Text("archiveofourown.org/works/…", fontSize = 13.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = ao3Link.isNotBlank(),
                    onClick = {
                        showAo3Dialog = false
                        onImportAo3Link(ao3Link.trim())
                        ao3Link = ""
                    }
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { showAo3Dialog = false }) { Text("Cancel") }
            }
        )
    }

    if (importError != null) {
        AlertDialog(
            onDismissRequest = onDismissImportError,
            title = { Text("Couldn't import") },
            text = { Text(importError, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = onDismissImportError) { Text("OK") }
            }
        )
    }

    if (showAppearance) {
        AppearanceSheet(appearance, onChange = onChangeAppearance, onDismiss = { showAppearance = false })
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "VoiceRead",
                    color = colors.textPrimary,
                    fontFamily = themeStyle.display,
                    fontSize = displaySize(28.sp),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                )
                Text(
                    text = "Audiobooks in your own voices",
                    color = colors.textSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { showAppearance = true }) {
                Icon(Icons.Rounded.Palette, "Appearance", tint = colors.textPrimary)
            }
            Surface(
                shape = themeShape(24.dp),
                color = colors.accent,
                modifier = Modifier.clickable(enabled = !isImporting, onClick = onImportBookClick)
            ) {
                Row(
                    modifier = Modifier.themeGloss().heightIn(min = 44.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Add, null, tint = colors.onAccent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Import", color = colors.onAccent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                "AO3 link" to { showAo3Dialog = true },
                "Paste text" to { showPasteDialog = true }
            ).forEach { (label, open) ->
                Surface(
                    shape = themeShape(16.dp),
                    color = colors.accentSoft,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = !isImporting, onClick = open)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.Add, null, tint = colors.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(label, color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        if (isImporting) {
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = themeShape(16.dp),
                color = colors.accentSoft,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = importStatus.ifBlank { "Indexing chapters and scanning characters…" },
                        color = colors.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        if (books.isEmpty() && !isImporting) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(colors.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.AutoStories,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = "Your library is empty",
                        color = colors.textPrimary,
                        fontFamily = themeStyle.display,
                        fontSize = displaySize(17.sp),
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "EPUB, PDF, Kindle without copy protection, FB2, Word, RTF, HTML or plain text. Chapters and characters are found for you.",
                        color = colors.textSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 21.sp
                    )
                    Spacer(Modifier.height(22.dp))
                    Surface(
                        shape = themeShape(24.dp),
                        color = colors.accent,
                        modifier = Modifier.clickable(onClick = onImportBookClick)
                    ) {
                        Text(
                            text = "Add your first book",
                            color = colors.onAccent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        } else {
            // English fork: one card for a book, with its AO3 details and actions
            val card: @Composable (BookEntity, String?) -> Unit = { book, partLabel ->
                BookCardRow(
                    book = book,
                    onOpen = { onOpenBook(book) },
                    onOpenCast = { onOpenCast(book) },
                    onDelete = { deleting = book },
                    // offered for books that came from AO3 or from a saved HTML file
                    canCheckForChapters = book.format == "EPUB" &&
                        (ao3Sources.containsKey(book.id) || book.filePath.substringAfterLast('/').startsWith("html_")),
                    checkEnabled = !isImporting,
                    onCheckForChapters = {
                        if (ao3Sources.containsKey(book.id)) {
                            onUpdateFromAo3(book, null)
                        } else {
                            updateLink = ""
                            askLinkFor = book
                        }
                    },
                    details = details[book.id],
                    partLabel = partLabel,
                    onShowDetails = { detailsFor = book }
                )
            }

            if (fandomCounts.isNotEmpty() || seriesGroups.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    ShelfChip(label = "All (${books.size})", selected = !showSeries && activeFandom == null) {
                        seriesChosen = false
                        chosenFandom = null
                    }
                    if (seriesGroups.isNotEmpty()) {
                        ShelfChip(label = "Series (${seriesGroups.size})", selected = showSeries) {
                            seriesChosen = true
                            chosenFandom = null
                        }
                    }
                    fandomCounts.forEach { (fandom, count) ->
                        ShelfChip(
                            label = (if (fandom.length > 30) fandom.take(29) + "…" else fandom) + " ($count)",
                            selected = !showSeries && activeFandom == fandom
                        ) {
                            seriesChosen = false
                            chosenFandom = fandom
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (showSeries) {
                val byId = books.associateBy { it.id }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 110.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    seriesGroups.forEach { group ->
                        item(key = "series_${group.seriesId}") {
                            SeriesHeader(group = group, onOpenSeries = { openOnAo3(group.url) })
                        }
                        // a book that is in two series is listed under both, so the key names the series too
                        items(group.entries, key = { "series_${group.seriesId}_${it.bookId}" }) { entry ->
                            byId[entry.bookId]?.let { book -> card(book, "Part ${entry.part}") }
                        }
                    }
                }
            } else {
                val shown = if (activeFandom == null) books else books.filter { details[it.id]?.fandoms?.contains(activeFandom) == true }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 110.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(shown, key = { it.id }) { book -> card(book, null) }
                }
            }
        }
    }
}

/** English fork: one choice in the shelf's filter row. */
@Composable
private fun ShelfChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    Surface(
        shape = themeShape(16.dp),
        color = if (selected) colors.accent else colors.surfaceElevated,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = if (selected) colors.onAccent else colors.textPrimary,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

/**
 * English fork: the heading of one series on the series shelf. Parts that are not in the library
 * are only known as gaps in the numbers; the button opens the series on AO3 in the browser, where
 * the missing part can be found and downloaded. The app does not fetch it.
 */
@Composable
private fun SeriesHeader(group: SeriesGroup, onOpenSeries: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    val have = group.entries.map { it.part }.distinct()
    val missing = group.missingParts
    Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            text = group.name,
            color = colors.textPrimary,
            fontFamily = themeStyle.display,
            fontSize = displaySize(17.sp),
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "In your library: " + (if (have.size == 1) "part " else "parts ") + numberList(have),
            color = colors.textSecondary,
            fontSize = 12.sp
        )
        if (missing.isNotEmpty()) {
            Text(
                text = "Not in your library: " + (if (missing.size == 1) "part " else "parts ") + numberList(missing),
                color = colors.textSecondary,
                fontSize = 12.sp
            )
        }
        TextButton(onClick = onOpenSeries, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)) {
            Text("Open series on AO3")
        }
    }
}

/** "1, 2, 4" for a short list; "1 to 13" style ranges for a long run, so thirteen missing parts stay one line. */
private fun numberList(numbers: List<Int>): String {
    val sorted = numbers.distinct().sorted()
    val pieces = ArrayList<String>()
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
        pieces.add(if (j - i >= 2) "${sorted[i]} to ${sorted[j]}" else (i..j).joinToString(", ") { sorted[it].toString() })
        i = j + 1
    }
    return pieces.joinToString(", ")
}

/** English fork: everything AO3 says about a work, as saved from its downloaded file. */
@Composable
private fun WorkDetailsDialog(title: String, details: WorkDetails, onOpenSeries: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                val numbers = listOf(details.statusLine, details.wordsLine).filter { it.isNotBlank() }.joinToString(" · ")
                DetailRow("Status", numbers)
                DetailRow(
                    "Dates",
                    listOfNotNull(
                        details.published.takeIf { it.isNotBlank() }?.let { "Published $it" },
                        details.updated.takeIf { it.isNotBlank() }?.let { (if (details.isComplete) "Completed " else "Updated ") + it }
                    ).joinToString(" · ")
                )
                DetailRow("Rating", details.rating)
                DetailRow("Archive warnings", details.warnings.joinToString(", "))
                DetailRow("Category", details.categories.joinToString(", "))
                DetailRow("Fandom", details.fandoms.joinToString(", "))
                DetailRow("Relationships", details.relationships.joinToString(", "))
                DetailRow("Characters", details.characters.joinToString(", "))
                DetailRow("Additional tags", details.tags.joinToString(", "))
                DetailRow("Language", details.language)
                details.series.forEach { part ->
                    Column {
                        Text("Series", color = colors.textSecondary, fontSize = 11.5.sp)
                        Text("Part ${part.part} of ${part.name}", fontSize = 13.5.sp)
                        TextButton(
                            onClick = { onOpenSeries(SeriesShelf.seriesUrl(part.seriesId)) },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                        ) { Text("Open series on AO3") }
                    }
                }
                Text(
                    "As of the last time this work was imported or checked for new chapters.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    if (value.isBlank()) return
    val colors = LocalVoiceReadColors.current
    Column {
        Text(label, color = colors.textSecondary, fontSize = 11.5.sp)
        Text(value, fontSize = 13.5.sp)
    }
}

@Composable
private fun BookCardRow(
    book: BookEntity,
    onOpen: () -> Unit,
    onOpenCast: () -> Unit,
    onDelete: () -> Unit,
    canCheckForChapters: Boolean = false,
    checkEnabled: Boolean = true,
    onCheckForChapters: () -> Unit = {},
    // English fork: AO3 details, when the book has them; "Part 2" on the series shelf
    details: WorkDetails? = null,
    partLabel: String? = null,
    onShowDetails: () -> Unit = {}
) {
    val colors = LocalVoiceReadColors.current
    val progress = if (book.totalChapters > 0) {
        ((book.lastChapterIndex + 1).toFloat() / book.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        shape = themeShape(20.dp),
        color = colors.surface,
        border = themeBorder(0.75.dp),
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorialBookCover(
                title = book.title,
                author = book.author,
                seed = book.coverSeed,
                modifier = Modifier
                    .width(82.dp)
                    .height(114.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = book.title,
                        color = colors.textPrimary,
                        fontFamily = themeStyle.display,
                        fontSize = displaySize(16.5.sp),
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    // a full-size target, pulled up into the card's corner so the title keeps its line
                    IconButton(onClick = onDelete, modifier = Modifier.size(44.dp).offset(x = 8.dp, y = (-8).dp)) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete book",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Text(
                    text = (if (partLabel != null) "$partLabel · " else "") +
                        "${book.author} · ${book.format} · ${book.totalChapters} chapters",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (details != null) {
                    if (details.fandoms.isNotEmpty()) {
                        Text(
                            text = details.fandoms.take(2).joinToString(" · ") +
                                (if (details.fandoms.size > 2) " +${details.fandoms.size - 2}" else ""),
                            color = colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val numbers = listOf(details.statusLine, details.wordsLine, details.shortRating)
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (numbers.isNotBlank()) {
                        Text(
                            text = numbers,
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (details.relationships.isNotEmpty()) {
                        Text(
                            text = details.relationships.take(2).joinToString(" · ") +
                                (if (details.relationships.size > 2) " +${details.relationships.size - 2}" else ""),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    // on the series shelf the heading above already names the series
                    if (partLabel == null && details.series.isNotEmpty()) {
                        val first = details.series.first()
                        Text(
                            text = "Part ${first.part} of ${first.name}" +
                                (if (details.series.size > 1) " +${details.series.size - 1}" else ""),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (book.synopsis.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = book.synopsis,
                        color = colors.textSecondary.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = themeShape(14.dp),
                        color = colors.accentSoft,
                        modifier = Modifier.clickable(onClick = onOpenCast)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Groups, null, tint = colors.accent, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Cast: top ${book.castTopX}",
                                color = colors.accent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Text(
                        text = "Chapter ${book.lastChapterIndex + 1}",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
                if (canCheckForChapters || details != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        if (canCheckForChapters) {
                            Surface(
                                shape = themeShape(14.dp),
                                color = colors.surfaceElevated,
                                modifier = Modifier.clickable(enabled = checkEnabled, onClick = onCheckForChapters)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Refresh, null, tint = colors.textPrimary, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "Check for new chapters",
                                        color = colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        if (details != null) {
                            Surface(
                                shape = themeShape(14.dp),
                                color = colors.surfaceElevated,
                                modifier = Modifier.clickable(onClick = onShowDetails)
                            ) {
                                Text(
                                    text = "Tags & details",
                                    color = colors.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(themeShape(2.dp))
                )
            }
        }
    }
}
