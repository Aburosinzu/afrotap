package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/** Semantic accent: pale rose on dark, deep rose on light (contrast). */
val Rose: Color get() = Mat.Rose
val Blush = Color(0xFFFFE3EA)

/**
 * V40: light theme removed (not good yet). Dark adaptive is
 * the only theme; a saved light/auto choice migrates to dark
 * on load and can never come back through Settings or restore.
 */
object ThemeState {
    var mode by mutableStateOf("dark")
    fun load(sp: SharedPreferences) {
        mode = "dark"
        if (sp.getString("ui_theme", "dark") != "dark")
            sp.edit().putString("ui_theme", "dark").apply()
        Mat.applyLight(false)
    }
    fun set(sp: SharedPreferences, m: String) {
        mode = "dark"
        sp.edit().putString("ui_theme", "dark").apply()
        Mat.applyLight(false)
    }
    fun isLight(systemDark: Boolean): Boolean = false
}

/** Material scheme follows the same resolved theme. */
@Composable fun AfroTapTheme(sp: SharedPreferences, content: @Composable () -> Unit) {
    // V40 dark only; light scheme below is unreachable legacy
    // kept compiling until the bright branches are stripped.
    val light = false
    MaterialTheme(
        typography = AfroTypography,
        colorScheme = if (light) lightColorScheme(
            // V32 bright: saturated song-colour page, white
            // primary (Play pill) with deep song ink, deep
            // same-hue surfaces for Material dialogs/menus/fields
            // so they inherit the design, not lavender-grey.
            primary = Color.White, onPrimary = Mat.Burgundy,
            primaryContainer = Mat.Burgundy, onPrimaryContainer = Mat.OnAccent,
            secondary = Color.White, onSecondary = Mat.Burgundy,
            background = Mat.Bright, onBackground = Color.White,
            // V38 dialogs/menus/fields: OPAQUE deep same-hue
            // surfaces (Mat.DialogBottom family) — a Material
            // dialog must never let the page/list bleed through.
            surface = Mat.DialogBottom, onSurface = Color.White,
            surfaceVariant = lerp(Mat.Bright, Color.Black, .36f),
            onSurfaceVariant = Color.White.copy(alpha = .88f),
            outline = Color.White.copy(alpha = .50f),
            outlineVariant = Color.White.copy(alpha = .25f),
            error = Color(0xFFFFD166), onError = Mat.Plum,
        ) else darkColorScheme(
            primary = Mat.Burgundy, onPrimary = Mat.OnAccent,
            background = Color(0xFF14060B), onBackground = Mat.OnAccent,
            surface = Mat.Panel, onSurface = Mat.OnAccent,
        ),
        content = content,
    )
}

/**
 * V32 bright page colour from a song accent (Compose twin of
 * Palette.brightForLight — keep in step): hue kept, saturation
 * floored .78, value lifted then guarded down until white text
 * clears 4.0:1 (V38, small white text on the crown; yellow ->
 * amber, neon green -> deep vivid).
 * Grey covers borrow burgundy's hue.
 */
