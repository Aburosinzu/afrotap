package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * V36 slice C — progression/cosmetics.
 *
 * Restore design (no new SQL): the deployed coin ledger validates exact
 * shop prices / mission amounts server-side (RESTORE.sql), so a NEW
 * coin-priced item or coin claim would be rejected on sync and un-owned /
 * reversed. Everything new therefore rides the existing restore paths:
 *  - new cosmetics are star/level/medal-gated (price 0 in the one
 *    V13_CATALOG; gates/prices still read through v13GateLabel /
 *    v13PriceLabel, the one source) or granted as rewards;
 *  - rewards pay XP (a max-merged state-blob counter, so two phones
 *    claiming offline cannot double-pay) plus cosmetic unlocks;
 *  - every claim is a mark in "v13_grants" (union-merged in the state
 *    blob) written BEFORE the reward, and owned items live in
 *    "v13_owned" (now union-merged in the blob too, Backend.kt);
 *  - equipped ids ride the blob's equipped section (Backend
 *    EQUIP_STR_KEYS covers the new kinds).
 * Claim marks: v36_chest_<day>, v36_complete_<group>,
 * v36_event_<seasonKey>_<missionId>, v36_event_all_<seasonKey>,
 * v36_own_<itemId> (reward-granted ownership).
 */

/** True if [mark] was already claimed locally or confirmed by the server
 *  ledger under the same name (belt and braces; marks normally ride the
 *  state blob, not the ledger). */
fun v36Claimed(sp: SharedPreferences, mark: String): Boolean =
    v13GrantMarked(sp, mark) || v35ServerClaimed(sp, mark)

/** Grant ownership of a catalog item as a reward (animated frames, theme
 *  members, completion exclusives). Idempotent; returns true if newly
 *  granted. The mark + owned set both restore via the state blob, and
 *  v13IsOwned honours the mark even before the owned set is rebuilt. */
fun v36GrantItem(sp: SharedPreferences, itemId: String): Boolean {
    val item = v13Item(itemId) ?: return false
    val fresh = !v36Claimed(sp, "v36_own_$itemId") && itemId !in
        sp.getStringSet("v13_owned", emptySet()).orEmpty()
    v13MarkGrant(sp, "v36_own_$itemId")
    val owned = sp.getStringSet("v13_owned", emptySet()).orEmpty().toMutableSet()
    if (owned.add(item.id)) sp.edit().putStringSet("v13_owned", owned).commit()
    return fresh
}


// ---------------------------------------------------------------- daily chest

/** 7-day streak chest: one claim per day, reward tier follows the daily
 *  streak's position in the 7-day cycle (day 7 is the big chest and, the
 *  first time, unlocks the Ripple frame). Playing today opens the chest;
 *  the streak only sets the tier, so a broken streak never locks it. */
val V36_CHEST_XP = listOf(20, 30, 40, 55, 70, 90, 150)

fun v36ChestTier(sp: SharedPreferences): Int =
    ((streak(sp) - 1).coerceAtLeast(0) % 7) + 1

fun v36ChestPlayedToday(sp: SharedPreferences): Boolean =
    dailyDone(sp) || sp.getInt("d_plays_${today()}", 0) > 0 ||
        sp.getLong("streakDay", -9) == today()

fun v36ChestClaimedToday(sp: SharedPreferences): Boolean =
    sp.getLong("v36_chest_day", -9) == today() ||
        sp.getLong("streakClaimDay", -9) == today() ||
        v36Claimed(sp, "v36_chest_${today()}")

/** V37 ONE daily reward: chest tier XP + streak bonus XP, paid in a
 *  single grant by the single daily claim. Pure, unit-tested. */
fun v37DailyRewardXp(tier: Int, streakDays: Int): Int =
    V36_CHEST_XP[(tier - 1).coerceIn(0, 6)] +
        10 * streakDays.coerceIn(0, 7)

/** Claim today's chest. Returns XP paid (0 = already claimed / not played
 *  yet). The day mark commits before XP moves; the mark and the
 *  v36_chest_day pref both restore (grants union + streak-section max),
 *  so clear-data + restore + re-claim pays nothing. */
fun v36ClaimChest(sp: SharedPreferences): Int {
    if (v36ChestClaimedToday(sp) || !v36ChestPlayedToday(sp)) return 0
    val day = today()
    if (!v13MarkGrant(sp, "v36_chest_$day")) return 0
    // Both day marks commit before XP moves: v36_chest_day and the
    // legacy streakClaimDay (restore max-merge + server claim key),
    // so the merged reward claims once and a clear-data restore
    // cannot pay it again. A day already paid by the old streak
    // ceremony also counts as claimed (v36ChestClaimedToday).
    sp.edit().putLong("v36_chest_day", day)
        .putLong("streakClaimDay", day).commit()
    val tier = v36ChestTier(sp)
    val xp = v37DailyRewardXp(tier, streak(sp))
    grantXp(sp, xp)
    if (tier == 7) v36GrantItem(sp, "frame_ripple")
    return xp
}

