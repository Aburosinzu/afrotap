package com.afrotap.app

import android.content.*
import android.graphics.*
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.*
import androidx.compose.ui.geometry.Size as Sz

// ---------- home effects driven by the preview that is actually playing ----------
/** Bass, middle and high loudness every 40 ms. */
fun envelope(p: Pcm): List<FloatArray> {
    val step = p.sr / 25; val n = p.data.size / p.ch / step; val e = List(3) { FloatArray(n) }
    var lo = 0f; var mid = 0f; val a = (2 * PI * 150 / p.sr).toFloat(); val b = (2 * PI * 2000 / p.sr).toFloat()
    for (i in 0 until n) { var x = 0f; var y = 0f; var z = 0f
        for (k in 0 until step) { val s = p.data[(i * step + k) * p.ch] / 32768f; lo += a * (s - lo); mid += b * (s - mid); x += lo * lo; y += (mid - lo) * (mid - lo); z += (s - mid) * (s - mid) }
        e[0][i] = sqrt(x / step); e[1][i] = sqrt(y / step); e[2][i] = sqrt(z / step) }
    for (band in e) { val top = band.sortedArray().let { if (n > 0) it[n * 95 / 100] else 1f }.coerceAtLeast(.001f); for (i in 0 until n) band[i] = (band[i] / top).coerceAtMost(1.2f) }
    return e
}
/** Worked out once per song, smoothed so it swells instead of flickering, then kept on disk. */
@Synchronized fun envelopeFor(c: Context, f: File, pcm: Pcm? = null): List<FloatArray>? = try {
    val cache = File(c.filesDir, "env_${f.name}")
    // V24: a corrupt/truncated cache is deleted and rebuilt, never served
    val cached = if (cache.exists()) try {
        java.io.DataInputStream(cache.inputStream().buffered()).use { s ->
            val n = s.readInt()
            if (n <= 0 || n > 200_000) null
            else List(3) { FloatArray(n) { s.readFloat() } }
                .takeIf { bands -> bands.all { b -> b.all { it.isFinite() } } }
        }
    } catch (e: Throwable) { cache.delete(); null } else null
    cached ?: run {
        val e = envelope(pcm ?: decode(f))
        for (band in e) { var v = 0f; for (i in band.indices) { v += (band[i] - v) * (if (band[i] > v) .45f else .12f); band[i] = v } }
        // atomic: a kill/full disk mid-write keeps no truncated cache
        runCatching {
            writeAtomically(cache) { out ->
                // flush only — writeAtomically owns closing/syncing the file
                val s = java.io.DataOutputStream(out.buffered())
                s.writeInt(e[0].size); e.forEach { b -> b.forEach { s.writeFloat(it) } }
                s.flush()
            }
        }
        e
    }
} catch (e: Throwable) { null }
@Composable fun previewEnv(f: File?): List<FloatArray>? {
    val c = LocalContext.current
    var env by remember(f?.name) { mutableStateOf<List<FloatArray>?>(null) }
    LaunchedEffect(f?.name) { if (f != null) env = withContext(Dispatchers.Default) { envelopeFor(c, f) } }
    return env
}
private fun level(e: List<FloatArray>?, band: Int, back: Int = 0): Float {
    val a = e?.get(band) ?: return 0f; val i = Preview.position() / 40 - back
    return if (i in a.indices) a[i] else 0f
}
@Composable fun LiveBackdrop(a: Color, b: Color, env: List<FloatArray>?, active: Boolean = true) {
    val ms = frameMs(active)
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height; val t = ms / 1000f; val bass = level(env, 0); val mid = level(env, 1); val high = level(env, 2); val kick = bass * bass * .45f
        for (i in 0..2) { val col = if (i == 1) b else a; val o = Offset(w * (.5f + .4f * sin(t * .25f + i * 2)), h * (.22f + .3f * i)); val r = w * (.4f + .35f * kick)
            drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(listOf(col.copy(alpha = .2f + .2f * kick), Color.Transparent), o, r), r, o) }
        // R5-4: equalizer/beat bar removed entirely
    }
}
@Composable fun BeatRings(col: Color, env: List<FloatArray>?, modifier: Modifier, active: Boolean = true) {
    val ms = frameMs(active)
    Canvas(modifier) { val t = ms
        for (i in 0..2) { val v = level(env, 0, i * 4); drawCircle(col.copy(alpha = (.12f + .3f * v * v).coerceAtMost(.45f) * (1f - i * .25f) + 0f * t), size.minDimension / 2 * (.9f + i * .05f + .04f * v * v), style = Stroke(3f + 4f * v * v)) } }
}

