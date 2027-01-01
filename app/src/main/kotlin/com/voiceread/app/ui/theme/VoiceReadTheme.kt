package com.voiceread.app.ui.theme

import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Immutable
data class VoiceReadColors(
    val background: Color,
    val surface: Color,
    val chromeSurface: Color,
    val surfaceElevated: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    /** Text and icons on [accent]. Dark themes have bright accents, where white cannot be read. */
    val onAccent: Color,
    val accentSoft: Color,
    val hairline: Color,
    val activeHighlightBg: Color,
    /** The story text of the sentence being read, on [activeHighlightBg]. */
    val onHighlight: Color,
    val maleBadge: Color,
    val femaleBadge: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    /** The two colours of the theme's backdrop, see [themeBackdrop]. */
    val pattern: Color,
    val patternAlt: Color,
    val isDark: Boolean
)

internal fun palette(
    background: Color,
    surface: Color,
    chromeSurface: Color,
    surfaceElevated: Color,
    textPrimary: Color,
    textSecondary: Color,
    accent: Color,
    onAccent: Color,
    accentSoft: Color,
    hairline: Color,
    activeHighlightBg: Color,
    pattern: Color,
    patternAlt: Color,
    isDark: Boolean,
    onHighlight: Color = textPrimary
): VoiceReadColors {
    // the shared signal colours, nudged until they can be read on this theme's cards
    fun signal(light: Long, dark: Long) = Color(if (isDark) dark else light).readableOn(surface).readableOn(background)
    return VoiceReadColors(
        background = background,
        surface = surface,
        chromeSurface = chromeSurface,
        surfaceElevated = surfaceElevated,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        accent = accent,
        onAccent = onAccent,
        accentSoft = accentSoft,
        hairline = hairline,
        activeHighlightBg = activeHighlightBg,
        onHighlight = onHighlight,
        maleBadge = signal(0xFF0369A1, 0xFF38BDF8),
        femaleBadge = signal(0xFFBE185D, 0xFFF472B6),
        success = signal(0xFF047857, 0xFF6EE7B7),
        warning = signal(0xFF9A5B00, 0xFFF5B84B),
        danger = signal(0xFFB3261E, 0xFFFF8A80),
        pattern = pattern,
        patternAlt = patternAlt,
        isDark = isDark
    )
}

/** WCAG contrast ratio between two opaque colours, 1 to 21. */
fun contrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

/**
 * This colour, moved towards black or white only as far as needed to be read on [ground]. Character
 * colours come from the book, not from the theme, so some would disappear without it.
 */
fun Color.readableOn(ground: Color, ratio: Float = 4.5f): Color {
    if (contrast(this, ground) >= ratio) return this
    val end = if (contrast(Color.Black, ground) > contrast(Color.White, ground)) Color.Black else Color.White
    for (step in 1..20) {
        val moved = lerp(this, end, step / 20f)
        if (contrast(moved, ground) >= ratio) return moved
    }
    return end
}

val LocalVoiceReadColors = staticCompositionLocalOf { Palettes.MORNING_PAPER_LIGHT }
val LocalAppTheme = staticCompositionLocalOf { AppTheme.MORNING_PAPER }

/** The fonts, corners and lines of the theme in use. */
val themeStyle: ThemeStyle
    @Composable @ReadOnlyComposable get() = LocalAppTheme.current.style

/** The shape of a card, chip or button that is [radius] round in the original design. */
@Composable
@ReadOnlyComposable
fun themeShape(radius: Dp): Shape = themeStyle.shape(radius)

@Composable
@ReadOnlyComposable
fun themeBorder(width: Dp, color: Color = LocalVoiceReadColors.current.hairline): BorderStroke =
    BorderStroke(maxOf(width, themeStyle.borderWidth), color)

private const val MAX_CONTROL_SCALE = 1.15f

/** How much larger than the controls the book's text is drawn, to follow the phone's text size in full. */
val LocalReadingScale = staticCompositionLocalOf { 1f }

/** The size of a heading in the theme's display font. Some of them draw small for their size. */
@Composable
@ReadOnlyComposable
fun displaySize(size: TextUnit): TextUnit = size * themeStyle.displayScale

