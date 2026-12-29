package com.voiceread.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.service.Appearance
import com.voiceread.app.ui.theme.AppTheme
import com.voiceread.app.ui.theme.DarkMode
import com.voiceread.app.ui.theme.LocalVoiceReadColors
import com.voiceread.app.ui.theme.displaySize
import com.voiceread.app.ui.theme.shape
import com.voiceread.app.ui.theme.themeShape
import com.voiceread.app.ui.theme.themeStyle

/** English fork: choosing the theme and light or dark. Every card is drawn in its own theme. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSheet(appearance: Appearance, onChange: (Appearance) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        AppearanceContent(appearance, onChange, Modifier.verticalScroll(rememberScrollState()))
    }
}

@Composable
fun AppearanceContent(appearance: Appearance, onChange: (Appearance) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalVoiceReadColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Appearance",
            color = colors.textPrimary,
            fontFamily = themeStyle.display,
            fontSize = displaySize(20.sp),
            fontWeight = FontWeight.Bold
        )
        DarkModePicker(appearance.darkMode) { onChange(appearance.copy(darkMode = it)) }
        AppTheme.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { theme ->
                    ThemeCard(
                        theme = theme,
                        selected = theme == appearance.theme,
                        onClick = { onChange(appearance.copy(theme = theme)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
fun DarkModePicker(selected: DarkMode, onSelect: (DarkMode) -> Unit) {
    val colors = LocalVoiceReadColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        DarkMode.entries.forEach { mode ->
            val sel = mode == selected
            Surface(
                shape = themeShape(14.dp),
                color = if (sel) colors.accent else colors.surfaceElevated,
                modifier = Modifier
                    .weight(if (mode == DarkMode.SYSTEM) 1.5f else 1f)
                    .selectable(selected = sel, role = Role.RadioButton) { onSelect(mode) }
            ) {
                Text(
                    text = mode.displayName,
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
}

@Composable
private fun ThemeCard(theme: AppTheme, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val outer = LocalVoiceReadColors.current
    val c = theme.colors(outer.isDark)
    val style = theme.style
    Surface(
        shape = style.shape(16.dp),
        color = c.background,
        border = if (selected) BorderStroke(3.dp, outer.accent) else BorderStroke(maxOf(1.dp, style.borderWidth), c.hairline),
        modifier = modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = theme.displayName,
                    color = c.textPrimary,
                    fontFamily = style.display,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp * style.displayScale,
                    lineHeight = 22.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = c.accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(5.dp))
            Text(
                text = "The lamp was still lit.",
                color = c.textPrimary,
                fontFamily = style.reader,
                fontSize = 13.sp * style.readerScale,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Surface(shape = style.shape(6.dp), color = c.activeHighlightBg) {
                Text(
                    text = "“You came back.”",
                    color = c.onHighlight,
                    fontFamily = style.reader,
                    fontSize = 13.sp * style.readerScale,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

/** The row that opens [AppearanceSheet] from another sheet. */
@Composable
fun AppearanceRow(appearance: Appearance, onClick: () -> Unit) {
    val colors = LocalVoiceReadColors.current
    Surface(
        shape = themeShape(14.dp),
        color = colors.surfaceElevated,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text("Theme: ${appearance.theme.displayName}", color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("Change colors, fonts and shapes", color = colors.textSecondary, fontSize = 12.sp)
        }
    }
}