// ---------- share cards (V36) ----------
//
// The V16/V35 split-panel poster that lived here is deleted.
// There is exactly one share renderer now — Cover.kt's loud
// adaptive card (avatar centre hero on player cards, album disc
// on results, one hero stat, personality on the card) — and the
// legacy entry points below delegate to it, so no caller can
// resurrect the old seam/Monoton design. Challenge codes are
// still caption-only, never drawn.

/** One supporting stat on a share card. */
class ShareTile(val value: String, val label: String)

/**
 * Legacy share spec, kept for existing callers. [heroValue] is
 * the one hero stat; [tiles] support it (at most three drawn).
 * [code] is caption-only and guaranteed into EXTRA_TEXT.
 */
class ShareImageSpec(
    val kicker: String,
    val headline: String,
    val sub: String = "",
    val tiles: List<ShareTile> = emptyList(),
    val body: String = "",
    val code: String = "",
    val footer: String = "Can you beat it?",
    val coverName: String? = null,
    val heroValue: String = "",
    val heroLabel: String = "",
)

/** Saves [bmp] to MediaStore (no FileProvider is declared in the manifest)
 *  and opens the image share chooser. [extraText] is the caption — where a
 *  challenge code belongs, never on the card itself. */
fun sharePngBitmap(c: Context, bmp: Bitmap, chooser: String, extraText: String? = null) {
    if (Build.VERSION.SDK_INT < 29) { Toast.makeText(c, "Sharing needs Android 10 or newer", Toast.LENGTH_SHORT).show(); return }
    try {
        val cr = c.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "afrotap_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
            ?: run { Toast.makeText(c, "Could not share", Toast.LENGTH_SHORT).show(); return }
        cr.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val send = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!extraText.isNullOrBlank()) send.putExtra(Intent.EXTRA_TEXT, extraText)
        send.clipData = ClipData.newUri(cr, "AfroTap share", uri)
        c.startActivity(Intent.createChooser(send, chooser))
    } catch (e: Exception) { Toast.makeText(c, plainError(e, "Could not share"), Toast.LENGTH_SHORT).show() }
}

/**
 * Legacy results share: delegates to the V36 results card (album
 * disc hero, small avatar corner, score the one hero stat).
 * [cnt]/[color] stay in the signature for callers, undrawn.
 */
fun shareCard(c: Context, name: String, title: String, artist: String, score: Int, stars: Int, tier: String, @Suppress("UNUSED_PARAMETER") cnt: IntArray, @Suppress("UNUSED_PARAMETER") color: Int, frame: Int = 0, medal: Int = 0) {
    v35ShareResults(c, name, title, artist, score, stars, tier, frame, medal)
}

/**
 * Legacy generic share: delegates to the V36 player card (avatar
 * centre hero, loud avatar/banner colour, personality chip).
 * A code hiding in the body is still caption-only, never drawn.
 */