fun brightColor(c: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(
        (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsv)
    if (hsv[1] < .14f) { hsv[0] = 345f; hsv[1] = .80f }
    hsv[1] = hsv[1].coerceIn(.78f, .95f)
    hsv[2] = hsv[2].coerceIn(.72f, .94f)
    var out = Color(android.graphics.Color.HSVToColor(hsv))
    while (contrast(out, Color.White) < 4.0f && hsv[2] > .38f) {
        hsv[2] -= .02f; out = Color(android.graphics.Color.HSVToColor(hsv))
    }
    return out
}

/**
 * The bright page gradient for a song accent: full saturated
 * colour at the top deepening toward the foot (white text
 * >= 4.0:1 at the crown, >= 6:1 at the bottom where lists and
 * the tab bar sit). Screens that paint their own background
 * (home, results, Find Songs) should use this in light instead
 * of a white wash.
 */
fun brightBrush(accent: Color): Brush {
    val top = brightColor(accent)
    return Brush.verticalGradient(listOf(top, lerp(top, Color.Black, .16f), lerp(top, Color.Black, .30f)))
}

/** The home screen's soft gradient, reused by every screen so the whole app takes its colour from the current song. */
@Composable fun AdaptiveBackdrop(a: Color, b: Color, content: @Composable BoxScope.() -> Unit) {
    // V32 bright backdrop: the saturated song colour IS the page
    // (reference), deepening downward, with the subtle dot
    // texture and a soft same-hue glow. Dark unchanged.
    val light = Mat.light
    val brightA = if (light) brightColor(a) else a
    val brightB = if (light) brightColor(b) else b
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(
        if (light) listOf(brightA, lerp(brightB, Color.Black, .16f), lerp(brightB, Color.Black, .30f))
        else listOf(lerp(a, Color.Black, .35f), lerp(b, Color.Black, .65f), Color(0xFF05060A))))) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            if (light) {
                // dot texture, staggered rows, barely there
                val step = w / 13f
                var row = 0; var y = step * .6f
                while (y < h) {
                    var x = if (row % 2 == 0) step * .5f else step
                    while (x < w) {
                        drawCircle(Color.White.copy(alpha = .05f), step * .055f, Offset(x, y))
                        x += step
                    }
                    y += step; row++
                }
                drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = .12f), Color.Transparent), Offset(w * .82f, h * .10f), w * .75f), w * .75f, Offset(w * .82f, h * .10f))
                drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = .14f), Color.Transparent), Offset(w * .10f, h * .88f), w * .85f), w * .85f, Offset(w * .10f, h * .88f))
            } else {
                drawCircle(Brush.radialGradient(listOf(a.copy(alpha = .22f), Color.Transparent), Offset(w * .8f, h * .18f), w * .7f), w * .7f, Offset(w * .8f, h * .18f))
                drawCircle(Brush.radialGradient(listOf(b.copy(alpha = .16f), Color.Transparent), Offset(w * .15f, h * .75f), w * .8f), w * .8f, Offset(w * .15f, h * .75f))
            }
        }
        content()
    }
}

/** Tab-bar icons are the same game-icons set as everywhere else (R6-3). */
fun DrawScope.navIcon(kind: String, c: Offset, r: Float, col: Color) = icon(kind, c, r, col)

@Composable private fun TabItem(kind: String, label: String, on: Boolean, big: Boolean = false, onClick: () -> Unit) {
    // V34 bright: the bar is frosted deep song tint in light
    // (see AppTabBar) and near-black glass in dark — white
    // labels both ways, centre Play disc white with deep ink,
    // current side tab a white frost disc with a white glyph.
    val tint = if (on || big) Mat.Cream else Mat.Cream.copy(alpha = .82f)
    Column(Modifier.clip(RoundedCornerShape(Afro.Radius.Md)).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(if (big) 34.dp else 26.dp).then(
            if (big) Modifier.gameSurface(Color.White, radius = Afro.Radius.Pill)
            else if (on) Modifier.gameSurface(
                if (Mat.light) Color.White.copy(alpha = .28f) else Mat.Burgundy, radius = Afro.Radius.Pill)
            else Modifier), Alignment.Center) {
            Canvas(Modifier.size(if (big) 22.dp else 18.dp)) { navIcon(kind, center, size.minDimension * .42f, if (big) if (Mat.light) Mat.Burgundy else Mat.Plum else tint) }
        }
        // V38 min label: 10sp tracked Archivo (was 8sp)
        Text(label.uppercase(), color = tint, fontSize = 10.sp, lineHeight = 12.sp, letterSpacing = 1.2.sp, fontFamily = Display)
    }
}

/** Bottom tab bar: Songs, Play (home, centre, white disc), Add. Profile is the top-left banner, Settings the top-right gear.
 *  Slim (~57dp tall: 34dp centre disc + 10sp label + 2dp item / 4dp row padding) and low: only the
 *  navigation-bar inset plus 4dp under it, so its top edge stays out of the screen's way. */
@Composable fun AppTabBar(current: String, onGo: (String) -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) {
        // V34 bright: soft frosted blurry bar like dark — deep
        // song tint translucent (.76 crown / .86 foot via the
        // Burgundy.copy(alpha) frost branch in Material.kt), so
        // the saturated page and scrolling lists soften through
        // it; white labels keep ~5.6:1 on the page, ~4.4:1 even
        // over a white card passing underneath. Dark unchanged.
        Row(Modifier.fillMaxWidth().gameSurface(
            if (Mat.light) Mat.Burgundy.copy(alpha = .80f) else Color(0xFF1E0E16), radius = Afro.Radius.Lg).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
            TabItem("list", "Songs", current == "songs") { onGo("songs") }
            TabItem("disc", "Play", current == "home", big = true) { onGo("home") }
            TabItem("plus", "Add", false) { onAdd() }
        }
    }
}

