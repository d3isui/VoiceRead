package com.voiceread.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.random.Random

/**
 * English fork: the background of the app in the current theme. Nothing here moves, and everything
 * strong stays in the margins or behind the header, so it never competes with the story.
 */
@Composable
fun Modifier.themeBackdrop(): Modifier {
    val c = LocalVoiceReadColors.current
    val kind = themeStyle.backdrop
    val top = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val base = this.background(c.background)
    if (kind == Backdrop.NONE) return base
    return base.drawWithCache {
        when (kind) {
            Backdrop.DITHER -> dither(c, top)
            Backdrop.GRID -> grid(c, top)
            Backdrop.TYPE_SCALE -> typeScale(c, top)
            Backdrop.VINES -> vines(c)
            Backdrop.SKY -> sky(c)
            Backdrop.RULES -> onDrawBehind {
                val inset = 20.dp.toPx()
                drawRect(c.pattern, Offset(inset, top + 1.dp.toPx()), Size(size.width - inset * 2, 3.dp.toPx()))
                drawRect(c.pattern, Offset(inset, top + 6.dp.toPx()), Size(size.width - inset * 2, 1.dp.toPx()))
            }
            Backdrop.FIREFLIES -> fireflies(c, top)
            Backdrop.LAMPLIGHT -> {
                val lamp = Offset(size.width * 0.85f, 0f)
                val glow = Brush.radialGradient(listOf(c.pattern, c.pattern.copy(alpha = 0f)), lamp, size.width * 0.95f)
                onDrawBehind { drawRect(glow) }
            }
            Backdrop.NONE -> onDrawBehind { }
        }
    }
}

/** The glassy shine of Frutiger Aero on buttons and bars; nothing in the other themes. */
@Composable
fun Modifier.themeGloss(): Modifier {
    if (!themeStyle.glossy) return this
    val strength = if (LocalVoiceReadColors.current.isDark) 0.22f else 0.34f
    return drawWithContent {
        drawRect(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = strength),
                0.48f to Color.White.copy(alpha = strength * 0.35f),
                0.5f to Color.Transparent,
                1f to Color.White.copy(alpha = strength * 0.3f),
                endY = size.height
            )
        )
        drawContent()
    }
}

private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

/** Ordered dithering, the way one-bit screens drew a gradient: from the top edge and the bottom edge inwards. */
private fun CacheDrawScope.dither(c: VoiceReadColors, top: Float): DrawResult {
    val cell = ceil(2.6.dp.toPx())
    fun band(height: Float, start: Float, fromTop: Boolean): ImageBitmap {
        val rows = (height / cell).toInt().coerceAtLeast(1)
        val cols = ceil(size.width / cell).toInt().coerceAtLeast(1)
        val image = ImageBitmap((cols * cell).toInt(), (rows * cell).toInt())
        val canvas = Canvas(image)
        val paint = Paint().apply { color = c.pattern; isAntiAlias = false }
        for (row in 0 until rows) {
            val density = start * (1f - row.toFloat() / rows)
            val y = (if (fromTop) row else rows - 1 - row) * cell
            for (col in 0 until cols) {
                if (density > (BAYER[(row % 4) * 4 + col % 4] + 0.5f) / 16f) {
                    canvas.drawRect(Rect(col * cell, y, (col + 1) * cell, y + cell), paint)
                }
            }
        }
        return image
    }
    // the dense part stays behind the status bar, clear of the small print in the header
    val header = band(top + 26.dp.toPx(), 0.62f, fromTop = true)
    val footer = band(110.dp.toPx(), 0.5f, fromTop = false)
    return onDrawBehind {
        drawImage(header)
        drawImage(footer, Offset(0f, size.height - footer.height))
    }
}

