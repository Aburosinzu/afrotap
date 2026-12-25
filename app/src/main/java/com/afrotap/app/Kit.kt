package com.afrotap.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

/** Afrotap's look: Archivo headlines with a real weight hierarchy, game-icons.net silhouettes (R6-3), soft frosted-glass cards over a song-colour gradient. */
// 1.1 font audit: archivo.ttf was Archivo Black (every weight
// rendered black-heavy). Real Archivo instances now, max
// SemiBold in UI; Agu stays hero/wordmark/score only.
val Display = FontFamily(
    Font(R.font.archivo_regular, FontWeight.Normal),
    Font(R.font.archivo_medium, FontWeight.Medium),
    Font(R.font.archivo_semibold, FontWeight.SemiBold),
    Font(R.font.archivo_bold, FontWeight.Bold),
)
/** R7-2 Agu Display (OFL, Seun Badejo): wordmark/score/titles/big numbers. Archivo stays UI. Digits present; no star/note glyphs — those stay icons/Archivo. */
val Agu = FontFamily(Font(R.font.agu_display))
// V28 semantic: KGold/KCream flip with Dark/Light so Section/Entry stay readable.
private val KGold: Color get() = Mat.Rose
private val KCream: Color get() = Mat.Cream
private val KForest = Color(0xFF3A0A17); private val KDeep = Color(0xFF14060B)


/**
 * V38 design tokens — the one place type, spacing, radius and
 * material strength are decided. Screens should read these
 * instead of inventing a size per call site.
 *
 * Type discipline: Agu Display is ONLY the wordmark and big
 * scores/numbers ([WordmarkText]/[ScoreText] are its two doors);
 * every other role is Archivo. Minimum label size is 10sp
 * (tab bar only, uppercase + tracked); body-adjacent labels
 * start at 12sp — nothing readable sits at 8-9sp any more.
 * Radius ladder is exactly 12 / 20 / 28 / 999: small tiles and
 * wells 12, content panels/cards 20, floating chrome and
 * dialogs 28, pills/discs 999.
 * Material: content panels are OPAQUE (lists never bleed
 * through a card or dialog); glass translucency is reserved
 * for floating chrome (tab bar, pause, chips, icon buttons)
 * over the page — see the alpha ladder in Material.kt.
 */
object Afro {
    object Radius {
        val Sm = 12.dp; val Md = 20.dp; val Lg = 28.dp; val Pill = 999.dp
    }
    object Space {
        val Xs = 4.dp; val Sm = 8.dp; val Md = 12.dp
        val Lg = 16.dp; val Xl = 24.dp; val Xxl = 32.dp
        /** Page side margin. */
        val Page = 20.dp
    }
    object Type {
        /** Agu — wordmark only. */
        val Wordmark = TextStyle(fontFamily = Agu, fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = 1.sp)
        /** Agu — score / hero number only. */
        val Score = TextStyle(fontFamily = Agu, fontSize = 56.sp, lineHeight = 60.sp)
        val Display = TextStyle(fontFamily = com.afrotap.app.Display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = .5.sp)
        val Title = TextStyle(fontFamily = com.afrotap.app.Display, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp)
        val Body = TextStyle(fontFamily = com.afrotap.app.Display, fontSize = 14.sp, lineHeight = 19.sp)
        val Label = TextStyle(fontFamily = com.afrotap.app.Display, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.sp)
        val Caption = TextStyle(fontFamily = com.afrotap.app.Display, fontSize = 12.sp, lineHeight = 16.sp)
        /** Quiet section header: Archivo, tracked, never Agu. */
        val Section = TextStyle(fontFamily = com.afrotap.app.Display, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 1.6.sp)
    }
}

/** Material typography from the same roles, so dialogs/menus/fields inherit Archivo. */
val AfroTypography = Typography(
    displayLarge = Afro.Type.Display, headlineMedium = Afro.Type.Display,
    titleLarge = Afro.Type.Title, titleMedium = Afro.Type.Title,
    bodyLarge = Afro.Type.Body, bodyMedium = Afro.Type.Body, bodySmall = Afro.Type.Caption,
    labelLarge = Afro.Type.Label, labelMedium = Afro.Type.Label, labelSmall = Afro.Type.Caption,
)

/** Agu door 1: the AfroTap wordmark. Nothing else uses Agu directly. */
@Composable fun WordmarkText(text: String = "AfroTap", color: Color = Mat.Cream,
    fontSize: TextUnit = 28.sp, modifier: Modifier = Modifier) =
    Text(text, color = color, style = Afro.Type.Wordmark.copy(fontSize = fontSize), modifier = modifier, maxLines = 1)

/** Agu door 2: score / hero numbers. */
@Composable fun ScoreText(text: String, color: Color = Mat.Cream,
    fontSize: TextUnit = 56.sp, modifier: Modifier = Modifier) =
    Text(text, color = color, style = Afro.Type.Score.copy(fontSize = fontSize), modifier = modifier, maxLines = 1)

private val iconPathCache = HashMap<String, Path>()