@Composable fun V36DailyChestCard(sp: SharedPreferences) {
    var rev by remember { mutableIntStateOf(0) }
    val tier = remember(rev) { v36ChestTier(sp) }
    val claimed = remember(rev) { v36ChestClaimedToday(sp) }
    val played = remember(rev) { v36ChestPlayedToday(sp) }
    val xp = v37DailyRewardXp(tier, streak(sp))
    Section("Daily chest", "chest")
    GameCard(Modifier.fillMaxWidth(), glow = !claimed && played) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).gameSurface(Mat.Burgundy, radius = 15.dp),
                Alignment.Center) {
                ChunkyIcon("chest", if (tier == 7) Mat.Gold else Mat.Cream, 28.dp)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                NoClipTitle(
                    if (tier == 7) "Day 7 chest" else "Day $tier chest",
                    color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1)
                Text(
                    when {
                        claimed -> "Claimed · back tomorrow"
                        !played -> "Play a song today to open it"
                        tier == 7 -> "+$xp XP · Ripple frame"
                        else -> "+$xp XP · ${streak(sp)} day streak"
                    },
                    color = Mat.Cream.copy(alpha = .65f),
                    fontFamily = Display, fontSize = 11.sp, maxLines = 2)
            }
            when {
                claimed -> ChunkyIcon("check", Mat.Rose, 24.dp)
                played -> GameChip("Claim", selected = true, iconKind = "gem") {
                    if (v36ClaimChest(sp) > 0) { Sfx.play("unlock", .55f); rev++ }
                }
                else -> ChunkyIcon("lock", Mat.Cream.copy(alpha = .5f), 22.dp)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in 1..7) {
                val done = d < tier || (d == tier && claimed)
                val now = d == tier && !claimed
                Box(Modifier.weight(1f).height(34.dp)
                    .gameSurface(
                        when { done -> Mat.Burgundy; now -> Mat.Rose; else -> Mat.PanelHi },
                        radius = 10.dp),
                    Alignment.Center) {
                    if (done) ChunkyIcon("check", Mat.Cream, 16.dp)
                    else Text(if (d == 7) "7" else "$d",
                        color = if (now) Mat.OnAccent else Mat.Cream.copy(alpha = .7f),
                        fontFamily = Display, fontSize = 12.sp)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

// ---------------------------------------------------------------- completion

/** One completable collection. [grantItem] unlocks on claim (exclusive
 *  route; most also have a star gate). Claim once ever per group. */
class V36Group(
    val id: String, val title: String, val icon: String,
    val got: Int, val total: Int, val xp: Int,
    val grantItem: String? = null,
) {
    val complete: Boolean get() = total > 0 && got >= total
    val mark: String get() = "v36_complete_$id"
}

fun v36GroupClaimed(sp: SharedPreferences, g: V36Group): Boolean =
    v36Claimed(sp, g.mark)

/** Claim a completed group's reward once. Mark commits before XP/item. */
fun v36ClaimGroup(sp: SharedPreferences, g: V36Group): Boolean {
    if (!g.complete || v36GroupClaimed(sp, g)) return false
    if (!v13MarkGrant(sp, g.mark)) return false
    grantXp(sp, g.xp)
    g.grantItem?.let { v36GrantItem(sp, it) }
    return true
}

private fun v36KindGroup(
    sp: SharedPreferences, kind: V13Kind, id: String, xp: Int,
    grantItem: String? = null,
): V36Group {
    // core set only: seasonal stock rotates and never blocks completion
    val items = v13Items(kind).filter { it.season == null }
    return V36Group(id, kind.label, kind.icon,
        items.count { v13IsOwnedReal(sp, it) }, items.size, xp, grantItem)
}

private fun v36CollCount(
    sp: SharedPreferences, stars: Int, kind: String, total: Int, key: String,
): Int {
    val equipped = sp.getInt(key, 0)
    // Real ownership only: the V37 temp unlock (and a temp-equipped
    // index) must never complete a group or mint its reward.
    val removed = when (kind) {
        "skins" -> setOf(5, 9, 10); "vinyl" -> setOf(3, 11)
        "tap" -> setOf(4, 5); "frame" -> setOf(2, 6); else -> emptySet() }
    return (0 until total).filter { it !in removed }.count {
        collUnlockedReal(sp, kind, it, stars) ||
            (it == equipped && !TempUnlock.ALL)
    }
}

/** Every completable set: avatar sets, cosmetic kinds, and the star-gated
 *  collection categories. Artist sets keep their own card in Journey
 *  (dynamic per artist) and claim through the same mark discipline. */
fun v36CompletionGroups(sp: SharedPreferences, stars: Int): List<V36Group> {
    val out = ArrayList<V36Group>()
    AVATAR_SETS.forEachIndexed { i, set ->
        out.add(V36Group(
            "avatar_${set.name.lowercase().replace("-", "")}",
            "${set.name} avatars", "ticket",
            setUnlockedCountReal(sp, i, stars), 6, 100 + 50 * i,
            grantItem = if (i == AVATAR_SETS.lastIndex) "frame_goldanim" else null))
    }
    out.add(v36KindGroup(sp, V13Kind.FRAME, "frames", 200))
    out.add(v36KindGroup(sp, V13Kind.NOTE, "notes", 150))
    out.add(v36KindGroup(sp, V13Kind.COMBO, "combo", 150))
    out.add(v36KindGroup(sp, V13Kind.JUDGE, "judge", 150))
    out.add(V36Group("tile", "Tile looks", "layers",
        v36CollCount(sp, stars, "skins", SKINS.size, "skin"), SKINS.size - 3, 200))
    out.add(V36Group("record", "Records", "disc",
        v36CollCount(sp, stars, "vinyl", VINYLS.size, "vinyl"), VINYLS.size - 2, 200))
    out.add(V36Group("tap", "Tap effects", "sparks",
        v36CollCount(sp, stars, "tap", TAP_FX.size, "tap"), TAP_FX.size - 2, 120))
    out.add(V36Group("trail", "Swipe trails", "wave",
        v36CollCount(sp, stars, "trail", TRAILS.size, "trail"), TRAILS.size, 120))
    out.add(V36Group("shareframe", "Share frames", "cards",
        v36CollCount(sp, stars, "frame", FRAMES.size, "frame"), FRAMES.size - 2, 120))
    out.add(V36Group("cassette", "Cassettes", "cassette",
        v36CollCount(sp, stars, "cassette", CASSETTES.size, "cassette"),
        CASSETTES.size, 200))
    return out
}

/** Avatar-set reward for the picker header (same group/claim as the
 *  completion card, so claiming in one place claims in both). */
fun v36AvatarSetGroup(sp: SharedPreferences, stars: Int, set: Int): V36Group =
    v36CompletionGroups(sp, stars)[set]

@Composable fun V36CompletionCard(sp: SharedPreferences, stars: Int) {
    var rev by remember { mutableIntStateOf(0) }
    val groups = remember(rev, stars) { v36CompletionGroups(sp, stars) }
    val ordered = groups.sortedWith(compareBy<V36Group>(
        { when {
            it.complete && !v36GroupClaimed(sp, it) -> 0
            !it.complete -> 1
            else -> 2 } },
        { -(it.got.toFloat() / it.total.coerceAtLeast(1)) }))
    Section("Collection rewards", "chest")
    CardCarousel(ordered, height = 196.dp, sidePadding = 64.dp) { g, _ ->
        val claimed = v36GroupClaimed(sp, g)
        GameCard(Modifier.fillMaxWidth(), glow = g.complete && !claimed) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                ChunkyIcon(g.icon, if (g.complete) Mat.Gold else Mat.Rose, 36.dp)
                NoClipTitle(g.title, color = Mat.Cream, fontFamily = Display,
                    fontSize = 15.sp, maxLines = 2, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp))
                // V41: no count on the card — title + reward only
                g.grantItem?.let {
                    Text("unlocks ${v13Item(it)?.name ?: it}",
                        color = Mat.Cream.copy(alpha = .65f), fontFamily = Display,
                        fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(10.dp))
                when {
                    claimed -> GameChip("CLAIMED", selected = true, iconKind = "check") {}
                    g.complete -> GameChip("Claim ${g.xp} XP", selected = true,
                        iconKind = "gem") {
                        if (v36ClaimGroup(sp, g)) { Sfx.play("unlock", .55f); rev++ }
                    }
                    else -> GameChip("${g.xp} XP", selected = false, locked = true) {}
                }
            }
        }
    }
}

