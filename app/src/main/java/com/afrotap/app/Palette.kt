package com.afrotap.app

import kotlin.math.*

class ThemeColors(val lanes: IntArray, val accent: Int, val bg: Int, val floor: Int, val stages: IntArray = IntArray(0))

fun hsv(c: Int): FloatArray {
    val r = (c shr 16 and 255) / 255f; val g = (c shr 8 and 255) / 255f; val b = (c and 255) / 255f
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
    val h = if (d == 0f) 0f else 60f * (if (mx == r) ((g - b) / d + 6) % 6 else if (mx == g) (b - r) / d + 2 else (r - g) / d + 4)
    return floatArrayOf(h, if (mx == 0f) 0f else d / mx, mx)
}
fun fromHsv(h: Float, s: Float, v: Float): Int {
    val hh = ((h % 360f) + 360f) % 360f / 60f; val i = hh.toInt(); val f = hh - i
    val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
    val (r, g, b) = when (i) { 0 -> Triple(v, t, p); 1 -> Triple(q, v, p); 2 -> Triple(p, v, t); 3 -> Triple(p, q, v); 4 -> Triple(t, p, v); else -> Triple(v, p, q) }
    return ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()
}
private fun hueDist(a: Float, b: Float): Float { val d = abs(a - b); return min(d, 360f - d) }

/** Median-cut quantiser: returns (rgb, pixelCount) swatches. */
fun quantize(px: IntArray, k: Int): List<Pair<Int, Int>> {
    val boxes = ArrayList<IntArray>(); boxes.add(px.copyOf())
    fun ch(c: Int, i: Int) = c shr (16 - 8 * i) and 255
    fun spread(b: IntArray, i: Int): Int { var lo = 255; var hi = 0; for (c in b) { val v = ch(c, i); if (v < lo) lo = v; if (v > hi) hi = v }; return hi - lo }
    while (boxes.size < k) {
        var bi = -1; var bs = 0.0
        for ((i, b) in boxes.withIndex()) { if (b.size < 2) continue; val s = b.size * max(spread(b, 0), max(spread(b, 1), spread(b, 2))).toDouble(); if (s > bs) { bs = s; bi = i } }
        if (bi < 0 || bs == 0.0) break
        val b = boxes.removeAt(bi); val axis = (0..2).maxByOrNull { spread(b, it) }!!
        val sorted = b.sortedBy { ch(it, axis) }.toIntArray(); val mid = sorted.size / 2
        boxes.add(sorted.copyOfRange(0, mid)); boxes.add(sorted.copyOfRange(mid, sorted.size))
    }
    return boxes.filter { it.isNotEmpty() }.map { b -> var r = 0L; var g = 0L; var bl = 0L; for (c in b) { r += ch(c, 0); g += ch(c, 1); bl += ch(c, 2) }
        (((r / b.size).toInt() shl 16) or ((g / b.size).toInt() shl 8) or (bl / b.size).toInt()) to b.size }
}

/** Builds a game theme from cover-art pixels. Lanes get three well-separated hues AND different brightness (so they survive colour blindness). Null if the art has no usable colour. */
fun themeFrom(pixels: IntArray): ThemeColors? {
    if (pixels.isEmpty()) return null
    val step = max(1, pixels.size / 6000); val s = IntArray(pixels.size / step) { pixels[it * step] and 0xFFFFFF }
    val sw = quantize(s, 12); val total = sw.sumOf { it.second }.toDouble()
    class C(val h: Float, val s: Float, val v: Float, val pop: Double)
    val cs = sw.map { val x = hsv(it.first); C(x[0], x[1], x[2], it.second / total) }
    // R3-9: ignore black/white/grey swatches, keep even small vibrant ones —
    // a green tint on a mostly-black cover must still win over the black.
    // R7-5: population leads (dominant colour), saturation breaks ties.
    // Before, s^2 let a tiny saturated speck outrank the cover's real colour,
    // so home read a different hue from the disc/results.
    val vib = cs.filter { it.s >= .10f && it.v >= .10f && !(it.v > .95f && it.s < .25f) }
        .sortedByDescending { Math.pow(it.pop, .65) * (0.35 + it.s) * (0.45f + 0.55f * it.v) }
    val picked = ArrayList<C>()
    for (c in vib) if (picked.size < 3 && picked.all { hueDist(it.h, c.h) >= 40f }) picked.add(c)
    if (picked.isEmpty()) {
        // grey, black or white art: stay neutral instead of borrowing a colour
        val light = cs.sumOf { it.v * it.pop }.toFloat()
        fun grey(v: Float) = fromHsv(220f, .05f, v.coerceIn(0f, 1f))
        val base = .5f + .35f * light
        return ThemeColors(intArrayOf(grey(.7f), grey(.95f), grey(.82f)), grey(.92f), grey(.07f), grey(.14f), intArrayOf(grey(base), grey(base * .6f), grey(base + .12f), grey(base * .75f), grey(.95f)))
    }
    var rot = 0
    while (picked.size < 3) { val b = picked[0]; picked.add(C((b.h + if (rot++ % 2 == 0) 150f else 210f) % 360f, .8f, .9f, 0.0)) }
    val vs = floatArrayOf(.72f, 1f, .88f)   // left darker, centre brightest, right mid: three brightness levels
    val order = listOf(1, 0, 2); val lanes = IntArray(3)
    for ((rank, lane) in order.withIndex()) { val c = picked[rank]; lanes[lane] = fromHsv(c.h, c.s.coerceIn(.6f, .95f), vs[lane]) }
    val acc = vib[0]
    // backdrop hue follows the vibrant colour, not a dominant black/grey mass
    val bh = acc.h; val bsat = min(.6f, max(.35f, acc.s))
    val st = ArrayList<C>(); for (c in vib) if (st.size < 5 && st.all { hueDist(it.h, c.h) >= 25f }) st.add(c)
    if (st.isEmpty()) st.add(picked[0])
    var r2 = 0; while (st.size < 3) { r2++; st.add(C((st[0].h + 130f + 80f * r2) % 360f, .8f, .9f, 0.0)) }
    // R7-5: ONE accent everywhere — stages[0] IS the accent (home, results,
    // gameplay stage 1, neighbour crossfade all read the same value), and its
    // saturation/value stay close to the cover instead of forced bright.
    val accent = fromHsv(acc.h, acc.s.coerceIn(.45f, .95f), acc.v.coerceIn(.65f, 1f))
    val rest = st.filter { hueDist(it.h, acc.h) >= 25f }
    val stages = intArrayOf(accent) + IntArray(rest.size) { fromHsv(rest[it].h, rest[it].s.coerceIn(.4f, .95f), rest[it].v.coerceIn(.72f, 1f)) }
    return ThemeColors(lanes, accent, fromHsv(bh, bsat, .075f), fromHsv(bh, bsat * .8f, .15f), stages)
}

