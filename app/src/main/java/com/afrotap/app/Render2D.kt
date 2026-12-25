package com.afrotap.app

import android.os.SystemClock
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.*

val paint = android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = false }
fun DrawScope.text(s: String, x: Float, y: Float, size: Float, c: Color, spacing: Float = 0f) { paint.typeface = null; paint.textSize = size; paint.color = c.toArgb(); paint.letterSpacing = spacing; drawContext.canvas.nativeCanvas.drawText(s, x, y, paint) }
/** Agu Display canvas text; falls back to default face pre-API 26. */
fun DrawScope.textAgu(s: String, x: Float, y: Float, size: Float, c: Color, spacing: Float = 0f) {
    paint.typeface = Elements.aguTypeface; paint.textSize = size; paint.color = c.toArgb(); paint.letterSpacing = spacing
    drawContext.canvas.nativeCanvas.drawText(s, x, y, paint); paint.typeface = null
}

fun stageAt(st: List<Double>, T: Double): Int { var i = 0; for (k in st.indices) if (st[k] <= T) i = k; return i }
/** The screen colour moves through the cover's colours as the song goes deeper, easing between stages. */
fun stageColor(th: Th, st: List<Double>, T: Double): Color {
    val i = stageAt(st, T); val c = th.stages[i % th.stages.size]
    return if (i > 0 && T - st[i] < 1.5) lerp(th.stages[(i - 1) % th.stages.size], c, ((T - st[i]) / 1.5).toFloat().coerceIn(0f, 1f)) else c
}
fun stageLabel(st: List<Double>, T: Double): String { val i = stageAt(st, T); return if (st.size <= 1) "STAGE 1" else if (i == 0) "INTRO" else if (i == st.size - 1) "FINAL STAGE" else "STAGE ${i + 1}" }
/** Judgement colours deepen on the light rack for contrast. */
fun judgeColor(t: String): Color = if (Mat.light) when {
    t.startsWith("Perfect") -> Color(0xFF0B8A4B)
    t.startsWith("Great") -> Color(0xFF0B6FA8)
    t.startsWith("Too") -> Color(0xFFA86E00)
    t.startsWith("SHIELD") -> Color(0xFF0B7E99)
    else -> Color(0xFFD92B2B)
} else when {
    t.startsWith("Perfect") -> Color(0xFF5CFF9D)
    t.startsWith("Great") -> Color(0xFF6FD8FF)
    t.startsWith("Too") -> Color(0xFFFFD166)
    t.startsWith("SHIELD") -> Color(0xFF7FE7FF)
    else -> Color(0xFFFF5C5C)
}

/**
 * V29 light rack: the stage colour is picked to glow on a dark
 * rack, so on white it washed out to grey/pastel. Same hue,
 * saturation floored and value capped into the vivid band —
 * saturated adaptive song-colour tiles on the white rack. A
 * near-grey cover has no hue to keep, so it borrows burgundy's.
 * Dark mode never calls this.
 */
