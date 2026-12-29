package com.voiceread.app.ui

import androidx.compose.ui.graphics.Color
import com.voiceread.app.ui.theme.AppTheme
import com.voiceread.app.ui.theme.Backdrop
import com.voiceread.app.ui.theme.VoiceReadColors
import com.voiceread.app.ui.theme.contrast
import com.voiceread.app.ui.theme.readableOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemesTest {
    private val sets: List<Triple<String, AppTheme, VoiceReadColors>> = AppTheme.entries.flatMap { t ->
        listOf(
            Triple("${t.displayName} light", t, t.colors(false)),
            Triple("${t.displayName} dark", t, t.colors(true)),
            Triple("${t.displayName} theater", t, t.theater)
        )
    }

    private val problems = mutableListOf<String>()

    private fun need(name: String, what: String, text: Color, ground: Color, ratio: Float) {
        val got = contrast(text, ground)
        if (got < ratio) problems += "$name: $what is %.2f, needs %.1f".format(got, ratio)
    }

    @Test
    fun `text can be read on everything it is put on, in every theme`() {
        for ((name, theme, c) in sets) {
            val grounds = mapOf(
                "background" to c.background, "surface" to c.surface,
                "chrome" to c.chromeSurface, "elevated" to c.surfaceElevated
            )
            for ((where, ground) in grounds) {
                need(name, "text on $where", c.textPrimary, ground, 7f)
                need(name, "small text on $where", c.textSecondary, ground, 4.5f)
            }
            need(name, "the sentence being read", c.onHighlight, c.activeHighlightBg, 7f)
            need(name, "accent on background", c.accent, c.background, 4.5f)
            need(name, "accent on surface", c.accent, c.surface, 4.5f)
            need(name, "accent on chrome", c.accent, c.chromeSurface, 4.5f)
            need(name, "accent on its soft tint", c.accent, c.accentSoft, 4.5f)
            need(name, "text on accent", c.onAccent, c.accent, 4.5f)
            for ((what, colour) in listOf("success" to c.success, "warning" to c.warning, "danger" to c.danger, "male" to c.maleBadge, "female" to c.femaleBadge)) {
                need(name, "$what on surface", colour, c.surface, 4.5f)
                need(name, "$what on background", colour, c.background, 4.5f)
            }
            if (theme.style.backdrop in listOf(Backdrop.DITHER, Backdrop.GRID, Backdrop.LAMPLIGHT)) {
                // these run behind text
                need(name, "text on the backdrop", c.textPrimary, c.pattern, 6f)
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `every character colour is made readable in every theme`() {
        val roles = listOf(
            0xFF4F46E5, 0xFFDB2777, 0xFF0284C7, 0xFF059669, 0xFFD97706, 0xFF7C3AED, 0xFFE11D48, 0xFF0D9488, 0xFFEA580C,
            0xFF2563EB, 0xFF16A34A, 0xFFCA8A04, 0xFF64748B, 0xFF0EA5E9, 0xFFEC4899, 0xFFEAB308, 0xFF22C55E
        ).map { Color(it) }
        for ((name, _, c) in sets) for (role in roles) for (ground in listOf(c.background, c.activeHighlightBg, c.surface)) {
            need(name, "a character's name", role.readableOn(ground), ground, 4.5f)
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `a colour that can already be read is left alone`() {
        assertEquals(Color(0xFF4F46E5), Color(0xFF4F46E5).readableOn(Color.White))
    }

    @Test
    fun `light is light and dark is dark`() {
        for (theme in AppTheme.entries) {
            assertTrue(theme.name, !theme.colors(false).isDark && theme.colors(true).isDark && theme.theater.isDark)
            assertTrue(theme.name, contrast(theme.colors(false).background, Color.Black) > 8f)
            assertTrue(theme.name, contrast(theme.colors(true).background, Color.White) > 13f)
        }
        assertEquals(12, AppTheme.entries.size)
    }
}
