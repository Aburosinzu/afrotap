package com.afrotap.app

import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/**
 * R7-1 real elements (licences in ELEMENT_CREDITS.md):
 *  - Kenney CC0 sounds (Interface/UI/Casino/Digital/Music Jingles) via SoundPool
 *  - Kenney Particle Pack CC0 sprites (star/spark/flare/magic/circle/light)
 *  - ambientCG CC0 base-colour textures (Wood095/Marble016/Foil002)
 */
object Sfx {
    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private val lastAt = HashMap<String, Long>()
    var enabled = true

    fun init(ctx: Context) {
        if (pool != null) return
        val sp = ctx.getSharedPreferences("afrotap", 0)
        enabled = sp.getBoolean("sfx", true)
        val p = SoundPool.Builder().setMaxStreams(6)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        pool = p
        val res = mapOf(
            "tap" to R.raw.sfx_tap, "button" to R.raw.sfx_button, "equip" to R.raw.sfx_equip,
            "unlock" to R.raw.sfx_unlock, "tick" to R.raw.sfx_tick, "land" to R.raw.sfx_land,
            "fanfare" to R.raw.sfx_fanfare, "complete" to R.raw.sfx_complete, "error" to R.raw.sfx_error, "swipe" to R.raw.sfx_swipe,
            "star" to R.raw.sfx_star, "back" to R.raw.sfx_back, "toggle" to R.raw.sfx_toggle)
        for ((k, r) in res) ids[k] = p.load(ctx, r, 1)
        Elements.init(ctx)
    }

    /** Low volume, per-sound throttle so spins/carousels never spam-overlap. */
    fun play(kind: String, volume: Float = .55f, minGapMs: Long = 70) {
        if (!enabled) return
        val p = pool ?: return
        val id = ids[kind] ?: return
        val now = System.currentTimeMillis()
        if (now - (lastAt[kind] ?: 0L) < minGapMs) return
        lastAt[kind] = now
        try { p.play(id, volume, volume, 1, 0, 1f) } catch (e: Exception) {}
    }
}

object Elements {
    var texWood: ImageBitmap? = null
    var texMarble: ImageBitmap? = null
    var texFoil: ImageBitmap? = null
    val particles = HashMap<String, ImageBitmap>()
    var aguTypeface: android.graphics.Typeface? = null
    private var done = false
    fun init(ctx: Context) {
        if (done) return; done = true
        fun bmp(res: Int) = try { BitmapFactory.decodeResource(ctx.resources, res)?.asImageBitmap() } catch (e: Exception) { null }
        aguTypeface = try { if (android.os.Build.VERSION.SDK_INT >= 26) ctx.resources.getFont(R.font.agu_display) else null } catch (e: Exception) { null }
        texWood = bmp(R.drawable.tex_wood); texMarble = bmp(R.drawable.tex_marble); texFoil = bmp(R.drawable.tex_foil)
        bmp(R.drawable.particle_star)?.let { particles["star"] = it }
        bmp(R.drawable.particle_spark)?.let { particles["spark"] = it }
        bmp(R.drawable.particle_flare)?.let { particles["flare"] = it }
        bmp(R.drawable.particle_magic)?.let { particles["magic"] = it }
        bmp(R.drawable.particle_circle)?.let { particles["circle"] = it }
        bmp(R.drawable.particle_light)?.let { particles["light"] = it }
    }
}

/** Draw a Kenney particle sprite tinted, centred at [c]. */
fun DrawScope.particle(kind: String, c: Offset, radius: Float, tint: Color, alpha: Float = 1f) {
    val img = Elements.particles[kind] ?: return
    val d = (radius * 2).toInt().coerceAtLeast(2)
    drawImage(img, dstOffset = IntOffset((c.x - radius).toInt(), (c.y - radius).toInt()),
        dstSize = IntSize(d, d), alpha = alpha.coerceIn(0f, 1f),
        colorFilter = ColorFilter.tint(tint))
}

/**
 * One-shot particle burst (results / unlock / equip moments). ~26 sprites,
 * transform+alpha only, stops drawing after [durationMs] — no steady-state cost.
 */
@Composable fun ParticleBurst(modifier: Modifier = Modifier, durationMs: Long = 1400, seed: Int = 7) {
    var start by remember { mutableLongStateOf(-1L) }
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameMillis { ms -> if (start < 0) start = ms; now = ms }
            if (start >= 0 && now - start > durationMs) break
        }
    }
    if (start < 0 || now - start > durationMs) return
    Canvas(modifier.fillMaxSize()) {
        val t = ((now - start).toFloat() / durationMs).coerceIn(0f, 1f)
        val rnd = java.util.Random(seed.toLong())
        val kinds = listOf("star", "spark", "flare", "magic", "circle")
        // V30 light: white/pale-green sparks vanish on the white
        // base — deepened set, same celebration, readable.
        val tints = if (Mat.light)
            listOf(Mat.Gold, Mat.Rose, Mat.Burgundy, Color(0xFF0B7E99), Color(0xFF0B8A4B))
        else listOf(Mat.Gold, Mat.Rose, Color(0xFF9E2438), Color.White, Color(0xFF2FA36B))
        for (i in 0 until 26) {
            val an = rnd.nextFloat() * 6.283f
            val dist = (0.12f + rnd.nextFloat() * 0.38f) * size.minDimension * (1f - (1f - t) * (1f - t))
            val c = Offset(size.width / 2 + cos(an) * dist,
                size.height * .42f + sin(an) * dist * .75f + t * t * size.height * .10f)
            val r = size.minDimension * (.018f + rnd.nextFloat() * .030f) * (1f - t * .45f)
            particle(kinds[i % kinds.size], c, r, tints[i % tints.size], (1f - t) * .95f)
        }
    }
}

