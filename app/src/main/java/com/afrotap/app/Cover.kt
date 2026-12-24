package com.afrotap.app

import androidx.compose.ui.text.font.FontWeight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlin.math.max
import kotlin.math.min

fun coverBitmap(f: File, maxDim: Int): Bitmap? {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(f.absolutePath)
        val b = r.embeddedPicture ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var s = 1; while (max(o.outWidth, o.outHeight) / (s * 2) >= maxDim) s *= 2
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (e: Exception) { return null } finally { try { r.release() } catch (e: Exception) {} }
}

fun thumbFile(c: Context, song: String) = File(File(c.filesDir, "covers").apply { mkdirs() }, song.replace('/', '_') + ".jpg")
fun loadThumb(c: Context, song: String): ImageBitmap? {
    val f = thumbFile(c, song)
    if (!f.exists() || f.length() == 0L) return null
    val bmp = runCatching {
        BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap()
    }.getOrNull()
    // Corrupt stub: drop it so rebuildMissingCovers regenerates.
    if (bmp == null) runCatching { f.delete() }
    return bmp
}

/**
 * V43: regenerate any missing cover thumbnail in the background
 * (first launch after an update that purged them, a failed write,
 * a restored library). Cheap exists() check per song when all
 * thumbs are present; prepareCover does the real work only for
 * songs whose thumb is actually missing. Safe to call every
 * launch — it self-limits to one pass per process.
 */
@Volatile private var coverRebuildStarted = false
fun rebuildMissingCovers(c: Context) {
    if (coverRebuildStarted) return
    coverRebuildStarted = true
    val app = c.applicationContext
    Thread {
        runCatching {
            val dir = File(app.filesDir, "songs")
            dir.listFiles()?.filter {
                it.isFile && !it.name.startsWith(".") &&
                    !it.name.endsWith(".part") &&
                    !it.name.endsWith(".tmp")
            }?.forEach { f ->
                val t = thumbFile(app, f.name)
                val sp = app.getSharedPreferences("afrotap", 0)
                // Missing thumb, or a downloaded song whose theme was
                // purged (thumb may be the monogram fallback label).
                if (!t.exists() || t.length() == 0L ||
                    (sp.contains("yt_${f.name}") &&
                        !sp.contains("theme6_${f.name}")))
                    runCatching { prepareCover(app, f) }
            }
        }
    }.apply { isDaemon = true; name = "cover-rebuild" }.start()
}

/** R5-3: pre-blurred backdrop art — the cover downscaled to 24px, so upscaling
 *  it full-screen IS the blur. No per-frame RenderEffect blur, ever. */
fun blurredOf(b: ImageBitmap?): ImageBitmap? = b?.let {
    try { Bitmap.createScaledBitmap(it.asAndroidBitmap(), 24, 24, true).asImageBitmap() } catch (e: Exception) { null }
}


// ------------------------------------------------- missing cover
/**
 * V38 designed fallback for a song with no artwork (online
 * picks whose cover fetch failed, files with no embedded art):
 * a record LABEL, never a flat acid disc — deep rich gradient
 * ground ([fallbackCoverColours], saturation/value capped),
 * AfroTap ripple rings, the artist/title monogram in Agu, and
 * a small letterspaced AFROTAP at the foot. Same song always
 * gets the same label (seeded by title+artist).
 */
fun coverMonogram(title: String, artist: String): String {
    fun initial(s: String) = s.trim().firstOrNull { it.isLetterOrDigit() }
        ?.uppercaseChar()?.toString() ?: ""
    val a = initial(artist); val t = initial(title)
    if (a.isNotEmpty() && t.isNotEmpty()) return a + t
    val words = title.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val two = words.take(2).joinToString("") { initial(it) }
    return two.ifEmpty { a.ifEmpty { "A" } }
}

