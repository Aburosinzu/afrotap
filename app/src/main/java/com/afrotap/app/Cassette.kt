package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * V17 cassette collection: 9 shells mirroring the 9 records, drawn in
 * Compose Canvas (no asset licence; cover-on-label, spinning reels and
 * tape-pack ratio come free). Equipping a cassette sets hero=cassette —
 * home and results render the cassette instead of the disc; equipping a
 * Record restores hero=disc. Shell gates are CASSETTE_NEED (= VINYL_NEED).
 */
val CASSETTES = listOf(
    "Classic Cream", "Burgundy", "Smoke Clear", "Rose", "Marble",
    "Wood", "Neon Night", "Gold Foil", "Picture",
)

fun cassetteId(sp: SharedPreferences) = sp.getInt("cassette", 0).coerceIn(0, CASSETTES.size - 1)
fun heroIsCassette(sp: SharedPreferences) = sp.getString("hero", "disc") == "cassette"

private class Shell(val body: Color, val label: Color, val stripe: Color, val ink: Color, val clear: Boolean = false)

private fun shellOf(id: Int, accent: Color): Shell = when (id) {
    1 -> Shell(Mat.Burgundy, Mat.OnAccent, Mat.Rose, Mat.Plum)
    2 -> Shell(Color(0xFF2A2E36).copy(alpha = .55f), Color(0xFF11141A).copy(alpha = .65f), Mat.Rose, Mat.Cream, clear = true)
    3 -> Shell(Color(0xFFF2A9BA), Mat.Cream, Mat.Burgundy, Mat.Plum)
    4 -> Shell(Color(0xFFD8DEE6), Mat.Cream, Color(0xFF5B7A99), Mat.Plum)
    5 -> Shell(Color(0xFFB57636), Color(0xFFFFF3D6), Color(0xFF6E401A), Color(0xFF3A2008))
    6 -> Shell(Color(0xFF0B0E1E), Color(0xFF141033), Color(0xFF2CE4FF), Color(0xFFBFF3FF))
    7 -> Shell(Color(0xFFC99700), Color(0xFFFFF3B0), Color(0xFF8A5A00), Color(0xFF4A2E00))
    8 -> Shell(Color(0xFF181018), Mat.OnAccent, accent, Mat.Plum)
    else -> Shell(Color(0xFFFFF3D6), Color.White, Mat.Burgundy, Mat.Plum)
}

/**
 * One cassette, straight on. [w] is the shell width (height = w/1.6).
 * [cover] sits on the label (Picture fills the label with it), [reelAngle]
 * spins both reels, [tapeFrac] 0..1 moves tape from the left pack to the
 * right. R19 label: [label] is the song title and [artist] the artist,
 * both written on the label (wrapping, never clipped), tinted with the
 * cover colour ([accent]) and finished with a cover-art strip along the
 * label's foot — no big AFROTAP label text. A blank/generic label (the
 * collection preview, no song) reads just "SIDE A".
 */