/** Texture fill clipped by caller; falls back silently if not decoded yet. */
fun DrawScope.textureRect(img: ImageBitmap?, topLeft: Offset, size: Size, alpha: Float = 1f) {
    if (img == null) return
    drawImage(img, dstOffset = IntOffset(topLeft.x.toInt(), topLeft.y.toInt()),
        dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
        alpha = alpha.coerceIn(0f, 1f))
}

// ---------------------------------------------------------------- V35
// Clean ripple frame (replaces the old zigzag share frame everywhere it
// is drawn from here) + a title that shrinks/wraps instead of clipping
// or dangling a lone letter/word on its last line.

/** Concentric rounded-rect ripple rings inside the current bounds. */
fun DrawScope.drawRippleFrame(color: Color, rings: Int = 3, corner: Float = 36f) {
    for (i in 0 until rings) {
        val inset = 6f + i * 13f
        if (size.width <= inset * 2 || size.height <= inset * 2) break
        drawRoundRect(
            color = color.copy(alpha = (0.55f - i * 0.16f).coerceAtLeast(0.12f)),
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                (corner - i * 8f).coerceAtLeast(8f)),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = if (i == 0) 3.5f else 2f),
        )
    }
}

/** Ripple rings around a disc/avatar (share hero, song-card cover). */
@Composable fun RippleRings(modifier: Modifier = Modifier, color: Color = Mat.Rose) {
    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f
        for (i in 0 until 3) {
            val rr = r - 3f - i * (r * 0.09f)
            if (rr <= 0f) break
            drawCircle(
                color.copy(alpha = (0.5f - i * 0.15f).coerceAtLeast(0.12f)),
                rr, c,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = if (i == 0) 3f else 1.8f),
            )
        }
    }
}

/**
 * Username/title text that never clips and never dangles: the type
 * shrinks (down to [minSize]) until the whole string fits [maxLines]
 * with no visual overflow and no last line of <=2 characters when a
 * smaller size can avoid it. Wrapping is always allowed; ellipsis is
 * never used, so a long title/username is shown whole.
 */
@Composable fun NoClipTitle(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    minSize: androidx.compose.ui.unit.TextUnit = 11.sp,
    fontWeight: androidx.compose.ui.text.font.FontWeight? = null,
    letterSpacing: androidx.compose.ui.unit.TextUnit = 0.sp,
    lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    maxLines: Int = 2,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val maxW = constraints.maxWidth
        var chosen = minSize
        var size = fontSize.value
        while (size >= minSize.value) {
            val style = androidx.compose.ui.text.TextStyle(
                color = color, fontFamily = fontFamily,
                fontSize = size.sp, fontWeight = fontWeight,
                letterSpacing = letterSpacing,
                // V42: Display/ExtraBold metrics are tight enough
                // that wrapped headlines collided (Wrapped preview).
                lineHeight = if (lineHeight == androidx.compose.ui.unit.TextUnit.Unspecified)
                    (size * 1.16f).sp else lineHeight,
                textAlign = textAlign ?: androidx.compose.ui.text.style.TextAlign.Start,
            )
            val layout = measurer.measure(
                androidx.compose.ui.text.AnnotatedString(text), style,
                constraints = androidx.compose.ui.unit.Constraints(maxWidth = maxW),
                maxLines = maxLines,
            )
            val lastLine = if (layout.lineCount > 0) {
                val s = layout.getLineStart(layout.lineCount - 1)
                val e = layout.getLineEnd(layout.lineCount - 1)
                text.substring(s.coerceIn(0, text.length), e.coerceIn(0, text.length)).trim()
            } else ""
            val dangles = layout.lineCount > 1 && lastLine.length <= 2 &&
                text.trim().length > 4
            if (!layout.hasVisualOverflow && !dangles) { chosen = size.sp; break }
            if (!layout.hasVisualOverflow && chosen == minSize) chosen = size.sp
            size -= 1f
        }
        androidx.compose.material3.Text(
            text, color = color, fontFamily = fontFamily, fontSize = chosen,
            fontWeight = fontWeight, letterSpacing = letterSpacing,
            lineHeight = if (lineHeight == androidx.compose.ui.unit.TextUnit.Unspecified)
                (chosen.value * 1.16f).sp else lineHeight,
            maxLines = maxLines,
            overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
            softWrap = true, textAlign = textAlign,
        )
    }
}
