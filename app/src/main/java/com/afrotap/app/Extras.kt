package com.afrotap.app

import android.content.*
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlin.math.*

fun today(): Long { val now = System.currentTimeMillis(); return (now + java.util.TimeZone.getDefault().getOffset(now)) / 86400000L }

// daily song and streak
val GOALS = listOf("earn 3 stars", "reach a 50 combo", "finish without a miss")
fun dailyName(sp: SharedPreferences, files: List<File>): String? {
    if (files.isEmpty()) return null
    val saved = sp.getString("daily", null)?.split("|", limit = 2)
    if (saved != null && saved.size > 1 && saved[0] == today().toString() && files.any { it.name == saved[1] }) return saved[1]
    val name = files.map { it.name }.sorted()[(today() % files.size).toInt()]
    sp.edit().putString("daily", "${today()}|$name").apply(); return name
}
fun dailyDone(sp: SharedPreferences) = sp.getLong("streakDay", -9) == today()
fun streak(sp: SharedPreferences) = if (sp.getLong("streakDay", -9) >= today() - 2) sp.getInt("streak", 0) else 0
fun checkDaily(sp: SharedPreferences, name: String, g: Game, pct: Double, tier: Int = 0) {
    if (dailyDone(sp) || sp.getString("daily", "") != "${today()}|$name") return
    val met = when ((today() % 3).toInt()) { 0 -> starsOf(pct, tier) >= 3; 1 -> g.maxC >= 50; else -> g.cnt[3] == 0 }
    if (met) sp.edit().putInt("a_days", sp.getInt("a_days", 0) + 1).putInt("streak", streak(sp) + 1).putLong("streakDay", today()).apply()
}

/**
 * V35 daily checklist: a pool of intriguing goals, four picked per day
 * deterministically (seeded by the day, one per category so a day
 * never asks for two versions of the same thing). The same day always
 * shows the same four on every phone; tomorrow reshuffles. Progress
 * counters are written by More.record on every clear (d_*_<day> keys);
 * goals backed by older counters fall back to them so a mid-day update
 * does not wipe today's progress.
 */
class DailyGoal(val id: String, val category: String, val label: String, val target: Int, val icon: String)
class DailyCheck(val goal: DailyGoal, val progress: Int, val label: String) {
    val done: Boolean get() = progress >= goal.target
}

val DAILY_POOL = listOf(
    DailyGoal("finish3", "finish", "Finish 3 songs", 3, "finishflag"),
    DailyGoal("finish5", "finish", "Finish 5 songs", 5, "finishflag"),
    DailyGoal("distinct3", "explore", "Clear 3 different songs", 3, "compass"),
    DailyGoal("genres3", "explore", "Clear songs in 3 genres", 3, "wave"),
    DailyGoal("stars10", "stars", "Earn 10 stars", 10, "star"),
    DailyGoal("stars15", "stars", "Earn 15 stars", 15, "starswirl"),
    DailyGoal("combo50", "combo", "Reach a 50 combo", 50, "stairs"),
    DailyGoal("combo100", "combo", "Reach a 100 combo", 100, "crown"),
    DailyGoal("clean1", "clean", "Finish without a miss", 1, "shield"),
    DailyGoal("clean3", "clean", "3 finishes without a miss", 3, "wings"),
    DailyGoal("perfect300", "perfect", "Hit 300 Perfects", 300, "eyetarget"),
    DailyGoal("perfect600", "perfect", "Hit 600 Perfects", 600, "crosshair"),
    DailyGoal("hard2", "tier", "Clear 2 Hard songs", 2, "firesil"),
    DailyGoal("extreme1", "tier", "Clear an Extreme song", 1, "diamondtrophy"),
    DailyGoal("medal1", "medal", "Earn a medal", 1, "ribbonmedal"),
    DailyGoal("diamond1", "medal", "Finish at Diamond", 1, "gem"),
    DailyGoal("five1", "medal", "5-star a song", 1, "starmedal"),
    DailyGoal("swipes20", "swipe", "Land 20 Perfect swipes", 20, "bigwave"),
    DailyGoal("holds30", "hold", "Hit 30 hold notes", 30, "hand"),
    DailyGoal("fever2", "fever", "Arm the shield in 2 songs", 2, "bolt"),
    DailyGoal("shield1", "fever", "Finish after a shield save", 1, "heartwings"),
    DailyGoal("nook1", "clean2", "Finish with no Too Early/Late", 1, "sparks"),
    DailyGoal("score50k", "score", "Score 50,000 in one song", 50000, "score"),
    DailyGoal("daily", "daily", "Today's song goal", 1, "calendar"),
)

private fun dailyInt(sp: SharedPreferences, key: String): Int =
    runCatching { sp.getInt(key, 0) }.getOrDefault(0)

/** Progress toward [goal] on [day], from record()'s counters with
 *  fallbacks to the pre-V35 daily keys. */
fun dailyGoalProgress(sp: SharedPreferences, goal: DailyGoal, day: Long = today()): Int {
    val d = day
    val plays = dailyInt(sp, "d_plays_$d")
    return when (goal.id) {
        "finish3", "finish5" -> plays
        "distinct3" -> sp.getStringSet("d_songs_$d", emptySet()).orEmpty().size
            .coerceAtLeast(if (plays > 0) 1 else 0)
        "genres3" -> sp.getStringSet("d_genres_$d", emptySet()).orEmpty().size
        "stars10", "stars15" -> dailyInt(sp, "d_stars_$d")
        "combo50", "combo100" -> max(dailyInt(sp, "d_combo_best_$d"),
            if (sp.getBoolean("d_combo_$d", false)) 50 else 0)
        "clean1", "clean3" -> max(dailyInt(sp, "d_clean_count_$d"),
            if (sp.getBoolean("d_clean_$d", false)) 1 else 0)
        "perfect300", "perfect600" -> dailyInt(sp, "d_perfect_$d")
        "hard2" -> dailyInt(sp, "d_hard_$d")
        "extreme1" -> dailyInt(sp, "d_extreme_$d")
        "medal1" -> dailyInt(sp, "d_medals_$d")
        "diamond1" -> dailyInt(sp, "d_diamond_$d")
        "five1" -> dailyInt(sp, "d_five_$d")
        "swipes20" -> dailyInt(sp, "d_pswipes_$d")
        "holds30" -> dailyInt(sp, "d_holds_$d")
        "fever2" -> dailyInt(sp, "d_fever_$d")
        "shield1" -> dailyInt(sp, "d_shield_saves_$d")
        "nook1" -> dailyInt(sp, "d_no_ok_$d")
        "score50k" -> dailyInt(sp, "d_best_score_$d")
        "daily" -> if (sp.getLong("streakDay", -9) == d) 1 else 0
        else -> 0
    }.coerceAtLeast(0)
}