/** Settings gear, top-right: frosted-glass circle matching the profile banner, game-icons cog (lorc/cog, R6-3).
 *  Sized near the banner pill's 56dp height on Home (52dp) so the two read as one header row. */
@Composable fun SettingsGear(active: Boolean = false, size: Dp = 48.dp, onClick: () -> Unit) {
    GameIconButton("gear", color = if (active) Mat.Burgundy else Mat.PanelHi,
        iconColor = if (active) Mat.OnAccent else Mat.Cream.copy(alpha = .95f), size = size, onClick = onClick)
}

/** R5-6 approved default banner: burgundy gradient + faint ripple rings,
 *  shown until a set banner is unlocked/equipped. */
@Composable fun DefaultBanner(modifier: Modifier = Modifier) {
    Box(modifier.background(Brush.linearGradient(
        listOf(Color(0xFF460A1A), Mat.Burgundy, Color(0xFFB03050)),
        start = Offset(0f, 0f), end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)))) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width * .92f, size.height * .5f)
            for (i in 1..4) drawCircle(Color(0xFFFFDCE4).copy(alpha = .16f - i * .025f),
                size.height * .34f * i, c, style = Stroke(3f))
        }
    }
}

/** Top-left profile banner: portrait, name, level with an XP bar, and the streak flame underneath.
 *  R13-1: the equipped banner — set art or gradient — covers the whole pill. */

@Composable fun ProfileBanner(sp: SharedPreferences, onClick: () -> Unit, modifier: Modifier = Modifier, stars: Int = 0) {
    val lv = level(sp); val xp = xpOf(sp); val from = 100 * (lv - 1) * (lv - 1); val to = 100 * lv * lv
    val frac = ((xp - from).toFloat() / (to - from).coerceAtLeast(1)).coerceIn(0f, 1f)
    val name = sp.getString("pname", "Player") ?: "Player"
    val st = streak(sp)
    Column(modifier) {
        val ban = equippedBanner(sp, stars)
        Box(Modifier.clip(RoundedCornerShape(Afro.Radius.Lg)).border(1.dp,
            Color.White.copy(alpha = .30f),
            RoundedCornerShape(Afro.Radius.Lg))) {
            BannerBackground(ban, Modifier.matchParentSize())
            // V30: name/LV are white/Blush by design in both
            // themes, but pale banner art swallowed them in light.
            // A plum scrim under the text side only — art still
            // shows through on the right, name always reads.
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(Mat.Plum.copy(alpha = .58f), Mat.Plum.copy(alpha = .30f), Color.Transparent))))
        Row(Modifier.clickable { onClick() }.padding(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(sp.getInt("avatar", 0), 44.dp)
            Column(Modifier.padding(start = 10.dp, end = 14.dp).widthIn(min = 120.dp, max = 190.dp)) {
                Text(name, color = Color.White, style = Afro.Type.Body, fontSize = 15.sp, maxLines = 1)
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("LV $lv", color = Blush, style = Afro.Type.Label, fontSize = 12.sp)
                    Spacer(Modifier.width(8.dp))
                    GameBar(frac, Modifier.weight(1f), height = 10.dp)
                }
            }
        }
        }
        Row(Modifier.padding(start = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AnimatedFlame(20.dp)
            Text("  $st ${if (st == 1) "day" else "days"}", color = Mat.Cream.copy(alpha = .92f), style = Afro.Type.Caption, fontSize = 12.sp)
        }
    }
}


