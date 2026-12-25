package com.afrotap.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * AfroTap's soft frosted-glass material (v16.1, back to the v15 look Aburosinzu
 * approved): white-alpha gradient, hairline white border, generous radius, blush
 * text, Rose only as a soft accent, and the song-colour AdaptiveBackdrop showing
 * through every surface. No thick outlines, no bottom lips, no fixed red faces —
 * the v16.0 blocky 3D material was rejected and removed. Depth is kept only where
 * it earns it: the white Play/Continue pill and the disc.
 *
 * The primitive API is unchanged from v16.0 so every call site keeps working;
 * [gameSurface] now interprets its colour softly:
 *  - dark panel colours  -> frosted glass (white-alpha gradient + hairline)
 *  - near-black colours  -> dark glass inset (tracks, tab bar, wells)
 *  - bright accents      -> pale tinted glass (blush Rose, pale gold, tier tints)
 *  - near-white          -> the white pill
 */
object Mat {
    /**
     * V28 Dark/Light/Auto; V32 light = BRIGHT, not white. The
     * V29/V30 white base was judged dull: light is now the
     * saturated adaptive song colour covering the whole page
     * (Beatstar reference), white text on colour, translucent
     * same-hue panels, white Play/primary pill with deep song
     * ink, dark navy tab bar. The game rack alone stays white
     * with saturated tiles (Render2D, locked earlier).
     * Semantic tokens flip so call sites keep working:
     *  - Cream = primary text: cream/white in BOTH themes now
     *    (dark backdrop and bright colour both carry white).
     *  - Rose = soft accent: blush on dark, white on bright
     *    (blush small text died on orange/magenta backgrounds;
     *    as a fill it still renders the deep accent, see
     *    isAccentFill). Gold stays bright in both.
     *  - OnAccent = text/icons ON burgundy fills, always cream;
     *    burgundy never carries small text alone on dark.
     *  - [Bright]/[BrightDeep] = the light page colour and its
     *    deepened gradient foot, refreshed by applyTheme from
     *    the song accent (Palette.brightForLight rules: hue
     *    kept, saturation floored, value guarded so white
     *    clears 3.7:1 even on yellow/pale covers).
     *  - Burgundy = the deep shade of the same hue: solid
     *    accent fills, and the ink on the white pill (cream on
     *    it and it on white both >= 5.2:1 by construction).
     * Banner art keeps its own design in both themes.
     */
    var light by mutableStateOf(false)
    var Rose by mutableStateOf(Color(0xFFF2A9BA))
    val RoseDeep = Color(0xFFC94F74)
    // Adaptive song-colour accent fill, state so it recolours
    // every burgundy surface app-wide without touching call sites.
    var Burgundy by mutableStateOf(Color(0xFF80182C))
    var BurgundyHi by mutableStateOf(Color(0xFF9E2438))
    val Plum = Color(0xFF3A0A17)
    val Panel = Color(0xFF2B1420)
    val PanelHi = Color(0xFF45202F)
    var Cream by mutableStateOf(Color(0xFFFFEFF3))
    val OnAccent = Color(0xFFFFEFF3)
    /** Light page colour (bright song colour); dark: unused white. */
    var Base by mutableStateOf(Color.White)
    var Bright by mutableStateOf(Color(0xFFBF264C))
    var BrightDeep by mutableStateOf(Color(0xFF951E3B))
    /** Legacy dark navy; V34 bright tab bar is frosted deep tint instead. */
    val Navy = Color(0xFF0E1730)
    var Gold by mutableStateOf(Color(0xFFFFC53D))
    /**
     * V34 bright hierarchy: soft frosted glass like dark, but
     * the glass is a DEEP SONG TINT (Burgundy deepened toward
     * black .20 crown / .32 foot) at translucent alpha, so the
     * saturated page and scrolling content soften through it
     * instead of the old flat black veils / solid fills. The
     * face is deepened, never lightened toward white — that is
     * what keeps white text readable through the translucency
     * (worst hue, yellow crown + frost sheen: Panel ~5.0:1,
     * PanelHi ~5.6:1, tab bar ~5.6:1, accent ~5.5:1; muted
     * white .84 ~4.1:1 on Panel). A white frost sheen (.07
     * fading by 60% height) + white hairline sell the glass;
     * no live backdrop blur (same as dark — translucency is
     * the blur). Alpha ladder, sunken -> floating:
     * V38: content panels are OPAQUE, glass is floating chrome
     * only. A card/dialog must never let the list bleed through
     * (the V34 .60 panel did, and read as washed); translucency
     * now belongs to things that float over the page — tab bar,
     * pause, chips, icon buttons — where seeing the colour
     * soften through IS the effect.
     *  - [Inset] .72-.80 / [InsetDeep] .80-.87 wells/tracks.
     *  - Panel card .93-.97 opaque deep tint (sheen + hairline
     *    keep it glassy, not flat), PanelHi raised glass
     *    .80-.87 (chips, icon buttons, hubs, glow cards).
     *  - Accent fill .90-.96; a caller passing Burgundy.copy(alpha = a)
     *    gets the floating variant a-.04 / a+.06 (tab bar
     *    a=.80, pause a=.88 over the white rack).
     *  - White Play/primary pill stays solid white.
     *  - [Muted] secondary text = white .88, [Faint] = white
     *    .70 (decorative/empty states). On dark these restore
     *    the plum-tint values (only light branches read them).
     *  - [Wash] = white .16 frost tint; it tints, never carries
     *    text. Bright accent faces (gold/tier) render pale
     *    tint cards with plum ink — the one light surface.
     */
    var Muted by mutableStateOf(Color(0xFF6E4453))
    var Faint by mutableStateOf(Color(0xFF9A7280))
    var Inset by mutableStateOf(Color(0xFFF6EEF1))
    var InsetDeep by mutableStateOf(Color(0xFFEFDFE6))
    var Wash by mutableStateOf(Color(0xFFF7E8EC))
    val Depth = 0.dp                // lip height — gone; kept so old padding maths still compiles
    val Radius = 20.dp              // = Afro.Radius.Md, the content-panel radius
    /**
     * V38 surface tokens for surfaces that paint their own
     * background instead of gameSurface (dialogs in Ui.kt, the
     * game rack in Render2D.kt — adopt these there so light
     * stays one system):
     *  - [DialogTop]/[DialogBottom]: OPAQUE deep same-hue card
     *    in light (never translucent, list never bleeds), the
     *    approved dark panel in dark. Ink on both: Cream.
     *  - [PanelSolid]: opaque content-panel face (light: deep
     *    song tint; dark: Panel). [PanelInk] = Cream both ways.
     *  - [Rack]/[RackLane]/[RackInk]: light game rack stays
     *    white with a pale song-tint lane wash and deep ink;
     *    dark rack is near-black with cream ink. Tiles keep
     *    their saturated song colour on either.
     */
    val DialogTop: Color get() = if (light) lerp(lerp(Bright, Color.Black, .42f), Color.White, .06f) else PanelHi
    val DialogBottom: Color get() = if (light) lerp(Bright, Color.Black, .54f) else Panel
    val PanelSolid: Color get() = if (light) lerp(Burgundy, Color.Black, .26f) else Panel
    val PanelInk: Color get() = Cream
    val Rack: Color get() = if (light) Color.White else Color(0xFF0B0B0D)
    val RackLane: Color get() = if (light) lerp(Bright, Color.White, .86f) else Color(0xFF17171C)
    val RackInk: Color get() = if (light) Burgundy else Cream