fun fallbackCoverBitmap(c: Context, title: String, artist: String, sizePx: Int = 384): Bitmap {
    val (ground, ring) = fallbackCoverColours(title, artist)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val s = sizePx.toFloat()
    fun argb(rgb: Int, a: Int = 0xFF) = (a shl 24) or (rgb and 0xFFFFFF)
    fun scaled(rgb: Int, f: Float): Int {
        fun ch(sh: Int) = (((rgb shr sh) and 0xFF) * f).toInt().coerceIn(0, 255)
        return argb((ch(16) shl 16) or (ch(8) shl 8) or ch(0))
    }
    // deep gradient ground, diagonal
    p.shader = android.graphics.LinearGradient(0f, 0f, s, s,
        intArrayOf(scaled(ground, 1.18f), argb(ground), scaled(ground, .58f)),
        floatArrayOf(0f, .55f, 1f), android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, s, s, p); p.shader = null
    // ring-colour glow, top corner
    p.shader = android.graphics.RadialGradient(s * .88f, s * .10f, s * .80f,
        intArrayOf(argb(ring, 0x59), 0x00000000), null,
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, s, s, p); p.shader = null
    // ripple rings from just right of centre
    p.style = android.graphics.Paint.Style.STROKE
    for (i in 0 until 4) {
        p.strokeWidth = s * .008f
        p.color = argb(ring, 0x66 - i * 0x12)
        cv.drawCircle(s * .56f, s * .46f, s * (.20f + i * .13f), p)
    }
    p.style = android.graphics.Paint.Style.FILL
    // monogram, Agu cream with a soft shadow
    val agu = try { c.resources.getFont(R.font.agu_display) }
        catch (e: Exception) { android.graphics.Typeface.DEFAULT_BOLD }
    val archivo = try { c.resources.getFont(R.font.archivo) }
        catch (e: Exception) { android.graphics.Typeface.DEFAULT }
    p.typeface = agu; p.textAlign = android.graphics.Paint.Align.CENTER
    p.color = 0xFFFFEFF3.toInt(); p.textSize = s * .34f
    p.setShadowLayer(s * .02f, 0f, s * .012f, 0x66000000)
    cv.drawText(coverMonogram(title, artist), s / 2, s * .60f, p)
    p.clearShadowLayer()
    // foot wordmark, quiet Archivo tracking (inside disc-label crop)
    p.typeface = android.graphics.Typeface.create(archivo, android.graphics.Typeface.BOLD)
    p.textSize = s * .052f; p.letterSpacing = .34f
    p.color = argb(0xFFEFF3, 0xD9)
    cv.drawText("AFROTAP", s / 2, s * .88f, p)
    p.letterSpacing = 0f
    return bmp
}

/**
 * Cover thumbnail helper: real art when present, the designed
 * monogram/ripple label when not — callers never render a
 * blank/flat disc for a missing online cover. [radius] follows
 * the Afro ladder (12 list thumb, 20 card, 999 disc label).
 */
@Composable fun CoverThumb(
    cover: ImageBitmap?, title: String, artist: String,
    modifier: Modifier = Modifier, radius: Dp = Afro.Radius.Sm,
) {
    if (cover != null) {
        Image(cover, null, modifier.clip(RoundedCornerShape(radius)),
            contentScale = ContentScale.Crop)
        return
    }
    val (ground, ring) = remember(title, artist) { fallbackCoverColours(title, artist) }
    val g = argb(ground); val r = argb(ring)
    BoxWithConstraints(modifier.clip(RoundedCornerShape(radius)).background(
        Brush.linearGradient(listOf(lerp(g, Color.White, .14f), g, lerp(g, Color.Black, .42f))))) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(
                listOf(r.copy(alpha = .35f), Color.Transparent),
                Offset(size.width * .88f, size.height * .10f), size.width * .8f),
                size.width * .8f, Offset(size.width * .88f, size.height * .10f))
            for (i in 0 until 4) drawCircle(r.copy(alpha = .40f - i * .07f),
                size.minDimension * (.20f + i * .13f),
                Offset(size.width * .56f, size.height * .46f),
                style = Stroke(size.minDimension * .008f))
        }
        Text(coverMonogram(title, artist), color = Mat.OnAccent, fontFamily = Display, fontWeight = FontWeight.Bold,
            fontSize = (maxWidth.value * .34f).sp,
            modifier = Modifier.align(Alignment.Center))
        if (maxWidth >= 72.dp) Text("AFROTAP", color = Mat.OnAccent.copy(alpha = .85f),
            fontFamily = Display, fontSize = (maxWidth.value * .052f).coerceAtLeast(7f).sp,
            letterSpacing = 2.sp,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = maxWidth * .07f))
    }
}

/** Title and artist from the file's tags, falling back to "Title - Artist" in the file name. Cached. */
fun songInfo(c: Context, f: File): Pair<String, String> {
    val sp = c.getSharedPreferences("afrotap", 0); val k = "info_${f.name}"
    runCatching { sp.getString(k, null) }.getOrNull()?.let { val i = it.indexOf('|'); if (i >= 0 && i > 0) return it.substring(0, i) to it.substring(i + 1) }
    var title = ""; var artist = ""; val r = MediaMetadataRetriever()
    try { r.setDataSource(f.absolutePath); title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""; artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "" } catch (e: Exception) {} finally { try { r.release() } catch (e: Exception) {} }
    if (title.isBlank()) { val p = f.nameWithoutExtension.split(" - ", limit = 2); if (p.size == 2) { title = p[0]; if (artist.isBlank()) artist = p[1] } else title = f.nameWithoutExtension }
    sp.edit().putString(k, "$title|$artist").apply(); return title to artist
}