/** Today's four checklist goals with progress. Deterministic in [day]:
 *  a seeded shuffle of the pool, first goal of each category wins,
 *  the daily-song goal always takes one slot. [files] only labels the
 *  daily-song goal with its title and rotating rule. */
fun dailyChecklist(sp: SharedPreferences, files: List<File> = emptyList(), day: Long = today()): List<DailyCheck> {
    val shuffled = DAILY_POOL.toMutableList()
    java.util.Collections.shuffle(shuffled, java.util.Random(day * 2654435761L + 97L))
    val picked = ArrayList<DailyGoal>()
    val cats = HashSet<String>()
    // daily song always present; three more from distinct categories
    picked.add(DAILY_POOL.first { it.id == "daily" }); cats.add("daily")
    for (g in shuffled) {
        if (picked.size >= 4) break
        if (g.category in cats) continue
        // the two clean-flavoured categories never pair up either
        if (g.category.startsWith("clean") && cats.any { it.startsWith("clean") }) continue
        picked.add(g); cats.add(g.category)
    }
    // stable display order: daily song second, as the old checklist had it
    val ordered = picked.sortedBy { if (it.id == "daily") 1 else 0 }
    return ordered.map { g ->
        val label = if (g.id == "daily") {
            val name = if (files.isEmpty()) null else dailyName(sp, files)
            "${name?.substringBeforeLast('.') ?: "Today's song"}: ${GOALS[((day % 3) + 3).toInt() % 3]}"
        } else g.label
        DailyCheck(g, dailyGoalProgress(sp, g, day), label)
    }
}

// tile looks unlocked with stars
class Skin(val name: String, val need: Int, val colors: List<Color>)
// V17 economy: gates raised hard again (Gold tile 240 -> 420); first
// non-default unlock in every category is >10 stars, ladders spread
// assuming a library that keeps growing (YouTube Music downloads). and are checked
// against GATE stars (earned, 5/song, no legacy bonus — see gateStars),
// never against the displayed total. Anything unlocked under the old gates
// is grandfathered forever via the V16 snapshot (ensureV16Grandfather).
val SKINS = listOf(Skin("Cover", 0, emptyList()),
    Skin("Neon", 35, listOf(Color(0xFF2CFFB0), Color(0xFF2CE4FF), Color(0xFFB6FF2C), Color(0xFFD65CFF), Color(0xFF2CFFB0))),
    Skin("Glass", 75, listOf(Color(0xFF9FD8FF), Color(0xFFBFE8FF), Color(0xFF7CC4F5), Color(0xFFCFEFFF), Color(0xFF9FD8FF))),
    Skin("Candy", 120, listOf(Color(0xFFFF5C9A), Color(0xFFFF8AB8), Color(0xFFFF3D7F), Color(0xFFFFB3D1), Color(0xFFFF5C9A))),
    Skin("Wood", 175, listOf(Color(0xFFC4843E), Color(0xFFB57636), Color(0xFFD1964F), Color(0xFFA96C2E), Color(0xFFC4843E))),
    Skin("Pixel", 240, listOf(Color(0xFF7CFF6B), Color(0xFF52E0FF), Color(0xFFFFD84A), Color(0xFFFF7B5C), Color(0xFF7CFF6B))),
    Skin("Aurora", 320, listOf(Color(0xFF39FFB5), Color(0xFF8A7CFF), Color(0xFF39D4FF), Color(0xFFB65CFF), Color(0xFF39FFB5))),
    Skin("Gold", 420, List(5) { Color(0xFFE8A317) }),
    // V36 tile looks
    Skin("Marble", 500, listOf(Color(0xFFD8DEE6), Color(0xFFB9C6D6), Color(0xFF8FA6BC), Color(0xFF5B7A99), Color(0xFFD8DEE6))),
    Skin("Sunset", 620, listOf(Color(0xFFFFC53D), Color(0xFFFF8A4C), Color(0xFFFF4F9A), Color(0xFF8A2C6B), Color(0xFFFF8A4C))),
    Skin("Diamond", 750, listOf(Color(0xFFBFF3FF), Color(0xFF7DE3FF), Color(0xFF3FA8D8), Color(0xFF8A7CFF), Color(0xFFBFF3FF))))