fun shareImageCard(c: Context, chooser: String, spec: ShareImageSpec, extraText: String? = null) {
    val bodyCode = spec.body.lines().map { it.trim() }
        .firstOrNull { it.startsWith("AT1|") } ?: ""
    val cleanBody = spec.body.lines()
        .filter { !it.trim().startsWith("AT1|") }
        .joinToString("\n").trim()
    vSplitShareImage(
        c, chooser,
        V35ShareSpec(
            kicker = spec.kicker,
            headline = spec.headline,
            sub = listOf(spec.sub, cleanBody)
                .filter { it.isNotBlank() }.joinToString("\n"),
            tiles = spec.tiles.map { it.value to it.label },
            coverName = spec.coverName,
            heroValue = spec.heroValue,
            heroLabel = spec.heroLabel,
            footer = spec.footer,
            code = spec.code.ifBlank { bodyCode },
            avatarHero = true,
            colourFromSong = spec.coverName != null,
        ),
        extraText = extraText,
    )
}

// ---------- shuffle, checklist, achievements, mastery ----------
fun shuffleSet(files: List<File>) = files.sortedBy { (it.name.hashCode() * 31L + today() * 7919L).hashCode() }.take(3)
private val RULES = listOf("3 stars on every song", "No misses across the set", "A 40 combo on every song")
/**
 * V35 merged secrets (20 — see SecretsV35 for storage/migration).
 * Buffed criteria: Fever Dream is 200 consecutive Perfects with fever
 * live (Great/Too breaks the run), Marathon 25 clears in a day, Loyal
 * Fan 50 plays of one song, Hard Core Diamond Perfect on Hard,
 * Extreme Measures Diamond on Extreme, Comeback shield spent in the
 * final 10% with a Diamond finish, Metronome 500+ notes / sd<15ms /
 * Diamond. New: Silent Shield, One-Hand King, Genre Nomad, Rival,
 * Perfect Week, Coin Tycoon, Tour Legend. Grants go through
 * SecretsV35.grant (versioned set; old easier "sec" names do not
 * carry buffed secrets over).
 *
 * [plays] is clears today including this one, [songPlays] plays of
 * this song including this one. [pct]/[name] enable the medal/genre
 * secrets; the old 6-arg call still works for the rest.
 */
fun secretBadges(sp: SharedPreferences, g: Game, tier: Int, plays: Int, stars: Int, songPlays: Int) =
    secretBadges(sp, g, tier, plays, stars, songPlays, pct = -1.0, name = "")