    /** Flip semantic tokens for the resolved theme. */
    fun applyLight(on: Boolean) {
        if (light == on && Muted == if (on) Color.White.copy(alpha = .88f) else Color(0xFF6E4453)) return
        light = on
        Cream = OnAccent
        Rose = if (on) Color.White else Color(0xFFF2A9BA)
        Gold = Color(0xFFFFC53D)
        // V38 contrast floor: Muted .88 / Faint .70 — Faint at
        // .55 fell under 3:1 on the bright crown; it is for
        // empty states, not unreadable ones.
        Muted = if (on) Color.White.copy(alpha = .88f) else Color(0xFF6E4453)
        Faint = if (on) Color.White.copy(alpha = .70f) else Color(0xFF9A7280)
        Inset = if (on) Color.Black.copy(alpha = .18f) else Color(0xFFF6EEF1)
        InsetDeep = if (on) Color.Black.copy(alpha = .28f) else Color(0xFFEFDFE6)
        Wash = if (on) Color.White.copy(alpha = .16f) else Color(0xFFF7E8EC)
        Base = if (on) Bright else Color.White
    }
}

fun darkShade(c: Color, f: Float = .55f) = lerp(c, Color(0xFF14060B), f)
fun lightShade(c: Color, f: Float = .45f) = lerp(c, Color.White, f)

