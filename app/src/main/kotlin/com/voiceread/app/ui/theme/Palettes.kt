package com.voiceread.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * English fork: the colours of every theme, one light and one dark set each. ThemesTest checks that
 * text stays readable on every surface it is used on: 7:1 for the story, 4.5:1 for the rest.
 */
internal object Palettes {
    val DITHER_LIGHT = palette(
        background = Color(0xFFE4E8E1),
        surface = Color(0xFFF4F6F2),
        chromeSurface = Color(0xFFD6DCD3),
        surfaceElevated = Color(0xFFCBD3C8),
        textPrimary = Color(0xFF14201A),
        textSecondary = Color(0xFF45524A),
        accent = Color(0xFF1F4A36),
        onAccent = Color(0xFFF4F6F2),
        accentSoft = Color(0xFFC9D9CD),
        hairline = Color(0xFF14201A),
        activeHighlightBg = Color(0xFFB5CDBB),
        pattern = Color(0xFFB7C7BA),
        patternAlt = Color(0xFFC4D0C5),
        isDark = false
    )

    val DITHER_DARK = palette(
        background = Color(0xFF101713),
        surface = Color(0xFF18211C),
        chromeSurface = Color(0xFF1C2621),
        surfaceElevated = Color(0xFF26332C),
        textPrimary = Color(0xFFDCEBDF),
        textSecondary = Color(0xFF9DB3A3),
        accent = Color(0xFF9FE0B4),
        onAccent = Color(0xFF0E1A13),
        accentSoft = Color(0xFF20382B),
        hairline = Color(0xFF9FB8A6),
        activeHighlightBg = Color(0xFF274835),
        pattern = Color(0xFF26382E),
        patternAlt = Color(0xFF1C2A22),
        isDark = true
    )