/**
 * V30 light rack colour, pure-Int twin of Render2D.saturatedTile
 * (kept in step deliberately — Render2D is the live caller; this
 * is for any non-Canvas caller and for testing the band): same
 * hue, saturation floored, value capped into the vivid band so
 * tiles stay saturated song colour on the white rack instead of
 * washing to pastel. A near-grey cover borrows burgundy's hue.
 * Band: S .68-.92, V .50-.86 (a touch deeper than V29's .52-.90
 * so tile edges hold against white at distance).
 */
fun saturatedForLight(argb: Int): Int {
    val x = hsv(argb and 0xFFFFFF)
    val h = if (x[1] < .14f) 345f else x[0]
    val s = if (x[1] < .14f) .80f else x[1].coerceIn(.68f, .92f)
    return fromHsv(h, s, x[2].coerceIn(.50f, .86f))
}

/** WCAG relative luminance of an 0xRRGGBB int, for the bright floor. */
fun relLumRgb(c: Int): Float {
    fun lin(v: Int): Float { val x = v / 255f
        return if (x <= .03928f) x / 12.92f else Math.pow(((x + .055f) / 1.055f).toDouble(), 2.4).toFloat() }
    return .2126f * lin(c shr 16 and 255) + .7152f * lin(c shr 8 and 255) + .0722f * lin(c and 255)
}

/**
 * V32 BRIGHT light background colour (pure-Int twin of
 * Theme.brightColor — keep in step): light mode is NOT white,
 * it is the song colour at full saturation covering the page
 * (Beatstar reference), white text on top. Same hue, saturation
 * floored .78 so a pale/washed cover still reads vivid, value
 * lifted into .72-.94, then deepened in value only (hue and
 * saturation untouched, so it never goes muddy/grey) until
 * white text clears 4.0:1 (V38: quiet Archivo section headers
 * and other small white text sit directly on the crown, where
 * 3.7:1 was not enough) — that guard turns a yellow
 * cover amber and a neon green cover a deep vivid green
 * instead of leaving white text unreadable on them. Small text
 * mostly sits on the translucent dark panels (black .15-.28
 * over this), which composite to >= 5.4:1; the backdrop
 * gradient also deepens toward the bottom. A near-grey cover
 * has no hue to keep and borrows burgundy's (345), same rule
 * as the light rack tiles.
 */
fun brightForLight(argb: Int): Int {
    val x = hsv(argb and 0xFFFFFF)
    val grey = x[1] < .14f
    val h = if (grey) 345f else x[0]
    val s = if (grey) .80f else x[1].coerceIn(.78f, .95f)
    var v = x[2].coerceIn(.72f, .94f)
    var out = fromHsv(h, s, v)
    while ((1.05f / (relLumRgb(out) + .05f)) < 4.0f && v > .38f) {
        v -= .02f; out = fromHsv(h, s, v)
    }
    return out
}

/** V30 light wash (90% white) — retired by V32 bright; kept for any caller. */
fun lightWash(argb: Int): Int {
    val c = argb and 0xFFFFFF
    fun ch(shift: Int) = ((c shr shift and 255) * .10f + 255f * .90f).roundToInt()
    return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/**
 * V38 missing-cover label colours: a stable deep/rich pair from
 * title+artist, NEVER flat acid. Saturation is capped (.60-.76)
 * and value held in the deep band (.42-.62) so a missing online
 * cover reads as a designed record label, not a neon disc; the
 * yellow/green band (where high value turns acid) is deepened
 * further. [second] is a neighbouring hue for the ripple rings,
 * not a clash. Returns (ground, ring) as 0xRRGGBB.
 */
fun fallbackCoverColours(title: String, artist: String): Pair<Int, Int> {
    val seed = (title.trim().lowercase() + "|" + artist.trim().lowercase())
        .hashCode() and 0x7FFFFFFF
    val h = (seed % 360).toFloat()
    val acidBand = h in 45f..110f
    val s = .60f + (seed / 360 % 17) / 100f          // .60-.76
    var v = .50f + (seed / 6120 % 13) / 100f         // .50-.62
    if (acidBand) v = min(v, .46f)
    val ground = fromHsv(h, s, v)
    val ring = fromHsv(h + 38f, min(.85f, s + .12f), min(.88f, v + .30f))
    return ground to ring
}

/** No artwork: a stable colour pair taken from the song's name. */
fun themeFor(name: String): ThemeColors? {
    val h = ((name.hashCode() and 0x7FFFFFFF) % 360).toFloat()
    return themeFrom(IntArray(100) { if (it < 65) fromHsv(h, .65f, .85f) else fromHsv(h + 165f, .55f, .7f) })
}
