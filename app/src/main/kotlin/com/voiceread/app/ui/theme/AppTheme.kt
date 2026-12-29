package com.voiceread.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceread.app.R

enum class Corners { ROUND, CUT }

/** What is drawn behind the screens, see [themeBackdrop]. */
enum class Backdrop { NONE, DITHER, GRID, TYPE_SCALE, VINES, SKY, RULES, FIREFLIES, LAMPLIGHT }

/**
 * English fork: everything about a theme that is not a colour.
 *
 * The display font carries the character of the theme and is only used for headings. The story and
 * the controls use fonts chosen to be read for hours; [readerScale] evens out how large they look at
 * the same size, so changing the theme does not change how big the story seems.
 */
@Immutable
class ThemeStyle(
    val display: FontFamily,
    val ui: FontFamily,
    val reader: FontFamily,
    /** Buttons, menus and dialogs. */
    val controls: FontFamily = ui,
    val displayScale: Float = 1f,
    val readerScale: Float = 1f,
    val readerLineHeight: Float = 1.6f,
    /** Letter spacing of the controls, in em. */
    val uiSpacing: Float = 0f,
    val uiLineHeight: TextUnit = 24.sp,
    val corners: Corners = Corners.ROUND,
    val cornerScale: Float = 1f,
    val borderWidth: Dp = 0.dp,
    val glossy: Boolean = false,
    val backdrop: Backdrop = Backdrop.NONE
)

/**
 * A font as separate files for its weights. Weights taken out of one variable font file did not
 * always come out: headings were drawn regular on one screen and bold on the next.
 */
private fun family(regular: Int, semibold: Int, bold: Int): FontFamily = FontFamily(
    Font(regular, FontWeight.Normal), Font(regular, FontWeight.Medium),
    Font(semibold, FontWeight.SemiBold), Font(bold, FontWeight.Bold)
)

/** A display font with a single weight: used as it is for every weight, never thickened artificially. */
private fun single(res: Int): FontFamily =
    FontFamily(listOf(400, 500, 600, 700, 800).map { Font(res, FontWeight(it)) })

private fun pair(regular: Int, bold: Int): FontFamily = family(regular, bold, bold)

private object Fonts {
    val spaceGrotesk = family(R.font.space_grotesk_regular, R.font.space_grotesk_semibold, R.font.space_grotesk_bold)
    val chakraPetch = pair(R.font.chakra_petch, R.font.chakra_petch_semibold)
    val courierPrime = pair(R.font.courier_prime, R.font.courier_prime_bold)
    val openSans = family(R.font.open_sans_regular, R.font.open_sans_semibold, R.font.open_sans_bold)
    val lora = family(R.font.lora_regular, R.font.lora_semibold, R.font.lora_bold)
    val hankenGrotesk = family(R.font.hanken_grotesk_regular, R.font.hanken_grotesk_semibold, R.font.hanken_grotesk_bold)
    val archivo = family(R.font.archivo_regular, R.font.archivo_semibold, R.font.archivo_bold)
    val nunito = family(R.font.nunito_regular, R.font.nunito_semibold, R.font.nunito_bold)
}

private val ORIGINAL_STYLE = ThemeStyle(
    display = FontFamily.Serif,
    ui = FontFamily.Serif,
    reader = FontFamily.Serif,
    controls = FontFamily.SansSerif,
    readerLineHeight = 1.65f,
    uiLineHeight = 29.sp
)