    val CYBERPUNK_LIGHT = palette(
        background = Color(0xFFE3E8F1),
        surface = Color(0xFFF5F7FC),
        chromeSurface = Color(0xFFD3DBEA),
        surfaceElevated = Color(0xFFC8D2E5),
        textPrimary = Color(0xFF10162B),
        textSecondary = Color(0xFF48527A),
        accent = Color(0xFFB3006E),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFF6D3E8),
        hairline = Color(0xFF8C9AC4),
        activeHighlightBg = Color(0xFFFFE94D),
        pattern = Color(0xFFD5DDED),
        patternAlt = Color(0xFFB3006E),
        isDark = false
    )

    val CYBERPUNK_DARK = palette(
        background = Color(0xFF0A0F21),
        surface = Color(0xFF121936),
        chromeSurface = Color(0xFF161E40),
        surfaceElevated = Color(0xFF1F2A55),
        textPrimary = Color(0xFFE4EEFF),
        textSecondary = Color(0xFF9FB0DA),
        accent = Color(0xFF2FE3F2),
        onAccent = Color(0xFF04141C),
        accentSoft = Color(0xFF10394F),
        hairline = Color(0xFF37508F),
        activeHighlightBg = Color(0xFF5A1250),
        pattern = Color(0xFF111A38),
        patternAlt = Color(0xFFFF4FB8),
        isDark = true
    )

    val TYPEWRITER_LIGHT = palette(
        background = Color(0xFFEFEFEA),
        surface = Color(0xFFFAFAF6),
        chromeSurface = Color(0xFFE3E3DC),
        surfaceElevated = Color(0xFFD9D9D0),
        textPrimary = Color(0xFF1D1D22),
        textSecondary = Color(0xFF56565E),
        accent = Color(0xFF3C3A9B),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFDFDFF2),
        hairline = Color(0xFFB9B9AE),
        activeHighlightBg = Color(0xFFD7D8F3),
        pattern = Color(0xFFA9A99D),
        patternAlt = Color(0xFFBDBDB2),
        isDark = false
    )

    val TYPEWRITER_DARK = palette(
        background = Color(0xFF191B22),
        surface = Color(0xFF22252E),
        chromeSurface = Color(0xFF262A34),
        surfaceElevated = Color(0xFF303541),
        textPrimary = Color(0xFFE6E4DA),
        textSecondary = Color(0xFFA6A8AE),
        accent = Color(0xFFAEB2FF),
        onAccent = Color(0xFF14152B),
        accentSoft = Color(0xFF2C2F52),
        hairline = Color(0xFF434956),
        activeHighlightBg = Color(0xFF34386B),
        pattern = Color(0xFF4B5160),
        patternAlt = Color(0xFF3A3F4C),
        isDark = true
    )

    val ELVEN_LIGHT = palette(
        background = Color(0xFFE6EEE6),
        surface = Color(0xFFF6FAF4),
        chromeSurface = Color(0xFFD8E4D8),
        surfaceElevated = Color(0xFFCBDACB),
        textPrimary = Color(0xFF17261E),
        textSecondary = Color(0xFF465B4E),
        accent = Color(0xFF7A5200),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFF0E4C2),
        hairline = Color(0xFFAABFAC),
        activeHighlightBg = Color(0xFFEFDFAE),
        pattern = Color(0xFFA9C2AD),
        patternAlt = Color(0xFFC2B27A),
        isDark = false
    )

    val ELVEN_DARK = palette(
        background = Color(0xFF0E1B19),
        surface = Color(0xFF162724),
        chromeSurface = Color(0xFF1A2E2A),
        surfaceElevated = Color(0xFF233C37),
        textPrimary = Color(0xFFE4EEE2),
        textSecondary = Color(0xFFA0B8AB),
        accent = Color(0xFFE5C877),
        onAccent = Color(0xFF1F1A07),
        accentSoft = Color(0xFF3A3A20),
        hairline = Color(0xFF34544B),
        activeHighlightBg = Color(0xFF4A4522),
        pattern = Color(0xFF274239),
        patternAlt = Color(0xFF6B6335),
        isDark = true
    )

    val AERO_LIGHT = palette(
        background = Color(0xFFDDF1FC),
        surface = Color(0xFFFAFDFF),
        chromeSurface = Color(0xFFC6E6F7),
        surfaceElevated = Color(0xFFBCDFF2),
        textPrimary = Color(0xFF0B2A3F),
        textSecondary = Color(0xFF3B5A6E),
        accent = Color(0xFF00629E),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFCDEBFB),
        hairline = Color(0xFF8CC6E4),
        activeHighlightBg = Color(0xFFC9F0B4),
        pattern = Color(0xFFFFFFFF),
        patternAlt = Color(0xFFD6F2C2),
        isDark = false
    )

    val AERO_DARK = palette(
        background = Color(0xFF052236),
        surface = Color(0xFF0B3350),
        chromeSurface = Color(0xFF0D3A5A),
        surfaceElevated = Color(0xFF144A70),
        textPrimary = Color(0xFFE6F6FF),
        textSecondary = Color(0xFF9FC6DC),
        accent = Color(0xFF6AD0FF),
        onAccent = Color(0xFF022033),
        accentSoft = Color(0xFF0F4A6E),
        hairline = Color(0xFF23648C),
        activeHighlightBg = Color(0xFF1D5C3A),
        pattern = Color(0xFF0F4A6E),
        patternAlt = Color(0xFF0A4A3C),
        isDark = true
    )

    val NEWSROOM_LIGHT = palette(
        background = Color(0xFFF1F0EC),
        surface = Color(0xFFFBFBF8),
        chromeSurface = Color(0xFFE4E3DD),
        surfaceElevated = Color(0xFFD9D8D1),
        textPrimary = Color(0xFF121212),
        textSecondary = Color(0xFF4F4F4C),
        accent = Color(0xFFA3121B),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFF3D9D7),
        hairline = Color(0xFFA7A69F),
        activeHighlightBg = Color(0xFFE9DFA8),
        pattern = Color(0xFF121212),
        patternAlt = Color(0xFF121212),
        isDark = false
    )

    val NEWSROOM_DARK = palette(
        background = Color(0xFF17181A),
        surface = Color(0xFF212326),
        chromeSurface = Color(0xFF25282B),
        surfaceElevated = Color(0xFF303438),
        textPrimary = Color(0xFFECEBE6),
        textSecondary = Color(0xFFA8A9A7),
        accent = Color(0xFFFF938A),
        onAccent = Color(0xFF2A0705),
        accentSoft = Color(0xFF4A2423),
        hairline = Color(0xFF4A4E52),
        activeHighlightBg = Color(0xFF4B4520),
        pattern = Color(0xFFECEBE6),
        patternAlt = Color(0xFFECEBE6),
        isDark = true
    )

    val FAERIE_LIGHT = palette(
        background = Color(0xFFF1E9F6),
        surface = Color(0xFFFCF8FE),
        chromeSurface = Color(0xFFE5D8EE),
        surfaceElevated = Color(0xFFDACAE7),
        textPrimary = Color(0xFF2B1938),
        textSecondary = Color(0xFF625072),
        accent = Color(0xFF8B2A7E),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFF2D3EB),
        hairline = Color(0xFFC6AFD6),
        activeHighlightBg = Color(0xFFCFEBD9),
        pattern = Color(0xFFF2D37A),
        patternAlt = Color(0xFFD59FCB),
        isDark = false
    )

    val FAERIE_DARK = palette(
        background = Color(0xFF20142C),
        surface = Color(0xFF2C1D3B),
        chromeSurface = Color(0xFF322244),
        surfaceElevated = Color(0xFF402E55),
        textPrimary = Color(0xFFF1E6F7),
        textSecondary = Color(0xFFBFA9CD),
        accent = Color(0xFFF4ACE0),
        onAccent = Color(0xFF34092B),
        accentSoft = Color(0xFF54274D),
        hairline = Color(0xFF594270),
        activeHighlightBg = Color(0xFF2A4C45),
        pattern = Color(0xFFF6DC8A),
        patternAlt = Color(0xFFD98FCB),
        isDark = true
    )

    val MINIMALIST_LIGHT = palette(
        background = Color(0xFFFFFFFF),
        surface = Color(0xFFFFFFFF),
        chromeSurface = Color(0xFFF6F6F6),
        surfaceElevated = Color(0xFFEFEFEF),
        textPrimary = Color(0xFF141414),
        textSecondary = Color(0xFF5E5E5E),
        accent = Color(0xFF141414),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFECECEC),
        hairline = Color(0xFFE2E2E2),
        activeHighlightBg = Color(0xFFEAEAEA),
        pattern = Color(0xFFFFFFFF),
        patternAlt = Color(0xFFFFFFFF),
        isDark = false
    )

    val MINIMALIST_DARK = palette(
        background = Color(0xFF000000),
        surface = Color(0xFF101010),
        chromeSurface = Color(0xFF141414),
        surfaceElevated = Color(0xFF1F1F1F),
        textPrimary = Color(0xFFEDEDED),
        textSecondary = Color(0xFFA0A0A0),
        accent = Color(0xFFF2F2F2),
        onAccent = Color(0xFF111111),
        accentSoft = Color(0xFF262626),
        hairline = Color(0xFF2B2B2B),
        activeHighlightBg = Color(0xFF2A2A2A),
        pattern = Color(0xFF000000),
        patternAlt = Color(0xFF000000),
        isDark = true
    )

    val BRUTALIST_LIGHT = palette(
        background = Color(0xFFD4D4CF),
        surface = Color(0xFFECECE8),
        chromeSurface = Color(0xFFC6C6C0),
        surfaceElevated = Color(0xFFB9B9B2),
        textPrimary = Color(0xFF0A0A0A),
        textSecondary = Color(0xFF3C3C39),
        accent = Color(0xFF0A0A0A),
        onAccent = Color(0xFFFFE600),
        accentSoft = Color(0xFFFFE600),
        hairline = Color(0xFF0A0A0A),
        activeHighlightBg = Color(0xFFFFE600),
        pattern = Color(0xFF0A0A0A),
        patternAlt = Color(0xFF0A0A0A),
        isDark = false
    )

    val BRUTALIST_DARK = palette(
        background = Color(0xFF1D1D1B),
        surface = Color(0xFF2A2A27),
        chromeSurface = Color(0xFF32322F),
        surfaceElevated = Color(0xFF3F3F3B),
        textPrimary = Color(0xFFF4F4EF),
        textSecondary = Color(0xFFBDBDB6),
        accent = Color(0xFFFFE600),
        onAccent = Color(0xFF0A0A0A),
        accentSoft = Color(0xFF4A4508),
        hairline = Color(0xFFF4F4EF),
        activeHighlightBg = Color(0xFFFFE600),
        pattern = Color(0xFFF4F4EF),
        patternAlt = Color(0xFFF4F4EF),
        onHighlight = Color(0xFF0A0A0A),
        isDark = true
    )

    val WARM_HUG_LIGHT = palette(
        background = Color(0xFFFBE5DC),
        surface = Color(0xFFFFF6F0),
        chromeSurface = Color(0xFFF5D5C8),
        surfaceElevated = Color(0xFFEFCABB),
        textPrimary = Color(0xFF3B1F1C),
        textSecondary = Color(0xFF77504A),
        accent = Color(0xFFA8324A),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFFBD3CF),
        hairline = Color(0xFFE3B7A8),
        activeHighlightBg = Color(0xFFFFDC9E),
        pattern = Color(0xFFFFD59A),
        patternAlt = Color(0xFFFFEBD0),
        isDark = false
    )

    val WARM_HUG_DARK = palette(
        background = Color(0xFF2B1916),
        surface = Color(0xFF3A2420),
        chromeSurface = Color(0xFF422A25),
        surfaceElevated = Color(0xFF533630),
        textPrimary = Color(0xFFFBE9DE),
        textSecondary = Color(0xFFCFAFA3),
        accent = Color(0xFFFFB38E),
        onAccent = Color(0xFF3B1408),
        accentSoft = Color(0xFF5C362A),
        hairline = Color(0xFF634339),
        activeHighlightBg = Color(0xFF6A4522),
        pattern = Color(0xFF6B3E24),
        patternAlt = Color(0xFF4A2A20),
        isDark = true
    )

    val MORNING_PAPER_LIGHT = palette(
        background = Color(0xFFF5ECE0),
        surface = Color(0xFFFFFCF7),
        chromeSurface = Color(0xFFEDE0CE),
        surfaceElevated = Color(0xFFE7D8C3),
        textPrimary = Color(0xFF201A14),
        textSecondary = Color(0xFF665849),
        accent = Color(0xFF0A6655),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFDCEEE8),
        hairline = Color(0xFFDCCBB4),
        activeHighlightBg = Color(0xFFD5EBE4),
        pattern = Color(0xFFF5ECE0),
        patternAlt = Color(0xFFF5ECE0),
        isDark = false
    )

    val MORNING_PAPER_DARK = palette(
        background = Color(0xFF0D0E12),
        surface = Color(0xFF161922),
        chromeSurface = Color(0xFF141720),
        surfaceElevated = Color(0xFF202533),
        textPrimary = Color(0xFFEAE6DF),
        textSecondary = Color(0xFF9CA3AF),
        accent = Color(0xFF2DD4BF),
        onAccent = Color(0xFF0A1F1C),
        accentSoft = Color(0xFF13332F),
        hairline = Color(0xFF272D3E),
        activeHighlightBg = Color(0xFF173D38),
        pattern = Color(0xFF0D0E12),
        patternAlt = Color(0xFF0D0E12),
        isDark = true
    )

    val WARM_PARCHMENT_LIGHT = palette(
        background = Color(0xFFEEE1C6),
        surface = Color(0xFFF8EEDB),
        chromeSurface = Color(0xFFE5D4B5),
        surfaceElevated = Color(0xFFE0CCA8),
        textPrimary = Color(0xFF2B2118),
        textSecondary = Color(0xFF5F4D37),
        accent = Color(0xFF8E3F06),
        onAccent = Color(0xFFFFFFFF),
        accentSoft = Color(0xFFFAE6C3),
        hairline = Color(0xFFD2BC95),
        activeHighlightBg = Color(0xFFF6D9A5),
        pattern = Color(0xFFEEE1C6),
        patternAlt = Color(0xFFEEE1C6),
        isDark = false
    )

    val WARM_PARCHMENT_DARK = palette(
        background = Color(0xFF211A12),
        surface = Color(0xFF2C2319),
        chromeSurface = Color(0xFF32281D),
        surfaceElevated = Color(0xFF3F3325),
        textPrimary = Color(0xFFF0E4CE),
        textSecondary = Color(0xFFBBA585),
        accent = Color(0xFFF0AA5E),
        onAccent = Color(0xFF2A1503),
        accentSoft = Color(0xFF4A331A),
        hairline = Color(0xFF4C3E2D),
        activeHighlightBg = Color(0xFF573D1B),
        pattern = Color(0xFF211A12),
        patternAlt = Color(0xFF211A12),
        isDark = true
    )

    /** The theater view of the two original themes keeps the indigo it always had. */
    val ORIGINAL_THEATER = palette(
        background = Color(0xFF0A0B10),
        surface = Color(0xFF1A1D2B),
        chromeSurface = Color(0xFF131622),
        surfaceElevated = Color(0xFF23273A),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFF94A3B8),
        accent = Color(0xFFA5B4FC),
        onAccent = Color(0xFF11132A),
        accentSoft = Color(0xFF1E1B4B),
        hairline = Color(0xFF232838),
        activeHighlightBg = Color(0xFF1E1B4B),
        pattern = Color(0xFF0A0B10),
        patternAlt = Color(0xFF0A0B10),
        isDark = true
    )
}