private fun Color.lum() = .2126f * red + .7152f * green + .0722f * blue

/** True when [color] renders as the solid burgundy accent fill. */
private fun isAccentFill(color: Color) =
    color == Mat.Burgundy || color == Mat.BurgundyHi ||
        color == Mat.RoseDeep ||
        // V33: Rose flips to White in bright light, so matching it
        // there made every white face (selected chip, Seg thumb,
        // tab-bar Play disc) render as the orange accent fill
        // with orange ink on it. White is never an accent fill;
        // explicit accent boxes pass Mat.Burgundy instead.
        (!Mat.light && color == Mat.Rose)

/**
 * Contrast guard for text/icons sitting on a gameSurface face.
 * The face a caller names is not always the face that renders
 * (Rose is the solid deep accent, Panel/PanelHi are translucent
 * dark veils in bright light and frosted glass in dark), so a
 * pale text colour can land on the white pill and a plum one on
 * a dark veil. Only egregious mismatches are corrected:
 *  - deep accent fill + dark text -> cream (OnAccent)
 *  - white pill + pale text -> deep song ink (bright) / plum
 *  - pale tint face (gold/tier) + pale text -> plum
 *  - dark face/veil + dark text -> cream, both themes
 * Translucent tints keep the caller's colour: they sit over
 * art/backdrop whose tone the caller already chose for.
 * V32: the old "light + pale text -> plum" rule is gone — in
 * bright light pale text on colour is the design.
 */
private fun onFace(face: Color, text: Color): Color = when {
    // V40: Rose renders as the deep adaptive accent fill, so
    // its ink is always cream — the pale-face rule below was
    // turning selected-chip text plum on the green accent.
    isAccentFill(face) -> Mat.OnAccent
    face.alpha < .5f -> text
    face.lum() > .82f && text.lum() > .55f -> if (Mat.light) Mat.Burgundy else Mat.Plum
    face.lum() > .30f && text.lum() > if (Mat.light) .55f else .75f -> Mat.Plum
    face.lum() <= .30f && text.lum() < .25f -> Mat.OnAccent
    else -> text
}

/**
 * Draws the soft glass surface behind content. [depth] and [outline] are accepted
 * for API compatibility and ignored — there is no lip and no outline any more.
 * [pressed] 0..1 gently deepens the glass instead of sinking a face into a lip.
 */
fun Modifier.gameSurface(
    color: Color,
    radius: Dp = Mat.Radius,
    depth: Dp = Mat.Depth,
    pressed: Float = 0f,
    gloss: Float = .5f,
    outline: Color = Color.Transparent,
): Modifier = this.then(Modifier.drawGlassSurface(color, radius, pressed, gloss))