/** The material drawn over a tile. */
fun DrawScope.skinTile(skin: Int, face: Path, l: Float, t: Float, r: Float, b: Float, c: Color, al: Float, ms: Long) {
    val w = r - l; val h = b - t; if (skin == 0 || w <= 0f || h <= 0f) return
    fun a(col: Color, x: Float = 1f) = col.copy(alpha = (al * x).coerceIn(0f, 1f))
    clipPath(face) {
        when (SKINS[skin.coerceIn(0, SKINS.size - 1)].name) {
            "Neon" -> { val pulse = (.6 + .4 * sin(ms / 160.0)).toFloat(); drawPath(face, a(Color(0xFF07080D), .93f))
                drawPath(face, a(c, .35f * pulse), style = Stroke(h * .42f)); drawPath(face, a(c), style = Stroke(h * .16f)); drawPath(face, a(Color.White, pulse), style = Stroke(h * .05f)) }
            "Glass" -> { drawRect(Brush.verticalGradient(listOf(a(Color.White, .75f), a(c, .35f), a(Color.White, .55f)), t, b), Offset(l, t), Size(w, h))
                drawLine(a(Color.White, .9f), Offset(l + w * .08f, t + h * .18f), Offset(l + w * .6f, t + h * .18f), h * .08f, StrokeCap.Round); drawPath(face, a(Color.White, .9f), style = Stroke(h * .05f)) }
            "Candy" -> { drawRect(a(Color.White), Offset(l, t), Size(w, h)); var x = l - h; while (x < r) { drawLine(a(c), Offset(x, b), Offset(x + h, t), w * .05f); x += w * .1f }
                drawOval(a(Color.White, .55f), Offset(l + w * .06f, t + h * .06f), Size(w * .88f, h * .34f)); drawPath(face, a(Color(0xFFD81B60)), style = Stroke(h * .06f)) }
            // R5-8 Wood (replaces Groove, same slot/gate): grain only, no knots/rings/circle
            "Wood" -> { // R7-1 ambientCG Wood095 base colour under the grain
                textureRect(Elements.texWood, Offset(l, t), Size(w, h), al)
                drawRect(Brush.horizontalGradient(
                    listOf(a(Color(0xFFB57636), .42f), a(Color(0xFFD1964F), .42f), a(Color(0xFFC4843E), .42f), a(Color(0xFFA96C2E), .42f), a(Color(0xFFC98A44), .42f)), l, r),
                    Offset(l, t), Size(w, h))
                var gx = l + w * .04f; var gi = 0
                while (gx < r) { val sway = sin(gi * 2.39f) * w * .012f
                    drawLine(a(Color(0xFF6E401A), .28f + .2f * abs(sin(gi * 1.7f))),
                        Offset(gx, t), Offset(gx + sway, b), if (gi % 4 == 0) 2.6f else 1.4f)
                    gx += w * (.045f + .03f * abs(sin(gi * 3.1f))); gi++ }
                drawRect(a(Color.White, .16f), Offset(l, t), Size(w, h * .30f)) }
            "Pixel" -> { val cols = 10; val rows = 4; val cw = w / cols; val ch = h / rows
                for (i in 0 until cols) for (j in 0 until rows) { val k = (i * 7 + j * 13 + (ms / 220).toInt() * (if ((i + j) % 3 == 0) 1 else 0)) % 5
                    drawRect(a(lerp(c, Color.Black, k * .13f)), Offset(l + i * cw + 1.5f, t + j * ch + 1.5f), Size(cw - 3f, ch - 3f)) } }
            "Aurora" -> { drawRect(a(Color(0xFF071318)), Offset(l, t), Size(w, h))
                for (i in 0..3) { val y = t + h * (.15f + .22f * i) + sin(ms / 500f + i) * h * .08f; val col = listOf(Color(0xFF39FFB5), Color(0xFF8A7CFF), Color(0xFF39D4FF), Color(0xFFB65CFF))[i]
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, a(col, .75f), Color.Transparent), y - h * .22f, y + h * .22f), Offset(l, y - h * .22f), Size(w, h * .44f)) } }
            "Marble" -> { textureRect(Elements.texMarble, Offset(l, t), Size(w, h), al)
                drawRect(Brush.verticalGradient(listOf(a(Color.White, .35f), a(Color(0xFF8FA6BC), .25f), a(Color.White, .15f)), t, b), Offset(l, t), Size(w, h))
                for (i in 0..3) { val y0 = t + h * (.18f + .22f * i)
                    drawLine(a(Color(0xFF5B7A99), .45f), Offset(l, y0), Offset(l + w * .45f, y0 + h * .10f), 2.2f)
                    drawLine(a(Color(0xFF5B7A99), .30f), Offset(l + w * .45f, y0 + h * .10f), Offset(r, y0 - h * .04f), 1.6f) }
                drawPath(face, a(Color.White, .8f), style = Stroke(h * .04f)) }
            "Sunset" -> { drawRect(Brush.verticalGradient(listOf(a(Color(0xFFFFC53D)), a(Color(0xFFFF8A4C)), a(Color(0xFFFF4F9A)), a(Color(0xFF5E1224))), t, b), Offset(l, t), Size(w, h))
                val sunY = t + h * (.62f - .10f * sin(ms / 900.0).toFloat())
                drawCircle(a(Color(0xFFFFF3B0), .95f), h * .30f, Offset(l + w / 2, sunY))
                drawRect(a(Color(0xFF5E1224), .55f), Offset(l, t + h * .72f), Size(w, h * .28f))
                drawLine(a(Color.White, .7f), Offset(l + w * .15f, t + h * .82f), Offset(l + w * .85f, t + h * .82f), 2.4f) }
            "Diamond" -> { drawRect(Brush.verticalGradient(listOf(a(Color(0xFF0B2A3D)), a(Color(0xFF123E5C)), a(Color(0xFF0B2A3D))), t, b), Offset(l, t), Size(w, h))
                val cx = l + w / 2; val cy = t + h / 2; val q = h * .42f
                val gem = Path().apply { moveTo(cx - q, cy - q * .35f); lineTo(cx - q * .45f, cy - q); lineTo(cx + q * .45f, cy - q); lineTo(cx + q, cy - q * .35f); lineTo(cx, cy + q); close() }
                drawPath(gem, Brush.verticalGradient(listOf(a(Color(0xFFBFF3FF)), a(Color(0xFF3FA8D8))), cy - q, cy + q))
                drawLine(a(Color.White, .9f), Offset(cx - q, cy - q * .35f), Offset(cx + q, cy - q * .35f), 2.4f)
                drawLine(a(Color.White, .65f), Offset(cx - q * .45f, cy - q), Offset(cx, cy + q), 1.8f)
                drawLine(a(Color.White, .65f), Offset(cx + q * .45f, cy - q), Offset(cx, cy + q), 1.8f)
                for (i in 0..2) { val p = ((ms / 800f + i * .37f) % 1f); val o = Offset(l + w * (.2f + .3f * i), t + h * (.25f + .2f * (i % 2))); val k = h * .13f * sin(p * PI).toFloat()
                    drawLine(a(Color.White), Offset(o.x - k, o.y), Offset(o.x + k, o.y), 2.6f); drawLine(a(Color.White), Offset(o.x, o.y - k), Offset(o.x, o.y + k), 2.6f) } }
            else -> { drawRect(Brush.verticalGradient(listOf(Color(0xFFFFF3B0), Color(0xFFE8A317), Color(0xFF8A5A00), Color(0xFFFFD45C)), t, b), Offset(l, t), Size(w, h), al)
                val x = l - w * .5f + w * 2f * ((ms % 1100) / 1100f)
                drawLine(a(Color.White, .75f), Offset(x, b), Offset(x + h * .8f, t), w * .09f); drawLine(a(Color.White, .4f), Offset(x + w * .13f, b), Offset(x + w * .13f + h * .8f, t), w * .03f)
                for (i in 0..2) { val p = ((ms / 700f + i * .37f) % 1f); val o = Offset(l + w * (.18f + .32f * i), t + h * (.25f + .2f * (i % 2))); val k = h * .14f * sin(p * PI).toFloat()
                    drawLine(a(Color.White), Offset(o.x - k, o.y), Offset(o.x + k, o.y), 3f); drawLine(a(Color.White), Offset(o.x, o.y - k), Offset(o.x, o.y + k), 3f) } }
        }
    }
}
@Composable fun frameMs(active: Boolean = true): Long { var ms by remember { mutableLongStateOf(0L) }; LaunchedEffect(active) { if (active) while (true) withFrameMillis { ms = it } }; return ms }
/**
 * V14 natural difficulty: a song's best percentage across ALL its stored
 * results (old scaled versions 0/1/2 and the natural-tier slot, which is one
 * of those keys), or null if never played. Stars are earned once per song
 * (max 5), converted under the song's natural tier thresholds.
 */
fun songBestPct(sp: SharedPreferences, name: String): Double? =
    (0..2).mapNotNull { v -> readBest(sp, name, v, tierMax(v))?.split("|")?.getOrNull(1)?.toDoubleOrNull()?.div(tierMax(v)) }
        .maxOrNull()