// ---------------------------------------------------------------- event bonus

/** All of this season's event missions claimed -> season bonus: XP once
 *  per season instance, Electric frame the first time ever. */
fun v36EventBonusClaimed(sp: SharedPreferences, seasonKey: String): Boolean =
    v36Claimed(sp, "v36_event_all_$seasonKey")

fun v36ClaimEventBonus(sp: SharedPreferences, seasonKey: String): Boolean {
    if (!v13MarkGrant(sp, "v36_event_all_$seasonKey")) return false
    grantXp(sp, 200)
    v36GrantItem(sp, "frame_electric")
    return true
}

// ---------------------------------------------------------------- gameplay fx

/** Lane-theme accent for rails/separators/pads; null = classic song colour. */
fun v36LaneAccent(id: String): Color? = when (id) {
    "lane_neon" -> Color(0xFF2CE4FF)
    "lane_burgundy" -> Mat.Rose
    "lane_gold" -> Mat.Gold
    "lane_aurora" -> Color(0xFF39FFB5)
    else -> null
}

/** Judgement-style colour override; null = classic judgement colours. */
fun v36JudgeColor(id: String, word: String, light: Boolean): Color? = when (id) {
    "judge_neon" -> when {
        word.startsWith("Perfect") -> Color(0xFF2CFFB0)
        word.startsWith("Great") -> Color(0xFF2CE4FF)
        word.startsWith("Too") -> Color(0xFFFFD166)
        else -> Color(0xFFFF4F9A)
    }
    "judge_gold" -> if (word.startsWith("Miss")) null
        else if (light) Color(0xFF9A6A00) else Color(0xFFFFC53D)
    "judge_ripple" -> if (word.startsWith("Perfect")) Color(0xFF7FE7FF) else null
    "judge_mic" -> if (word.startsWith("Perfect")) Mat.Rose else null
    else -> null
}

/** Gameplay background overlay, drawn over the base gradient and under
 *  the lanes. Subtle in light mode so the white rack stays readable;
 *  deterministic (seeded positions, no per-frame randomness). */