private fun Modifier.drawGlassSurface(color: Color, radius: Dp, pressed: Float, gloss: Float): Modifier =
    drawBehind {
        val r = radius.toPx().coerceAtMost(size.minDimension / 2f)
        val cr = CornerRadius(r, r)
        val shape = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, cr)) }
        val lum = color.lum()
        // V32 bright elevation: 0 sunken well, 1 card, 2 raised.
        // Dark keeps its single approved shadow (white pill only).
        var elev = 0
        // V34 bright frost: deep song tint (see Mat doc). Crown
        // is the less-deep end, foot the deeper; both stay well
        // under Burgundy so translucency never washes text out.
        val frostTop = lerp(Mat.Burgundy, Color.Black, .20f)
        val frostBot = lerp(Mat.Burgundy, Color.Black, .32f)
        var frost = false
        // Face + hairline per colour family (see file doc). Pressed deepens slightly.
        val (top, bottom, hair) = when {
            // V34 floating frost: Burgundy.copy(alpha = a) — the
            // tab bar (a=.80) and pause button (a=.88) ask for
            // this explicitly; alpha rides the caller's value.
            Mat.light && color.alpha < 1f &&
                (color.copy(alpha = 1f) == Mat.Burgundy ||
                    color.copy(alpha = 1f) == Mat.BurgundyHi) -> {
                elev = 2; frost = true
                Triple(frostTop.copy(alpha = (color.alpha - .04f).coerceIn(0f, 1f)),
                    frostBot.copy(alpha = (color.alpha + .06f).coerceIn(0f, 1f)),
                    Color.White.copy(alpha = .45f))
            }
            // Burgundy accent fills (Rose/RoseDeep/BurgundyHi map
            // here too). Dark: solid as approved. Bright V34:
            // near-solid frosted deep tint (.86-.94) — buttons
            // soften into the page, cream text keeps ~5.5:1.
            isAccentFill(color) -> {
                elev = 1
                if (Mat.light) {
                    frost = true
                    Triple(lerp(Mat.Burgundy, Color.Black, .12f).copy(alpha = .90f),
                        lerp(Mat.Burgundy, Color.Black, .24f).copy(alpha = .96f),
                        Color.White.copy(alpha = .42f))
                } else Triple(Mat.BurgundyHi, Mat.Burgundy, Color.White.copy(alpha = .40f))
            }
            // V34 bright panels/hubs: frosted deep tint, the
            // saturated page softening through — PanelHi raised
            // is the more opaque end of the ladder.
            Mat.light && color == Mat.PanelHi -> {
                elev = 2; frost = true
                Triple(frostTop.copy(alpha = .80f), frostBot.copy(alpha = .87f),
                    Color.White.copy(alpha = .40f))
            }
            // V38 opaque content panel: deep tint at .93-.97 —
            // the page tints it, the list behind never shows.
            Mat.light && color == Mat.Panel -> {
                elev = 1; frost = true
                Triple(frostTop.copy(alpha = .93f), frostBot.copy(alpha = .97f),
                    Color.White.copy(alpha = .34f))
            }
            Mat.light && (color == Mat.Inset || color == Mat.InsetDeep) -> {
                frost = true
                Triple(frostTop.copy(alpha = if (color == Mat.InsetDeep) .80f else .72f),
                    frostBot.copy(alpha = if (color == Mat.InsetDeep) .87f else .80f),
                    Color.White.copy(alpha = .26f))
            }
            // Legacy Navy (old tab-bar colour) joins the frost
            // family at tab-bar strength if anything still asks.
            Mat.light && color == Mat.Navy -> {
                elev = 2; frost = true
                Triple(frostTop.copy(alpha = .76f), frostBot.copy(alpha = .86f),
                    Color.White.copy(alpha = .40f))
            }
            // Any other opaque dark request in bright (search
            // wells, near-black insets): same frost family.
            Mat.light && lum <= .30f && color.alpha >= .5f -> {
                frost = true
                Triple(frostTop.copy(alpha = .84f), frostBot.copy(alpha = .90f),
                    Color.White.copy(alpha = .30f))
            }
            color.alpha < .5f -> // translucent tint: keep it (frosted white reads on colour), floor alpha
                Triple(
                    color.copy(alpha = (color.alpha + .05f).coerceIn(if (Mat.light) .12f else 0f, 1f)),
                    color.copy(alpha = (color.alpha * .55f).coerceAtLeast(if (Mat.light) .08f else 0f)),
                    Color.White.copy(alpha = if (Mat.light) .30f else .28f))
            lum > .82f -> { // near-white: the Play/primary pill in both themes now
                elev = 2
                Triple(Color.White, if (Mat.light) Color.White else Color(0xFFF3E9EE),
                    Color.White.copy(alpha = .65f))
            }
            lum > .30f -> Triple( // bright accent: pale tint card, plum ink (onFace)
                lerp(color, Color.White, if (Mat.light) .55f else .48f)
                    .copy(alpha = if (Mat.light) 1f else .94f),
                lerp(color, Color.White, if (Mat.light) .38f else .20f)
                    .copy(alpha = if (Mat.light) 1f else .90f),
                if (Mat.light) Color.White.copy(alpha = .55f)
                else Color.White.copy(alpha = .55f))
            lum > .055f -> { // dark panel: frosted glass, stronger for the "Hi" variant
                val hi = (lum - .055f) / .10f
                Triple(
                    Color.White.copy(alpha = .11f + .08f * hi.coerceIn(0f, 1f)),
                    Color.White.copy(alpha = .045f + .035f * hi.coerceIn(0f, 1f)),
                    Color.White.copy(alpha = .24f + .10f * hi.coerceIn(0f, 1f)))
            }
            else -> Triple( // near-black: dark glass inset over the backdrop
                Color.Black.copy(alpha = .34f),
                Color.Black.copy(alpha = .42f),
                Color.White.copy(alpha = .20f))
        }
        val deepen = pressed * .10f
        if (Mat.light && elev > 0 && color.alpha >= .5f && lum <= .82f) {
            // Soft shadow on colour: layered black veils standing
            // in for blur (drawBehind has none), raised higher.
            // Pressing settles the surface toward the page.
            val lift = (if (elev == 2) 1f else .65f) * (1f - pressed * .55f)
            for ((dy, grow, a) in listOf(Triple(10f, 3f, .10f), Triple(6f, 2f, .09f), Triple(3f, 1f, .08f)))
                drawPath(Path().apply { addRoundRect(RoundRect(-grow, dy * lift, size.width + grow, size.height + dy * lift, cr)) },
                    Color.Black.copy(alpha = a * lift))
        }
        if (lum > .82f && color.alpha >= .5f) // the one place depth earns it: white Play/primary pill
            drawPath(Path().apply { addRoundRect(RoundRect(0f, 7f, size.width, size.height + 7f, cr)) },
                Color.Black.copy(alpha = .28f * (1f - pressed * .5f)))
        drawPath(shape, Brush.linearGradient(
            listOf(lerp(top, Color.Black, deepen), lerp(bottom, Color.Black, deepen)),
            Offset(0f, 0f), Offset(size.width * .35f, size.height)))
        if (frost) // V34 frost sheen: light catching the glass crown, gone by 60% height
            drawPath(shape, Brush.verticalGradient(
                listOf(Color.White.copy(alpha = .07f * (1f - pressed * .5f)), Color.Transparent),
                0f, size.height * .60f))
        // hairline border, brighter toward the top-left like v15's GameCard
        drawPath(shape, Brush.linearGradient(
            listOf(hair, hair.copy(alpha = hair.alpha * .25f)),
            Offset(0f, 0f), Offset(size.width, size.height)), style = Stroke(1.4f))
    }

