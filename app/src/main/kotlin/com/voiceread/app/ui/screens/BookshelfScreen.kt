package com.voiceread.app.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.data.Ao3Sources
import com.voiceread.app.data.BookEntity
import com.voiceread.app.ui.components.EditorialBookCover
import com.voiceread.app.ui.theme.LocalVoiceReadColors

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
    modifier: Modifier = Modifier
) {
    val colors = LocalVoiceReadColors.current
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "VoiceRead",
                    color = colors.textPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.8).sp
                )
                Text(
                    text = "Offline audiobooks in your own voices",
                    color = colors.textSecondary,
                    fontSize = 12.5.sp
                )
            }
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.accent,
                modifier = Modifier.clickable(enabled = !isImporting, onClick = onImportBookClick)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Add, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Import book", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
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
                    shape = RoundedCornerShape(16.dp),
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
                shape = RoundedCornerShape(16.dp),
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
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Import a local EPUB or TXT book. Chapters and characters are detected automatically and matched to the voices you've saved.",
                        color = colors.textSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 21.sp
                    )
                    Spacer(Modifier.height(22.dp))
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = colors.accent,
                        modifier = Modifier.clickable(onClick = onImportBookClick)
                    ) {
                        Text(
                            text = "Import your first EPUB / TXT",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 110.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(books, key = { it.id }) { book ->
                    BookCardRow(
                        book = book,
                        onOpen = { onOpenBook(book) },
                        onOpenCast = { onOpenCast(book) },
                        onDelete = { onDeleteBook(book) },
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
                        }
                    )
                }
            }
        }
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
    onCheckForChapters: () -> Unit = {}
) {
    val colors = LocalVoiceReadColors.current
    val progress = if (book.totalChapters > 0) {
        ((book.lastChapterIndex + 1).toFloat() / book.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.75.dp, colors.hairline),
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = book.title,
                        color = colors.textPrimary,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete book",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Text(
                    text = "${book.author} · ${book.format} · ${book.totalChapters} chapters",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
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
                        shape = RoundedCornerShape(14.dp),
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
                if (canCheckForChapters) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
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
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}