/** Reads the embedded cover once per song: saves a square thumbnail and caches the colour theme. Null = no art or no usable colour. */
fun prepareCover(c: Context, f: File): ThemeColors? {
    val sp = c.getSharedPreferences("afrotap", 0); val key = "theme6_${f.name}" // R7-5 cache bump: unified extraction
    val cached = sp.getString(key, null)
    if (cached != null) {
        ensureThumb(c, f)
        return if (cached == "none") null else runCatching { cached.split(",").map { it.toInt() }.let { ThemeColors(intArrayOf(it[0], it[1], it[2]), it[3], it[4], it[5], it.drop(6).toIntArray()) } }.getOrNull()
    }
    val bmp = coverBitmap(f, 256)
    if (bmp == null) {
        // Downloaded song: real cover may be restorable.
        if (restoreDownloadedCover(c, f.name))
            return prepareCover(c, f)
        writeFallbackThumb(c, f); return themeFor(f.name) }
    val s = min(bmp.width, bmp.height); val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
    // V24: atomic thumb write — a kill/full disk keeps the old thumb
    try { writeAtomically(thumbFile(c, f.name)) { Bitmap.createScaledBitmap(sq, 160, 160, true).compress(Bitmap.CompressFormat.JPEG, 85, it) } } catch (e: Throwable) {}
    // R7-5: extract from the FULL cover (96px, as the loading screen always
    // did), not the centre crop — crop-only sampling missed edge colour and
    // home disagreed with results/gameplay.
    val small = Bitmap.createScaledBitmap(bmp, 96, 96, true); val px = IntArray(96 * 96); small.getPixels(px, 0, 96, 0, 0, 96, 96)
    val th = themeFrom(px)
    sp.edit().putString(key, if (th == null) "none" else "${th.lanes[0]},${th.lanes[1]},${th.lanes[2]},${th.accent},${th.bg},${th.floor}" + th.stages.joinToString("") { ",$it" }).apply()
    return th
}

/** V38: a song with no embedded art gets the designed label
 *  as its thumbnail, so every loadThumb surface (home disc,
 *  lists, Discover blur, cassette) shows art, never blank. */