/** game-icons.net silhouette icon (R6-3), tinted [col]. */
@Composable fun ChunkyIcon(kind: String, col: Color = Mat.Cream, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { icon(kind, center, this.size.minDimension * .42f, col) }
}

/** A pressable soft pill. White for primary (Play/Continue), blush glass for accents, frosted for quiet. */
@Composable fun GameButton(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Mat.Burgundy,
    textColor: Color = Mat.OnAccent,
    enabled: Boolean = true,
    iconKind: String? = null,
    onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sink by animateFloatAsState(if (pressed && enabled) 1f else 0f, tween(120), label = "press")
    // Disabled: bright = sunken dark well (InsetDeep) with dim
    // white text — clearly not pressable, still readable on
    // colour. Dark keeps the grey wash.
    val face = when {
        enabled -> color
        Mat.light -> Mat.InsetDeep
        else -> lerp(color, Color(0xFF55505A), .65f)
    }
    val ink = when {
        !enabled && Mat.light -> Color.White.copy(alpha = .74f)
        !enabled -> onFace(face, textColor).copy(alpha = .78f)
        else -> onFace(face, textColor)
    }
    Box(
        modifier.height(54.dp)
            .graphicsLayer { val s = 1f - sink * .025f; scaleX = s; scaleY = s }
            .gameSurface(face, radius = Afro.Radius.Pill, pressed = sink)
            .clickable(interactionSource = src, indication = null, enabled = enabled) { Sfx.play("button", .45f); onClick() },
        Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (iconKind != null) ChunkyIcon(iconKind, ink, 20.dp)
            Text(text.uppercase(), color = ink, fontFamily = Display, fontSize = 15.sp, letterSpacing = 2.sp, maxLines = 1)
        }
    }
}