enum class AppTheme(
    val displayName: String,
    private val light: VoiceReadColors,
    private val dark: VoiceReadColors,
    /** The theater view is always dark. */
    val theater: VoiceReadColors,
    val style: ThemeStyle
) {
    MORNING_PAPER(
        "Warm paper", Palettes.MORNING_PAPER_LIGHT, Palettes.MORNING_PAPER_DARK, Palettes.ORIGINAL_THEATER, ORIGINAL_STYLE
    ),
    DITHER(
        "Dither", Palettes.DITHER_LIGHT, Palettes.DITHER_DARK, Palettes.DITHER_DARK,
        ThemeStyle(
            display = single(R.font.jersey10), displayScale = 1.28f,
            ui = Fonts.spaceGrotesk, reader = Fonts.spaceGrotesk,
            cornerScale = 0f, borderWidth = 1.dp, backdrop = Backdrop.DITHER
        )
    ),
    CYBERPUNK(
        "Cyberpunk", Palettes.CYBERPUNK_LIGHT, Palettes.CYBERPUNK_DARK, Palettes.CYBERPUNK_DARK,
        ThemeStyle(
            display = single(R.font.oxanium_bold),
            ui = Fonts.chakraPetch, reader = Fonts.chakraPetch,
            corners = Corners.CUT, cornerScale = 0.5f, borderWidth = 1.dp, backdrop = Backdrop.GRID
        )
    ),
    TYPEWRITER(
        "Typewriter", Palettes.TYPEWRITER_LIGHT, Palettes.TYPEWRITER_DARK, Palettes.TYPEWRITER_DARK,
        ThemeStyle(
            display = single(R.font.special_elite),
            ui = Fonts.courierPrime, uiSpacing = -0.045f,
            reader = Fonts.courierPrime, readerScale = 0.96f, readerLineHeight = 1.62f,
            cornerScale = 0.15f, backdrop = Backdrop.TYPE_SCALE
        )
    ),
    ELVEN(
        "Elven", Palettes.ELVEN_LIGHT, Palettes.ELVEN_DARK, Palettes.ELVEN_DARK,
        ThemeStyle(
            display = single(R.font.cormorant_upright_bold), displayScale = 1.16f,
            ui = pair(R.font.alegreya_sans_medium, R.font.alegreya_sans_bold), uiSpacing = 0.01f,
            reader = pair(R.font.alegreya_regular, R.font.alegreya_bold), readerScale = 1.12f, readerLineHeight = 1.5f,
            cornerScale = 0.7f, backdrop = Backdrop.VINES
        )
    ),
    FRUTIGER_AERO(
        "Frutiger Aero", Palettes.AERO_LIGHT, Palettes.AERO_DARK, Palettes.AERO_DARK,
        ThemeStyle(
            display = Fonts.openSans, ui = Fonts.openSans,
            reader = Fonts.openSans, readerScale = 0.96f, readerLineHeight = 1.65f,
            cornerScale = 1.1f, borderWidth = 1.dp, glossy = true, backdrop = Backdrop.SKY
        )
    ),
    NEWSROOM(
        "Newsroom", Palettes.NEWSROOM_LIGHT, Palettes.NEWSROOM_DARK, Palettes.NEWSROOM_DARK,
        ThemeStyle(
            display = single(R.font.old_standard_bold), displayScale = 1.06f,
            ui = family(R.font.libre_franklin_regular, R.font.libre_franklin_semibold, R.font.libre_franklin_bold),
            reader = pair(R.font.newsreader_regular, R.font.newsreader_bold), readerScale = 1.08f, readerLineHeight = 1.52f,
            cornerScale = 0.1f, backdrop = Backdrop.RULES
        )
    ),
    FAERIE(
        "Faerie", Palettes.FAERIE_LIGHT, Palettes.FAERIE_DARK, Palettes.FAERIE_DARK,
        ThemeStyle(
            display = single(R.font.milonga), ui = Fonts.lora, reader = Fonts.lora, readerLineHeight = 1.65f,
            cornerScale = 1.3f, backdrop = Backdrop.FIREFLIES
        )
    ),
    MINIMALIST(
        "Minimalist", Palettes.MINIMALIST_LIGHT, Palettes.MINIMALIST_DARK, Palettes.MINIMALIST_DARK,
        ThemeStyle(
            display = Fonts.hankenGrotesk, ui = Fonts.hankenGrotesk, reader = Fonts.hankenGrotesk,
            readerLineHeight = 1.65f, cornerScale = 0.5f
        )
    ),
    BRUTALIST(
        "Brutalist", Palettes.BRUTALIST_LIGHT, Palettes.BRUTALIST_DARK, Palettes.BRUTALIST_DARK,
        ThemeStyle(
            display = single(R.font.archivo_black), displayScale = 0.94f,
            ui = Fonts.archivo, reader = Fonts.archivo, readerLineHeight = 1.55f,
            cornerScale = 0f, borderWidth = 2.dp
        )
    ),
    WARM_HUG(
        "A warm hug", Palettes.WARM_HUG_LIGHT, Palettes.WARM_HUG_DARK, Palettes.WARM_HUG_DARK,
        ThemeStyle(
            display = single(R.font.fraunces_soft_bold), ui = Fonts.nunito,
            reader = Fonts.nunito, readerScale = 1.04f, readerLineHeight = 1.62f,
            cornerScale = 1.4f, backdrop = Backdrop.LAMPLIGHT
        )
    ),
    WARM_PARCHMENT(
        "Parchment", Palettes.WARM_PARCHMENT_LIGHT, Palettes.WARM_PARCHMENT_DARK, Palettes.ORIGINAL_THEATER, ORIGINAL_STYLE
    );

    fun colors(dark: Boolean): VoiceReadColors = if (dark) this.dark else light
}

enum class DarkMode(val displayName: String) {
    SYSTEM("Same as phone"),
    LIGHT("Light"),
    DARK("Dark")
}