/**
 * V28 canonical tier storage. tier28_ is the only stored tier any
 * screen trusts; the legacy per-engine keys are written alongside
 * (same value) for older readers, but never read back — a stale
 * tier_new_/tier_classic_ from before the canonical derivation
 * must not resurrect a split classification. -1 = not yet
 * recomputed under the canonical rule (badge shows ··· until
 * ensureMeta/pre-analysis lands it, never a wrong tier).
 */
fun storedNaturalTier(sp: SharedPreferences, name: String): Int {
    val t = sp.getInt("tier28_$name", -1)
    return if (t in 0..2) t else -1
}

fun storeSongTier(sp: SharedPreferences, name: String, tier: Int) {
    sp.edit().putInt("tier28_$name", tier)
        .putInt("tier_$name", tier)
        .putInt("tier_new_$name", tier)
        .putInt("tier_classic_$name", tier)
        .apply()
}

/** (stars, display score at the canonical cap). While the
 *  canonical tier is still recomputing, the best slot's own cap
 *  scales the display so the score never jumps caps. */
fun songBest(sp: SharedPreferences, name: String): Pair<Int, Int>? {
    var bestPct = -1.0; var bestSlot = 0
    for (v in 0..2) {
        val pct = readBest(sp, name, v, tierMax(v))
            ?.split("|")?.getOrNull(1)?.toDoubleOrNull()?.div(tierMax(v))
            ?: continue
        if (pct > bestPct) { bestPct = pct; bestSlot = v }
    }
    if (bestPct < 0) return null
    val stored = storedNaturalTier(sp, name)
    val tier = if (stored in 0..2) stored else bestSlot
    return starsOf(bestPct, tier) to (bestPct * tierMax(tier)).roundToInt()
}

fun songStars(sp: SharedPreferences, name: String): Int = songBest(sp, name)?.first ?: 0

/**
 * V43 challenge target: the song's real best, at its real tier.
 * The create card used storedNaturalTier().coerceIn(0,2) — after
 * an update purged tier prefs that read -1, coerced to Normal,
 * found no Normal best and fell back to 40% of 50,000 = 20,000
 * even for an Extreme song with a 99,860 best ("update bug
 * reducing my score"). Now: canonical tier if known, else the
 * tier slot holding the best percentage; target is that best
 * scaled to the tier cap (songBest already does exactly this).
 * No best at all keeps the 40%-of-cap starter target.
 */
fun challengeTarget(sp: SharedPreferences, name: String): Pair<Int, Int> {
    val best = songBest(sp, name)
    val stored = storedNaturalTier(sp, name)
    val tier = when {
        stored in 0..2 -> stored
        best != null -> (0..2).maxByOrNull { v ->
            readBest(sp, name, v, tierMax(v))
                ?.split("|")?.getOrNull(1)?.toDoubleOrNull()
                ?.div(tierMax(v)) ?: -1.0
        } ?: 0
        else -> 0
    }
    val target = if (best != null && best.second > 0) best.second
        else tierMax(tier) * 2 / 5
    return tier to target
}

/**
 * V35 CANONICAL STARS — the one star source. Display, gates, tour,
 * wrapped and restore all read this number, so they can never
 * disagree again (the 84-stars-displayed / 80-cassette-locked bug:
 * display carried a legacy bonus + restored floor that gates
 * excluded). Canonical is the max of every star fact the player has:
 * one-difficulty earned stars (5/song), the legacy-inclusive total,
 * the displayed floor, the stored gate ratchet and both restored
 * floors. It only ever ratchets up, and every ratchet pref is written
 * back to the canonical value so any surface reading any of them
 * agrees. 84 canonical unlocks the 80 cassette and the 75 avatar.
 */
fun canonicalStars(sp: SharedPreferences, files: List<File>): Int {
    val oldSum = files.sumOf { f -> (0..2).sumOf { v ->
        readBest(sp, f.name, v, tierMax(v))?.substringBefore('|')?.toIntOrNull() ?: 0 } }
    val newSum = files.sumOf { songStars(sp, it.name) }
    var bonus = sp.getInt("legacy_stars_bonus", 0)
    if (oldSum - newSum > bonus) bonus = oldSum - newSum
    val canonical = canonicalStarTotal(listOf(
        newSum, newSum + bonus,
        sp.getInt("stars_total_floor", 0),
        sp.getInt("v16_gate_stars", 0),
        sp.getInt("v35_canonical_stars", 0),
        sp.getInt("v35_stars", 0),
        sp.getInt("sb_restored_stars", 0),
        sp.getInt("sb_restored_earned", 0),
    ))
    if (bonus != sp.getInt("legacy_stars_bonus", 0) ||
        canonical > sp.getInt("v35_canonical_stars", 0) ||
        canonical > sp.getInt("v16_gate_stars", 0) ||
        canonical > sp.getInt("stars_total_floor", 0)) {
        sp.edit()
            .putInt("legacy_stars_bonus", bonus)
            .putInt("v35_canonical_stars", canonical)
            .putInt("v35_stars", canonical)
            .putInt("v16_gate_stars", canonical)
            .putInt("stars_total_floor", canonical)
            .apply()
    }
    // Grandfather snapshots run on the canonical number (display and
    // gate are the same now), then the V35 snapshot freezes whatever
    // canonical stars have unlocked so nothing can ever re-lock.
    ensureV16Grandfather(sp, canonical)
    ensureV17Grandfather(sp, canonical)
    ensureV35Grandfather(sp, canonical)
    return canonical
}

/** Displayed total stars = canonical stars. */
fun totalStars(sp: SharedPreferences, files: List<File>): Int = canonicalStars(sp, files)

/** Earned stars = canonical stars (one source; the raw one-difficulty
 *  sum is [localSongStars] for anyone who needs the un-floored count). */
fun earnedStars(sp: SharedPreferences, files: List<File>): Int = canonicalStars(sp, files)

/** Raw stars from songs currently in the library, 5 max per song, no
 *  legacy bonus, no floors. Not a gate/display source any more. */
fun localSongStars(sp: SharedPreferences, files: List<File>): Int =
    files.sumOf { songStars(sp, it.name) }

/** Gate stars = canonical stars. */
fun gateStars(sp: SharedPreferences, files: List<File>): Int = canonicalStars(sp, files)

/** Canonical stars for surfaces without the file list (pickers, shop):
 *  the max of every stored star pref, including restored floors, so a
 *  restored 84 unlocks before home has recomputed anything. Ratchets
 *  the stored prefs up to that max. -1 only when no star pref exists
 *  at all (brand-new player, canonical not yet computed). */