private fun writeFallbackThumb(c: Context, f: File) {
    try {
        val (title, artist) = songInfo(c, f)
        val label = fallbackCoverBitmap(c, title, artist, 320)
        writeAtomically(thumbFile(c, f.name)) {
            label.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    } catch (e: Throwable) {}
}

/** Thumb missing on the cached-theme path (older build, failed
 *  write, art-less song): regenerate the real thumb if the file
 *  has art, else the designed label. Runs once — after this the
 *  thumb exists and this is a single exists() check. */
private fun ensureThumb(c: Context, f: File) {
    if (thumbFile(c, f.name).exists()) return
    val bmp = coverBitmap(f, 256)
    if (bmp == null) {
        if (!restoreDownloadedCover(c, f.name))
            writeFallbackThumb(c, f)
        return }
    try {
        val s = min(bmp.width, bmp.height)
        val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
        writeAtomically(thumbFile(c, f.name)) {
            Bitmap.createScaledBitmap(sq, 160, 160, true)
                .compress(Bitmap.CompressFormat.JPEG, 85, it) }
    } catch (e: Throwable) {}
}

/** Game theme: a list of stage colours (the screen moves through them as the song goes deeper), a background tint and the cover. */
class Th(val stages: List<Color>, val bg: Color, val cover: ImageBitmap?, val marks: Boolean = false, val skin: Int = 0, val tap: Int = 0, val trail: Int = 0)
val DefaultStages = listOf(Color(0xFF2D8CFF), Color(0xFF7B4DFF), Color(0xFF19C37D), Color(0xFFF2B134), Color(0xFFF6EEDB))
fun argb(i: Int) = Color(0xFF000000.toInt() or i)
fun thOf(t: ThemeColors?, cover: ImageBitmap?, marks: Boolean = false): Th {
    if (t == null) return Th(DefaultStages, Color(0xFF05060A), cover, marks)
    val st = if (t.stages.size >= 3) t.stages.map { argb(it) } else listOf(argb(t.accent), argb(t.lanes[0]), argb(t.lanes[1]), argb(t.lanes[2]))
    return Th(st, argb(t.bg), cover, marks)
}

// ---------------------------------------------------------------- share
// V36: one share-image renderer for every surface (Wrapped, Challenge,
// Missions, Daily Shuffle, achievement, generic, results), truly
// redesigned from the V35 split sharp/blurred seam poster:
//  - Loud adaptive colour full-bleed, extracted from the song cover
//    (results/challenge/shuffle/top-song), the avatar or the banner
//    (player cards) — never a dead burgundy wash, never a seam.
//  - Wrapped / Challenge / Missions / Daily Shuffle / achievement:
//    the player's AVATAR is the centre hero over AfroTap ripple
//    rings, with their rhythm personality on the card.
//  - Results: the album cover is the centre disc hero and the
//    avatar sits small in its corner.
//  - Exactly one hero stat; at most three supporting stats in a
//    quiet strip under it. Agu Display headlines, Archivo labels.
//  - The old zigzag share frame is gone: the equipped frame tints
//    the outer ripple ring only.
//  - Username/title never clip and never dangle: type shrinks until
//    every word fits whole, wrapping rebalances a lone-letter last
//    line, and nothing is ellipsised (ShareTextMath). Challenge
//    codes stay caption-only. V35 entry-point names/signatures are
//    kept so existing callers compile unchanged.

/** Canonical username for share surfaces: account name first, then the
 *  local profile name (the two used to disagree between renderers). */
fun v35Username(sp: android.content.SharedPreferences): String =
    (sp.getString("sb_username", null)?.takeIf { it.isNotBlank() }
        ?: sp.getString("pname", null)?.takeIf { it.isNotBlank() }
        ?: "Player").trim().removePrefix("@")

fun v35AvatarBitmap(c: Context, avatarId: Int): Bitmap? {
    val res = c.resources.getIdentifier(
        "avatar_${avatarId.coerceIn(0, 29)}", "drawable", c.packageName)
    if (res == 0) return null
    return runCatching { BitmapFactory.decodeResource(c.resources, res) }.getOrNull()
}

/** The equipped avatar (locked ids fall back like the profile). */
fun v35AvatarBitmap(c: Context, sp: android.content.SharedPreferences): Bitmap? =
    v35AvatarBitmap(c, runCatching {
        equippedAvatar(sp, sp.getInt("v35_stars", 0))
    }.getOrDefault(sp.getInt("avatar", 0)))

/** Share-frame tint. Index 2 was "Zigzag" — it now tints the outer
 *  ripple ring instead of drawing a zigzag; the cosmetic still shows. */
fun v35ShareFrameAccent(frame: Int): Int = when (frame) {
    1 -> 0xFFFFC53D.toInt()          // Gold
    2 -> 0xFFE4572E.toInt()          // was Zigzag -> ripple, same tint
    3 -> 0xFF2CFFB0.toInt()          // Neon
    4 -> 0xFF7FE7FF.toInt()          // V36 Ripple
    5 -> 0xFF8A7CFF.toInt()          // V36 Electric
    6 -> 0xFFFF8A4C.toInt()          // V36 Sunset
    else -> 0xFFF2A9BA.toInt()       // Rose
}

/**
 * One share card. [heroValue]/[heroLabel] is the ONE hero stat
 * (when blank, the first tile becomes it); [tiles] are at most
 * three supporting stats. [avatarHero] puts the avatar centre
 * stage; false is results (album disc hero, avatar corner).
 * [colourFromSong] takes the loud ground from [coverName]'s art
 * instead of the avatar/banner. [personality] blank on a player
 * card resolves the rhythm personality from history.
 */
class V35ShareSpec(
    val kicker: String,
    val headline: String,
    val sub: String = "",
    val tiles: List<Pair<String, String>> = emptyList(),
    val coverName: String? = null,
    val heroValue: String = "",
    val heroLabel: String = "",
    val footer: String = "Can you beat it?",
    val code: String = "",
    val avatarHero: Boolean = true,
    val frame: Int = 0,
    val username: String = "",
    val personality: String = "",
    val colourFromSong: Boolean = false,
)

/** V36: wrap/fit rules live in ShareTextMath (pure, unit-tested);
 *  this is the Paint-backed adapter. Same behaviour as V35. */
private fun v35Wrap(text: String, p: android.graphics.Paint, maxW: Float): List<String> =
    ShareTextMath.wrap(text, maxW) { p.measureText(it) }

private fun v35ShareCover(c: Context, songName: String?): Bitmap? {
    fun artOf(name: String): Bitmap? {
        val f = File(songDir(c), name)
        return (if (f.exists()) coverBitmap(f, 1024) else null)
            ?: thumbFile(c, name).takeIf { it.exists() }
                ?.let { BitmapFactory.decodeFile(it.absolutePath) }
    }
    // A named song with no art gets NO cover — never another
    // song's art as its hero disc. The most-played fallback is
    // only for cards that name no song at all.
    if (!songName.isNullOrBlank()) return artOf(songName)
    return try {
        HistoryDb.get(c).songPlays().take(8).firstNotNullOfOrNull { artOf(it.first) }
    } catch (e: Throwable) { null }
}

/**
 * V36 loud adaptive palette for a share card: [ground] is the
 * full-bleed colour (bright, saturated, white-text-safe via
 * [brightForLight]), [deep] its gradient foot, [pop] the second
 * colour (rings, hero bar), [ink] the text colour that wins on
 * [ground]. Extracted from the song cover, the avatar or the
 * banner — whichever the card is about — never a fixed burgundy
 * wash and never the old split sharp/blurred seam.
 */
private class V36SharePalette(
    val ground: Int, val deep: Int, val pop: Int, val ink: Int,
)

private fun v36Argb(rgb: Int): Int = (0xFF shl 24) or (rgb and 0xFFFFFF)
private fun v36Scale(rgb: Int, f: Float): Int {
    fun ch(shift: Int) = (((rgb shr shift) and 0xFF) * f).toInt().coerceIn(0, 255)
    return v36Argb((ch(16) shl 16) or (ch(8) shl 8) or ch(0))
}
private fun v36ComposeArgb(col: Color): Int = v36Argb(
    ((col.red * 255).toInt() shl 16) or
        ((col.green * 255).toInt() shl 8) or (col.blue * 255).toInt())

/** Vibrant accent + second colour from a bitmap, or null when the
 *  art is grey/black/white and has no hue worth going loud with. */
private fun v36BitmapColours(bmp: Bitmap?): Pair<Int, Int>? {
    if (bmp == null) return null
    return try {
        val small = Bitmap.createScaledBitmap(bmp, 64, 64, true)
        val px = IntArray(64 * 64)
        small.getPixels(px, 0, 64, 0, 0, 64, 64)
        if (small !== bmp) small.recycle()
        val th = themeFrom(px) ?: return null
        if (hsv(th.accent)[1] < 0.18f) return null
        val second = th.stages.firstOrNull {
            it != th.accent && hsv(it)[1] >= 0.18f
        } ?: th.lanes.firstOrNull { hsv(it)[1] >= 0.18f } ?: th.accent
        th.accent to second
    } catch (e: Throwable) { null }
}

private fun v36PaletteOf(colours: Pair<Int, Int>): V36SharePalette {
    val ground = v36Argb(brightForLight(colours.first))
    val deep = v36Scale(ground, 0.52f)
    // pop: the second colour lifted loud; if it lands on the same
    // hue as the ground, rotate it so rings/bar still read
    var pop = v36Argb(brightForLight(colours.second))
    val gh = hsv(ground)[0]; val ph = hsv(pop)[0]
    val dist = min(kotlin.math.abs(gh - ph), 360f - kotlin.math.abs(gh - ph))
    if (dist < 35f) pop = v36Argb(fromHsv(gh + 150f, 0.82f, 0.92f))
    val cream = 0xFFFFEFF3.toInt(); val dark = 0xFF14060B.toInt()
    fun contrast(a: Int, b: Int): Float {
        val la = relLumRgb(a); val lb = relLumRgb(b)
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }
    val ink = if (contrast(cream, ground) >= contrast(dark, ground)) cream else dark
    return V36SharePalette(ground, deep, pop, ink)
}

/** Equipped banner art (set banners) or its gradient pair. */
private fun v36BannerColours(
    c: Context, sp: android.content.SharedPreferences,
): Pair<Bitmap?, Pair<Int, Int>?> {
    val stars = sp.getInt("v35_stars", 0)
    val id = runCatching { equippedBanner(sp, stars) }
        .getOrDefault(BANNER_GRADIENT_BASE)
    if (id in 0 until BANNER_GRADIENT_BASE) {
        val res = c.resources.getIdentifier(
            "banner_$id", "drawable", c.packageName)
        val bmp = if (res == 0) null else runCatching {
            BitmapFactory.decodeResource(c.resources, res) }.getOrNull()
        return bmp to v36BitmapColours(bmp)
    }
    val g = GRADIENT_BANNERS[(id - BANNER_GRADIENT_BASE)
        .coerceIn(0, GRADIENT_BANNERS.size - 1)]
    // the bright end of the player's own gradient goes loud
    return null to (v36ComposeArgb(g.b) to v36ComposeArgb(g.a))
}

private fun v36SharePalette(
    c: Context, sp: android.content.SharedPreferences,
    spec: V35ShareSpec, cover: Bitmap?, avatar: Bitmap?,
): V36SharePalette {
    val (_, bannerColours) = v36BannerColours(c, sp)
    val coverColours = v36BitmapColours(cover)
    val avatarColours = v36BitmapColours(avatar)
    val bannerArtColours = bannerColours
    val picked = when {
        // results / challenge / shuffle / Wrapped top song: the song
        spec.colourFromSong || !spec.avatarHero ->
            coverColours ?: avatarColours ?: bannerArtColours
        // Wrapped / Missions / achievement / generic: the player —
        // avatar first, their banner behind it
        else -> avatarColours ?: bannerArtColours ?: coverColours
    }
    if (picked != null) {
        // keep the banner in the mix as the pop colour on player
        // cards when the avatar supplied the ground
        val withBanner = if (spec.avatarHero && !spec.colourFromSong &&
            picked === avatarColours && bannerArtColours != null)
            picked.first to bannerArtColours.first else picked
        return v36PaletteOf(withBanner)
    }
    // No usable colour anywhere (grey art, no cover): a loud hue
    // seeded by the card itself — deterministic, and steered away
    // from the dead burgundy band so it never reads as the old wash.
    var hue = ((spec.kicker + spec.headline + v35Username(sp))
        .hashCode() and 0x7FFFFFFF) % 360
    if (hue in 325..359 || hue in 0..18) hue = (hue + 140) % 360
    return v36PaletteOf(
        fromHsv(hue.toFloat(), 0.82f, 0.85f) to
            fromHsv(hue + 150f, 0.82f, 0.92f))
}

/** Rhythm personality for share cards, from the one history
 *  source. Empty until the personality exists (10+ plays). */
fun v36SharePersonality(c: Context): String = try {
    val input = HistoryDb.get(c).identityInput()
    if (input.plays >= 10) IdentityMath.classify(input).name else ""
} catch (e: Throwable) { "" }

/**
 * V39 flat share poster for every remaining share surface
 * (Personality/Challenge/Wrapped/Results/achievements/missions):
 * the Figma system Aburosinzu picked for now. Spec at 540x960,
 * drawn at 2x for 1080x1920: margin 48, top row y48 h40,
 * ripple/hero centre (270,300), hero diameter 252, Archivo
 * headline 58-62 / hero 96 / label 19 tracked +3, Agu for
 * AFROTAP only, footer y884. Flat opaque adaptive ground — no
 * panel, glow, grain, shadow or supporting strip. One hero,
 * one stat; a hero value repeating the headline never draws.
 */
private fun v36DrawSharePoster(c: Context, spec: V35ShareSpec): Bitmap {
    val w = 1080; val h = 1920
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val archivo = try { c.resources.getFont(R.font.archivo) }
        catch (e: Exception) { android.graphics.Typeface.DEFAULT }
    fun weight(wt: Int) = if (android.os.Build.VERSION.SDK_INT >= 28)
        android.graphics.Typeface.create(archivo, wt, false)
    else android.graphics.Typeface.create(archivo,
        if (wt >= 700) android.graphics.Typeface.BOLD
        else android.graphics.Typeface.NORMAL)
    val xb = weight(800); val bold = weight(700)
    val medium = weight(500); val regular = weight(400)
    val agu = try { c.resources.getFont(R.font.agu_display) }
        catch (e: Exception) { archivo }
    val sp = c.getSharedPreferences("afrotap", 0)
    val cover = v35ShareCover(c, spec.coverName)
    val avatar = v35AvatarBitmap(c, sp)
    val pal = v36SharePalette(c, sp, spec, cover, avatar)
    val ink = pal.ink
    val softInk = (0xD9 shl 24) or (ink and 0xFFFFFF)
    val margin = 96f; val contentW = w - margin * 2; val cx = w / 2f
    val username = spec.username.ifBlank { v35Username(sp) }
    val headline = spec.headline.trim().ifBlank { "AfroTap" }

    fun setPaint(size: Float, face: android.graphics.Typeface, col: Int,
                 spacing: Float = 0f,
                 align: android.graphics.Paint.Align =
                     android.graphics.Paint.Align.CENTER) {
        p.style = android.graphics.Paint.Style.FILL; p.shader = null
        p.typeface = face; p.textSize = size; p.color = col
        p.letterSpacing = spacing; p.textAlign = align
        p.clearShadowLayer()
    }
    fun measure(text: String, size: Float,
                face: android.graphics.Typeface, spacing: Float = 0f): Float {
        setPaint(size, face, ink, spacing)
        val m = p.measureText(text); p.letterSpacing = 0f; return m
    }
    fun fit(text: String, start: Float, min: Float,
            face: android.graphics.Typeface, maxLines: Int,
            spacing: Float = 0f): Pair<Float, List<String>> =
        ShareTextMath.fit(text, start, min, contentW, maxLines) { t, size ->
            measure(t, size, face, spacing)
        }
    fun drawCentred(lines: List<String>, size: Float,
                    face: android.graphics.Typeface, col: Int,
                    top: Float, spacing: Float = 0f): Float {
        var y = top
        setPaint(size, face, col, spacing)
        for (line in lines) { y += size; cv.drawText(line, cx, y, p); y += size * 0.16f }
        p.letterSpacing = 0f
        return y
    }
    fun isStars(s: String) = s.isNotEmpty() && s.all { it == '★' || it == '☆' }
    fun drawStars(value: String, size: Float, top: Float) {
        val r = size * 0.39f
        val totalW = value.length * r * 2 + (value.length - 1) * 12f
        value.forEachIndexed { i, ch ->
            val sx = cx - totalW / 2 + i * (r * 2 + 12f) + r
            val sy = top + size * 0.52f
            val path = android.graphics.Path()
            for (k in 0 until 10) {
                val rr = if (k % 2 == 0) r else r * 0.45f
                val a = -Math.PI / 2 + k * Math.PI / 5
                val px = sx + (rr * kotlin.math.cos(a)).toFloat()
                val py = sy + (rr * kotlin.math.sin(a)).toFloat()
                if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            if (ch == '★') {
                p.style = android.graphics.Paint.Style.FILL
                p.color = 0xFFFFC53D.toInt(); cv.drawPath(path, p)
            } else {
                p.style = android.graphics.Paint.Style.STROKE
                p.strokeWidth = 3.5f
                p.color = (0xB3 shl 24) or (ink and 0xFFFFFF)
                cv.drawPath(path, p)
            }
        }
        p.style = android.graphics.Paint.Style.FILL
    }

    // Flat opaque adaptive ground.
    p.style = android.graphics.Paint.Style.FILL
    p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(pal.ground, pal.deep), null,
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null

    // Top row y96, height 80: AFROTAP left, category pill right.
    val topY = 96f; val topH = 80f; val baseline = topY + 54f
    setPaint(44f, agu, ink, 0.08f, android.graphics.Paint.Align.LEFT)
    cv.drawText("AFROTAP", margin, baseline, p); p.letterSpacing = 0f
    val category = spec.kicker.trim()
        .replace(Regex("(?i)^afrotap\\s*[·\\-–—:]?\\s*"), "").trim()
        .ifEmpty { "AfroTap" }.uppercase()
    var catSize = 34f
    while (catSize > 20f &&
        measure(category, catSize, bold, 0.14f) > contentW * 0.52f)
        catSize -= 2f
    val pillW = measure(category, catSize, bold, 0.14f) + 56f
    p.style = android.graphics.Paint.Style.FILL; p.color = 0xFFFFEFF3.toInt()
    cv.drawRoundRect(w - margin - pillW, topY, w - margin, topY + topH,
        topH / 2, topH / 2, p)
    setPaint(catSize, bold, pal.deep, 0.14f)
    cv.drawText(category, w - margin - pillW / 2 + catSize * 0.07f,
        baseline, p); p.letterSpacing = 0f

    // Hero centre (540,600), diameter 504, flat rings outside.
    val heroCy = 600f; val r = 252f
    p.style = android.graphics.Paint.Style.STROKE
    for (i in 0 until 3) {
        p.strokeWidth = 3f
        p.color = ((0x4D - i * 0x14) shl 24) or (ink and 0xFFFFFF)
        cv.drawCircle(cx, heroCy, r + 24f + i * 64f, p)
    }
    p.style = android.graphics.Paint.Style.FILL
    fun drawDisc(img: Bitmap, dcx: Float, dcy: Float, dr: Float) {
        val s = min(img.width, img.height)
        val src = android.graphics.Rect((img.width - s) / 2,
            (img.height - s) / 2, (img.width + s) / 2,
            (img.height + s) / 2)
        val path = android.graphics.Path().apply {
            addCircle(dcx, dcy, dr, android.graphics.Path.Direction.CW)
        }
        cv.save(); cv.clipPath(path); p.isFilterBitmap = true
        cv.drawBitmap(img, src,
            android.graphics.RectF(dcx - dr, dcy - dr, dcx + dr, dcy + dr), p)
        p.isFilterBitmap = false; cv.restore()
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 5f
        p.color = 0xFFFFEFF3.toInt(); cv.drawCircle(dcx, dcy, dr - 2.5f, p)
        p.style = android.graphics.Paint.Style.FILL
    }
    if (spec.avatarHero) {
        drawDisc(avatar ?: cover
            ?: fallbackCoverBitmap(c, username, headline, 512), cx, heroCy, r)
    } else {
        drawDisc(cover
            ?: fallbackCoverBitmap(c, headline, spec.sub, 512), cx, heroCy, r)
        // Results: small avatar in the disc corner.
        if (avatar != null) drawDisc(avatar, cx + r * 0.78f, heroCy + r * 0.78f, 84f)
    }

    // One stat: explicit hero, else first tile. Duplicates of the
    // headline/category never draw; supporting tiles are dropped.
    var heroValue = spec.heroValue.trim()
    var heroLabel = spec.heroLabel.trim()
    if (heroValue.isEmpty() && spec.tiles.isNotEmpty()) {
        heroValue = spec.tiles[0].first.trim(); heroLabel = spec.tiles[0].second.trim()
    }
    if (heroValue.equals(headline, true)) { heroValue = ""; heroLabel = "" }
    if (heroLabel.equals(category, true)) heroLabel = ""
    // Stars tile (results) rides under the score as its label row.
    val starsTile = spec.tiles.firstOrNull { isStars(it.first.trim()) }
        ?.first?.trim()?.takeUnless { it == heroValue } ?: ""
    // Artist/sub line only when short and not a repeat/story.
    val sub = spec.sub.trim()
        .takeIf { it.length in 1..56 && !it.equals(headline, true) } ?: ""

    val (headSize, headLines) = fit(headline, 124f, 56f, xb, 3)
    val (subSize, subLines) = if (sub.isEmpty()) 0f to emptyList<String>()
        else fit(sub, 44f, 30f, regular, 2)
    val (heroSize, heroLines) = when {
        heroValue.isEmpty() -> 0f to emptyList<String>()
        isStars(heroValue) -> {
            var s = 120f
            while (s > 56f && heroValue.length * s * 0.78f +
                (heroValue.length - 1) * 12f > contentW) s -= 6f
            s to listOf(heroValue)
        }
        else -> fit(heroValue, 192f, 64f, xb, 2)
    }
    val (labelSize, labelLines) =
        if (heroValue.isEmpty() || heroLabel.isEmpty())
            0f to emptyList<String>()
        else fit(heroLabel.uppercase(), 38f, 26f, bold, 2, spacing = 0.16f)
    val stackH = headLines.size * headSize * 1.16f +
        (if (subLines.isEmpty()) 0f else 18f + subLines.size * subSize * 1.25f) +
        (if (heroLines.isEmpty()) 0f
         else 56f + heroLines.size * heroSize * 1.16f) +
        (if (labelLines.isEmpty()) 0f
         else 20f + labelLines.size * labelSize * 1.16f) +
        (if (starsTile.isEmpty()) 0f else 76f)
    var y = 960f + maxOf(0f, (700f - stackH) / 2f)
    y = drawCentred(headLines, headSize, xb, ink, y)
    if (subLines.isNotEmpty()) {
        y += 18f
        y = drawCentred(subLines, subSize, regular, softInk, y)
    }
    if (heroLines.isNotEmpty()) {
        y += 56f
        if (isStars(heroValue)) {
            drawStars(heroValue, heroSize, y); y += heroSize * 1.16f
        } else y = drawCentred(heroLines, heroSize, xb, ink, y)
        if (labelLines.isNotEmpty()) {
            y += 20f
            y = drawCentred(labelLines, labelSize, bold, softInk, y, 0.16f)
        }
    }
    if (starsTile.isNotEmpty()) drawStars(starsTile, 64f, y + 12f)

    // Footer y1768: username left, dare right when it fits.
    val userText = "@" + username.trim().removePrefix("@")
    val footerText = spec.footer.ifBlank { "Feel the ripple" }.uppercase()
    var footSize = 36f
    while (footSize > 22f &&
        measure(userText, footSize, medium, 0.04f) +
            measure(footerText, footSize, bold, 0.14f) > contentW - 48f)
        footSize -= 2f
    setPaint(footSize, medium, softInk, 0.04f,
        android.graphics.Paint.Align.LEFT)
    cv.drawText(userText, margin, 1768f, p); p.letterSpacing = 0f
    if (measure(userText, footSize, medium, 0.04f) +
        measure(footerText, footSize, bold, 0.14f) <= contentW - 48f) {
        setPaint(footSize, bold, softInk, 0.14f,
            android.graphics.Paint.Align.RIGHT)
        cv.drawText(footerText, w - margin, 1768f, p); p.letterSpacing = 0f
    }
    return bmp
}

/** Share a poster image. [V35ShareSpec.code] is caption-only. */
fun v35ShareImage(c: Context, chooser: String, spec: V35ShareSpec,
                  extraText: String? = null) {
    if (android.os.Build.VERSION.SDK_INT < 29) {
        android.widget.Toast.makeText(c, "Sharing needs Android 10 or newer",
            android.widget.Toast.LENGTH_SHORT).show(); return
    }
    val caption = when {
        spec.code.isBlank() -> extraText
        extraText.isNullOrBlank() -> "Paste this code in AfroTap Challenges:\n${spec.code}"
        extraText.contains(spec.code) -> extraText
        else -> "$extraText\n${spec.code}"
    }
    try {
        sharePngBitmap(c, v36DrawSharePoster(c, spec), chooser, caption)
    } catch (e: Exception) {
        android.widget.Toast.makeText(c, plainError(e, "Could not share"),
            android.widget.Toast.LENGTH_SHORT).show()
    }
}

/**
 * Results share (Screens.kt hook): album cover disc hero centre,
 * small avatar in its corner, score as the one hero stat, stars
 * supporting. Loud colour from the song. [frame] tints the outer
 * ripple ring only; the old zigzag frame is gone for good.
 */
fun v35ShareResults(
    c: Context, name: String, title: String, artist: String,
    score: Int, stars: Int, tier: String, frame: Int = 0, medal: Int = 0,
) {
    val safeStars = stars.coerceIn(0, 5)
    v35ShareImage(c, "Share score", V35ShareSpec(
        kicker = "Results",
        headline = title.ifBlank { "My score" },
        sub = artist,
        tiles = listOf(
            ("★".repeat(safeStars) + "☆".repeat(5 - safeStars)) to
                StatMath.medalName(medal).ifEmpty { "stars" },
        ),
        coverName = name,
        heroValue = "%,d".format(score),
        heroLabel = listOf("score", tier, StatMath.medalName(medal))
            .filter { it.isNotBlank() }.joinToString(" · "),
        avatarHero = false,
        colourFromSong = true,
        frame = frame,
    ))
}