/**
 * R6-3: every icon is a game-icons.net silhouette (see GameIcons.kt for the
 * path data, authors and CC BY 3.0 licence). [kind] selects the icon; it is
 * drawn centred at [c] with radius [r], tinted [col]. Unknown kinds fall
 * back to the star so a typo never renders as a blank/dot.
 */
fun DrawScope.icon(kind: String, c: Offset, r: Float, col: Color) {
    val data = GameIcons.PATHS[kind] ?: GameIcons.PATHS.getValue("star")
    val path = iconPathCache.getOrPut(kind) {
        androidx.compose.ui.graphics.vector.PathParser().parsePathString(data).toPath()
    }
    val s = (2f * r) / 512f
    withTransform({ translate(c.x - r, c.y - r); scale(s, s, Offset.Zero) }) {
        drawPath(path, col)
    }
}

@Composable fun Ico(kind: String, col: Color = KGold, size: Dp = 22.dp) = Canvas(Modifier.size(size)) { icon(kind, center, this.size.minDimension * .42f, col) }

@Composable fun Section(title: String, kind: String = "star") {
    Row(Modifier.fillMaxWidth().padding(top = Afro.Space.Xl, bottom = Afro.Space.Sm), verticalAlignment = Alignment.CenterVertically) {
        // V35 bright: KGold is Mat.Rose, which flips to white
        // in light — a white tile with a cream icon was
        // invisible on the bright page. The deep song accent
        // carries the cream icon at full contrast instead
        // (same face as the Settings icon boxes); dark keeps
        // the approved blush tile.
        Box(Modifier.size(30.dp).gameSurface(
            if (Mat.light) Mat.Burgundy else KGold, radius = Afro.Radius.Sm),
            Alignment.Center) { ChunkyIcon(kind, Mat.OnAccent, 19.dp) }
        Text(title.uppercase(), color = KCream, style = Afro.Type.Section, modifier = Modifier.padding(start = Afro.Space.Md))
        Box(Modifier.padding(start = Afro.Space.Md).weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(KGold.copy(alpha = .45f), Color.Transparent))))
    }
}
@Composable fun GameCard(modifier: Modifier = Modifier, glow: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(vertical = 5.dp)
        .gameSurface(if (glow) Mat.PanelHi else Mat.Panel, radius = Afro.Radius.Md)
        .padding(start = Afro.Space.Lg, end = Afro.Space.Lg, top = 14.dp, bottom = 14.dp), content = content)
}
/** One line of a list: a chip with a game-icons icon, a title, a small note, and a state mark on the right. */
@Composable fun Entry(icon: String, title: String, note: String = "", done: Boolean = false, locked: Boolean = false, onClick: (() -> Unit)? = null) {
    GameCard(if (onClick != null) Modifier.clickable { onClick() } else Modifier, glow = done) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Bright done tile: deep accent, not white Rose
            // under a cream icon (see Section above).
            Box(Modifier.size(42.dp).gameSurface(if (done && Mat.light) Mat.Burgundy else if (done) KGold else Mat.PanelHi, radius = Afro.Radius.Sm), Alignment.Center) { ChunkyIcon(if (locked) "lock" else icon, if (done) Mat.OnAccent else if (locked && Mat.light) Mat.Faint else KGold.copy(alpha = if (locked) .72f else 1f), 26.dp) }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                // Bright text hierarchy: white title, dim-white note/locked
                Text(title, color = if (locked && Mat.light) Color.White.copy(alpha = .74f) else KCream.copy(alpha = if (locked) .78f else 1f), style = Afro.Type.Body, maxLines = 2)
                if (note.isNotEmpty()) Text(note, color = if (Mat.light) Mat.Muted else KCream.copy(alpha = .88f), style = Afro.Type.Caption)
            }
            if (done) ChunkyIcon("check", KGold, 24.dp)
        }
    }
}

val AVATARS = listOf("disc" to 0xFFF2A9BA, "note" to 0xFFFF7A59, "star" to 0xFF3FB8AF, "flame" to 0xFFE4572E, "trophy" to 0xFF8E6BFF, "medal" to 0xFF2FA36B, "play" to 0xFFE35D9A, "pin" to 0xFF4C8DFF)
@Composable fun Avatar(id: Int, size: Dp = 64.dp, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val res = remember(id) { ctx.resources.getIdentifier("avatar_${id.coerceAtLeast(0)}", "drawable", ctx.packageName) }
    if (res != 0) {
        Image(painterResource(res), null, modifier.size(size).clip(CircleShape).border(2.dp,
            Color.White.copy(alpha = .4f), CircleShape), contentScale = ContentScale.Crop)
        return
    }
    val (kind, col) = AVATARS[id.coerceIn(0, AVATARS.size - 1)]
    Canvas(modifier.size(size)) { val c = center; val r = this.size.minDimension / 2
        drawCircle(Brush.verticalGradient(listOf(Color(col).copy(alpha = 1f), lerp(Color(col), Color.Black, .45f))), r, c)
        drawCircle(Color.White.copy(alpha = .22f), r * .86f, c, style = Stroke(r * .05f))
        icon(kind, c, r * .5f, Color(0xFFFFEFF3)) }
}