fun DrawScope.cassetteDraw(
    id: Int, cx: Float, cy: Float, w: Float,
    cover: ImageBitmap? = null, reelAngle: Float = 0f, tapeFrac: Float = .35f,
    label: String = "", accent: Color = Mat.Rose, artist: String = "",
) {
    val shell = shellOf(id.coerceIn(0, CASSETTES.size - 1), accent)
    val h = w / 1.6f
    val l = cx - w / 2; val t = cy - h / 2
    val r = CornerRadius(w * .045f)
    val bodyPath = Path().apply { addRoundRect(RoundRect(l, t, l + w, t + h, r)) }
    // soft shadow
    drawPath(Path().apply { addRoundRect(RoundRect(l, t + h * .035f, l + w, t + h * 1.035f, r)) },
        Color.Black.copy(alpha = .35f))
    // shell body (+ real texture where the shell calls for it)
    drawPath(bodyPath, Brush.verticalGradient(
        listOf(lerp(shell.body, Color.White, .18f), shell.body, lerp(shell.body, Color.Black, .22f)), t, t + h))
    clipPath(bodyPath) {
        when (id) {
            4 -> textureRect(Elements.texMarble, Offset(l, t), Size(w, h), .8f)
            5 -> textureRect(Elements.texWood, Offset(l, t), Size(w, h), .75f)
            7 -> textureRect(Elements.texFoil, Offset(l, t), Size(w, h), .55f)
            6 -> drawRect(Brush.verticalGradient(
                listOf(Color(0xFF2CE4FF).copy(alpha = .18f), Color.Transparent, Color(0xFFFF4F9A).copy(alpha = .16f)), t, t + h),
                Offset(l, t), Size(w, h))
        }
        // glass sheen, frosted-glass language
        drawRect(Brush.linearGradient(
            listOf(Color.White.copy(alpha = .20f), Color.Transparent),
            Offset(l, t), Offset(l + w * .55f, t + h * .7f)), Offset(l, t), Size(w, h))
    }
    drawPath(bodyPath, Color.White.copy(alpha = if (shell.clear) .35f else .18f), style = Stroke(w * .006f))

    // label panel
    val labL = l + w * .055f; val labT = t + h * .09f
    val labW = w * .89f; val labH = h * .62f
    val labPath = Path().apply { addRoundRect(RoundRect(labL, labT, labL + labW, labT + labH, CornerRadius(w * .03f))) }
    if (id == 8 && cover != null) {
        clipPath(labPath) {
            drawImage(cover, dstOffset = IntOffset(labL.toInt(), labT.toInt()),
                dstSize = IntSize(labW.toInt(), labH.toInt()))
            drawRect(Color.Black.copy(alpha = .18f), Offset(labL, labT), Size(labW, labH))
        }
    } else {
        drawPath(labPath, shell.label)
        if (cover != null && id != 2) clipPath(labPath) {
            // cover wash on the label, kept pale so the writing stays readable
            drawImage(cover, dstOffset = IntOffset(labL.toInt(), labT.toInt()),
                dstSize = IntSize(labW.toInt(), labH.toInt()), alpha = .28f)
            drawRect(shell.label.copy(alpha = .55f), Offset(labL, labT), Size(labW, labH))
            // cover colour tint over the wash (R19: label in cover colours)
            drawRect(accent.copy(alpha = .14f), Offset(labL, labT), Size(labW, labH))
        }
    }
    // R19 cover-art strip along the label's foot (centre-cropped, never
    // stretched), with a thin cover-colour rule above it. No cover: the
    // shell's own stripe stands in, so collection previews keep identity.
    clipPath(labPath) {
        val stripT = labT + labH * .80f; val stripH = labH * .20f
        if (cover != null) {
            val target = labW / stripH
            val srcW: Int; val srcH: Int
            if (cover.width.toFloat() / cover.height > target) {
                srcH = cover.height; srcW = (cover.height * target).toInt().coerceIn(1, cover.width)
            } else {
                srcW = cover.width; srcH = (cover.width / target).toInt().coerceIn(1, cover.height)
            }
            drawImage(cover,
                srcOffset = IntOffset((cover.width - srcW) / 2, (cover.height - srcH) / 2),
                srcSize = IntSize(srcW, srcH),
                dstOffset = IntOffset(labL.toInt(), stripT.toInt()),
                dstSize = IntSize(labW.toInt(), stripH.toInt()))
            drawRect(Color.Black.copy(alpha = .12f), Offset(labL, stripT), Size(labW, stripH))
        } else {
            drawRect(shell.stripe, Offset(labL, stripT), Size(labW, stripH))
        }
        drawRect(accent, Offset(labL, stripT - labH * .035f), Size(labW, labH * .035f))
        if (id == 6) drawRect(Color(0xFFFF4F9A), Offset(labL, labT + labH * .74f), Size(labW, labH * .06f))
    }
    drawPath(labPath, Color.Black.copy(alpha = .18f), style = Stroke(w * .005f))

    // window + tape packs + reels
    val winW = w * .62f; val winH = h * .30f
    val winL = cx - winW / 2; val winT = t + h * .30f
    val winPath = Path().apply { addRoundRect(RoundRect(winL, winT, winL + winW, winT + winH, CornerRadius(winH / 2))) }
    drawPath(winPath, Color(0xFF0B0B0E).copy(alpha = if (shell.clear) .75f else .92f))
    val reelY = winT + winH / 2
    val reelLX = cx - w * .205f; val reelRX = cx + w * .205f
    val frac = tapeFrac.coerceIn(0f, 1f)
    val packBase = winH * .46f
    val packL = packBase * (1.12f - .52f * frac)
    val packR = packBase * (.60f + .52f * frac)
    clipPath(winPath) {
        // tape line between the packs
        drawLine(Color(0xFF3A2415), Offset(reelLX, reelY + packL * .82f),
            Offset(reelRX, reelY + packR * .82f), w * .012f)
        for ((rx, pack) in listOf(reelLX to packL, reelRX to packR)) {
            drawCircle(Color(0xFF2A1A10), pack, Offset(rx, reelY))
            drawCircle(Color(0xFF4A2E1A), pack, Offset(rx, reelY), style = Stroke(w * .008f))
            drawCircle(Color(0xFF1A0F08), pack * .72f, Offset(rx, reelY))
        }
    }
    for ((rx, pack) in listOf(reelLX to packL, reelRX to packR)) {
        val hub = winH * .30f
        // emptier reel spins faster, like the real thing
        val ang = reelAngle * (packBase / maxOf(pack, 1f))
        rotate(ang, Offset(rx, reelY)) {
            for (k in 0 until 6) {
                val a = k * 1.0472f
                drawLine(shell.ink.copy(alpha = .9f),
                    Offset(rx + cos(a) * hub * .35f, reelY + sin(a) * hub * .35f),
                    Offset(rx + cos(a) * hub, reelY + sin(a) * hub), w * .016f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
        drawCircle(shell.label, hub * .42f, Offset(rx, reelY))
        drawCircle(shell.ink, hub * .42f, Offset(rx, reelY), style = Stroke(w * .006f))
        drawCircle(shell.ink, hub * .14f, Offset(rx, reelY))
    }
    drawPath(winPath, Color.White.copy(alpha = .22f), style = Stroke(w * .005f))

    // trapezoid bottom edge (the cassette's chin)
    val chin = Path().apply {
        moveTo(l + w * .16f, t + h); lineTo(l + w * .24f, t + h * .84f)
        lineTo(l + w * .76f, t + h * .84f); lineTo(l + w * .84f, t + h); close()
    }
    drawPath(chin, lerp(shell.body, Color.Black, .18f).copy(alpha = if (shell.clear) .7f else 1f))
    drawPath(chin, Color.Black.copy(alpha = .22f), style = Stroke(w * .005f))
    for (fx in listOf(.36f, .5f, .64f))
        drawCircle(Color.Black.copy(alpha = .35f), w * .014f, Offset(l + w * fx, t + h * .925f))

    // corner screws
    for ((fx, fy) in listOf(.035f to .07f, .965f to .07f, .035f to .93f, .965f to .93f)) {
        val c = Offset(l + w * fx, t + h * fy)
        drawCircle(Color.Black.copy(alpha = .28f), w * .016f, c)
        drawCircle(Color.White.copy(alpha = .35f), w * .016f, c, style = Stroke(w * .004f))
        drawLine(Color.Black.copy(alpha = .4f), Offset(c.x - w * .010f, c.y), Offset(c.x + w * .010f, c.y), w * .005f)
    }

    // R19 hand-written label: song title + artist above the window,
    // wrapping and shrinking to fit — never truncated, never clipped.
    // No big AFROTAP text anywhere on the label.
    val rawTitle = label.trim()
    val title = when {
        rawTitle.isEmpty() -> "SIDE A"
        artist.isBlank() && rawTitle.uppercase().startsWith("AFROTAP") -> "SIDE A"
        else -> rawTitle.uppercase()
    }
    val artistLine = artist.trim()
    val ink = if (id == 8 && cover != null) Color.White else shell.ink
    if (id == 8 && cover != null) clipPath(labPath) {
        // scrim behind the writing so it stays readable on full-bleed art
        drawRect(Color.Black.copy(alpha = .38f), Offset(labL, labT), Size(labW, winT - labT))
    }
    // measure with the same paint text() draws with (centred, fake-bold)
    fun measure(s: String, size: Float, spacing: Float): Float {
        paint.typeface = null; paint.textSize = size; paint.letterSpacing = spacing
        return paint.measureText(s)
    }
    fun wrap(s: String, size: Float, spacing: Float, maxW: Float): List<String> {
        val lines = ArrayList<String>(); var line = ""
        for (word in s.split(" ").filter { it.isNotEmpty() }) {
            var rest = word
            while (measure(rest, size, spacing) > maxW && rest.length > 1) {
                var n = rest.length
                while (n > 1 && measure(rest.substring(0, n), size, spacing) > maxW) n--
                if (line.isNotEmpty()) { lines.add(line); line = "" }
                lines.add(rest.substring(0, n)); rest = rest.substring(n)
            }
            val cand = if (line.isEmpty()) rest else "$line $rest"
            if (measure(cand, size, spacing) <= maxW) line = cand
            else { if (line.isNotEmpty()) lines.add(line); line = rest }
        }
        if (line.isNotEmpty()) lines.add(line)
        return lines.ifEmpty { listOf("") }
    }
    val textMaxW = labW * .88f
    val zoneT = labT + h * .018f
    val zoneH = (winT - h * .012f) - zoneT
    var titleSize = min(w * .050f, h * .115f)
    var titleLines: List<String>; var artistLines: List<String>; var artistSize: Float
    while (true) {
        titleLines = wrap(title, titleSize, .03f, textMaxW)
        artistSize = titleSize * .62f
        artistLines = if (artistLine.isEmpty()) emptyList()
            else wrap(artistLine, artistSize, .06f, textMaxW)
        val blockH = titleLines.size * titleSize * 1.16f +
            if (artistLines.isEmpty()) 0f
            else titleSize * .28f + artistLines.size * artistSize * 1.16f
        if (blockH <= zoneH || titleSize <= h * .045f) break
        titleSize *= .92f
    }
    val blockH = titleLines.size * titleSize * 1.16f +
        if (artistLines.isEmpty()) 0f
        else titleSize * .28f + artistLines.size * artistSize * 1.16f
    var ty = zoneT + (zoneH - blockH) / 2
    for (line in titleLines) {
        ty += titleSize
        text(line, cx, ty, titleSize, ink, .03f)
        ty += titleSize * .16f
    }
    if (artistLines.isNotEmpty()) {
        ty += titleSize * .28f - titleSize * .16f
        for (line in artistLines) {
            ty += artistSize
            text(line, cx, ty, artistSize, ink.copy(alpha = .88f), .06f)
            ty += artistSize * .16f
        }
    }
    paint.letterSpacing = 0f
    // side marker only — the strip below carries the cover art
    text("A", l + w * .085f, t + h * .80f, h * .11f,
        if (shell.clear || id == 6) Mat.Cream else shell.ink)
}

/** Home/results hero cassette: reels turn while [spin] (settled page).
 *  [label] is the song title, [artist] the artist — both on the label. */
@Composable fun CassetteHero(
    id: Int, cover: ImageBitmap?, accent: Color, label: String,
    modifier: Modifier = Modifier, spin: Boolean = true, tapeFrac: Float = .35f,
    artist: String = "",
) {
    var ang by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spin) {
        if (spin) {
            var last = -1L
            while (true) withFrameMillis { ms ->
                if (last >= 0) ang = (ang + (ms - last) * .09f) % 360f
                last = ms
            }
        }
    }
    Canvas(modifier) {
        val w = min(size.width, size.height * 1.6f) * .98f
        cassetteDraw(id, size.width / 2, size.height / 2, w, cover, ang, tapeFrac, label, accent, artist = artist)
    }
}