fun secretBadges(sp: SharedPreferences, g: Game, tier: Int, plays: Int, stars: Int, songPlays: Int,
                 pct: Double, name: String) {
    val got = ArrayList<String>()
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    val medal = if (pct >= 0.0) StatMath.medalOf(pct) else 0
    val dur = g.a.dur
    val shieldFinal = g.shieldUsed && dur > 0 && g.shieldUsedAt >= dur * .9
    if (hour < 5) got.add("Night Owl")
    if (hour in 5..7) got.add("Early Bird")
    if (shieldFinal) got.add("Photo Finish")
    if (tier == 2 && g.cnt[3] == 0) got.add("Untouchable")
    if (medal == 4) got.add("Flawless")
    // Fever Dream: longest consecutive-Perfect run from the judgement
    // errors. Fever needs at most 20 Perfects to arm, so run-20 is a
    // safe lower bound on consecutive fever-live Perfects; a pref
    // recorded by the game surface (exact streak) wins when present.
    var run = 0; var bestRun = 0
    for (e in g.errs) {
        if (abs(e) <= WIN[0]) { run++; if (run > bestRun) bestRun = run } else run = 0
    }
    val feverStreak = maxOf(g.maxFeverStreak, bestRun - 20, 0,
        SecretsV35.prefInt(sp, "b35_fever_streak_best"),
        SecretsV35.prefInt(sp, "v35_fever_streak_best"))
    if (feverStreak > SecretsV35.prefInt(sp, "v35_fever_streak_best"))
        sp.edit().putInt("v35_fever_streak_best", feverStreak).apply()
    if (feverStreak >= 200) got.add("Fever Dream")
    if (plays >= 25) got.add("Marathon")
    if (maxOf(songPlays, SecretsV35.maxSongPlays(sp)) >= 50) got.add("Loyal Fan")
    if (tier == 1 && medal == 4) got.add("Hard Core")
    if (tier == 2 && medal >= 3) got.add("Extreme Measures")
    if (shieldFinal && medal >= 3) got.add("Comeback")
    // Metronome: timing sd over this run's hit errors
    if (g.notes.size >= 500 && medal >= 3 && g.errs.size > 1) {
        val mean = g.errs.average()
        val sdMs = sqrt(g.errs.sumOf { (it - mean) * (it - mean) } / g.errs.size) * 1000.0
        if (sdMs < 15.0) got.add("Metronome")
    }
    if (medal == 4 && g.shieldUnused) got.add("Silent Shield")
    if (g.oneHand && tier == 1) {
        if (medal > SecretsV35.prefInt(sp, "onehand_best_medal_hard"))
            sp.edit().putInt("onehand_best_medal_hard", medal).apply()
        if (medal >= 3) got.add("One-Hand King")
    }
    if (name.isNotBlank()) {
        genreOf(sp, name)?.canonical?.let { genre ->
            val set = sp.getStringSet("genre_clear_set", emptySet()).orEmpty() + genre
            sp.edit().putStringSet("genre_clear_set", set).apply()
        }
    }
    if (SecretsV35.genreClearCount(sp) >= 10) got.add("Genre Nomad")
    if (SecretsV35.raceWins(sp) >= 25) got.add("Rival Slayer")
    if (streak(sp) >= 7 || SecretsV35.consecutivePlayDays(sp) >= 7) got.add("Perfect Week")
    if (sp.getInt("v13_coins_earned", 0) >= 50000) got.add("Coin Tycoon")
    if (SecretsV35.tourLegendReached(sp)) got.add("Tour Legend")
    // pref mirrors so history-only evaluation can prove run facts
    val mirrors = sp.edit()
    if ("Photo Finish" in got) mirrors.putBoolean("v35_photo_finish", true)
    if ("Untouchable" in got) mirrors.putBoolean("v35_untouchable", true)
    if ("Comeback" in got) mirrors.putBoolean("v35_comeback_diamond", true)
    if ("Silent Shield" in got) mirrors.putBoolean("v35_silent_shield", true)
    if ("One-Hand King" in got) mirrors.putBoolean("v35_onehand_king", true)
    mirrors.apply()
    SecretsV35.grant(sp, got)
}

// V35: the merged 20. Each secret has its own game-icons icon.
// Names must match SecretsV35.NAMES exactly.
val SECRETS = listOf(
    Triple("Night Owl", "Finished a song after midnight", "moonbats"),
    Triple("Early Bird", "Finished a song between 5 and 8 in the morning", "chicken"),
    Triple("Photo Finish", "Shield spent in the final stretch, still finished", "telescope"),
    Triple("Untouchable", "No misses on an Extreme song", "shield"),
    Triple("Flawless", "Diamond Perfect on any song", "starmedal"),
    Triple("Phoenix", "Cleared a song after failing it three times in a row", "feather"),
    Triple("Fever Dream", "200 Perfects in a row with fever live", "nightsleep"),
    Triple("Marathon", "Cleared 25 songs in one day", "whistle"),
    Triple("Loyal Fan", "Played the same song 50 times", "lovemystery"),
    Triple("Hard Core", "Diamond Perfect on a Hard song", "crown"),
    Triple("Extreme Measures", "Diamond on an Extreme song", "bolt"),
    Triple("Comeback", "Shield spent in the final 10%, Diamond finish", "heartwings"),
    Triple("Metronome", "Diamond on a 500+ note song, timing sd under 15ms", "metronome"),
    Triple("Silent Shield", "Diamond Perfect with the shield armed and unspent", "ring"),
    Triple("One-Hand King", "Diamond on a Hard song, one-hand mode", "hand"),
    Triple("Genre Nomad", "Cleared songs in 10 genres", "compass"),
    Triple("Rival Slayer", "Won 25 live races", "podium"),
    Triple("Perfect Week", "Played 7 days in a row", "calendar"),
    Triple("Coin Tycoon", "Earned 50,000 Groove Coins", "gem"),
    Triple("Tour Legend", "Reached The O2, London", "pin"))