/** Small soft chip (filters, categories, chips). Selected = blush glass. */
@Composable fun GameChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Mat.Rose,
    locked: Boolean = false,
    iconKind: String? = null,
    onClick: () -> Unit = {},
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sink by animateFloatAsState(if (pressed) 1f else 0f, tween(120), label = "chipPress")
    // V32 bright chip hierarchy: selected (default Rose) = white
    // pill with deep song ink, like Play; a caller-coloured
    // selection (gold/tier) keeps its pale tint card. Open =
    // raised frost, locked = sunken frost well, dim white ink.
    val face = when {
        selected && Mat.light && color == Mat.Rose -> Color.White
        selected -> color
        locked && Mat.light -> Mat.InsetDeep
        locked -> Color(0xFF241722)
        else -> Mat.PanelHi
    }
    Row(
        modifier.graphicsLayer { val s = 1f - sink * .03f; scaleX = s; scaleY = s }
            .gameSurface(face, radius = Afro.Radius.Pill, pressed = sink)
            .clickable(interactionSource = src, indication = null) { if (locked) Sfx.play("error", .5f) else Sfx.play("tap", .4f); onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // selected face may be burgundy (Rose) or pale glass
        // (gold/tier tints): ink follows the rendered face
        val ink = when {
            selected && Mat.light && color == Mat.Rose -> Mat.Burgundy
            selected -> onFace(face, Mat.OnAccent)
            locked && Mat.light -> Color.White.copy(alpha = .74f)
            locked -> Mat.Cream.copy(alpha = .78f)
            else -> Mat.Cream.copy(alpha = .95f)
        }
        if (locked) ChunkyIcon("lock", if (Mat.light) Color.White.copy(alpha = .74f) else Mat.Cream.copy(alpha = .78f), 15.dp)
        else if (iconKind != null) ChunkyIcon(iconKind, if (selected) ink else Mat.Rose, 16.dp)
        Text(text, color = ink,
            fontFamily = Display, fontSize = 12.sp, maxLines = 1)
    }
}

/** Round frosted-glass icon button (favourite, +, gear, arrows). */
@Composable fun GameIconButton(
    kind: String,
    modifier: Modifier = Modifier,
    color: Color = Mat.PanelHi,
    iconColor: Color = Mat.Cream,
    size: Dp = 44.dp,
    onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sink by animateFloatAsState(if (pressed) 1f else 0f, tween(120), label = "iconPress")
    Box(
        modifier.size(size)
            .graphicsLayer { val s = 1f - sink * .05f; scaleX = s; scaleY = s }
            .gameSurface(color, radius = size / 2, pressed = sink)
            .clickable(interactionSource = src, indication = null) { Sfx.play("tap", .4f); onClick() },
        Alignment.Center
    ) { ChunkyIcon(kind, onFace(color, iconColor), size * .5f) }
}

