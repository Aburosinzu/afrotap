package com.afrotap.app
import androidx.compose.ui.input.pointer.pointerInput

import android.content.SharedPreferences
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

/** Ten "line boil" scenes, tinted with the colours of the cover about to be played. */
private typealias Line = List<Pair<Float, Float>>
private fun ring(r: Float, x: Float = 0f, y: Float = 0f, ry: Float = r): Line = (0..28).map { x + r * cos(it * PI.toFloat() / 14) to y + ry * sin(it * PI.toFloat() / 14) }
private fun box(x: Float, y: Float, w: Float, h: Float): Line = listOf(x to y, x + w / 2 to y, x + w to y, x + w to y + h, x + w / 2 to y + h, x to y + h, x to y)
private fun seg(vararg v: Int): Line = (v.indices step 2).map { v[it].toFloat() to v[it + 1].toFloat() }
private val SCENES: List<Pair<String, List<Line>>> = listOf(
    "Rewinding the tape" to listOf(box(-30f, -18f, 60f, 36f), box(-23f, -11f, 46f, 18f), ring(6f, -12f, -2f), ring(6f, 12f, -2f), seg(-18, 18, -13, 11, 13, 11, 18, 18)),
    "Spinning the vinyl" to listOf(ring(30f), ring(22f), ring(10f), ring(2f), seg(34, -28, 30, -6, 14, 6)),
    "Testing the speaker" to listOf(box(-18f, -30f, 36f, 60f), ring(13f, 0f, 10f), ring(5f, 0f, 10f), ring(6f, 0f, -18f), seg(24, -4, 30, 6, 24, 18), seg(30, -12, 40, 6, 30, 26)),
    "Mic check, one two" to listOf(ring(12f, 0f, -18f), seg(-11, -14, 11, -14), seg(-7, -7, -3, 22, 3, 22, 7, -7), seg(0, 22, 0, 30, -12, 34, 12, 34)),
    "Warming the drums" to listOf(ring(24f, 0f, -6f, 8f), seg(-24, -6, -24, 20), seg(24, -6, 24, 20), ring(24f, 0f, 20f, 8f), seg(-34, -32, -6, -8), seg(34, -32, 6, -8)),
    "Headphones on" to listOf((0..14).map { -28f * cos(it * PI.toFloat() / 14) to -28f * sin(it * PI.toFloat() / 14) }, box(-34f, -2f, 12f, 22f), box(22f, -2f, 12f, 22f)),
    "Trying the keys" to listOf(box(-32f, -14f, 64f, 28f), seg(-19, -14, -19, 14), seg(-6, -14, -6, 14), seg(7, -14, 7, 14), seg(20, -14, 20, 14), box(-23f, -14f, 8f, 16f), box(3f, -14f, 8f, 16f), box(16f, -14f, 8f, 16f)),
    "Tuning the radio" to listOf(box(-32f, -12f, 64f, 36f), ring(10f, 15f, 6f), box(-26f, -5f, 26f, 8f), seg(-22, -12, 20, -34), seg(-24, 12, -4, 12)),
    "Tuning the guitar" to listOf(ring(16f, 0f, 16f), ring(11f, 0f, -6f), ring(5f, 0f, 10f), seg(-3, -16, -3, -38, 3, -38, 3, -16), box(-6f, -46f, 12f, 8f)),
    "Catching the notes" to listOf(ring(7f, -18f, 16f), seg(-11, 16, -11, -22, 25, -30, 25, 8), seg(-11, -12, 25, -20), ring(7f, 18f, 8f)))
private val CAPTIONS = listOf(
    listOf("Blowing dust off the tape", "Untangling the ribbon", "Finding side B", "Pencil ready, winding"),
    listOf("Cleaning the grooves", "Dropping the needle gently", "Checking for scratches", "Feeling that 33 rpm"),
    listOf("Shaking the walls a little", "Warning the neighbours", "Feeding it more bass", "Tightening loose screws"),
    listOf("Clearing the throat", "Is this thing on?", "Catching every ad-lib", "Chasing the high note"),
    listOf("Tightening the skins", "Counting the kicks", "Hunting the log drum", "Feeling the shaker"),
    listOf("Shutting out the noise", "Left ear, right ear", "Turning it up a notch", "Nodding already"),
    listOf("Finding the right chord", "Dusting the black keys", "Borrowing a melody", "Pressing all the sweet spots"),
    listOf("Scanning for the vibe", "Stretching the antenna", "Dodging static", "Locking the frequency"),
    listOf("Twisting the pegs", "Plucking a test string", "Strumming softly", "Humming along"),
    listOf("Sorting high from low", "Counting the bars", "Bagging the sweet bits", "Arranging them in lanes"))