fun DrawScope.v36BgOverlay(id: String, nowMs: Long, light: Boolean, sc: Color) {
    val w = size.width; val h = size.height
    val dim = if (light) .45f else 1f
    when (id) {
        "bg_stars" -> {
            for (i in 0 until 90) {
                val hx = ((i * 2654435761L) % 1000) / 1000f
                val hy = ((i * 40503L + 7919) % 1000) / 1000f
                val tw = .35f + .65f * (.5f + .5f * sin(nowMs / 700f + i * 1.7f))
                drawCircle(
                    (if (i % 5 == 0) Color(0xFF7FE7FF) else Color.White)
                        .copy(alpha = .5f * tw * dim),
                    if (i % 7 == 0) 3.2f else 1.8f, Offset(hx * w, hy * h))
            }
        }
        "bg_aurora" -> {
            val cols = listOf(Color(0xFF39FFB5), Color(0xFF8A7CFF), Color(0xFF39D4FF))
            for (i in 0..2) {
                val y = h * (.10f + .13f * i) + sin(nowMs / 900f + i * 2f) * h * .02f
                drawRect(
                    Brush.verticalGradient(
                        listOf(Color.Transparent,
                            cols[i].copy(alpha = .20f * dim), Color.Transparent),
                        y - h * .09f, y + h * .09f),
                    Offset(0f, y - h * .09f), Size(w, h * .18f))
            }
        }
        "bg_sunset" -> {
            drawRect(Brush.verticalGradient(
                listOf(Color(0xFFFF8A4C).copy(alpha = .20f * dim),
                    Color(0xFFFF4F9A).copy(alpha = .10f * dim),
                    Color.Transparent), 0f, h * .55f),
                Offset(0f, 0f), Size(w, h * .55f))
            val cy = h * .20f; val r = w * .16f
            drawCircle(Brush.radialGradient(
                listOf(Color(0xFFFFC53D).copy(alpha = .45f * dim),
                    Color.Transparent), Offset(w / 2, cy), r * 2.2f),
                r * 2.2f, Offset(w / 2, cy))
            drawCircle(Color(0xFFFFC53D).copy(alpha = .35f * dim), r, Offset(w / 2, cy))
        }
        "bg_ember" -> {
            for (i in 0 until 42) {
                val hx = ((i * 2654435761L) % 1000) / 1000f
                val rise = ((nowMs / 9000f) + i * .173f) % 1f
                val x = hx * w + sin(nowMs / 600f + i) * 14f
                val y = h * (1f - rise)
                drawCircle(
                    (if (i % 3 == 0) Mat.Gold else Color(0xFFFF8A4C))
                        .copy(alpha = .55f * (1f - rise) * dim),
                    2f + (i % 4), Offset(x, y))
            }
        }
        else -> Unit // bg_classic: today's look
    }
    // song-colour wash keeps every background adaptive, never fixed-flat
    if (id != "bg_classic") drawRect(
        Brush.verticalGradient(
            listOf(sc.copy(alpha = .10f * dim), Color.Transparent), 0f, h * .4f),
        Offset(0f, 0f), Size(w, h * .4f))
}

/** Ripple rings behind the judgement word (judge_ripple / judge_mic). */
fun DrawScope.v36JudgeRings(centre: Offset, ageMs: Float, col: Color, fade: Float) {
    for (i in 0..2) {
        val p = ((ageMs / 650f) + i / 3f) % 1f
        drawCircle(col.copy(alpha = .35f * (1f - p) * fade),
            40f + p * 150f, centre, style = Stroke(3f))
    }
}

// ---------------------------------------------------------------- share fx

/** Equipped animated profile frame around the share poster's avatar disc
 *  (static rendering of the ripple/electric/gold ring). */
fun v36PosterFrame(
    cv: android.graphics.Canvas, p: android.graphics.Paint,
    cx: Float, cy: Float, r: Float, frameId: String,
) {
    p.style = android.graphics.Paint.Style.STROKE; p.shader = null
    when (frameId) {
        "frame_ripple" -> for (i in 0..2) {
            p.strokeWidth = if (i == 0) 6f else 3.5f
            p.color = ((0xE6 - i * 0x40) shl 24) or 0x7FE7FF
            cv.drawCircle(cx, cy, r + 10f + i * 22f, p)
        }
        "frame_electric" -> {
            p.strokeWidth = 6f; p.color = 0xE67FE7FF.toInt()
            cv.drawCircle(cx, cy, r + 10f, p)
            p.strokeWidth = 4f; p.color = 0xE68A7CFF.toInt()
            for (i in 0 until 12) {
                val a = i * PI / 6
                val r1 = r + 16f; val r2 = r + 16f + if (i % 2 == 0) 30f else 16f
                val am = a + .12
                cv.drawLine(
                    cx + (r1 * cos(a)).toFloat(), cy + (r1 * sin(a)).toFloat(),
                    cx + ((r1 + 14f) * cos(am)).toFloat(),
                    cy + ((r1 + 14f) * sin(am)).toFloat(), p)
                cv.drawLine(
                    cx + ((r1 + 14f) * cos(am)).toFloat(),
                    cy + ((r1 + 14f) * sin(am)).toFloat(),
                    cx + (r2 * cos(a + .24)).toFloat(),
                    cy + (r2 * sin(a + .24)).toFloat(), p)
            }
        }
        "frame_goldanim" -> {
            p.strokeWidth = 8f; p.color = 0xFFFFC53D.toInt()
            cv.drawCircle(cx, cy, r + 10f, p)
            p.strokeWidth = 3f; p.color = 0xB3FFE08A.toInt()
            cv.drawCircle(cx, cy, r + 24f, p)
            p.style = android.graphics.Paint.Style.FILL; p.color = 0xFFFFF3B0.toInt()
            for (i in 0 until 8) {
                val a = i * PI / 4 + .4
                cv.drawCircle(cx + ((r + 17f) * cos(a)).toFloat(),
                    cy + ((r + 17f) * sin(a)).toFloat(), 5f, p)
            }
        }
    }
    p.style = android.graphics.Paint.Style.FILL
}