/** A frosted-glass panel/card surface with column content. */
@Composable fun GamePanel(
    modifier: Modifier = Modifier,
    color: Color = Mat.Panel,
    radius: Dp = Mat.Radius,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.gameSurface(color, radius = radius).padding(contentPadding), content = content)
}

/** Small soft label (EQUIPPED, NEW BEST, grade) — pale tinted glass, gentle tilt. */
@Composable fun GameSticker(text: String, color: Color = Mat.Burgundy, textColor: Color = Mat.OnAccent, modifier: Modifier = Modifier, tilt: Float = -4f) {
    Box(
        modifier.graphicsLayer { rotationZ = tilt }
            .gameSurface(color, radius = Afro.Radius.Pill)
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) { Text(text.uppercase(), color = onFace(color, textColor), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 1.sp, maxLines = 1) }
}

/** Soft progress track: white-alpha groove, Rose-to-white fill like the v15 XP bar. */
@Composable fun GameBar(frac: Float, modifier: Modifier = Modifier, color: Color = Mat.Rose, height: Dp = 12.dp) {
    Box(modifier.height(height).gameSurface(
        // Bright: groove is the sunken dark well over colour
        if (Mat.light) Mat.InsetDeep
        else Color.White.copy(alpha = .16f), radius = height / 2)) {
        if (frac > 0f) Box(
            Modifier.fillMaxWidth(frac.coerceIn(.04f, 1f)).fillMaxHeight()
                .drawBehind {
                    val r = size.height / 2f
                    drawPath(Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r, r))) },
                        // Bright fill runs white -> gold on the dark
                        // groove (a deep-accent tail vanished into it)
                        Brush.horizontalGradient(if (Mat.light)
                            listOf(Color.White, Mat.Gold)
                            else listOf(color, Color.White)))
                }
        )
    }
}

/**
 * Stacked-card carousel grouping (items 8/11/18): finger-following pager, side cards
 * scale/tilt/fade with transform+opacity only, tap a side card to centre it, dots below.
 */
@Composable fun <T> CardCarousel(
    items: List<T>,
    modifier: Modifier = Modifier,
    height: Dp = 210.dp,
    sidePadding: Dp = 52.dp,
    initialPage: Int = 0,
    dots: Boolean = true,
    onPage: (Int) -> Unit = {},
    itemContent: @Composable (T, Boolean) -> Unit,
) {
    if (items.isEmpty()) return
    val pager = rememberPagerState(initialPage = initialPage.coerceIn(0, items.size - 1), pageCount = { items.size })
    val scope = rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(pager.currentPage) { onPage(pager.currentPage) }
    Column(modifier) {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = sidePadding),
            pageSpacing = 10.dp,
            modifier = Modifier.fillMaxWidth().height(height)
        ) { p ->
            val off = (pager.currentPage - p) + pager.currentPageOffsetFraction
            val a = abs(off).coerceAtMost(1.6f)
            Box(
                Modifier.fillMaxHeight().graphicsLayer {
                    scaleX = 1f - a * .12f; scaleY = 1f - a * .12f
                    rotationZ = off * -3.5f; alpha = 1f - a * .30f
                }.pointerInput(p, pager.currentPage) {
                    detectTapGestures { if (p != pager.currentPage) scope.launch { pager.animateScrollToPage(p) } }
                }
            ) { itemContent(items[p], p == pager.currentPage) }
        }
        if (dots && items.size > 1) Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.Center) {
            items.indices.forEach { i ->
                val on = i == pager.currentPage
                Box(
                    Modifier.padding(horizontal = 3.dp)
                        .size(width = if (on) 20.dp else 7.dp, height = 7.dp)
                        .gameSurface(if (on && Mat.light) Color.White else if (on) Mat.Rose else Mat.Cream.copy(alpha = .35f), radius = 4.dp)
                        .clickable { scope.launch { pager.animateScrollToPage(i) } }
                )
            }
        }
    }
}