fun saturatedTile(c: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(
        (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsv)
    if (hsv[1] < .14f) { // grey/black/white cover: burgundy hue
        android.graphics.Color.RGBToHSV(0x80, 0x18, 0x2C, hsv)
    }
    hsv[1] = hsv[1].coerceIn(.72f, .96f)
    hsv[2] = hsv[2].coerceIn(.52f, .90f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

// Score-disc geometry (fractions of the game Canvas size). V12: the disc is
// display only — fever arms itself at a full bar, there is nothing to tap.
// V38 compact HUD: smaller disc, score stays the hero, multiplier /
// stage / combo step down under it — lanes get the room back.
object FeverDisc { const val CX = .5f; const val CY = .10f; const val R_W = .21f }

// Fever-bar geometry (fractions of the game Canvas height), shared with
// Screens.kt so its touch-exclusion strip always matches the drawn bar.
// R13-2b: shifted up out of the pad tap zone (was .30H-.84H).
object FeverBar { const val TOP = .16f; const val BOT = .62f }

/** Polygon with rounded corners, so tiles and pads can follow the slanted lane edges exactly. */
fun roundedPoly(p: List<Offset>, r: Float): Path {
    val path = Path(); val n = p.size
    for (i in 0 until n) {
        val a = p[(i + n - 1) % n]; val b = p[i]; val c = p[(i + 1) % n]
        val abx = a.x - b.x; val aby = a.y - b.y; val cbx = c.x - b.x; val cby = c.y - b.y
        val la = sqrt(abx * abx + aby * aby); val lc = sqrt(cbx * cbx + cby * cby); val rr = min(r, min(la, lc) / 2)
        val x1 = b.x + abx / la * rr; val y1 = b.y + aby / la * rr; val x2 = b.x + cbx / lc * rr; val y2 = b.y + cby / lc * rr
        if (i == 0) path.moveTo(x1, y1) else path.lineTo(x1, y1)
        path.quadraticTo(b.x, b.y, x2, y2)
    }
    path.close(); return path
}


// ------------------------------------------------------------------
// V43 physical per-glyph effects. The equipped style behaves like
// its material ON each letter/digit — flame tongues rooted at the
// glyph baseline and licking past its top, rain streaks landing
// on the cap height with drips off the baseline, sparks born at
// glyph corners, a star circling its own glyph, gold glints,
// ripple arcs from each baseline, mic-drop dust. Not tint+shine
// (that read as light colour/light text), and never a ring or
// orbit around the whole word. Pure function of time + a
// deterministic per-glyph hash: no state, no allocation beyond
// small paths, <=3 primitives per glyph per pass.
// ------------------------------------------------------------------

/** Normalise judge/combo ids to one material name. */
private fun fxMaterial(style: String): String = when (style) {
    "combo_flame" -> "flame"
    "combo_firstrains", "judge_ripple" -> "water"
    "combo_sparks" -> "sparks"
    "combo_swirl" -> "swirl"
    "judge_neon" -> "neon"
    "judge_gold" -> "gold"
    "judge_mic" -> "mic"
    else -> "classic"
}

private fun fxHash(seed: Int, k: Int): Float {
    var h = seed * 2654435761L + k * 40503L + 7919L
    h = h xor (h shr 13); h *= 1274126177L; h = h xor (h shr 16)
    return ((h and 0xFFFFFF) % 1000) / 1000f
}

/** Underlay pass: drawn behind the glyph (flame body, rain, arcs). */
private fun DrawScope.glyphFxUnder(
    material: String, cx: Float, baseline: Float, size: Float,
    alpha: Float, nowMs: Float, seed: Int, k: Float,
) {
    if (alpha <= 0f || k <= 0f) return
    val cap = size * .72f
    when (material) {
        "flame" -> {
            // 3 tongues rooted at the baseline, tips past the cap
            // height, each flickering on its own phase.
            val cols = listOf(
                Color(0xFFFF3D00), Color(0xFFFF8A00), Color(0xFFFFD54F))
            for (t in 0..2) {
                val fx = cx + (t - 1) * size * .20f
                val flick = .78f + .34f * sin(
                    nowMs / (70f + t * 23f) + seed * 1.7f + t * 2.1f)
                val hgt = size * (1.05f - t * .16f) * flick * k
                val sway = sin(nowMs / 110f + seed + t * 1.3f) *
                    size * .10f
                val wHalf = size * (.20f - t * .035f)
                val path = Path().apply {
                    moveTo(fx - wHalf, baseline)
                    quadraticTo(fx - wHalf * .7f,
                        baseline - hgt * .55f, fx + sway,
                        baseline - hgt)
                    quadraticTo(fx + wHalf * .7f,
                        baseline - hgt * .55f, fx + wHalf, baseline)
                    close()
                }
                drawPath(path, cols[t].copy(
                    alpha = alpha * (.55f + t * .16f) * k))
            }
        }
        "water" -> {
            // rain streaks falling onto the cap height + a puddle
            // ellipse gathering under the glyph.
            val rain = Color(0xFF7FE7FF)
            for (t in 0..2) {
                val rx = cx + (fxHash(seed, t) - .5f) * size * .8f
                val fall = ((nowMs / 2.6f + fxHash(seed, t + 9) *
                    size * 2f) % (size * 1.5f))
                val ry = baseline - cap - size * .55f + fall
                if (ry < baseline - cap * .2f) drawLine(
                    rain.copy(alpha = alpha * .65f * k),
                    Offset(rx, ry), Offset(rx - size * .05f,
                        ry + size * .30f), size * .045f,
                    StrokeCap.Round)
            }
            drawOval(rain.copy(alpha = alpha * .30f * k),
                Offset(cx - size * .34f, baseline + size * .03f),
                Size(size * .68f, size * .11f))
        }
        "ripple" -> Unit // water material covers ripple arcs below
        "mic" -> {
            // dust ticks kicked out at the baseline on landing
            val dust = Color(0xFFFFC9D6)
            for (side in listOf(-1f, 1f)) for (t in 0..1) {
                val dx = side * size * (.30f + t * .16f)
                drawLine(dust.copy(alpha = alpha * .7f * k),
                    Offset(cx + dx, baseline),
                    Offset(cx + dx + side * size * .14f,
                        baseline - size * (.06f + t * .07f)),
                    size * .04f, StrokeCap.Round)
            }
        }
    }
    if (material == "water") {
        // ripple arcs expanding from this glyph's baseline
        val rain = Color(0xFF7FE7FF)
        for (t in 0..1) {
            val ph = ((nowMs / 620f + fxHash(seed, t + 20)) % 1f)
            val rw = size * (.18f + ph * .42f)
            drawArc(rain.copy(alpha = alpha * (1f - ph) * .55f * k),
                0f, 180f, false,
                Offset(cx - rw, baseline - rw * .34f),
                Size(rw * 2, rw * .68f),
                style = Stroke(size * .04f, cap = StrokeCap.Round))
        }
    }
}

/** Overlay pass: drawn over the glyph (embers, drips, glints). */
private fun DrawScope.glyphFxOver(
    material: String, cx: Float, baseline: Float, size: Float,
    alpha: Float, nowMs: Float, seed: Int, k: Float,
) {
    if (alpha <= 0f || k <= 0f) return
    val cap = size * .72f
    when (material) {
        "flame" -> {
            // embers rising off the glyph top, shrinking as they go
            for (t in 0..1) {
                val ph = ((nowMs / (520f + t * 170f) +
                    fxHash(seed, t + 30)) % 1f)
                val ex = cx + (fxHash(seed, t + 40) - .5f) *
                    size * .6f + sin(nowMs / 90f + t * 2f) * size * .06f
                val ey = baseline - cap - ph * size * .85f
                drawCircle(
                    Color(0xFFFFB74D).copy(
                        alpha = alpha * (1f - ph) * .9f * k),
                    size * .055f * (1f - ph * .6f), Offset(ex, ey))
            }
        }
        "water" -> {
            // droplets dripping off the baseline, stretching then
            // falling — the letter behaves like it is wet.
            val rain = Color(0xFFB3F0FF)
            for (t in 0..1) {
                val ph = ((nowMs / (700f + t * 260f) +
                    fxHash(seed, t + 50)) % 1f)
                val dx = cx + (fxHash(seed, t + 60) - .5f) * size * .7f
                val dy = baseline + ph * ph * size * .55f
                drawOval(rain.copy(alpha = alpha * (1f - ph) * .95f * k),
                    Offset(dx - size * .045f, dy),
                    Size(size * .09f, size * (.13f + ph * .12f)))
            }
        }
        "sparks" -> {
            // spark crosses born at the glyph's top corners on
            // short gravity arcs, twinkling out.
            for (t in 0..2) {
                val ph = ((nowMs / (430f + t * 130f) +
                    fxHash(seed, t + 70)) % 1f)
                val sx = cx + (fxHash(seed, t + 80) - .5f) * size * .95f
                val sy = baseline - cap + ph * ph * size * .5f -
                    ph * size * .35f
                val r = size * .11f * (1f - ph) * k
                if (r > 1f) {
                    val c = Color(0xFFFFC53D).copy(
                        alpha = alpha * (1f - ph))
                    drawLine(c, Offset(sx - r, sy), Offset(sx + r, sy),
                        size * .04f, StrokeCap.Round)
                    drawLine(c, Offset(sx, sy - r), Offset(sx, sy + r),
                        size * .04f, StrokeCap.Round)
                }
            }
        }
        "swirl" -> {
            // one star circling THIS glyph (small ellipse round its
            // centre) with a fading trail — never round the word.
            val cy = baseline - cap / 2
            for (t in 0..2) {
                val ang = nowMs / 300f + seed * .9f - t * .55f
                val sx = cx + cos(ang) * size * .42f
                val sy = cy + sin(ang) * size * .40f
                val r = size * (.13f - t * .035f) * k
                if (r > 1f) {
                    val c = Color(0xFFD9C6FF).copy(
                        alpha = alpha * (.95f - t * .3f))
                    val star = Path().apply {
                        moveTo(sx, sy - r); lineTo(sx + r * .28f, sy - r * .28f)
                        lineTo(sx + r, sy); lineTo(sx + r * .28f, sy + r * .28f)
                        lineTo(sx, sy + r); lineTo(sx - r * .28f, sy + r * .28f)
                        lineTo(sx - r, sy); lineTo(sx - r * .28f, sy - r * .28f)
                        close()
                    }
                    drawPath(star, c)
                }
            }
        }
        "gold" -> {
            // glint cross at the top corner as the shine passes
            val ph = ((nowMs / 900f + seed * .18f) % 1f)
            val glint = (1f - abs(ph - .5f) * 2f).coerceIn(0f, 1f)
            if (glint > .15f) {
                val gx = cx + size * .30f; val gy = baseline - cap
                val r = size * .20f * glint * k
                val c = Color(0xFFFFF1B0).copy(alpha = alpha * glint)
                drawLine(c, Offset(gx - r, gy), Offset(gx + r, gy),
                    size * .045f, StrokeCap.Round)
                drawLine(c, Offset(gx, gy - r), Offset(gx, gy + r),
                    size * .045f, StrokeCap.Round)
            }
        }
        "neon" -> {
            // electric crackle ticks off the glyph edges
            val seedNow = (nowMs / 110f).toInt()
            for (t in 0..1) {
                if (fxHash(seed + seedNow, t + 90) < .45f) continue
                val side = if (t == 0) -1f else 1f
                val ex = cx + side * size * .34f
                val ey = baseline - cap * fxHash(seed, t + 95)
                drawLine(Color(0xFF2CE4FF).copy(alpha = alpha * .8f * k),
                    Offset(ex, ey),
                    Offset(ex + side * size * .16f,
                        ey - size * .10f),
                    size * .04f, StrokeCap.Round)
            }
        }
    }
}

/**
 * V38 judgement/combo effects live ON the letters/digits
 * themselves — no rings, orbits or particles around the word.
 * The equipped style is still the existing V13Render id
 * (judge_* / combo_*); only where it renders changed:
 *  - judge_classic: staggered letter pop + shine sweep
 *  - judge_neon:    each letter carries its own glow copy
 *  - judge_gold:    stronger gold shine through the letters
 *  - judge_ripple:  a wave ripples through the letters
 *                   (scale + lift per letter, decaying)
 *  - judge_mic:     letters drop in and settle, staggered
 * [intensity] scales the performance (Perfect 1, Great .6,
 * Ok .3, Miss .8 with a falling jitter instead of a rise).
 */
private fun DrawScope.letterWord(
    word: String, cx: Float, baseline: Float, size: Float,
    col: Color, ageMs: Float, fade: Float, style: String,
    light: Boolean, intensity: Float,
) {
    if (word.isEmpty()) return
    paint.typeface = null; paint.textSize = size; paint.letterSpacing = 0f
    val gap = size * .08f
    val widths = word.map { paint.measureText(it.toString()) }
    val total = widths.sum() + gap * (word.length - 1)
    var x = cx - total / 2
    val shinePos = (ageMs / 480f) * (word.length + 2) - 1f
    val miss = intensity < 0f
    val k = abs(intensity)
    word.forEachIndexed { i, ch ->
        val p = ((ageMs - i * 38f * k) / (230f * k.coerceAtLeast(.3f)))
            .coerceIn(0f, 1f)
        val q = p - 1f
        val back = 1f + 2.2f * q * q * q + 1.2f * q * q
        var scale = (1f - .45f * k) + .45f * k * back.coerceAtLeast(0f)
        var lift = (1f - p) * 16f * k
        var jitterX = 0f
        when (style) {
            "judge_ripple" -> {
                val wave = sin(ageMs / 90f - i * .9f) *
                    (1f - (ageMs / 650f).coerceIn(0f, 1f))
                lift += wave * 9f * k; scale += wave * .07f * k
            }
            "judge_mic" -> lift = (1f - p) * (1f - p) * 54f * k
        }
        if (miss) {
            lift = -(1f - p) * 10f
            jitterX = sin(ageMs / 28f + i * 2.1f) * 3f * (1f - p)
        }
        val shine = (1f - abs(i - shinePos) / 1.6f).coerceIn(0f, 1f)
        val shineCol = when (style) {
            "judge_gold" -> if (light) Color(0xFFB77900) else Color(0xFFFFF1B0)
            else -> if (light) Color(0xFFB77900) else Color.White
        }
        val shineAmt = shine * (if (style == "judge_gold") .9f else .75f) * k
        val c = lerp(col, shineCol, shineAmt)
        val alpha = fade * p.coerceAtLeast(.001f)
        val lx = x + widths[i] / 2 + jitterX
        val ly = baseline - lift
        // V43: the material performs on the letter itself.
        // Classic judgement inherits the equipped combo material
        // so PERFECT burns/drips/sparkles with the combo style;
        // a chosen judge style wins. Miss keeps jitter only.
        val material = if (miss) "classic" else fxMaterial(style)
            .takeIf { it != "classic" }
            ?: fxMaterial(V13Render.comboFx)
        if (!miss) glyphFxUnder(material, lx, ly, size * scale,
            alpha, ageMs, i * 7 + ch.code, k)
        // neon: the glow is the letter itself, drawn larger
        // behind itself, flickering like a tube — never a ring
        if (material == "neon") {
            val flicker = if (fxHash(i, (ageMs / 90f).toInt()) < .18f)
                .25f else 1f
            text(ch.toString(), lx, ly, size * scale * 1.22f,
                col.copy(alpha = alpha * .22f * flicker))
            text(ch.toString(), lx, ly, size * scale * 1.12f,
                col.copy(alpha = alpha * .40f * flicker))
        }
        // mic drop: squash on landing, then settle
        val squash = if (material == "mic" && p in .55f..1f)
            sin((p - .55f) / .45f * PI.toFloat()) * .20f * k else 0f
        if (squash > .01f) {
            with(drawContext.canvas) {
                save()
                translate(lx, ly)
                scale(1f + squash * .6f, 1f - squash)
                translate(-lx, -ly)
                text(ch.toString(), lx, ly, size * scale,
                    c.copy(alpha = alpha))
                restore()
            }
        } else text(ch.toString(), lx, ly, size * scale,
            c.copy(alpha = alpha))
        if (!miss) glyphFxOver(material, lx, ly, size * scale,
            alpha, ageMs, i * 7 + ch.code, k)
        x += widths[i] + gap
    }
    paint.letterSpacing = 0f
}

/** Combo style tint by existing V13Render.comboFx id; null = classic. */
private fun comboTint(id: String): Color? = when (id) {
    "combo_sparks" -> Color(0xFFFFC53D)
    "combo_flame" -> Color(0xFFFF8A4C)
    "combo_swirl" -> Color(0xFFB58CFF)
    "combo_firstrains" -> Color(0xFF7FE7FF)
    "combo_hearts" -> Color(0xFFFF4F9A)
    "combo_bolts" -> Color(0xFF7FE7FF)
    else -> null
}

/**
 * V38 combo counter: the digits perform — each digit pops on
 * the hit (staggered from the units digit) and the equipped
 * combo style runs as a shine travelling through the digits
 * themselves. No orbiting icons / rotating ring around it.
 * Below 10 combo the style shine stays quiet, as before.
 */
private fun DrawScope.comboDigits(
    combo: Int, cx: Float, baseline: Float, size: Float,
    col: Color, popAt: Long, now: Long, style: String,
) {
    val s = "$combo COMBO"
    val digits = combo.toString().length
    paint.typeface = null; paint.textSize = size; paint.letterSpacing = 0f
    val gap = size * .06f
    val widths = s.map { paint.measureText(it.toString()) }
    val total = widths.sum() + gap * (s.length - 1)
    var x = cx - total / 2
    val tint = if (combo >= 10) comboTint(style) else null
    s.forEachIndexed { i, ch ->
        if (ch != ' ') {
            val isDigit = i < digits
            // pop stagger: units digit first, then tens, then word
            val order = if (isDigit) digits - 1 - i else i - digits + 2
            val p = ((now - popAt - order * 22L) / 170f).coerceIn(0f, 1f)
            val pop = (1f - p) * (if (isDigit) .38f else .16f)
            var scale = 1f + pop
            var lift = pop * size * .18f
            var c = col
            if (tint != null) {
                // shine travelling through the characters; swirl
                // also waves their lift, flame flickers the tint
                val phase = now / 620f - i * .55f
                val shine = (.5f + .5f * sin(phase)).let { it * it }
                c = lerp(col, tint, .35f + .55f * shine)
                when (style) {
                    "combo_swirl" -> lift += sin(now / 240f - i * .8f) * 3.5f
                    "combo_flame" -> scale += .03f * sin(now / 90f + i * 1.7f)
                }
            }
            // V43: digits carry the material physically —
            // flame tongues/embers, rain/drips, sparks, swirl
            // stars — scaled by combo tier, not tint alone.
            val gx = x + widths[i] / 2
            val gy = baseline - lift
            val material = if (tint != null) fxMaterial(style)
                else "classic"
            val tierK = when {
                combo >= 100 -> 1.25f; combo >= 50 -> 1f
                combo >= 25 -> .8f; else -> .6f
            }
            glyphFxUnder(material, gx, gy, size * scale, 1f,
                now.toFloat(), i * 11 + ch.code, tierK)
            if (material == "neon") text(ch.toString(), gx, gy,
                size * scale * 1.14f, c.copy(alpha = .35f))
            text(ch.toString(), gx, gy, size * scale, c)
            glyphFxOver(material, gx, gy, size * scale, 1f,
                now.toFloat(), i * 11 + ch.code, tierK)
        }
        x += widths[i] + gap
    }
    paint.letterSpacing = 0f
}

fun DrawScope.drawGame(g: Game, a: Analysis, th: Th) {
    val W = size.width; val H = size.height; val T = g.T; val now = SystemClock.uptimeMillis()
    val fi = (T / a.dt).toInt().coerceAtLeast(0)
    val pul = min(1f, a.lo.getOrElse(fi) { 0f } / a.lx); val streak = min(1f, g.combo / 40f)
    // No multiplier white wash. Background deepens with song stage (stage
    // colour, darker/richer deeper in); an armed shield cools it electric.
    // sc = effective tile/lane colour: the song stage colour, always.
    // V28 light game: white rack, coloured tiles, subtle song tint
    // (Beatstar principle, AfroTap identity). Dark game unchanged.
    val light = Mat.light
    val ink = if (light) Mat.Plum else Color.White
    val gold = if (light) Color(0xFFB77900) else Color(0xFFF2B134)
    val cream = Color(0xFFFFF3D6)
    val elec = if (light) Color(0xFF0B7E99) else Color(0xFF7FE7FF)
    val shieldOn = g.shieldArmed
    val sc0 = stageColor(th, g.stages, T)
    // V29: light tiles/rails/glow use the saturated song colour;
    // dark uses the stage colour exactly as before.
    val scBase = if (light) saturatedTile(sc0) else sc0
    // Fever never recolours the song: tiles/rack/glow stay in
    // the song's own colour. Shield/XP read on the fever bar
    // and disc ring only — no purple/orange wash over play.
    val sc = scBase
    val glow = if (light) lerp(scBase, Mat.Plum, .20f)
        else lerp(sc0, Color.White, .45f)
    val stageFrac = if (g.stages.size > 1) stageAt(g.stages, T).toFloat() / (g.stages.size - 1) else 0f
    var top = lerp(lerp(Color(0xFF0D0E14), sc0, .30f), Color.Black, .30f * stageFrac)
    // background top stays song-coloured in fever too
    if (light) {
        // V33 pale song-colour base (was near-white, read as a
        // blank white rack): tinted gradient, fever cools it
        // faintly; saturated tiles carry the strong colour.
        val lt = lerp(scBase, Color.White, .78f)
        drawRect(Brush.verticalGradient(listOf(lt, lerp(scBase, Color.White, .90f))))
    } else drawRect(Brush.verticalGradient(listOf(top, lerp(top, Color.Black, .35f))))
    val laneAccent: Color? = null // V38 lane themes/backgrounds removed
    val R = W * FeverDisc.R_W; val cy = H * FeverDisc.CY; val cc = Offset(W * FeverDisc.CX, cy)
    // compact halo: three faint rings hugging the disc, not six
    // reaching past the lanes
    for (i in 1..3) drawCircle(ink.copy(alpha = max(0f, .06f - i * .012f + pul * .02f + streak * .015f) * if (light) 1.6f else 1f), R + i * W * .055f, cc, style = Stroke(2f))
    val nb = min(7, ((W / 2 - R - 24f) / 15f).toInt().coerceAtLeast(0)); val mm = max(a.mm, 1e-6f) * 3f
    for (i in 0 until nb) {
        val fall = 1f - i / (nb * 1.4f)
        val hl = 6f + 46f * min(1f, a.mid.getOrElse((fi - i * 2).coerceAtLeast(0)) { 0f } / mm) * fall
        val hr = 6f + 46f * min(1f, a.mid.getOrElse(fi + 2 + i * 2) { 0f } / mm) * fall
        drawRoundRect(glow.copy(alpha = .65f), Offset(W / 2 - R - 24f - i * 15f, cy - hl / 2), Size(8f, hl), CornerRadius(4f))
        drawRoundRect(glow.copy(alpha = .65f), Offset(W / 2 + R + 16f + i * 15f, cy - hr / 2), Size(8f, hr), CornerRadius(4f))
    }
    val padY = H * .72f; val topY = H * .27f; val laneW = W * .315f; val sTop = 1f / 1.6f
    fun sOf(tau: Float) = 1f / (1f + .6f * tau)
    fun yOf(tau: Float) = topY + (padY - topY) * ((sOf(tau) - sTop) / (1f - sTop))
    // sides: dashes that swell with the beat; gold outline shapes only in fever
    for (k in 0 until 38) { val y = topY + k * (H - topY) / 38f; val s = sTop + (y - topY) / (padY - topY) * (1f - sTop); val half = laneW * 1.5f * s + 10f
        val ix = (T * 25).toInt() - k * 2
        for (d in listOf(-1f, 1f)) { val band = g.env?.get(if (d < 0) 0 else 1); val raw = if (band != null && ix in band.indices) band[ix] else .25f * pul
            val lv = ((raw - .15f) / .85f).coerceIn(0f, 1f); val len = (5f + 170f * lv * lv) * s
            drawLine((if (light) glow else Color.White).copy(alpha = (.35f + .55f * lv) * if (light) .80f else 1f), Offset(W / 2 + d * half, y), Offset(W / 2 + d * (half + len), y + 10f * s), (7f + 7f * lv) * s, StrokeCap.Round) } }
    // outline shapes are a shield-armed electric accent only
    if (shieldOn) for (k in 0 until 16) {
        val p = ((T.toFloat() * (.04f + (k % 3) * .02f) + k * .173f) % 1f + 1f) % 1f; val side = if (k % 2 == 0) W * .02f + (k % 5) * W * .022f else W * .98f - (k % 5) * W * .022f
        val c = Offset(side, H * (1f - p)); val r = W * (.014f + (k % 4) * .006f) * (1f + .4f * pul); val n = 3 + k % 4
        val shape = androidx.compose.ui.graphics.Path().apply { for (q in 0..n) { val an = q * 6.283f / n + T.toFloat() + k; val x = c.x + r * kotlin.math.cos(an); val y = c.y + r * kotlin.math.sin(an); if (q == 0) moveTo(x, y) else lineTo(x, y) } }
        drawPath(shape, elec.copy(alpha = .18f * g.vis.coerceIn(0f, 1f)), style = Stroke(3f))
    }
    fun xAt(e: Float, s: Float) = W / 2 + (e - 1.5f) * laneW * s
    fun trap(e0: Float, e1: Float, ta: Float, tb: Float): Path { val sa = sOf(ta); val sb = sOf(tb); val p = Path(); p.moveTo(xAt(e0, sa), yOf(ta)); p.lineTo(xAt(e1, sa), yOf(ta)); p.lineTo(xAt(e1, sb), yOf(tb)); p.lineTo(xAt(e0, sb), yOf(tb)); p.close(); return p }
    val tTop = 1.15f; val tBot = -.31f
    if (light) {
        // V29 the white rack: same trapezoid/perspective geometry
        // as dark (trap/sOf/yOf are shared — only colour differs).
        // The face dissolves at the top exactly where the dark
        // rack fades to black, so there is no straight slab edge
        // and top tiles shrink/fade into the distance the same way.
        drawPath(trap(-.03f, 3.03f, tTop, tBot), lerp(scBase, Mat.Plum, .30f).copy(alpha = .28f))
        // V33 lane face = pale song-colour gradient, not white
        drawPath(trap(0f, 3f, tTop, tBot), Brush.verticalGradient(
            0f to lerp(scBase, Color.White, .84f).copy(alpha = .35f),
            .30f to lerp(scBase, Color.White, .74f).copy(alpha = .96f),
            1f to lerp(scBase, Color.White, .64f),
            startY = yOf(tTop), endY = yOf(tBot)))
    } else drawPath(trap(0f, 3f, tTop, tBot), Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .42f)), yOf(tTop), yOf(tTop) + H * .16f))
    // V33 stronger lane separators on the tinted rack
    for (e in 1..2) drawLine(
        if (laneAccent != null) laneAccent.copy(alpha = if (light) .65f else .45f)
        else if (light) lerp(sc, Mat.Plum, .35f).copy(alpha = .55f) else ink.copy(alpha = .14f),
        Offset(xAt(e.toFloat(), sOf(tTop)), yOf(tTop)), Offset(xAt(e.toFloat(), sOf(tBot)), yOf(tBot)),
        if (light) 3.5f else 2f)
    val bs = 60 / a.bpm
    for (k in floor((T - .3 - a.ph) / bs).toInt()..ceil((T + LEAD - a.ph) / bs).toInt()) {
        val tau = (((k * bs + a.ph) - T) / LEAD).toFloat(); if (tau < -.25f || tau > 1.1f) continue
        drawLine(ink.copy(alpha = if (light) (if (k % 4 == 0) .20f else .09f) else (if (k % 4 == 0) .12f else .05f)), Offset(xAt(0f, sOf(tau)), yOf(tau)), Offset(xAt(3f, sOf(tau)), yOf(tau)), 2f)
    }
    for (l in 0..2) { val ag = ((now - g.down[l]) / 280f).coerceIn(0f, 1f); if (ag < 1f) drawPath(trap(l.toFloat(), l + 1f, 1.05f, 0f), Brush.verticalGradient(listOf(Color.Transparent, sc.copy(alpha = .55f * (1 - ag))), topY, padY)) }
    if (!light) drawPath(trap(0f, 3f, tTop, tBot), Brush.verticalGradient(listOf(Color.Transparent, lerp(sc, Color.Black, .5f).copy(alpha = .55f), Color.Transparent), topY - H * .02f, topY + H * .16f))
    for (e in listOf(0f, 3f)) {
        val p0 = Offset(xAt(e, sOf(tTop)), yOf(tTop)); val p1 = Offset(xAt(e, sOf(tBot)), yOf(tBot)); val wd = 12f + 6f * streak
        drawLine(Brush.verticalGradient(listOf(Color.Transparent, (laneAccent ?: sc).copy(alpha = .95f)), p0.y, p0.y + H * .14f), p0, p1, wd)
        drawLine(Brush.verticalGradient(listOf(Color.Transparent, ink.copy(alpha = if (light) .45f else .85f)), p0.y, p0.y + H * .14f), p0, p1, wd, pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 13f), ((T * 300) % 22).toFloat()))
    }
    fun trapPts(e0: Float, e1: Float, ta: Float, tb: Float): List<Offset> { val sa = sOf(ta); val sb = sOf(tb); return listOf(Offset(xAt(e0, sa), yOf(ta)), Offset(xAt(e1, sa), yOf(ta)), Offset(xAt(e1, sb), yOf(tb)), Offset(xAt(e0, sb), yOf(tb))) }
    for (l in 0..2) {
        val pr = (1 - ((now - g.down[l]) / 260f)).coerceIn(0f, 1f)
        val pad = roundedPoly(trapPts(l + .04f, l + .96f, .075f, -.075f), 26f)
        if (light) {
            // V33 tinted pad, strong saturated edge + Perfect bar
            drawPath(pad, lerp(lerp(scBase, Color.White, .70f), sc, .20f + .38f * pr))
            drawPath(pad, (laneAccent?.let { lerp(it, Mat.Plum, .25f) }
                ?: lerp(sc, Mat.Plum, .25f)).copy(alpha = .88f + .12f * pr), style = Stroke(7f))
            drawPath(roundedPoly(trapPts(l + .18f, l + .82f, .010f, -.010f), 8f),
                lerp(sc, Mat.Plum, .15f).copy(alpha = .92f + .08f * pr))
        } else {
            drawPath(pad, lerp(Color(0xFF15181E), sc, .55f * pr))
            drawPath(pad, laneAccent ?: Color(0xFFD5DAE2), style = Stroke(6f))
            drawPath(roundedPoly(trapPts(l + .24f, l + .76f, .007f, -.007f), 8f), Color.White.copy(alpha = .75f + .25f * pr))
        }
    }
    for (n in g.notes.asReversed()) {
        if (n.done) continue // already-played notes are never drawn as empty/ghost tiles (V25)
        val tau = ((n.t - T) / LEAD).toFloat(); val tailTau = ((n.t + n.dur - T) / LEAD).toFloat()
        val stay = n.held || (n.again && !n.done && tau < 0f); if (!stay && (tau > 1.1f || tailTau < -.27f)) continue
        // A held tile stays where the finger pressed it (heldTau),
        // early or late — it never slides down to the Perfect line.
        val ta = when {
            n.held && n.heldTau.isFinite() -> n.heldTau.toFloat()
            stay -> max(tau, 0f)
            else -> tau
        }; val s = sOf(ta); val y = yOf(ta); val cx = xAt(n.lane + .5f, s)
        val w = laneW * s * .88f; val h = w * .74f; val al = ((1.1f - ta) / .2f).coerceIn(0f, 1f)
        if (n.dur > 0) {
            // R8-3: the hold body is the tile itself extended — same lane width,
            // same gradient/skin/shadow lip as the head tile, rounded far end.
            // No narrow plain rectangle tail.
            val tt = min(1.1f, max(ta, ((n.t + n.dur - T) / LEAD).toFloat()))
            val bPts = trapPts(n.lane + .06f, n.lane + .94f, tt, ta)
            val bTop = bPts[0].y; val bBot = bPts[3].y
            val tileH = yOf(ta - .064f) - yOf(ta + .064f); val brr = tileH * .14f
            val body = roundedPoly(bPts, brr)
            drawPath(roundedPoly(bPts.map { Offset(it.x, it.y + tileH * .09f) }, brr),
                (if (light) Mat.Plum.copy(alpha = .22f) else lerp(sc, Color.Black, .6f)).copy(alpha = al * if (light) .5f else 1f))
            drawPath(body, Brush.verticalGradient(
                listOf(lerp(sc, Color.White, if (light) .16f else .35f), sc, lerp(sc, Color.Black, if (light) .30f else .25f)), bTop, bBot), alpha = al)
            skinTile(th.skin, body, bPts.minOf { it.x }, bTop, bPts.maxOf { it.x }, bBot, sc, al, now)
            drawPath(body, Color.White.copy(alpha = (if (n.held) .45f else .22f) * al), style = Stroke(3f))
        }
        val pts = trapPts(n.lane + .06f, n.lane + .94f, ta + .064f, ta - .064f); val ytop = pts[0].y; val ybot = pts[3].y; val rr = (ybot - ytop) * .14f
        drawPath(roundedPoly(pts.map { Offset(it.x, it.y + (ybot - ytop) * .09f) }, rr),
            (if (light) Mat.Plum.copy(alpha = .22f) else lerp(sc, Color.Black, .6f)).copy(alpha = al * if (light) .5f else 1f))
        drawPath(roundedPoly(pts, rr), Brush.verticalGradient(listOf(lerp(sc, Color.White, if (light) .16f else .35f), sc, lerp(sc, Color.Black, if (light) .30f else .25f)), ytop, ybot), alpha = al)
        // V38: no white dividing line across the tile middle — the
        // note-skin glyph sits centred on the tile face itself
        // (lane centre x, tile centre y), swipe glyph likewise.
        skinTile(th.skin, roundedPoly(pts, rr), pts.minOf { it.x }, ytop, pts.maxOf { it.x }, ybot, sc, al, now); v13NoteSkinOverlay(V13Render.noteSkin, roundedPoly(pts, rr), Offset(cx, (ytop + ybot) / 2), w * .22f, sc, al)
        // light: a deepened song-colour edge so the tile holds
        // its shape against the white rack at every distance
        if (light) drawPath(roundedPoly(pts, rr),
            lerp(sc, Color.Black, .38f).copy(alpha = .60f * al), style = Stroke(3f))
        if (n.sw != 0) {
            // arrow set into the key: dark recessed face with a glowing glyph
            val face = roundedPoly(trapPts(n.lane + .11f, n.lane + .89f, ta + .053f, ta - .053f), rr * .8f)
            drawPath(face, lerp(sc, Color.Black, .88f).copy(alpha = al)); drawPath(face, sc.copy(alpha = .5f * al), style = Stroke(3f))
            val (dx, dy) = SWIPE[n.sw]; val mid = (ytop + ybot) / 2; val q = min(w * .7f, ybot - ytop) * .3f
            val tip = Offset(cx + dx * q, mid + dy * q); val tail = Offset(cx - dx * q, mid - dy * q)
            fun head(side: Float) = Offset(tip.x + (-dx - dy * side) * q * .8f, tip.y + (-dy + dx * side) * q * .8f)
            val glyph = Path().apply { moveTo(tail.x, tail.y); lineTo(tip.x, tip.y); head(1f).let { moveTo(it.x, it.y) }; lineTo(tip.x, tip.y); head(-1f).let { lineTo(it.x, it.y) } }
            val t0 = (ybot - ytop) * .08f
            for ((wd, col) in listOf(t0 * 3f to sc.copy(alpha = .22f * al), t0 * 1.8f to sc.copy(alpha = .5f * al), t0 to lerp(sc, Color.White, .75f).copy(alpha = al)))
                drawPath(glyph, col, style = Stroke(wd, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        if (th.marks) for (i in 0..n.lane) drawCircle(Color.White.copy(alpha = al), w * .035f, Offset(cx + (i - n.lane / 2f) * w * .12f, (ytop + ybot) / 2))
    }
    if (light) {
        // V29 perspective fade, mirroring dark: top tiles dissolve
        // into the white base over the same .16H band where dark
        // tiles dissolve into black. Clipped to the rack trapezoid
        // so fever bar / disc / judgement are untouched; pads sit
        // far below the band. Geometry was already shared — this
        // is the missing fade that made light tiles read flat.
        clipPath(trap(0f, 3f, tTop, tBot)) {
            drawRect(Brush.verticalGradient(
                listOf(lerp(scBase, Color.White, .80f).copy(alpha = .92f), Color.Transparent),
                yOf(tTop), yOf(tTop) + H * .16f),
                Offset(0f, yOf(tTop)), Size(W, H * .16f))
        }
    }
    for (f in g.flies) {
        val age = (now - f.at) / 380f; if (age >= 1f) continue
        val (dx, dy) = SWIPE[f.sw]; val move = 1f - (1f - age) * (1f - age); val fade = 1f - age
        val cx = if (f.xFrac >= 0f) W * f.xFrac else xAt(f.lane + .5f, 1f)
        val fy = if (f.yFrac >= 0f) H * f.yFrac else padY
        val q = laneW * .24f
        val c = Offset(cx + dx * move * laneW * 1.4f, fy + dy * move * laneW * 1.4f)
        swipeTrail(th.trail, Offset(cx, fy), c, fade, sc, laneW)
        val tip = Offset(c.x + dx * q, c.y + dy * q); val tail = Offset(c.x - dx * q, c.y - dy * q)
        for ((wd, col) in listOf(q * .8f to sc.copy(alpha = .25f * fade), q * .28f to lerp(sc, Color.White, .75f).copy(alpha = fade))) {
            drawLine(col, tail, tip, wd, StrokeCap.Round)
            for (side in listOf(-1f, 1f)) drawLine(col, tip, Offset(tip.x + (-dx - dy * side) * q * .8f, tip.y + (-dy + dx * side) * q * .8f), wd, StrokeCap.Round)
        }
    }
    for (b in g.bursts) {
        val age = (now - b.at) / 700f; if (age >= 1f) continue
        val bx = if (b.xFrac >= 0f) W * b.xFrac else xAt(b.lane + .5f, 1f)
        val by = if (b.yFrac >= 0f) H * b.yFrac else padY
        drawCircle((if (light) glow else cream).copy(alpha = (1 - age) * .55f), laneW * (.15f + age * .55f), Offset(bx, by), style = Stroke(6f * (1 - age) + 1f))
        drawCircle(sc.copy(alpha = (1 - age) * .35f), laneW * (.2f + age * .35f), Offset(bx, by))
        tapFx(th.tap, Offset(bx, by), age, laneW, glow, b.lane)
        particle("spark", Offset(bx, by), laneW * (.22f + age * .30f), glow, (1f - age) * .8f)
        // R10-7 sparks rising from the pad, denser + taller as combo climbs
        // (deterministic per burst so they don't shimmer between frames)
        val tier = min(b.combo, 120) / 120f
        val count = 4 + (tier * 20).toInt()
        val rise = H * (.07f + tier * .22f)
        for (i in 0 until count) {
            val h1 = ((b.at * 31 + i * 2654435761L) % 1000) / 1000f
            val h2 = ((b.at * 17 + i * 40503L + 7919) % 1000) / 1000f
            val sx = bx + (h1 - .5f) * laneW * .8f + (h1 - .5f) * laneW * .5f * age
            val sy = by - rise * (.45f + .55f * h2) * (1f - (1f - age) * (1f - age))
            particle(if (i % 4 == 0) "star" else "spark", Offset(sx, sy),
                laneW * (.035f + .05f * h2) * (1f - age * .5f),
                glow, (1f - age) * (.45f + .5f * tier))
        }
    }
    drawCircle(if (light) lerp(scBase, Mat.Plum, .20f).copy(alpha = .55f) else Color.White, R, cc)
    drawCircle(if (light) Color.White else Color(0xFF05070C), R - 14f, cc)
    th.cover?.let { img -> val r2 = R - 14f; val clip = Path().apply { addOval(Rect(cc.x - r2, cc.y - r2, cc.x + r2, cc.y + r2)) }
        clipPath(clip) { drawImage(img, dstOffset = IntOffset((cc.x - r2).toInt(), (cc.y - r2).toInt()), dstSize = IntSize((2 * r2).toInt(), (2 * r2).toInt()), alpha = if (light) .30f + .08f * pul else .30f + .12f * pul); drawRect((if (light) Color.White else Color.Black).copy(alpha = if (light) .58f else .35f), Offset(cc.x - r2, cc.y - r2), Size(2 * r2, 2 * r2)) } }
    val prog = (T / a.dur).toFloat().coerceIn(0f, 1f); val atl = Offset(cc.x - R + 34f, cc.y - R + 34f); val asz = Size(2 * R - 68f, 2 * R - 68f)
    drawArc(ink.copy(alpha = .18f), -90f, 360f, false, atl, asz, style = Stroke(9f))
    drawArc(glow, -90f, 360f * prog, false, atl, asz, style = Stroke(9f, cap = StrokeCap.Round))
    // armed shield: a calm pulsing electric ring round the disc
    if (shieldOn) {
        val pulse = .5f + .5f * sin(now / 220f)
        drawCircle(elec.copy(alpha = .45f + .4f * pulse), R + 10f + 5f * pulse, cc, style = Stroke(7f))
    }
    // V38 compact hierarchy: score hero, multiplier above it
    // smaller, stage smallest under it, combo tight under disc
    // V43: no "· SHIELD" beside the multiplier — the fever bar
    // already carries the shield glyph + label (duplicate).
    text("x${g.mult()}", W / 2, cy - R * .40f, R * .17f, if (shieldOn) elec else glow)
    text(g.shown.toInt().toString(), W / 2, cy + R * .14f, R * .42f, ink)
    drawFeverBar(g, now)
    text(stageLabel(g.stages, T), W / 2, cy + R * .50f, R * .13f, glow, .15f)
    val hyb = cy + R + 10f // combo line sits straight under the disc (no health bar in V12)
    if (g.combo > 1) {
        // Milestone 25/50/100: the digits/letters themselves pop
        // gold (letterWord) — no particle burst around the line.
        val mAge = (now - g.milestoneAt) / 900f
        if (g.milestoneAt > 0 && mAge < 1f) {
            letterWord("${g.milestoneCombo} COMBO", W / 2, hyb + 34f, 40f,
                if (light) gold else lerp(gold, cream, .3f),
                mAge * 900f, 1f - mAge * mAge, "judge_gold", light, 1f)
        } else {
            comboDigits(g.combo, W / 2, hyb + 34f, 34f,
                if (shieldOn) elec else lerp(ink, glow, streak),
                g.pop, now, V13Render.comboFx)
        }
    }
    g.fx.lastOrNull { !it.text.startsWith("STREAK") }?.let { j ->
        // judgement lands where the finger landed, lifted clear
        // of it — never snapped back to the Perfect line
        val banx = if (j.xFrac >= 0f) (W * j.xFrac).coerceIn(W * .30f, W * .70f) else W / 2
        val bany = if (j.yFrac >= 0f) (H * j.yFrac - H * .07f).coerceIn(H * .20f, H * .84f)
            else padY - H * .13f
        val ageMs = (now - j.at).toFloat()
        val age = (ageMs / 650f).coerceIn(0f, 1f)
        val parts = j.text.split(" \u00b7 ")
        // V36 judgement style colour by id; V38 renders the style
        // on the letters themselves (below).
        val col = v36JudgeColor(V13Render.judge, j.text, light) ?: judgeColor(j.text)
        val word = parts[0].uppercase()
        // Hold full alpha, fade only at the tail — readable both themes.
        val fade = if (age < .68f) 1f else ((1f - age) / .32f).coerceIn(0f, 1f)
        // V38: style effect on the letters themselves (letterWord
        // by V13Render.judge id) — ripple/mic rings and the gold
        // orbit crosses around the word are gone. Sizes step down
        // with the compact HUD; Perfect still performs most.
        when (parts[0]) {
            "Perfect+", "Perfect" -> letterWord(word, banx, bany, 76f, col,
                ageMs, fade, V13Render.judge, light, 1f)
            "Great" -> letterWord(word, banx, bany, 64f, col,
                ageMs, fade, V13Render.judge, light, .6f)
            "Too Early", "Too Late" -> letterWord(word, banx, bany, 54f, col,
                ageMs, fade * .95f, V13Render.judge, light, .3f)
            "Missed" -> letterWord(word, banx, bany, 68f, col,
                ageMs, fade, V13Render.judge, light, -.8f)
            // SHIELD READY / SHIELDED: a rise, never miss jitter
            else -> letterWord(word, banx, bany, 56f, col,
                ageMs, fade, V13Render.judge, light, .8f)
        }
        if (parts.size > 1) text(parts[1].uppercase(), banx, bany + 38f, 26f, ink.copy(alpha = fade * .85f), .2f)
    }
    g.fx.lastOrNull { it.text.startsWith("STREAK") }?.let { j -> val age = ((now - j.at) / 650f).coerceIn(0f, 1f); text("STREAK LOST", W / 2, padY - H * .13f + 82f, 34f, ink.copy(alpha = (1 - age) * .8f), .1f) }
}

/**
 * V12 fever bar (R12-3/R12-4): vertical, right side, no flame. An electric
 * spiral wraps the filled part of the bar and climbs as it charges; at full
 * the shield is armed — the spiral runs the whole bar, crackle arcs jump off
 * it, and the shield glyph lights. When a miss spends the shield the bar
 * discharges (rings + radiating bolts) and empties, then refills in gold as
 * the XP charge. Pure Canvas: helix polylines + deterministic jagged arcs.
 */
private fun DrawScope.drawFeverBar(g: Game, now: Long) {
    val W = size.width; val H = size.height
    val light = Mat.light
    val elec = if (light) Color(0xFF0B7E99) else Color(0xFF7FE7FF)
    val violet = Color(0xFF8A7CFF); val gold = if (light) Color(0xFFB77900) else Color(0xFFF2B134)
    val cx = W - 30f; val bw = 16f
    val top = H * FeverBar.TOP; val bot = H * FeverBar.BOT; val bh = bot - top
    val fill = g.fever.coerceIn(0f, 1f); val fillTop = bot - bh * fill
    val armed = g.shieldArmed; val xpPhase = g.shieldUsed
    val pulse = .5f + .5f * sin(now / 220f)
    // glass track
    // light track is a plum groove — a white track on the white
    // base left the unfilled bar invisible
    drawRoundRect((if (light) Mat.Plum else Color.Black).copy(alpha = if (light) .12f else .45f), Offset(cx - bw / 2, top), Size(bw, bh), CornerRadius(bw / 2))
    drawRoundRect((if (light) Mat.Plum else Color.White).copy(alpha = if (light) .38f else .20f), Offset(cx - bw / 2, top), Size(bw, bh), CornerRadius(bw / 2), style = Stroke(2f))
    if (armed) drawRoundRect(elec.copy(alpha = .14f + .12f * pulse), Offset(cx - bw / 2 - 9f, top - 9f), Size(bw + 18f, bh + 18f), CornerRadius(bw))
    // fill, bottom-up: burgundy -> rose while charging, electric when armed, gold in the XP phase
    if (fill > 0f) {
        val cols = when {
            // light: no white/pale cap segment — it vanished on white
            armed && light -> listOf(violet, elec, lerp(elec, Color.White, .30f))
            armed -> listOf(violet, elec, Color.White)
            xpPhase && light -> listOf(Color(0xFF8A5A00), gold, Color(0xFFFFC53D))
            xpPhase -> listOf(Color(0xFF8A5A00), gold, Color(0xFFFFF1B0))
            else -> listOf(Mat.Burgundy, Mat.RoseDeep, Mat.Rose)
        }
        drawRoundRect(Brush.verticalGradient(cols, bot, fillTop), Offset(cx - bw / 2, fillTop), Size(bw, bh * fill), CornerRadius(bw / 2))
    }
    // electric spiral wrap: two helix strands around the filled part,
    // front of the wrap bright, back of the wrap faint
    val wrapCol = if (xpPhase && !armed) gold else elec
    if (fill > .02f) {
        val speed = if (armed) now / 150f else now / 320f
        for (strand in 0..1) {
            var py = bot; var px = cx + sin(speed + strand * PI.toFloat()) * (bw * .95f)
            var y = bot - 7f
            while (y >= fillTop - 4f) {
                val ang = (bot - y) * .045f + speed + strand * PI.toFloat()
                val x = cx + sin(ang) * (bw * .95f)
                val front = max(0f, cos(ang))
                drawLine(wrapCol.copy(alpha = (.18f + .72f * front) * if (armed) 1f else .75f),
                    Offset(px, py), Offset(x, y), 2.5f + 2f * front, StrokeCap.Round)
                px = x; py = y; y -= 7f
            }
        }
    }
    // crackle: short jagged arcs jumping off the bar once it is nearly or
    // fully charged; the pattern re-rolls every ~110ms so it snaps, not flows
    if (armed || fill > .75f) {
        val seed = now / 110
        fun rnd(i: Int, k: Int): Float { var h = seed * 2654435761L + i * 40503L + k * 7919L; h = h xor (h shr 13); h *= 1274126177L; return ((h shr 8) % 1000) / 1000f }
        val bolts = if (armed) 6 else 3
        for (i in 0 until bolts) {
            val side = if (i % 2 == 0) -1f else 1f
            var x = cx + side * bw / 2; var y = top + rnd(i, 0) * bh * fill.coerceAtLeast(.2f)
            val flicker = .35f + .65f * rnd(i, 9)
            for (seg in 0..2) {
                val nx = x + side * (10f + rnd(i, seg + 1) * 20f)
                val ny = y + (rnd(i, seg + 4) - .5f) * 46f
                drawLine(elec.copy(alpha = .8f * flicker), Offset(x, y), Offset(nx, ny), 2.5f, StrokeCap.Round)
                drawLine(Color.White.copy(alpha = .55f * flicker), Offset(x, y), Offset(nx, ny), 1.2f, StrokeCap.Round)
                x = nx; y = ny
            }
        }
    }
    // discharge: the moment the shield is spent
    val dAge = if (g.shieldDischargeAt > 0) (now - g.shieldDischargeAt) / 650f else 2f
    if (dAge in 0f..1f) {
        val midY = (top + bot) / 2; val fade = 1f - dAge
        drawRoundRect((if (light) elec else Color.White).copy(alpha = .5f * fade), Offset(cx - bw / 2 - 6f, top), Size(bw + 12f, bh), CornerRadius(bw))
        for (r in 1..3) drawCircle(elec.copy(alpha = .55f * fade), 26f + dAge * (70f + r * 46f), Offset(cx, midY), style = Stroke(4f * fade + 1f))
        for (i in 0 until 10) {
            val an = i * .628f + .3f; val len = (30f + (i % 3) * 26f) * (0.4f + dAge)
            var x = cx; var y = midY
            for (seg in 1..3) {
                val nx = cx + cos(an) * len * seg / 3 + sin(seg * 2.4f + i) * 9f
                val ny = midY + sin(an) * len * seg / 3 * 1.6f + cos(seg * 2.1f + i) * 9f
                drawLine(elec.copy(alpha = .85f * fade), Offset(x, y), Offset(nx, ny), 3f, StrokeCap.Round)
                x = nx; y = ny
            }
        }
    }
    // glyph above the bar: shield while charging/armed, bolt in the XP phase
    val gy = top - 34f
    if (xpPhase && !armed) {
        val bolt = Path().apply {
            moveTo(cx + 5f, gy - 17f); lineTo(cx - 9f, gy + 3f); lineTo(cx - 1f, gy + 3f)
            lineTo(cx - 5f, gy + 17f); lineTo(cx + 10f, gy - 4f); lineTo(cx + 1f, gy - 4f); close()
        }
        drawPath(bolt, gold.copy(alpha = .9f))
    } else {
        val shield = Path().apply {
            moveTo(cx, gy - 17f)
            quadraticTo(cx + 14f, gy - 12f, cx + 13f, gy - 2f)
            quadraticTo(cx + 12f, gy + 10f, cx, gy + 18f)
            quadraticTo(cx - 12f, gy + 10f, cx - 13f, gy - 2f)
            quadraticTo(cx - 14f, gy - 12f, cx, gy - 17f)
            close()
        }
        if (armed) { drawPath(shield, elec.copy(alpha = .85f + .15f * pulse)); drawPath(shield, Color.White.copy(alpha = .8f), style = Stroke(2.5f)) }
        else drawPath(shield, (if (light) Mat.Burgundy else Color.White).copy(alpha = .45f + .45f * fill), style = Stroke(2.5f))
    }
    // rotated label down the left of the bar
    // R13-3: XP banks while armed too, so show it accumulating on the bar.
    val label = when { armed && g.feverBonusXp > 0 -> "SHIELD +${g.feverBonusXp} XP"; armed -> "SHIELD"; xpPhase -> "+${g.feverBonusXp} XP"; else -> "FEVER" }
    val lc = when { armed -> elec; xpPhase -> gold; else -> (if (light) Mat.Plum else Color.White).copy(alpha = .75f) }
    with(drawContext.canvas.nativeCanvas) {
        save(); translate(cx - 26f, (top + bot) / 2); rotate(-90f)
        paint.typeface = null; paint.textSize = 25f; paint.color = lc.toArgb(); paint.letterSpacing = .22f
        drawText(label, 0f, 8f, paint); restore()
    }
    paint.letterSpacing = 0f
}