/** Mini preview art for the new kinds in shop/Style cards: the thing
 *  itself (lane rack, background, judgement word), nothing behind it. */
@Composable fun V36KindPreview(item: V13Item) {
    Box(Modifier.size(84.dp), Alignment.Center) {
        when (item.kind) {
            V13Kind.JUDGE -> Text(
                "PERFECT", fontFamily = Display, fontSize = 15.sp,
                color = v36JudgeColor(item.id, "Perfect", Mat.light)
                    ?: Color(0xFF5CFF9D), maxLines = 1)
            else -> ChunkyIcon(item.icon, item.colors.firstOrNull() ?: Mat.Cream, 48.dp)
        }
    }
}

// ---------------------------------------------------------------- V38 Wrapped + share poster
// V38 subtraction (design audit): Wrapped is at most five cards,
// one fact per card, no story/sub/rows; the avatar sits exactly on
// the ripple centre; there is ONE share button, under the carousel,
// sharing the card on screen. The share poster is one headline,
// one hero, one footer — Archivo ExtraBold for headline/numbers,
// Agu for AFROTAP only, corners on one baseline with equal
// margins, fully opaque, no duplicate stats and no story text.
// (Lives here because this round edits Profile/V36/MainActivity
// only; Journey and YOU point at these instead of the V13/V36
// story cards and the old poster. Other share surfaces still use
// the old renderer until their files are in scope.)

/** One Wrapped card: headline + one hero stat + composed stat
 *  rows (icon, value, label). V42: cards were one headline on an
 *  empty card — every card now carries its supporting stats, and
 *  the grouped Wrapped summary card is back first. */
private class V38Card(
    val category: String, val headline: String,
    val heroValue: String = "", val heroLabel: String = "",
    val rows: List<Triple<String, String, String>> = emptyList(),
    val coverName: String? = null,
)

private val V38_CARD_COLOURS = listOf(
    Color(0xFF0E7C66) to Color(0xFF073B4C),
    Color(0xFFC2410C) to Color(0xFF7C2D12),
    Color(0xFF6D28D9) to Color(0xFF1E1B4B),
    Color(0xFFBE185D) to Color(0xFF500724),
    Color(0xFF0369A1) to Color(0xFF082F49),
    Color(0xFFB45309) to Color(0xFF451A03),
)

@Composable fun V38WrappedScreen(sp: SharedPreferences) {
    val ctx = LocalContext.current
    val d = remember { v13Wrapped(ctx, sp) }
    QuietSection("AfroTap Wrapped")
    if (d.plays == 0) {
        Entry("party", "Nothing to wrap yet")
        return
    }
    fun playsRow(icon: String, name: String, n: Int, label: String) =
        Triple(icon, name, "$label · $n ${if (n == 1) "play" else "plays"}")
    val accuracy = d.personality.traits
        .firstOrNull { it.startsWith("Average accuracy") }
        ?.substringAfter("Average accuracy")?.trim().orEmpty()
    val cards = ArrayList<V38Card>()
    // Grouped Wrapped: the whole story on one card, first.
    cards.add(V38Card(
        "Wrapped",
        if (d.plays >= 10) d.personality.name else "My Wrapped",
        heroValue = "%,d".format(d.minutes), heroLabel = "minutes played",
        rows = listOfNotNull(
            if (d.topArtist.isNotEmpty())
                playsRow("mic", d.topArtist, d.topArtistPlays, "top artist")
            else null,
            if (d.topSong.isNotEmpty())
                playsRow("disc", d.topSong, d.topSongPlays, "top song")
            else null,
            if (d.topGenre.isNotEmpty())
                playsRow("wave", d.topGenre, d.topGenrePlays, "top genre")
            else null,
            Triple("star", "%,d".format(d.stars), "stars earned"),
        ),
    ))
    if (d.plays >= 10) cards.add(V38Card(
        "Rhythm personality", d.personality.name,
        heroValue = accuracy, heroLabel = "average accuracy",
        rows = listOf(
            // V43: no minutes row here — grouped card hero and
            // the Minutes card already carry it (duplicate).
            Triple("check", "%,d".format(d.completed), "clears"),
            Triple("star", "%,d".format(d.stars), "stars earned"),
            Triple("flame", "%,d".format(d.longestCombo), "best combo"),
        ),
    ))
    cards.add(V38Card(
        // V43: unit on the number itself — a bare "111" headline
        // read as a mystery stat. Hero plays stays labelled.
        "Minutes", "%,d minutes".format(d.minutes),
        heroValue = "%,d".format(d.plays), heroLabel = "plays",
        rows = listOf(
            Triple("disc", "%,d".format(d.songs), "songs played"),
            Triple("check", "%,d".format(d.completed), "clears"),
            Triple("flame", "${d.streakNow} days", "current streak"),
        ),
    ))
    if (d.topArtist.isNotEmpty()) cards.add(V38Card(
        "Top artist", d.topArtist,
        heroValue = "%,d".format(d.topArtistPlays), heroLabel = "plays",
        rows = listOfNotNull(
            d.topArtists.getOrNull(1)?.let {
                playsRow("mic", it.first, it.second, "number 2") },
            d.topArtists.getOrNull(2)?.let {
                playsRow("mic", it.first, it.second, "number 3") },
            if (d.topGenre.isNotEmpty())
                playsRow("wave", d.topGenre, d.topGenrePlays, "top genre")
            else null,
        ),
    ))
    if (d.topSong.isNotEmpty()) cards.add(V38Card(
        "Top song", d.topSong,
        heroValue = "%,d".format(d.topSongPlays), heroLabel = "plays",
        rows = listOfNotNull(
            if (d.topSongArtist.isNotEmpty())
                Triple("mic", d.topSongArtist, "artist") else null,
            d.topSongs.getOrNull(1)?.let {
                playsRow("disc", it.first, it.second, "number 2") },
            if (d.bestScore > 0)
                Triple("trophy", "%,d".format(d.bestScore), "best score")
            else null,
        ),
        coverName = d.topSongFile.ifEmpty { null },
    ))
    if (d.topGenre.isNotEmpty()) cards.add(V38Card(
        "Top genre", d.topGenre,
        heroValue = "%,d".format(d.topGenrePlays), heroLabel = "plays",
        rows = listOfNotNull(
            d.topGenres.getOrNull(1)?.let {
                playsRow("wave", it.first, it.second, "number 2") },
            if (d.topArtist.isNotEmpty())
                playsRow("mic", d.topArtist, d.topArtistPlays, "top artist")
            else null,
            if (d.dnaTop.isNotEmpty())
                Triple("wave", d.dnaTop, "music DNA") else null,
        ),
    ))
    var page by remember { mutableIntStateOf(0) }
    CardCarousel(cards, height = 560.dp, sidePadding = 36.dp,
        onPage = { page = it }) { card, _ ->
        V38WrappedCard(sp, d.stars, card, cards.indexOf(card))
    }
    Spacer(Modifier.height(12.dp))
    // The one share button: shares the card currently centred,
    // stat rows and all, on the split card.
    Pill("Share", Modifier.fillMaxWidth()) {
        val card = cards[page.coerceIn(0, cards.size - 1)]
        vSplitShareImage(ctx, "Share Wrapped",
            V35ShareSpec(
                kicker = card.category,
                headline = card.headline,
                heroValue = card.heroValue,
                heroLabel = card.heroLabel,
                tiles = card.rows.map { it.second to it.third },
                coverName = card.coverName,
                avatarHero = true,
                colourFromSong = card.coverName != null,
            ),
            extraText = v13WrappedText(sp, d))
    }
    Spacer(Modifier.height(24.dp))
}