internal fun ThemeStyle.shape(radius: Dp): Shape = when (corners) {
    Corners.ROUND -> RoundedCornerShape(radius * cornerScale)
    Corners.CUT -> (radius * cornerScale).let { CutCornerShape(topStart = it, topEnd = 0.dp, bottomEnd = it, bottomStart = 0.dp) }
}

private fun typographyOf(style: ThemeStyle): Typography {
    val ui = TextStyle(fontFamily = style.ui, letterSpacing = style.uiSpacing.em)
    val control = ui.copy(fontFamily = style.controls)
    val heading = TextStyle(
        fontFamily = if (style.controls == style.ui) style.display else style.controls,
        fontWeight = FontWeight.Bold
    )
    val base = Typography()
    return base.copy(
        headlineSmall = heading.copy(fontSize = 21.sp * style.displayScale, lineHeight = 27.sp * style.displayScale),
        headlineMedium = heading.copy(fontSize = 24.sp * style.displayScale),
        titleLarge = heading.copy(fontSize = 19.sp * style.displayScale),
        titleMedium = control.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp),
        titleSmall = control.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
        // every Text without a style of its own starts from this one
        // Line heights are given as a share of the text's size. Most text on the screens sets its
        // own size and nothing else; with a line height fixed for 17sp, small text sat in lines
        // twice its height.
        bodyLarge = ui.copy(fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = (style.uiLineHeight.value / 17f).em),
        bodyMedium = control.copy(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 1.5.em),
        bodySmall = control.copy(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 1.42.em),
        labelLarge = control.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
        labelMedium = control.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp),
        labelSmall = control.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp)
    )
}

@Composable
fun VoiceReadTheme(theme: AppTheme, dark: Boolean, content: @Composable () -> Unit) {
    val c = theme.colors(dark)
    val style = theme.style
    val scheme = remember(theme, dark) {
        (if (dark) darkColorScheme() else lightColorScheme()).copy(
            primary = c.accent,
            onPrimary = c.onAccent,
            primaryContainer = c.accentSoft,
            onPrimaryContainer = c.accent,
            secondary = c.accent,
            onSecondary = c.onAccent,
            secondaryContainer = c.accentSoft,
            onSecondaryContainer = c.accent,
            tertiary = c.accent,
            onTertiary = c.onAccent,
            background = c.background,
            onBackground = c.textPrimary,
            surface = c.surface,
            onSurface = c.textPrimary,
            surfaceVariant = c.surfaceElevated,
            onSurfaceVariant = c.textSecondary,
            surfaceTint = c.surface,
            surfaceContainerLowest = c.surface,
            surfaceContainerLow = c.surface,
            surfaceContainer = c.surface,
            surfaceContainerHigh = c.surface,
            surfaceContainerHighest = c.surfaceElevated,
            inverseSurface = c.textPrimary,
            inverseOnSurface = c.background,
            inversePrimary = c.accentSoft,
            outline = c.textSecondary,
            outlineVariant = c.hairline,
            error = c.danger,
            onError = c.surface
        )
    }
    val typography = remember(theme) { typographyOf(style) }
    val shapes = remember(theme) {
        fun corner(r: Dp) = if (style.corners == Corners.CUT) {
            CutCornerShape(r * style.cornerScale)
        } else {
            RoundedCornerShape(r * style.cornerScale)
        }
        Shapes(corner(6.dp), corner(8.dp), corner(12.dp), corner(18.dp), corner(26.dp))
    }

    // Buttons, tabs and rows are laid out for text up to a little larger than usual; beyond that
    // they stop fitting and wrap a letter at a time. The phone's text size is followed up to
    // MAX_CONTROL_SCALE for those, and in full for the book's own text (readingScale).
    val density = LocalDensity.current
    val controls = remember(density) { Density(density.density, density.fontScale.coerceAtMost(MAX_CONTROL_SCALE)) }
    CompositionLocalProvider(
        LocalVoiceReadColors provides c,
        LocalAppTheme provides theme,
        LocalDensity provides controls,
        LocalReadingScale provides (density.fontScale / controls.fontScale)
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
    }
}