fun gateStarsStored(sp: SharedPreferences): Int {
    val keys = listOf("v35_canonical_stars", "v35_stars", "v16_gate_stars", "stars_total_floor",
        "sb_restored_stars", "sb_restored_earned")
    if (keys.none { sp.contains(it) }) return -1
    val canonical = canonicalStarTotal(keys.map { sp.getInt(it, 0) })
    if (canonical > sp.getInt("v35_canonical_stars", 0) ||
        canonical > sp.getInt("v16_gate_stars", 0) ||
        canonical > sp.getInt("stars_total_floor", 0)) {
        sp.edit()
            .putInt("v35_canonical_stars", canonical)
            .putInt("v35_stars", canonical)
            .putInt("v16_gate_stars", canonical)
            .putInt("stars_total_floor", canonical)
            .apply()
    }
    return canonical
}

/** Canonical stars to enforce when the caller only has a stars:Int:
 *  whichever is higher, the stored canonical or the value passed in
 *  (itself canonical from totalStars/gateStars) — display and gates
 *  agree by construction. */
fun effectiveGateStars(sp: SharedPreferences, displayStars: Int): Int =
    max(gateStarsStored(sp), displayStars)

// ---- V16 grandfathering -------------------------------------------------
// Raising every gate must never take anything away. On the first V16 run
// (first totalStars call, i.e. home at launch) we snapshot everything the
// player had already unlocked under the V15 gates at their displayed
// total — avatars, set banners, skins, tap/trail/share-frame, vinyls,
// tour venues — plus whatever is currently equipped, and those ids stay
// unlocked forever regardless of the new gates. A fresh player snapshots
// only the free defaults, so the legacy bonus can no longer unlock most
// of the game for anyone new. Frozen V15 gate values live below; do not
// "update" them when gates move again — add a new snapshot instead.
private val V15_AVATAR_GATES = listOf(
    0, 4, 8, 12, 16, 20, 24, 28, 32, 36, 40, 44, 48, 53, 58, 62, 67, 72,
    76, 81, 86, 90, 95, 100, 104, 109, 114, 118, 123, 128)
private val V15_SKIN_NEED = listOf(0, 16, 28, 40, 56, 72, 88, 112)
private val V15_TAP_NEED = listOf(0, 12, 32, 64)
private val V15_TRAIL_NEED = listOf(0, 16, 40, 80)
private val V15_FRAME_NEED = listOf(0, 20, 48, 100)
private val V15_VINYL_NEED = listOf(0, 8, 24, 36, 48, 60, 72, 96, 120)
private val V15_TOUR_GATES = listOf(0, 4, 10, 18, 28, 40, 56, 76, 100, 128)

/** V16 tour venue gates (Profile's VENUES thresholds, spread 128 -> 275).
 *  Integrator: VENUES[i].first should become TOUR_GATES[i], Tour should
 *  receive gateStars(sp, files), and a venue counts as reached when
 *  [tourUnlocked] says so (grandfathered venues stay reached). */
val TOUR_GATES = listOf(0, 15, 42, 75, 118, 172, 240, 330, 450, 600)

/** V16 record-vinyl gates (Profile's VINYLS needs, spread 120 -> 240).
 *  Integrator: VINYLS[i].second should become VINYL_NEED_V16[i] and the
 *  collection check should use [vinylUnlocked]. */
val VINYL_NEED = listOf(0, 28, 80, 125, 175, 230, 295, 375, 470, 560, 660, 780) // V36 records appended
/** V17 cassette shells gate on the same ladder as records (parallel hero collections). */
val CASSETTE_NEED = VINYL_NEED

/** One-time V16 snapshot. [displayStars] must be the DISPLAYED total
 *  (totalStars), never gate stars. Returns true if it ran now. Safe to
 *  call on every launch; only the first call writes. Integrator may call
 *  it explicitly in MainActivity onCreate with totalStars(sp, songs) —
 *  totalStars already does, so that is belt-and-braces only. */
fun ensureV16Grandfather(sp: SharedPreferences, displayStars: Int): Boolean {
    if (sp.getBoolean("v16_gf_done", false)) return false
    fun unlocked(needs: List<Int>, equipped: Int): Set<String> =
        needs.indices.filter { displayStars >= needs[it] ||
                (it == equipped && !TempUnlock.ALL) }
            .map { it.toString() }.toSet()
    val avatars = unlocked(V15_AVATAR_GATES, sp.getInt("avatar", 0).coerceIn(0, 29))
    // a set banner was unlocked when its whole set was (old gates), or is equipped
    val banners = (0 until 5).filter { s ->
        (0 until 6).all { displayStars >= V15_AVATAR_GATES[s * 6 + it] } ||
            !TempUnlock.ALL && (sp.getInt("banner_id", -1) == s || sp.getInt("banner", -1) == s)
    }.map { it.toString() }.toSet()
    sp.edit()
        .putStringSet("v16_gf_avatars", avatars)
        .putStringSet("v16_gf_banners", banners)
        .putStringSet("v16_gf_skins", unlocked(V15_SKIN_NEED, sp.getInt("skin", 0)))
        .putStringSet("v16_gf_tap", unlocked(V15_TAP_NEED, sp.getInt("tap", 0)))
        .putStringSet("v16_gf_trail", unlocked(V15_TRAIL_NEED, sp.getInt("trail", 0)))
        .putStringSet("v16_gf_frame", unlocked(V15_FRAME_NEED, sp.getInt("frame", 0)))
        .putStringSet("v16_gf_vinyl", unlocked(V15_VINYL_NEED, sp.getInt("vinyl", 0)))
        .putStringSet("v16_gf_tour", unlocked(V15_TOUR_GATES, -1))
        .putInt("v16_gf_stars", displayStars)
        .putBoolean("v16_gf_done", true)
        .commit()
    return true
}

/** Grandfathered indices for a kind: "avatars", "banners", "skins",
 *  "tap", "trail", "frame", "vinyl", "tour". Empty before the snapshot. */
fun v16Grandfathered(sp: SharedPreferences, kind: String): Set<Int> =
    sp.getStringSet("v16_gf_$kind", emptySet()).orEmpty()
        .mapNotNull { it.toIntOrNull() }.toSet()

// ---- V17 grandfathering -------------------------------------------------
// V17 raises every star gate hard (first non-default unlock >10 stars in
// every category; ladders spread for a growing library). Same rule as
// V16: raising gates never takes anything away. On the first V17 run we
// snapshot everything unlocked under the frozen V16 gates at the player's
// GATE stars (earned, no legacy bonus), plus V16-grandfathered ids and
// whatever is equipped. Shop items need no snapshot: owned items equip
// forever and gates only block new purchases. Frozen V16 values below;
// do not update them when gates move again — add a new snapshot instead.
private val V16_AVATAR_GATES = listOf(
    0, 6, 12, 20, 28, 36, 45, 55, 65, 75, 85, 95, 105, 118, 130, 142, 155, 168,
    180, 192, 205, 218, 232, 245, 255, 268, 280, 292, 305, 320)