@Composable private fun V38WrappedCard(
    sp: SharedPreferences, stars: Int, card: V38Card, index: Int,
) {
    val avatarId = remember {
        runCatching { equippedAvatar(sp, stars) }.getOrDefault(0)
    }
    val colours = V38_CARD_COLOURS[index % V38_CARD_COLOURS.size]
    val cream = Color(0xFFFFEFF3)
    Column(
        Modifier.fillMaxWidth().fillMaxHeight()
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(
                listOf(colours.first, colours.second)))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Corners: AFROTAP left, category pill hugging the
        // top-right corner (pulled into the card padding).
        Row(Modifier.fillMaxWidth().height(36.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("AFROTAP", color = cream, fontFamily = Agu,
                fontSize = 17.sp, letterSpacing = 2.sp, maxLines = 1,
                modifier = Modifier.weight(1f))
            Box(Modifier.offset(x = 12.dp, y = (-8).dp)
                .clip(RoundedCornerShape(999.dp))
                .background(cream)
                .padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(card.category.uppercase(), color = colours.second,
                    fontFamily = Display, fontWeight = FontWeight.Medium,
                    fontSize = 11.sp, letterSpacing = 1.sp, maxLines = 1)
            }
        }
        // Hero: ripple and avatar share this box, so the avatar is
        // centred exactly on the ripple centre by construction.
        Box(Modifier.fillMaxWidth().height(208.dp),
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
                val c = Offset(size.width / 2, size.height / 2)
                for (i in 0 until 4) {
                    drawCircle(
                        cream.copy(alpha = 0.20f - i * 0.04f),
                        size.minDimension * (0.34f + i * 0.13f), c,
                        style = Stroke(if (i == 0) 3f else 2f),
                    )
                }
            }
            Image(
                painterResource(avatarRes(avatarId)), null,
                Modifier.size(136.dp).clip(CircleShape)
                    .background(cream)
                    .border(3.dp, cream, CircleShape),
                contentScale = ContentScale.Crop,
            )
        }
        NoClipTitle(
            card.headline, color = cream, fontFamily = Display,
            fontWeight = FontWeight.SemiBold,
            fontSize = 38.sp, minSize = 22.sp,
            lineHeight = 44.sp,
            textAlign = TextAlign.Center, maxLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        if (card.heroValue.isNotEmpty()) Row(
            Modifier.padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(card.heroValue, color = cream, fontFamily = Display,
                fontWeight = FontWeight.SemiBold, fontSize = 30.sp,
                maxLines = 1)
            if (card.heroLabel.isNotEmpty()) Text(
                "  " + card.heroLabel.uppercase(),
                color = cream.copy(alpha = .88f), fontFamily = Display,
                fontWeight = FontWeight.Medium, fontSize = 11.sp,
                letterSpacing = 1.sp, maxLines = 2,
                modifier = Modifier.width(110.dp))
        }
        // Composed stat rows fill the card — no empty bottom.
        Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
            card.rows.forEach { (icon, value, label) ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChunkyIcon(icon, cream, 20.dp)
                    NoClipTitle(
                        value, color = cream, fontFamily = Display,
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                        minSize = 12.sp, maxLines = 1,
                        modifier = Modifier.weight(1f)
                            .padding(start = 10.dp),
                    )
                    Text(label.uppercase(),
                        color = cream.copy(alpha = .82f),
                        fontFamily = Display,
                        fontWeight = FontWeight.Medium, fontSize = 10.sp,
                        letterSpacing = 1.sp, maxLines = 1,
                        modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("@${v35Username(sp)}", color = cream.copy(alpha = .85f),
            fontFamily = Display, fontWeight = FontWeight.Medium,
            fontSize = 13.sp, maxLines = 1)
    }
}

/** One decluttered share poster: category, one headline, one hero
 *  (avatar, or the song cover when [coverName] is set), an optional
 *  single hero value/label, and the username footer. Nothing else
 *  is drawn — no sub, no tiles, no personality pill, no story. */
class V38PosterSpec(
    val category: String,
    val headline: String,
    val heroValue: String = "",
    val heroLabel: String = "",
    val coverName: String? = null,
    // V42: composed stat rows under the hero — no sparse cards
    val tiles: List<Pair<String, String>> = emptyList(),
)

fun v38SharePoster(
    ctx: android.content.Context, chooser: String,
    spec: V38PosterSpec, extraText: String? = null,
) {
    if (android.os.Build.VERSION.SDK_INT < 29) {
        android.widget.Toast.makeText(ctx, "Sharing needs Android 10 or newer",
            android.widget.Toast.LENGTH_SHORT).show(); return
    }
    try {
        sharePngBitmap(ctx, v38DrawPoster(ctx, spec), chooser, extraText)
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, plainError(e, "Could not share"),
            android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Saturated colour sampled from the hero art, darkened until cream
 *  type clears it; burgundy/plum when the art has no hue to give. */
private fun v38PosterGround(bmp: android.graphics.Bitmap?): Pair<Int, Int> {
    val fallback = 0xFF5E1224.toInt() to 0xFF2A0D1E.toInt()
    if (bmp == null) return fallback
    return try {
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, 32, 32, true)
        val px = IntArray(32 * 32)
        small.getPixels(px, 0, 32, 0, 0, 32, 32)
        if (small !== bmp) small.recycle()
        var best = 0; var bestScore = -1f
        for (c in px) {
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mx < 70 || mx > 235) continue
            val sat = if (mx == 0) 0f else (mx - mn).toFloat() / mx
            val score = sat * mx
            if (score > bestScore) { bestScore = score; best = c }
        }
        if (bestScore < 40f) return fallback
        fun scale(c: Int, f: Float): Int {
            fun ch(shift: Int) = (((c shr shift) and 0xFF) * f).toInt()
                .coerceIn(0, 255)
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        // Darken until the brightest channel is poster-safe for cream.
        var f = 1f
        val mx = maxOf((best shr 16) and 0xFF, (best shr 8) and 0xFF, best and 0xFF)
        if (mx > 150) f = 150f / mx
        val ground = scale(best, f)
        ground to scale(ground, 0.52f)
    } catch (e: Throwable) { fallback }
}

/**
 * V39 flat share poster — the Figma system Aburosinzu picked for
 * now (feature still under development). Spec at 540x960, drawn
 * at 2x for the 1080x1920 export: margin 48, top row y48 h40,
 * ripple/avatar centre (270,300), avatar diameter 252, Archivo
 * headline 58-62 / hero 96 / label 19 tracked +3, Agu for
 * AFROTAP only, footer y884. Flat: opaque adaptive ground, no
 * panel, glow, grain or shadow. One hero, one stat, no duplicate
 * title, no story.
 */
private fun v38DrawPoster(
    ctx: android.content.Context, spec: V38PosterSpec,
): android.graphics.Bitmap {
    val w = 1080; val h = 1920
    val bmp = android.graphics.Bitmap.createBitmap(
        w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val archivo = try { ctx.resources.getFont(R.font.archivo_regular) }
        catch (e: Exception) { android.graphics.Typeface.DEFAULT }
    fun weight(wt: Int): android.graphics.Typeface = try {
        ctx.resources.getFont(when {
            wt >= 700 -> R.font.archivo_bold
            wt >= 600 -> R.font.archivo_semibold
            wt >= 500 -> R.font.archivo_medium
            else -> R.font.archivo_regular
        })
    } catch (e: Exception) { archivo }
    val xb = weight(600); val bold = weight(600); val medium = weight(500)
    val agu = try { ctx.resources.getFont(R.font.agu_display) }
        catch (e: Exception) { archivo }
    val sp = ctx.getSharedPreferences("afrotap", 0)
    val cover = spec.coverName?.let { name ->
        val f = java.io.File(songDir(ctx), name)
        (if (f.exists()) coverBitmap(f, 1024) else null)
            ?: thumbFile(ctx, name).takeIf { it.exists() }
                ?.let { android.graphics.BitmapFactory.decodeFile(it.absolutePath) }
    }
    val heroImg = cover ?: v35AvatarBitmap(ctx, sp)
    val (ground, deep) = v38PosterGround(heroImg)
    val cream = 0xFFFFEFF3.toInt()
    val soft = (0xD9 shl 24) or (cream and 0xFFFFFF)
    val margin = 96f; val contentW = w - margin * 2; val cx = w / 2f
    val headline = spec.headline.trim().ifBlank { "AfroTap" }
    val heroValue = spec.heroValue.trim()
        .takeUnless { it.equals(headline, true) } ?: ""
    val heroLabel = spec.heroLabel.trim()
        .takeUnless { it.equals(spec.category.trim(), true) } ?: ""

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
        setPaint(size, face, cream, spacing)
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

    // Flat opaque adaptive ground.
    p.style = android.graphics.Paint.Style.FILL
    p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(),
        intArrayOf(ground, deep), null,
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null

    // Top row y96 (48x2), height 80: AFROTAP left, pill right.
    val topY = 96f; val topH = 80f; val baseline = topY + 54f
    setPaint(44f, agu, cream, 0.08f, android.graphics.Paint.Align.LEFT)
    cv.drawText("AFROTAP", margin, baseline, p); p.letterSpacing = 0f
    val category = spec.category.trim().uppercase().ifBlank { "WRAPPED" }
    var catSize = 34f
    while (catSize > 20f &&
        measure(category, catSize, bold, 0.14f) > contentW * 0.52f)
        catSize -= 2f
    val pillW = measure(category, catSize, bold, 0.14f) + 56f
    p.style = android.graphics.Paint.Style.FILL; p.color = cream
    cv.drawRoundRect(w - margin - pillW, topY, w - margin, topY + topH,
        topH / 2, topH / 2, p)
    setPaint(catSize, bold, deep, 0.14f)
    cv.drawText(category, w - margin - pillW / 2 + catSize * 0.07f,
        baseline, p); p.letterSpacing = 0f

    // Hero: ripple and avatar share centre (540,600); avatar
    // diameter 504 (252x2), flat rings outside it.
    val heroCy = 600f; val r = 252f
    p.style = android.graphics.Paint.Style.STROKE
    for (i in 0 until 3) {
        p.strokeWidth = 3f
        p.color = ((0x4D - i * 0x14) shl 24) or (cream and 0xFFFFFF)
        cv.drawCircle(cx, heroCy, r + 24f + i * 64f, p)
    }
    p.style = android.graphics.Paint.Style.FILL
    if (heroImg != null) {
        val s = minOf(heroImg.width, heroImg.height)
        val src = android.graphics.Rect((heroImg.width - s) / 2,
            (heroImg.height - s) / 2, (heroImg.width + s) / 2,
            (heroImg.height + s) / 2)
        val path = android.graphics.Path().apply {
            addCircle(cx, heroCy, r, android.graphics.Path.Direction.CW)
        }
        cv.save(); cv.clipPath(path); p.isFilterBitmap = true
        cv.drawBitmap(heroImg, src,
            android.graphics.RectF(cx - r, heroCy - r, cx + r, heroCy + r), p)
        p.isFilterBitmap = false; cv.restore()
    } else {
        val label = fallbackCoverBitmap(ctx, v35Username(sp), headline, 512)
        val path = android.graphics.Path().apply {
            addCircle(cx, heroCy, r, android.graphics.Path.Direction.CW)
        }
        cv.save(); cv.clipPath(path); p.isFilterBitmap = true
        cv.drawBitmap(label, null,
            android.graphics.RectF(cx - r, heroCy - r, cx + r, heroCy + r), p)
        p.isFilterBitmap = false; cv.restore()
    }
    p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 5f
    p.color = cream; cv.drawCircle(cx, heroCy, r - 2.5f, p)
    p.style = android.graphics.Paint.Style.FILL

    // One headline (116-124), one hero stat (192), one label (38).
    val (headSize, headLines) = fit(headline, 124f, 56f, xb, 3)
    val (heroSize, heroLines) = if (heroValue.isEmpty())
        0f to emptyList<String>() else fit(heroValue, 192f, 64f, xb, 2)
    val (labelSize, labelLines) =
        if (heroValue.isEmpty() || heroLabel.isEmpty())
            0f to emptyList<String>()
        else fit(heroLabel.uppercase(), 38f, 26f, bold, 2, spacing = 0.16f)
    val stackH = headLines.size * headSize * 1.16f +
        (if (heroLines.isEmpty()) 0f
         else 64f + heroLines.size * heroSize * 1.16f) +
        (if (labelLines.isEmpty()) 0f
         else 20f + labelLines.size * labelSize * 1.16f)
    var y = 960f + maxOf(0f, (700f - stackH) / 2f)
    y = drawCentred(headLines, headSize, xb, cream, y)
    if (heroLines.isNotEmpty()) {
        y += 64f
        y = drawCentred(heroLines, heroSize, xb, cream, y)
        if (labelLines.isNotEmpty()) {
            y += 20f
            drawCentred(labelLines, labelSize, bold, soft, y, 0.16f)
        }
    }

    // Footer y1768 (884x2): username, medium weight.
    val userText = "@" + v35Username(sp)
    var footSize = 36f
    while (footSize > 22f &&
        measure(userText, footSize, medium, 0.04f) > contentW)
        footSize -= 2f
    setPaint(footSize, medium, soft, 0.04f,
        android.graphics.Paint.Align.LEFT)
    cv.drawText(userText, margin, 1768f, p); p.letterSpacing = 0f
    return bmp
}