private var lastScene = -1
@Composable fun DoodleScreen(status: String, file: java.io.File?) {
    var start by remember { mutableLongStateOf(0L) }; val ms = frameMs(); if (start == 0L) start = ms
    val first = remember { var n = (0 until SCENES.size).random(); if (n == lastScene) n = (n + 1) % SCENES.size; lastScene = n; n }
    val cols = remember(file?.name) {
        val art = file?.let { coverBitmap(it, 96) }
        val th = art?.let { b -> val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); themeFrom(px) } ?: themeFor(file?.name ?: "afrotap")
        th?.stages?.map { Color(it) } ?: listOf(Color(0xFFF2B134), Color(0xFFF6EEDB), Color.White)
    }
    val since = ms - start; val scene = first; val lt = since / 1000f; val fade = 1f
    val a = cols[0]; val b = cols[1 % cols.size]; val c = lerp(cols[2 % cols.size], Color.White, .35f)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(lerp(a, Color.Black, .45f), lerp(b, Color.Black, .75f), Color(0xFF05060A)))).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }) {
        // R10-1: Aburosinzu's own line-boil loading screen restored
        // exactly (v16.8); only the v16.9 loading bar below is kept.
        Canvas(Modifier.fillMaxSize()) {
            val u = size.width / 100; val t = (ms - start) / 1000f; val boil = (ms / 130).toInt() % 3; val cx = size.width / 2; val cy = size.height * .42f
            val beat = (t * 2f) % 1f; val kick = (1 - beat) * (1 - beat)
            // confetti that rises in the song's colours
            for (i in 0 until 22) { val p = (t * (.05f + (i % 5) * .02f) + i * .137f) % 1f; val o = Offset(size.width * ((i * .618f) % 1f), size.height * (1 - p))
                val col = cols[i % cols.size].copy(alpha = .55f); val k = u * (1.2f + (i % 3))
                if (i % 2 == 0) drawCircle(col, k, o, style = Stroke(u * .5f)) else { drawLine(col, Offset(o.x - k, o.y), Offset(o.x + k, o.y), u * .6f); drawLine(col, Offset(o.x, o.y - k), Offset(o.x, o.y + k), u * .6f) } }
            for (i in 0..2) { val p = (beat + i) / 3; drawCircle(c.copy(alpha = .3f * (1 - p)), u * (30 + 30 * p), Offset(cx, cy), style = Stroke(u * .8f)) }
            val zoom = 1f + .06f * kick; val tilt = sin(t * 2.2f + scene) * (if (scene == 1) 0f else .12f)
            SCENES[scene].second.forEachIndexed { li, line ->
                val shown = (lt * 2.2f - li * .22f).coerceIn(0f, 1f) * (line.size - 1)
                if (shown <= 0f) return@forEachIndexed
                val path = Path()
                for (i in 0..ceil(shown).toInt()) { val f = if (i > shown) shown - (i - 1) else 1f; val q = line[i]; val prev = line[max(0, i - 1)]
                    val lx = prev.first + (q.first - prev.first) * f; val ly = prev.second + (q.second - prev.second) * f
                    val x = cx + (lx * cos(tilt) - ly * sin(tilt)) * u * zoom + sin(i * 12.9f + boil * 4.1f + li) * u * .4f
                    val y = cy + (lx * sin(tilt) + ly * cos(tilt)) * u * zoom + cos(i * 7.3f + boil * 5.7f) * u * .4f
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                drawPath(path, listOf(Color.White, c, lerp(a, Color.White, .5f))[li % 3].copy(alpha = fade), style = Stroke(u * 1.1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for (i in 0 until 40) { val h = u * (1 + 9 * abs(sin(i * .5f + t * 4)) * (.4f + kick)); val x = (i + .5f) * size.width / 40
                drawLine(cols[i % cols.size], Offset(x, size.height * .68f - h), Offset(x, size.height * .68f + h), u * 1.1f, StrokeCap.Round) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 48.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // R8-4: title and artist separate like home — long titles wrap
            // over two lines instead of being cut off on one.
            val ctx = LocalContext.current
            val info = remember(file?.name) { file?.let { songInfo(ctx, it) } }
            Text(info?.first ?: "", color = Color.White, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 25.sp,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!info?.second.isNullOrBlank()) Text(info!!.second, color = Color.White.copy(alpha = .7f), fontSize = 14.sp,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp))
            val all = listOf(SCENES[scene].first) + CAPTIONS[scene]; val ph = (since % 8000L) / 1000f
            val soft = min(1f, min(ph, 8f - ph) * 1.5f)
            Text(all[(since / 8000L).toInt() % all.size], color = c.copy(alpha = soft), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            // R10-1: status text ("Listening to the beat" etc.) not shown
            // R10-1 kept v16.9 progress bar: real % when the status carries one, else a
            // burgundy segment sweeping the track.
            Spacer(Modifier.height(12.dp))
            // R12-5: bar enters from the side — slides in from the left on
            // appear, fill eases toward the real % (no stuck reset), and the
            // indeterminate segment travels fully off both edges.
            // R13-6: everything is clipped to the rounded track, so neither
            // the sweeping segment nor the fill can paint outside it (the
            // side entry moves track and fill together). The old loading
            // screen above is untouched.
            val enter = ((ms - start) / 550f).coerceIn(0f, 1f)
            val eased = 1f - (1f - enter) * (1f - enter) * (1f - enter)
            var shownPct by remember { mutableFloatStateOf(0f) }
            val targetPct = Regex("(\\d+)%").find(status)?.groupValues?.get(1)?.toFloatOrNull()?.div(100f)
            // R13-6: easing runs in a frame effect, not by mutating state
            // during composition. Restarts when the reported % changes.
            LaunchedEffect(targetPct) {
                val target = targetPct?.coerceIn(0f, 1f) ?: return@LaunchedEffect
                while (abs(target - shownPct) > .001f) {
                    withFrameNanos { shownPct += (target - shownPct) * .08f }
                }
                shownPct = target
            }
            Canvas(Modifier.fillMaxWidth(.7f).height(6.dp)
                .offset(x = (-(1f - eased) * 260).dp)) {
                val track = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(size.height / 2))) }
                clipPath(track) {
                    drawRoundRect(Color.White.copy(alpha = .15f * eased), Offset(0f, 0f), size, CornerRadius(size.height / 2))
                    if (targetPct != null) drawRoundRect(Mat.Burgundy.copy(alpha = eased), Offset(0f, 0f),
                        Size(size.width * shownPct.coerceIn(0f, 1f), size.height), CornerRadius(size.height / 2))
                    else { val seg = size.width * .32f
                        val x = ((ms / 1100f) % 1f) * (size.width + seg) - seg
                        drawRoundRect(Mat.Burgundy.copy(alpha = eased), Offset(x, 0f),
                            Size(seg, size.height), CornerRadius(size.height / 2)) }
                }
            }
        }
    }
}

// ---------- ranks and badges ----------
/**
 * V35 song badges: 12, reworked. Dead On is 90% Perfect (was 80),
 * the streak badge is Combo King, and Hold 50 / Swipe 20 / Fever
 * Diamond / Diamond Touch / Last Note / Comeback Note / Full House
 * join Clean Sweep, Big Song and Five Stars. Each badge has its own
 * game-icons icon (third element).
 *
 * Restore-safe storage: new grants land in "bdg_v35_<song>" (and are
 * mirrored into the legacy "bdg_<song>" set the sync layer already
 * carries). Reading merges both sets across ALL songs in prefs —
 * including restored ghost songs not yet re-downloaded — and only
 * unchanged-criteria legacy badges migrate (Swiper counts as Swipe
 * 20; a pre-V35 Dead On at 80% does not grant the 90% badge).
 * Legacy-only names (Perfect Run, Flawless, 100 Streak, Fever Rider)
 * stay in the stored sets untouched; they just have no V35 card.
 */
val BADGES = listOf(
    Triple("Dead On", "90% or more Perfect", "eyetarget"),
    Triple("Clean Sweep", "No Too Early/Late", "sparks"),
    Triple("100 Streak", "Combo of 100 or more", "stairs"),
    Triple("250 Streak", "Combo of 250 or more", "crown"),
    Triple("500 Streak", "Combo of 500 or more", "flame"),
    Triple("Big Song", "Hit 600 notes in one run", "drum"),
    Triple("Hold Master", "50 Perfect holds in one song", "hand"),
    Triple("Swipe Master", "20 Perfect swipes in one song", "bigwave"),
    Triple("Fever Rider", "Shield save and Diamond finish", "bolt"),
    Triple("Five Stars", "5 stars on a run", "starswirl"),
    Triple("Diamond Touch", "Reach a Diamond medal", "gem"),
    Triple("Last Note", "Perfect on the final note", "finishflag"),
    Triple("Comeback Note", "Perfect on the note after a shield save", "heartwings"),
    Triple("Full House", "Perfect, Great and Too all present, clear", "cards"))
val RANKS = listOf("Keep going", "Learner", "Vibing", "Correct", "Sharp Sharp", "Odogwu")

/** Legacy badge names whose criteria did not change in V35, mapped to
 *  their V35 name. Anything not here does not migrate. */
val BADGE_LEGACY_ALIASES = mapOf(
    "Swiper" to "Swipe Master", "Swipe 20" to "Swipe Master", "Hold 50" to "Hold Master", "Fever Diamond" to "Fever Rider", "Clean Sweep" to "Clean Sweep",
    "Combo King" to "250 Streak", "100 Streak" to "100 Streak", "Big Song" to "Big Song",
    "Five Stars" to "Five Stars")

fun badgesFor(g: Game, failed: Boolean): List<String> {
    if (failed) return emptyList()
    val hits = g.cnt[0] + g.cnt[1] + g.cnt[2] + g.cnt[4] // Perfect+Great+Too Early+Too Late
    val pct = if (g.mx > 0) g.score / g.mx else 0.0
    val medal = StatMath.medalOf(pct)
    val holdsHit = g.perfectHolds
    val hasHolds = g.notes.any { it.dur > 0.0 }
    val hasSwipes = g.notes.any { it.sw > 0 }
    // Last Note: the final chart note was hit Perfect (errs/hitAt are
    // parallel; a Perfect swipe allows the wider 1.5x window)
    val lastT = g.notes.maxOfOrNull { it.t } ?: -1.0
    val lastIdx = g.hitAt.indices.maxByOrNull { g.hitAt[it] } ?: -1
    val lastNote = g.lastNotePerfect || (lastIdx >= 0 &&
        kotlin.math.abs(g.hitAt[lastIdx] - lastT) < 0.001 &&
        kotlin.math.abs(g.errs.getOrElse(lastIdx) { 9f }) <= WIN[0] * 1.5)
    // Comeback Note: first hit after the shield was spent is Perfect
    val comebackIdx = if (g.shieldUsed)
        g.hitAt.indices.firstOrNull { g.hitAt[it] > g.shieldUsedAt } else null
    val comebackNote = g.comebackNotePerfect || (comebackIdx != null &&
        kotlin.math.abs(g.errs.getOrElse(comebackIdx) { 9f }) <= WIN[0] * 1.5)
    return listOfNotNull(
        "Dead On".takeIf { hits > 0 && g.cnt[0] * 10 >= hits * 9 },
        "Clean Sweep".takeIf { g.cnt[2] + g.cnt[4] == 0 },
        "100 Streak".takeIf { g.maxC >= 100 },
        "250 Streak".takeIf { g.maxC >= 250 },
        "500 Streak".takeIf { g.maxC >= 500 },
        "Big Song".takeIf { hits >= 600 },
        "Hold Master".takeIf { holdsHit >= 50 },
        "Swipe Master".takeIf { g.perfectSwipes >= 20 },
        "Fever Rider".takeIf { medal >= 3 && g.shieldUsed },
        "Five Stars".takeIf { starsOf(pct, g.tier) == 5 },
        "Diamond Touch".takeIf { medal >= 3 },
        "Last Note".takeIf { lastNote },
        "Comeback Note".takeIf { comebackNote },
        "Full House".takeIf { g.cnt[0] > 0 && g.cnt[1] > 0 && g.cnt[2] + g.cnt[4] > 0 })
}

/** Persist badges earned on [song]: V35 set + legacy mirror (the sync
 *  layer carries bdg_<song>; bdg_v35_ is the versioned source). */
fun storeSongBadges(sp: SharedPreferences, song: String, earned: Collection<String>) {
    if (earned.isEmpty()) return
    val v35 = sp.getStringSet("bdg_v35_$song", emptySet()).orEmpty() + earned
    val legacy = sp.getStringSet("bdg_$song", emptySet()).orEmpty() + earned
    sp.edit().putStringSet("bdg_v35_$song", v35).putStringSet("bdg_$song", legacy).apply()
}

/** V35 badges earned on one song (versioned set + migrated legacy). */
fun songBadges(sp: SharedPreferences, song: String): Set<String> {
    val out = HashSet<String>()
    out.addAll(sp.getStringSet("bdg_v35_$song", emptySet()).orEmpty())
    for (b in sp.getStringSet("bdg_$song", emptySet()).orEmpty())
        BADGE_LEGACY_ALIASES[b]?.let { out.add(it) }
    return out.intersect(BADGES.map { it.first }.toSet())
}

/**
 * Every V35 badge earned anywhere, with per-badge song counts —
 * scanned from prefs, not the file list, so badges restored for
 * ghost songs (not yet re-downloaded) still count. Display surfaces
 * should use this instead of flat-mapping the library files.
 */
fun allSongBadgeCounts(sp: SharedPreferences): Map<String, Int> {
    val songs = HashSet<String>()
    for (k in sp.all.keys) {
        if (k.startsWith("bdg_v35_")) songs.add(k.removePrefix("bdg_v35_"))
        else if (k.startsWith("bdg_")) songs.add(k.removePrefix("bdg_"))
    }
    val counts = HashMap<String, Int>()
    for (song in songs) for (b in songBadges(sp, song))
        counts[b] = (counts[b] ?: 0) + 1
    return counts
}

// ---------- song search and grouping ----------
val GROUPS = listOf("A-Z", "Artist", "Normal", "Hard", "Extreme", "Most played", "Newest")
@Composable fun SearchBar(query: String, group: Int, onQuery: (String) -> Unit, onGroup: (Int) -> Unit, extra: List<String> = emptyList()) {
    Column(Modifier.padding(bottom = 10.dp)) {
        Box(Modifier.fillMaxWidth().gameSurface(Color(0xFF160A10), radius = 16.dp).padding(14.dp)) {
            if (query.isEmpty()) Text("Search song or artist", color = if (Mat.light) Mat.Muted else Color.White.copy(alpha = .5f), fontSize = 15.sp)
            androidx.compose.foundation.text.BasicTextField(query, onQuery, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Mat.Cream, fontSize = 15.sp), cursorBrush = SolidColor(Mat.Cream))
        }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
            (GROUPS + extra).forEachIndexed { i, n -> Box(Modifier.padding(end = 8.dp)) { GameChip(n, selected = i == group) { onGroup(i) } } }
        }
    }
}
fun arrange(files: List<java.io.File>, sp: SharedPreferences, query: String, group: Int, info: (java.io.File) -> Pair<String, String>): List<Pair<String, java.io.File>> {
    val v = (group - 2).coerceIn(0, 2)
    fun stars(f: java.io.File) = readBest(sp, f.name, v, listOf(50000, 75000, 100000)[v])?.substringBefore('|')?.toIntOrNull() ?: 0
    return files.map { it to info(it) }.filter { (_, i) -> query.isBlank() || i.first.contains(query.trim(), true) || i.second.contains(query.trim(), true) }
        .sortedWith(when (group) {
            1 -> compareBy({ it.second.second.lowercase() }, { it.second.first.lowercase() })
            2, 3, 4 -> compareByDescending<Pair<java.io.File, Pair<String, String>>> { stars(it.first) }.thenBy { it.second.first.lowercase() }
            5 -> compareByDescending { sp.getInt("plays_${it.first.name}", 0) }
            6 -> compareByDescending { it.first.lastModified() }
            else -> compareBy { it.second.first.lowercase() } })
        .map { (f, i) -> (when (group) { 1 -> i.second; 2, 3, 4 -> "${stars(f)} stars on ${listOf("Normal", "Hard", "Extreme")[v]}"; else -> "" }) to f }
}