private fun CacheDrawScope.grid(c: VoiceReadColors, top: Float): DrawResult {
    val step = 28.dp.toPx()
    val edge = 6.dp.toPx()
    val arm = 34.dp.toPx()
    val cut = 8.dp.toPx()
    fun corner(x: Float, y: Float, dx: Float, dy: Float) = Path().apply {
        moveTo(x, y + dy * arm)
        lineTo(x, y + dy * cut)
        lineTo(x + dx * cut, y)
        lineTo(x + dx * arm * 2, y)
    }
    val upper = corner(edge, top + 2.dp.toPx(), 1f, 1f)
    val lower = corner(size.width - edge, size.height - edge, -1f, -1f)
    val stroke = Stroke(2.dp.toPx())
    return onDrawBehind {
        var x = 0f
        while (x < size.width) {
            drawLine(c.pattern, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            x += step
        }
        var y = 0f
        while (y < size.height) {
            drawLine(c.pattern, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            y += step
        }
        drawPath(upper, c.patternAlt, style = stroke)
        drawPath(lower, c.patternAlt, style = stroke)
    }
}

/** The carriage scale that runs above the paper of a typewriter. */
private fun CacheDrawScope.typeScale(c: VoiceReadColors, top: Float): DrawResult = onDrawBehind {
    val inset = 20.dp.toPx()
    val step = 6.5.dp.toPx()
    var x = inset
    var i = 0
    while (x <= size.width - inset) {
        val length = if (i % 10 == 0) 8.dp else if (i % 5 == 0) 5.5.dp else 3.dp
        drawLine(c.pattern, Offset(x, top), Offset(x, top + length.toPx()), 1.dp.toPx())
        x += step
        i++
    }
}

/** Two strands woven down each margin, with a leaf in every fourth loop. */
private fun CacheDrawScope.vines(c: VoiceReadColors): DrawResult {
    val centre = 8.dp.toPx()
    val sway = 4.5.dp.toPx()
    val turn = 22.dp.toPx()
    val sides = listOf(centre, size.width - centre)
    fun strand(x: Float, phase: Double) = Path().apply {
        moveTo(x + sway * sin(phase).toFloat(), 0f)
        var y = 0f
        while (y <= size.height) {
            lineTo(x + sway * sin(y / turn + phase).toFloat(), y)
            y += 2.dp.toPx()
        }
    }
    val first = sides.map { strand(it, 0.0) }
    val second = sides.map { strand(it, PI) }
    val leaves = Path().apply {
        val half = 7.dp.toPx()
        val width = 5.dp.toPx()
        sides.forEach { x ->
            var y = turn * (PI / 2).toFloat()
            while (y < size.height) {
                moveTo(x, y - half)
                quadraticTo(x + width, y, x, y + half)
                quadraticTo(x - width, y, x, y - half)
                y += turn * (2 * PI).toFloat()
            }
        }
    }
    val stroke = Stroke(1.3.dp.toPx())
    return onDrawBehind {
        first.forEach { drawPath(it, c.pattern, style = stroke) }
        second.forEach { drawPath(it, c.patternAlt, style = stroke) }
        drawPath(leaves, c.pattern)
    }
}

/** Open sky over grass, and bubbles. x and y are parts of the screen, the radius is in dp. */
private fun CacheDrawScope.sky(c: VoiceReadColors): DrawResult {
    val ground = Brush.verticalGradient(0f to c.background, 0.55f to c.background, 1f to c.patternAlt)
    val bubbles = listOf(
        Triple(0.92f, 0.07f, 38), Triple(0.74f, 0.02f, 16), Triple(0.05f, 0.86f, 30),
        Triple(0.96f, 0.62f, 20), Triple(0.5f, 0.95f, 46), Triple(0.82f, 0.82f, 12)
    ).map { (x, y, r) ->
        val centre = Offset(size.width * x, size.height * y)
        val radius = r.dp.toPx()
        val light = Offset(centre.x - radius * 0.3f, centre.y - radius * 0.35f)
        Triple(
            centre, radius,
            Brush.radialGradient(
                0f to c.pattern.copy(alpha = 0.65f), 0.7f to c.pattern.copy(alpha = 0.2f), 1f to c.pattern.copy(alpha = 0.6f),
                center = light, radius = radius * 1.4f
            )
        )
    }
    return onDrawBehind {
        drawRect(ground)
        bubbles.forEach { (centre, radius, brush) -> drawCircle(brush, radius, centre) }
    }
}

private fun CacheDrawScope.fireflies(c: VoiceReadColors, top: Float): DrawResult {
    val random = Random(77)
    val lights = List(22) { i ->
        // a few drift along the top, the rest keep to the margins
        val x = when {
            i < 7 -> random.nextFloat()
            i % 2 == 0 -> random.nextFloat() * 0.035f
            else -> 0.965f + random.nextFloat() * 0.035f
        }
        val y = if (i < 7) random.nextFloat() * (top + 10.dp.toPx()) else random.nextFloat() * size.height
        val radius = (5f + 7f * random.nextFloat()).dp.toPx()
        val centre = Offset(x * size.width, y)
        val colour = if (i % 3 == 0) c.patternAlt else c.pattern
        Triple(
            centre, radius,
            Brush.radialGradient(
                0f to colour, 0.22f to colour.copy(alpha = 0.6f), 1f to colour.copy(alpha = 0f),
                center = centre, radius = radius
            )
        )
    }
    return onDrawBehind { lights.forEach { (centre, radius, brush) -> drawCircle(brush, radius, centre) } }
}