private val V16_SKIN_NEED = listOf(0, 24, 48, 75, 105, 140, 185, 240)
private val V16_TAP_NEED = listOf(0, 20, 55, 110)
private val V16_TRAIL_NEED = listOf(0, 28, 75, 140)
private val V16_FRAME_NEED = listOf(0, 35, 90, 175)
private val V16_VINYL_NEED = listOf(0, 16, 48, 72, 96, 125, 155, 195, 240)
private val V16_TOUR_GATES = listOf(0, 8, 20, 36, 56, 80, 110, 150, 205, 275)

/** One-time V17 snapshot. [gateStars] must be earned gate stars, never the
 *  displayed total. Safe to call on every launch; only the first writes. */
fun ensureV17Grandfather(sp: SharedPreferences, gateStars: Int): Boolean {
    if (sp.getBoolean("v17_gf_done", false)) return false
    fun unlocked(kind: String, needs: List<Int>, equipped: Int): Set<String> =
        needs.indices.filter { gateStars >= needs[it] ||
            (it == equipped && !TempUnlock.ALL) ||
            it in v16Grandfathered(sp, kind) }.map { it.toString() }.toSet()
    val lv = level(sp); val medals = v13MedalCount(sp)
    val avatars = (0 until 30).filter { i ->
        gateStars >= V16_AVATAR_GATES[i] &&
            lv >= avatarLevelGate(i) && medals >= avatarMedalGate(i) ||
            i in v16Grandfathered(sp, "avatars") ||
            (!TempUnlock.ALL && sp.getInt("avatar", 0) == i)
    }.map { it.toString() }.toSet()
    val banners = (0 until 5).filter { set ->
        (0 until 6).all { (set * 6 + it).toString() in avatars } ||
            set in v16Grandfathered(sp, "banners")
    }.map { it.toString() }.toSet()
    sp.edit()
        .putStringSet("v17_gf_avatars", avatars)
        .putStringSet("v17_gf_banners", banners)
        .putStringSet("v17_gf_skins", unlocked("skins", V16_SKIN_NEED, sp.getInt("skin", 0)))
        .putStringSet("v17_gf_tap", unlocked("tap", V16_TAP_NEED, sp.getInt("tap", 0)))
        .putStringSet("v17_gf_trail", unlocked("trail", V16_TRAIL_NEED, sp.getInt("trail", 0)))
        .putStringSet("v17_gf_frame", unlocked("frame", V16_FRAME_NEED, sp.getInt("frame", 0)))
        .putStringSet("v17_gf_vinyl", unlocked("vinyl", V16_VINYL_NEED, sp.getInt("vinyl", 0)))
        .putStringSet("v17_gf_tour", unlocked("tour", V16_TOUR_GATES, -1))
        // cassette is new in V17: only the free shell (and an equipped id,
        // which cannot exist pre-V17) is grandfathered.
        .putStringSet("v17_gf_cassette", if (TempUnlock.ALL) setOf("0")
            else setOf("0", sp.getInt("cassette", 0).toString()))
        .putInt("v17_gf_stars", gateStars)
        .putBoolean("v17_gf_done", true)
        .commit()
    return true
}

/** V17-grandfathered indices for a kind (same kinds as [v16Grandfathered]
 *  plus "cassette"). Empty before the snapshot. */
fun v17Grandfathered(sp: SharedPreferences, kind: String): Set<Int> =
    sp.getStringSet("v17_gf_$kind", emptySet()).orEmpty()
        .mapNotNull { it.toIntOrNull() }.toSet()

// ---- V35 grandfathering -------------------------------------------------
// Canonical stars already include every floor, so nothing unlocked by
// stars can re-lock. This snapshot is the belt to that braces: on the
// first V35 canonical computation, freeze everything canonical stars
// (plus older grandfather sets and equipped items) have unlocked,
// avatars/banners included, under v35_gf_<kind>.

/** One-time V35 snapshot at [canonical] stars. Safe every launch. */
fun ensureV35Grandfather(sp: SharedPreferences, canonical: Int): Boolean {
    if (sp.getBoolean("v35_gf_done", false)) return false
    fun unlocked(kind: String, needs: List<Int>, equipped: Int): Set<String> =
        needs.indices.filter { canonical >= needs[it] ||
            (it == equipped && !TempUnlock.ALL) ||
            it in v16Grandfathered(sp, kind) || it in v17Grandfathered(sp, kind) }
            .map { it.toString() }.toSet()
    val lv = level(sp); val medals = v13MedalCount(sp)
    val avatars = (0 until 30).filter { i ->
        canonical >= avatarGate(i) && lv >= avatarLevelGate(i) &&
            medals >= avatarMedalGate(i) ||
            i in v16Grandfathered(sp, "avatars") ||
            i in v17Grandfathered(sp, "avatars") ||
            (!TempUnlock.ALL && sp.getInt("avatar", 0) == i)
    }.map { it.toString() }.toSet()
    val banners = (0 until 5).filter { set ->
        (0 until 6).all { (set * 6 + it).toString() in avatars } ||
            set in v16Grandfathered(sp, "banners") ||
            set in v17Grandfathered(sp, "banners")
    }.map { it.toString() }.toSet()
    sp.edit()
        .putStringSet("v35_gf_avatars", avatars)
        .putStringSet("v35_gf_banners", banners)
        .putStringSet("v35_gf_skins", unlocked("skins", SKINS.map { it.need }, sp.getInt("skin", 0)))
        .putStringSet("v35_gf_tap", unlocked("tap", TAP_NEED, sp.getInt("tap", 0)))
        .putStringSet("v35_gf_trail", unlocked("trail", TRAIL_NEED, sp.getInt("trail", 0)))
        .putStringSet("v35_gf_frame", unlocked("frame", FRAME_NEED, sp.getInt("frame", 0)))
        .putStringSet("v35_gf_vinyl", unlocked("vinyl", VINYL_NEED, sp.getInt("vinyl", 0)))
        .putStringSet("v35_gf_cassette", unlocked("cassette", CASSETTE_NEED, sp.getInt("cassette", 0)))
        .putStringSet("v35_gf_tour", unlocked("tour", TOUR_GATES, -1))
        .putInt("v35_gf_stars", canonical)
        .putBoolean("v35_gf_done", true)
        .commit()
    return true
}

/** V35-grandfathered indices for a kind (same kinds as
 *  [v17Grandfathered]). Empty before the snapshot. */
fun v35Grandfathered(sp: SharedPreferences, kind: String): Set<Int> =
    sp.getStringSet("v35_gf_$kind", emptySet()).orEmpty()
        .mapNotNull { it.toIntOrNull() }.toSet()