fun record(sp: SharedPreferences, name: String, g: Game, pct: Double, tier: Int = 0, prevBest: Int = 0) {
    val d = today(); val e = sp.edit()
    val stars = starsOf(pct, tier); val medal = StatMath.medalOf(pct)
    val clearsToday = sp.getInt("d_plays_$d", 0) + 1
    e.putInt("d_plays_$d", clearsToday)
    if (clearsToday > sp.getInt("d_clears_best", 0)) e.putInt("d_clears_best", clearsToday)
    if (g.maxC >= 50) e.putBoolean("d_combo_$d", true)
    if (g.cnt[3] == 0) e.putBoolean("d_clean_$d", true) // one-miss rules: clean = no miss at all
    if (g.cnt[3] == 0) e.putBoolean("a_full", true)
    e.putInt("a_swipes", sp.getInt("a_swipes", 0) + g.flies.size)
    val hits = g.cnt[0] + g.cnt[1] + g.cnt[2] + g.cnt[4]
    e.putInt("fin", sp.getInt("fin", 0) + 1).putInt("a_perf", sp.getInt("a_perf", 0) + g.cnt[0]).putInt("a_fever", sp.getInt("a_fever", 0) + g.feverCount)
    e.putInt("a_hits", sp.getInt("a_hits", 0) + hits)
    if (g.cnt[3] == 0) e.putInt("a_fcs", sp.getInt("a_fcs", 0) + 1)
    e.putInt("r_combo", maxOf(sp.getInt("r_combo", 0), g.maxC)).putInt("r_score", maxOf(sp.getInt("r_score", 0), g.shown.toInt()))
    e.putInt("w_plays_${d / 7}", sp.getInt("w_plays_${d / 7}", 0) + 1)
    // V35 daily-checklist progress counters (Extras.DAILY_POOL reads these)
    e.putInt("d_stars_$d", sp.getInt("d_stars_$d", 0) + stars)
    e.putInt("d_perfect_$d", sp.getInt("d_perfect_$d", 0) + g.cnt[0])
    e.putInt("d_combo_best_$d", maxOf(sp.getInt("d_combo_best_$d", 0), g.maxC))
    if (g.cnt[3] == 0) e.putInt("d_clean_count_$d", sp.getInt("d_clean_count_$d", 0) + 1)
    if (g.cnt[2] + g.cnt[4] == 0) e.putInt("d_no_ok_$d", sp.getInt("d_no_ok_$d", 0) + 1)
    if (tier == 1) e.putInt("d_hard_$d", sp.getInt("d_hard_$d", 0) + 1)
    if (tier == 2) e.putInt("d_extreme_$d", sp.getInt("d_extreme_$d", 0) + 1)
    if (medal >= 1) e.putInt("d_medals_$d", sp.getInt("d_medals_$d", 0) + 1)
    if (medal >= 3) e.putInt("d_diamond_$d", sp.getInt("d_diamond_$d", 0) + 1)
    if (stars == 5) e.putInt("d_five_$d", sp.getInt("d_five_$d", 0) + 1)
    e.putInt("d_pswipes_$d", sp.getInt("d_pswipes_$d", 0) + g.perfectSwipes)
    val holdsHit = (g.notes.count { it.dur > 0.0 && it.done } - if (g.shieldUsed) 1 else 0).coerceAtLeast(0)
    e.putInt("d_holds_$d", sp.getInt("d_holds_$d", 0) + holdsHit)
    e.putInt("d_fever_$d", sp.getInt("d_fever_$d", 0) + g.feverCount)
    if (g.shieldUsed) e.putInt("d_shield_saves_$d", sp.getInt("d_shield_saves_$d", 0) + 1)
    e.putInt("d_best_score_$d", maxOf(sp.getInt("d_best_score_$d", 0), g.shown.toInt()))
    e.putStringSet("d_songs_$d", sp.getStringSet("d_songs_$d", emptySet()).orEmpty() + name)
    genreOf(sp, name)?.canonical?.let { genre ->
        e.putStringSet("d_genres_$d", sp.getStringSet("d_genres_$d", emptySet()).orEmpty() + genre)
        e.putStringSet("genre_clear_set",
            sp.getStringSet("genre_clear_set", emptySet()).orEmpty() + genre)
    }
    e.putString("sh_${d}_$name", "${g.shown.toInt()}|${starsOf(pct, tier)}|${g.cnt[3]}|${g.maxC}").commit() // V24: progress never lost
    // V35 song badges persist here too (results panel also writes them;
    // union, so either path alone is restore-safe)
    storeSongBadges(sp, name, badgesFor(g, failed = false))
    // V16 economy: diminishing replay, bonuses for first clear/new best/medal up
    val priorPlays = v16PlaysToday(sp, name)
    val cap = listOf(50000, 75000, 100000)[tier.coerceIn(0, 2)]
    val isFirst = prevBest <= 0
    val isNewBest = prevBest > 0 && g.shown.toInt() > prevBest
    val medalUp = prevBest > 0 && StatMath.medalOf(pct) > StatMath.medalOf(prevBest.toDouble() / cap)
    grantXp(sp, xpForRun(pct, priorPlays, isFirst, isNewBest, medalUp, g.feverBonusXp))
    grantCoinsSp(sp, g.shown.toInt(), starsOf(pct, tier), StatMath.medalOf(pct), tier,
        isFirstClear = isFirst, isNewBest = isNewBest, medalUp = medalUp, songKey = name)
    // Secrets last, so Coin Tycoon sees this run's coins and Perfect
    // Week sees today's committed clear.
    secretBadges(sp, g, tier, clearsToday, stars, sp.getInt("plays_$name", 0), pct, name)
}
@Composable fun ExtrasScreen(sp: SharedPreferences, files: List<File>, onPlay: (File) -> Unit) {
    val d = today(); val c = LocalContext.current
    @Composable fun head(s: String) = Section(s, when { s.startsWith("DAILY") -> "calendar"; s.startsWith("TODAY") -> "bolt"; else -> "star" })
    @Composable fun tick(ok: Boolean, s: String) = Entry(if (ok) "check" else "note", s, done = ok)
    val set = shuffleSet(files)
    // V24: corrupt shuffle entries are ignored, never crash the page
    val runs = set.map {
        runCatching { sp.getString("sh_${d}_${it.name}", null) }.getOrNull()
            ?.split("|")?.map { x -> x.toIntOrNull() }
            ?.takeIf { v -> v.size >= 4 && v.take(4).all { n -> n != null } }
            ?.map { n -> n ?: 0 }
    }
    val done = set.size == 3 && runs.all { it != null }; val rule = (d % 3).toInt()
    val won = done && runs.filterNotNull().let { r -> when (rule) { 0 -> r.all { it[1] >= 3 }; 1 -> r.sumOf { it[2] } == 0; else -> r.all { it[3] >= 40 } } }
    if (won && !sp.getBoolean("a_shuffle", false)) sp.edit().putBoolean("a_shuffle", true).apply()
    head("DAILY SHUFFLE"); Text(RULES[rule], color = Mat.Cream, fontSize = 13.sp)
    if (set.size < 3) tick(false, "Add at least 3 songs")
    else CardCarousel(set.indices.toList(), height = 118.dp, sidePadding = 44.dp) { i, centre ->
        val f = set[i]
        GameCard(Modifier.fillMaxWidth(), glow = runs[i] != null) {
            Row(Modifier.clickable { onPlay(f) }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).gameSurface(if (runs[i] != null) Mat.Burgundy else Mat.PanelHi, radius = 15.dp),
                    androidx.compose.ui.Alignment.Center) {
                    ChunkyIcon(if (runs[i] != null) "check" else "play", if (runs[i] != null) Mat.Cream else Mat.Rose, 28.dp)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(f.name.substringBeforeLast('.'), color = Mat.Cream, fontFamily = Display, fontSize = 15.sp, maxLines = 2)
                    Text(runs[i]?.let { "Score ${"%,d".format(it[0])}" } ?: "Tap to play", color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp)
                }
            }
        }
    }
    if (done) { val total = runs.filterNotNull().sumOf { it[0] }
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            GameSticker(if (won) "Cleared" else "Rule missed", color = if (won) Mat.Gold else Mat.PanelHi,
                textColor = if (won) Color(0xFF3A0A17) else Color.White, tilt = -3f)
            Text("TOTAL ${"%,d".format(total)}", color = Mat.Cream, fontFamily = Display, fontSize = 14.sp)
            GameChip("Share", selected = false, iconKind = "share") {
                // R14-1b audit: image card, not text-only
                val tiles = ArrayList<ShareTile>()
                set.forEachIndexed { i, f ->
                    tiles.add(ShareTile(runs[i]?.let { "%,d".format(it[0]) } ?: "—", f.name.substringBeforeLast('.')))
                }
                vSplitShareImage(
                    c, "Share Daily Shuffle",
                    V35ShareSpec(
                        kicker = "AfroTap · Daily Shuffle",
                        headline = "Daily Shuffle",
                        sub = RULES[rule],
                        tiles = tiles.map { it.value to it.label }, avatarHero = true,
                        // V36: avatar centre hero, loud colour from
                        // the first shuffle song, total the hero stat.
                        coverName = set.firstOrNull()?.name,
                        colourFromSong = true,
                        heroValue = "%,d".format(total),
                        heroLabel = "total · ${if (won) "cleared" else "rule missed"}",
                    ),
                    extraText = "My Afrotap Daily Shuffle: ${"%,d".format(total)}. Can you beat it?",
                )
            }
        } }
    head("TODAY'S CHECKLIST  ·  STREAK ${streak(sp)}")
    // V35: four deterministic-random goals from the pool, with progress
    val checks = dailyChecklist(sp, files, d)
    CardCarousel(checks, height = 104.dp, sidePadding = 44.dp) { check, centre ->
        val ok = check.done
        GameCard(Modifier.fillMaxWidth(), glow = ok) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).gameSurface(if (ok) Mat.Burgundy else Mat.PanelHi, radius = 13.dp),
                    androidx.compose.ui.Alignment.Center) {
                    ChunkyIcon(if (ok) "check" else check.goal.icon, if (ok) Mat.Cream else Mat.Rose, 26.dp)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(check.label, color = Mat.Cream, fontFamily = Display, fontSize = 14.sp, maxLines = 2)
                    if (check.goal.target > 1) Text(
                        "${min(check.progress, check.goal.target)}/${check.goal.target}",
                        color = Mat.Cream.copy(alpha = .75f), fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}
/** R15-1 single difficulty: mastery follows the song's one best (5 stars
 *  max, songBest), not a count across three difficulty versions. */
fun mastery(sp: SharedPreferences, f: File?): String {
    if (f == null) return ""
    return when (songBest(sp, f.name)?.first ?: 0) {
        5 -> "◆◆◆ GOLD MASTER"
        4 -> "◆◆ SILVER"
        3 -> "◆ BRONZE"
        else -> ""
    }
}
