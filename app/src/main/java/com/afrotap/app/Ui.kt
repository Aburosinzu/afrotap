package com.afrotap.app

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Night = Color(0xFF14060B); val Ink = Color(0xFF101219)

/**
 * The soft pill button (Continue/Play/Replay...). V32: white
 * primary in BOTH themes (reference PLAY pill) — deep song ink
 * on bright, Ink on dark; secondary is the raised veil/glass.
 */
@Composable fun Pill(t: String, modifier: Modifier = Modifier, primary: Boolean = true, onClick: () -> Unit) =
    GameButton(t, modifier,
        color = if (primary) Color(0xFFF4F6FB) else Mat.PanelHi,
        textColor = when { primary && Mat.light -> Mat.Burgundy; primary -> Ink; else -> Mat.Cream },
        onClick = onClick)

@Composable fun Toggle(on: Boolean, accent: Color, onChange: (Boolean) -> Unit) =
    // Bright: off = sunken dark well, white knob; on = deep accent.
    Box(Modifier.size(58.dp, 34.dp).gameSurface(
        if (on) accent else if (Mat.light) Mat.InsetDeep else Color(0xFF241722), radius = 17.dp)
        .clickable { onChange(!on) }.padding(4.dp),
        if (on) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(24.dp).gameSurface(Color(0xFFF4F6FB), radius = 12.dp))
    }

@Composable fun Seg(items: List<String>, sel: Int, onSel: (Int) -> Unit) =
    // Bright: sunken dark track, white thumb with deep song ink,
    // dim white resting labels. Dark: accent thumb, cream.
    Row(Modifier.fillMaxWidth().gameSurface(if (Mat.light) Mat.Inset else Color(0xFF1E0E16), radius = 16.dp).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { i, s -> Box(Modifier.weight(1f).then(if (i == sel) Modifier.gameSurface(if (Mat.light) Color.White else Mat.Burgundy, radius = 12.dp) else Modifier)
            .clickable { onSel(i) }.padding(vertical = 9.dp), Alignment.Center) {
            Text(s.uppercase(), color = when { i == sel && Mat.light -> Mat.Burgundy; i == sel -> Mat.OnAccent; Mat.light -> Mat.Muted; else -> Mat.Cream }, fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 1.sp) } }
    }

/** A vinyl record that spins slowly, with the song's cover art as its label. */
@Composable fun Disc(cover: ImageBitmap?, accent: Color, modifier: Modifier, spin: Boolean = true) {
    // R9-2: angle freezes where it is when spin pauses (slide), instead of
    // snapping to 0 / competing with the slide transform every frame.
    var ang by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spin) {
        if (spin) { var last = -1L
            while (true) withFrameMillis { ms -> if (last >= 0) ang = (ang + (ms - last) * .04f) % 360f; last = ms } }
    }
    Canvas(modifier) {
        val c = center; val r = size.minDimension / 2
        // Disc shadow on colour/dark alike
        drawCircle(Color.Black.copy(alpha = if (Mat.light) .30f else .35f), r * 1.03f, c + Offset(0f, 12f))
        rotate(ang, c) {
            drawCircle(Color(0xFF0B0B0D), r, c)
            for (i in 1..9) drawCircle(Color(0xFF2A2A2E), r * (.40f + i * .06f), c, style = Stroke(2f))
            drawArc(Color.White.copy(alpha = .09f), -30f, 60f, true, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r))
            drawArc(Color.White.copy(alpha = .09f), 150f, 60f, true, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r))
            val lr = r * .62f
            if (cover != null) { val clip = Path().apply { addOval(Rect(c.x - lr, c.y - lr, c.x + lr, c.y + lr)) }; clipPath(clip) { drawImage(cover, dstOffset = IntOffset((c.x - lr).toInt(), (c.y - lr).toInt()), dstSize = IntSize((2 * lr).toInt(), (2 * lr).toInt())) } }
            else { // V38 missing cover: deep label + ripple, never flat acid
                drawCircle(Brush.radialGradient(listOf(lerp(accent, Color.Black, .25f), lerp(accent, Color.Black, .55f)), c, lr), lr, c)
                for (i in 1..3) drawCircle(Color.White.copy(alpha = .28f - i * .06f), lr * (.35f + i * .18f), c, style = Stroke(2.5f))
                drawCircle(Color.White.copy(alpha = .85f), lr * .10f, c) }
            drawCircle(Color(0xFF0B0B0D), r * .045f, c)
        }
    }
}

@Composable fun Panel(title: String, sub: String, items: List<Pair<String, () -> Unit>>) =
    // V34 bright dialog: dark dim over the colour page, deep
    // same-hue card with a frosted sheen crown — still OPAQUE
    // (list never bleeds through a dialog), white hairline,
    // white title. Dark unchanged.
    Box(Modifier.fillMaxSize().background(
        if (Mat.light) Color.Black.copy(alpha = .68f) else Color(0xEB06080C)
    ).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }, Alignment.Center) {
        Column(Modifier.fillMaxWidth().padding(24.dp).clip(RoundedCornerShape(28.dp))
            .background(if (Mat.light) Brush.verticalGradient(listOf(
                lerp(lerp(Mat.Bright, Color.Black, .38f), Color.White, .07f),
                lerp(Mat.Bright, Color.Black, .38f),
                lerp(Mat.Bright, Color.Black, .50f)))
                else Brush.verticalGradient(listOf(Mat.Panel, Mat.Panel)))
            .border(1.dp, Color.White.copy(alpha = if (Mat.light) .38f else .28f), RoundedCornerShape(28.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title.uppercase(), fontSize = 32.sp, fontFamily = Display, fontWeight = FontWeight.Medium, color = Mat.Cream, textAlign = TextAlign.Center, letterSpacing = 2.sp)
            if (sub.isNotEmpty()) Text(sub, color = Mat.Cream.copy(alpha = .88f), fontSize = 13.sp, textAlign = TextAlign.Center)
            items.forEachIndexed { i, it -> Pill(it.first, Modifier.fillMaxWidth(.75f), i == 0, it.second) }
        }
    }

/** Drawn stars, not a text glyph. */
@Composable fun Stars(n: Int, size: TextUnit = 18.sp, modifier: Modifier = Modifier) =
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        // Bright: empty star is dim white (Faint) on colour/panel
        for (i in 0 until 5) ChunkyIcon("star",
            if (i < n) Mat.Gold else if (Mat.light) Mat.Faint else Mat.Cream.copy(alpha = .35f), (size.value + 4).dp)
    }