private fun collectionUnlocked(
    sp: SharedPreferences, kind: String, index: Int, need: Int, displayStars: Int,
): Boolean = index in v16Grandfathered(sp, kind) ||
    index in v17Grandfathered(sp, kind) ||
    index in v35Grandfathered(sp, kind) ||
    effectiveGateStars(sp, displayStars) >= need

/** Generic collection unlock by grandfather kind — CollectionCarousel uses
 *  this so grandfathered items never show locked there (the V16 bug: it
 *  locked purely on stars < needs). */
fun collUnlocked(sp: SharedPreferences, kind: String, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collUnlockedReal(sp, kind, index, displayStars))

/** Real collection ownership, ignoring the V37 temp unlock. Completion
 *  rewards count this, so the flag can never mint a claim. */
fun collUnlockedReal(sp: SharedPreferences, kind: String, index: Int, displayStars: Int): Boolean {
    val need = when (kind) {
        "skins" -> SKINS.getOrNull(index)?.need
        "vinyl" -> VINYL_NEED.getOrNull(index)
        "cassette" -> CASSETTE_NEED.getOrNull(index)
        "tap" -> TAP_NEED.getOrNull(index)
        "trail" -> TRAIL_NEED.getOrNull(index)
        "frame" -> FRAME_NEED.getOrNull(index)
        "tour" -> TOUR_GATES.getOrNull(index)
        else -> null
    } ?: Int.MAX_VALUE
    return collectionUnlocked(sp, kind, index, need, displayStars)
}

fun cassetteUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "cassette", index, CASSETTE_NEED.getOrNull(index) ?: Int.MAX_VALUE, displayStars))

/** Collection unlock checks for integrator surfaces (CollectionCarousel):
 *  grandfathered OR gate stars meet the new need. [displayStars] is the
 *  totalStars value the surface already has. */
fun skinUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "skins", index, SKINS.getOrNull(index)?.need ?: Int.MAX_VALUE, displayStars))
fun tapUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "tap", index, TAP_NEED.getOrNull(index) ?: Int.MAX_VALUE, displayStars))
fun trailUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "trail", index, TRAIL_NEED.getOrNull(index) ?: Int.MAX_VALUE, displayStars))
fun shareFrameUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "frame", index, FRAME_NEED.getOrNull(index) ?: Int.MAX_VALUE, displayStars))
fun vinylUnlocked(sp: SharedPreferences, index: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "vinyl", index, VINYL_NEED.getOrNull(index) ?: Int.MAX_VALUE, displayStars))
fun tourUnlocked(sp: SharedPreferences, venue: Int, displayStars: Int): Boolean =
    TempUnlock.allows(collectionUnlocked(sp, "tour", venue, TOUR_GATES.getOrNull(venue) ?: Int.MAX_VALUE, displayStars))
fun skinned(th: Th, sp: SharedPreferences): Th { val raw = sp.getInt("skin", 0); val id = if (SKINS.getOrNull(raw)?.name in listOf("Pixel","Sunset","Diamond")) 0 else raw; val s = SKINS.getOrElse(id) { SKINS[0] }; val tap = if (sp.getInt("tap",0) in listOf(4,5)) 0 else sp.getInt("tap",0); return if (s.colors.isEmpty()) Th(deepening(th.stages[0]), th.bg, th.cover, th.marks, 0, tap, sp.getInt("trail", 0)) else Th(s.colors, th.bg, th.cover, th.marks, id, tap, sp.getInt("trail", 0)) }
@Composable fun SkinPicker(sp: SharedPreferences, stars: Int) {
    var pick by remember { mutableIntStateOf(sp.getInt("skin", 0)) }
    Column(Modifier.fillMaxWidth()) {
        Section("Tile look", "layers")
        val ms = frameMs()
        SKINS.withIndex().chunked(4).forEach { rowItems ->
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), Arrangement.spacedBy(14.dp)) {
                rowItems.forEach { (i, k) ->
                    // V16: gate stars / grandfathered / currently equipped — never the displayed total alone
                    val open = skinUnlocked(sp, i, stars) || i == pick
                    Column(Modifier.weight(1f).clickable(enabled = open) { pick = i; sp.edit().putInt("skin", i).apply() }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(Modifier.fillMaxWidth().height(76.dp)) {
                            val c = k.colors.firstOrNull() ?: Color(0xFF2D8CFF); val face = Path().apply { addRoundRect(RoundRect(3f, 3f, size.width - 3f, size.height - 3f, CornerRadius(18f))) }
                            drawPath(face, c); skinTile(i, face, 3f, 3f, size.width - 3f, size.height - 3f, c, 1f, ms)
                            if (i == pick) drawPath(face, Color.White, style = Stroke(5f))
                            if (!open) drawPath(face, Color.Black.copy(alpha = .6f))
                        }
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!open) { Ico("lock", Color.White.copy(alpha = .5f), 14.dp); Ico("star", Mat.Gold, 14.dp) }
                            Text(if (open) k.name else "${k.need}", color = Mat.Cream.copy(alpha = if (open) 1f else .5f), fontFamily = Display, fontSize = 11.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
                repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}


/** One hue from the cover, getting richer and deeper stage by stage. Grey art stays grey. */
fun deepening(c: Color): List<Color> {
    val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    val grey = hsv[1] < .15f
    return listOf(.32f to 1f, .48f to .97f, .64f to .93f, .8f to .86f, .95f to .76f).map { (s, v) ->
        Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], if (grey) hsv[1] else s, if (grey) v - .25f else v))) }
}