/** R20: home streak flame burns — rising ember particles + flicker. */
@Composable fun AnimatedFlame(flameSize: Dp = 20.dp) {
    var t by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { t = it } }
    val sec = t / 1_000_000_000f
    Box(Modifier.size(flameSize * 1.5f), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            // V24: embers are born inside the flame body (flame spans
            // y .167H-.833H in this 1.5x box) and rise out of its tip —
            // never spawning below the flame. Spread starts narrow at
            // the flame's core and widens as they climb; alpha fades in
            // at birth so none pops into existence outside the flame.
            for (i in 0 until 14) {
                val ph = (sec * (0.55f + (i % 5) * 0.13f) + i * 0.618f) % 1f
                val x = size.width / 2f +
                    kotlin.math.sin((sec * 3f + i * 2.4f).toDouble()).toFloat() *
                        size.width * (0.03f + 0.13f * ph)
                val y = size.height * (0.72f - ph * 0.62f)
                val r = size.width * 0.10f * (1f - ph) + 1f
                val col = if (i % 3 == 0) Color(0xFFFFD166) else Color(0xFFFF8A4C)
                val fadeIn = (ph / 0.15f).coerceAtMost(1f)
                drawCircle(col.copy(alpha = (1f - ph) * 0.85f * fadeIn), r, Offset(x, y))
            }
        }
        val flick = 1f + 0.10f * kotlin.math.sin((sec * 11f).toDouble()).toFloat() +
            0.05f * kotlin.math.sin((sec * 23f).toDouble()).toFloat()
        Box(Modifier.graphicsLayer { scaleX = flick; scaleY = 2f - flick }) {
            Ico("flame", Color(0xFFFF8A4C), flameSize)
        }
    }
}

/** One settings row: a title, an optional hint and an on/off switch. */
@Composable fun SettingRow(title: String, hint: String, on: Boolean, icon: String = "gear", onChange: (Boolean) -> Unit) {
    GameCard {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = Afro.Radius.Sm), Alignment.Center) { ChunkyIcon(icon, Mat.OnAccent, 26.dp) }
            Column(Modifier.weight(1f).padding(start = Afro.Space.Md)) {
                Text(title.uppercase(), color = Mat.Cream, style = Afro.Type.Section, fontSize = 13.sp)
                if (hint.isNotEmpty()) Text(hint, color = Mat.Cream.copy(alpha = .88f), style = Afro.Type.Caption)
            }
            Toggle(on, Mat.Burgundy, onChange)
        }
    }
}

/** WCAG relative luminance / contrast, for the accent floor below. */
private fun relLum(c: Color): Float {
    fun lin(x: Float) = if (x <= .03928f) x / 12.92f
        else Math.pow(((x + .055f) / 1.055f).toDouble(), 2.4).toFloat()
    return .2126f * lin(c.red) + .7152f * lin(c.green) + .0722f * lin(c.blue)
}
private fun contrast(a: Color, b: Color): Float {
    val (hi, lo) = if (relLum(a) >= relLum(b)) relLum(a) to relLum(b) else relLum(b) to relLum(a)
    return (hi + .05f) / (lo + .05f)
}
/** Deepen [c] toward black, hue untouched, until cream text on it clears [floor]. */
private fun deepenForCream(c: Color, floor: Float): Color {
    var out = c; var guard = 0
    while (contrast(out, Mat.OnAccent) < floor && guard++ < 40)
        out = lerp(out, Color.Black, .07f)
    return out
}

/**
 * Adaptive song colour always (V19); V28 adds Dark/Light/Auto
 * around it. V32 bright light, one hue pipeline per song:
 *  - [Mat.Bright] = brightColor(accent): the saturated page
 *    colour, white text >= 3.7:1 by construction (yellow/pale
 *    covers deepen in value only, never grey out).
 *  - Burgundy = that same colour deepened until cream on it
 *    (and it as ink on the white pill) clears 5.2:1 — the
 *    solid accent fill and white-pill ink. BurgundyHi is its
 *    gradient crown, cream >= 4.6:1.
 *  - [Mat.BrightDeep]/[Mat.Base] track the gradient foot.
 * Dark is exactly as before. Profile banner untouched.
 */
fun applyTheme(sp: SharedPreferences, songAccent: Color, systemDark: Boolean = true) {
    val light = false // V40 dark adaptive only
    Mat.applyLight(false)
    val bright = brightColor(songAccent)
    if (Mat.Bright != bright) {
        Mat.Bright = bright
        Mat.BrightDeep = lerp(bright, Color.Black, .30f)
        if (light) Mat.Base = bright
    }
    val base = if (light) deepenForCream(bright, 5.2f)
        else lerp(songAccent, Color.Black, .38f)
    // gradient crown: lighter, but in light never below cream 4.6:1
    val hi = if (light) deepenForCream(lerp(base, Color.White, .14f), 4.6f)
        else lerp(base, Color.White, .16f)
    if (Mat.Burgundy != base) { Mat.Burgundy = base; Mat.BurgundyHi = hi }
}