// ---------- tap effects and swipe trails ----------
val TAP_FX = listOf("Ring", "Sparks", "Notes", "Stars", "Hearts", "Bolts")
val TRAILS = listOf("Comet", "Ribbon", "Sparkle", "Rainbow", "Electric", "Gold Dust")
val FRAMES = listOf("None", "Gold", "Ember", "Neon", "Ripple", "Electric", "Sunset")
// V16: spread wider (was 64/80/100); checked via tapUnlocked/trailUnlocked/shareFrameUnlocked
// V36: appended indices only — equipped/grandfathered ids never move.
val TAP_NEED = listOf(0, 32, 95, 200, 300, 430)
val TRAIL_NEED = listOf(0, 45, 130, 250, 360, 500)
val FRAME_NEED = listOf(0, 60, 160, 320, 420, 560, 700)
fun DrawScope.tapFx(kind: Int, c: Offset, age: Float, w: Float, col: Color, seed: Int) {
    val fade = 1f - age
    when (kind) {
        1 -> for (i in 0..13) { val an = i * .449f + seed; val r0 = w * (.2f + age * .3f); val r1 = r0 + w * (.25f + .2f * (i % 3)) * fade
            drawLine(col.copy(alpha = fade), Offset(c.x + cos(an) * r0, c.y + sin(an) * r0 * .7f), Offset(c.x + cos(an) * r1, c.y + sin(an) * r1 * .7f), 5f, StrokeCap.Round) }
        2 -> for (i in 0..4) { val an = -PI.toFloat() * (.15f + .7f * i / 4f); val d = w * (.2f + .45f * age); val o = Offset(c.x + cos(an) * d * 1.3f, c.y + sin(an) * d * .8f + age * age * w * .25f); val r = w * .06f * (1f - age * .4f); val col = Color.White.copy(alpha = fade)
            drawOval(col, Offset(o.x - r * 1.2f, o.y - r * .8f), androidx.compose.ui.geometry.Size(r * 2.4f, r * 1.6f)); drawLine(col, Offset(o.x + r * 1.1f, o.y), Offset(o.x + r * 1.1f, o.y - r * 3f), 4f, StrokeCap.Round); drawLine(col, Offset(o.x + r * 1.1f, o.y - r * 3f), Offset(o.x + r * 2.2f, o.y - r * 2f), 4f, StrokeCap.Round) }
        3 -> for (i in 0..5) { val an = i * 1.047f + age * 3; val o = Offset(c.x + cos(an) * age * w * .9f, c.y + sin(an) * age * w * .6f - age * 40f); val k = w * .11f * fade
            drawLine(col.copy(alpha = fade), Offset(o.x - k, o.y), Offset(o.x + k, o.y), 5f, StrokeCap.Round); drawLine(col.copy(alpha = fade), Offset(o.x, o.y - k), Offset(o.x, o.y + k), 5f, StrokeCap.Round) }
        4 -> for (i in 0..5) { val an = -PI.toFloat() * (.15f + .7f * i / 5f); val d = w * (.15f + .5f * age)
            val o = Offset(c.x + cos(an) * d * 1.25f, c.y + sin(an) * d * .8f - age * w * .18f); val r = w * .075f * (1f - age * .35f)
            val heart = Path().apply { moveTo(o.x, o.y + r * 1.25f)
                cubicTo(o.x - r * 1.7f, o.y + r * .1f, o.x - r * .8f, o.y - r * 1.15f, o.x, o.y - r * .35f)
                cubicTo(o.x + r * .8f, o.y - r * 1.15f, o.x + r * 1.7f, o.y + r * .1f, o.x, o.y + r * 1.25f); close() }
            drawPath(heart, Color(0xFFFF4F9A).copy(alpha = fade)) }
        5 -> for (i in 0..7) { val an = i * .785f + seed; val r0 = w * (.12f + age * .25f)
            var prev = Offset(c.x + cos(an) * r0, c.y + sin(an) * r0 * .7f)
            for (seg in 1..3) { val rr = r0 + w * .16f * seg * fade; val aa = an + (if (seg % 2 == 0) .22f else -.22f)
                val next = Offset(c.x + cos(aa) * rr, c.y + sin(aa) * rr * .7f)
                drawLine(Color(0xFF7FE7FF).copy(alpha = fade), prev, next, 4.5f, StrokeCap.Round); prev = next } }
        else -> for (i in 0..9) { val an = i * .628f + seed; drawCircle(col.copy(alpha = fade), 7f * fade + 1f, Offset(c.x + cos(an) * age * w * .7f, c.y + sin(an) * age * w * .5f - age * 70f)) }
    }
}
fun DrawScope.swipeTrail(kind: Int, from: Offset, to: Offset, fade: Float, col: Color, w: Float) {
    val n = 14; fun pt(t: Float) = Offset(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)
    val nx = -(to.y - from.y); val ny = to.x - from.x; val len = max(1f, hypot(nx, ny))
    for (i in 1..n) { val t = i / n.toFloat(); val a = pt(t); val b = pt(t - 1f / n); val al = fade * t
        when (kind) {
            1 -> for (s in listOf(-1f, 1f)) { val o = sin(t * 14f) * s * w * .35f; drawLine(col.copy(alpha = al), Offset(a.x + nx / len * o, a.y + ny / len * o), Offset(b.x + nx / len * o, b.y + ny / len * o), w * .12f, StrokeCap.Round) }
            2 -> drawCircle(Color.White.copy(alpha = al), w * .1f * t + 2f, Offset(a.x + sin(i * 5f) * w * .3f, a.y + cos(i * 3f) * w * .3f))
            3 -> for ((k, rc) in listOf(Color(0xFFFF5C5C), Color(0xFFFFC53D), Color(0xFF7CFFB0), Color(0xFF5CA8FF)).withIndex()) { val o = (k - 1.5f) * w * .14f; drawLine(rc.copy(alpha = al), Offset(a.x + nx / len * o, a.y + ny / len * o), Offset(b.x + nx / len * o, b.y + ny / len * o), w * .1f, StrokeCap.Round) }
            4 -> { val jag = sin(i * 12.9898f) * w * .30f
                drawLine(Color(0xFF7FE7FF).copy(alpha = al), Offset(a.x + nx / len * jag, a.y + ny / len * jag), Offset(b.x - nx / len * jag * .6f, b.y - ny / len * jag * .6f), w * .09f, StrokeCap.Round)
                if (i % 3 == 0) drawCircle(Color.White.copy(alpha = al), w * .05f + 1.5f, Offset(a.x + nx / len * jag, a.y + ny / len * jag)) }
            5 -> { drawLine(Color(0xFFFFC53D).copy(alpha = al * .8f), a, b, w * .16f * t, StrokeCap.Round)
                drawCircle(Color(0xFFFFF3B0).copy(alpha = al), w * .07f * t + 1.5f,
                    Offset(a.x + sin(i * 7.3f) * w * .34f, a.y + cos(i * 5.1f) * w * .34f))
                if (i % 4 == 0) { val o = Offset(a.x + sin(i * 3.7f) * w * .4f, a.y + cos(i * 2.9f) * w * .4f); val k = w * .09f * t
                    drawLine(Color(0xFFFFE08A).copy(alpha = al), Offset(o.x - k, o.y), Offset(o.x + k, o.y), 2.6f)
                    drawLine(Color(0xFFFFE08A).copy(alpha = al), Offset(o.x, o.y - k), Offset(o.x, o.y + k), 2.6f) } }
            else -> drawLine(col.copy(alpha = al * .8f), a, b, w * .25f * t, StrokeCap.Round)
        } }
}

/**
 * V37: the streak XP is part of the ONE daily reward — the daily
 * chest (V36.kt) pays chest XP + this streak bonus in a single claim.
 * The old separate streak ceremony/popup and its second XP grant are
 * gone; streakClaimDay is still written by the chest claim so restore
 * and the server claim registration keep working.
 */
fun streakReward(sp: SharedPreferences) = 10 * streak(sp).coerceIn(0, 7)
