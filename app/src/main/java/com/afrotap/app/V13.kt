package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

/**
 * V13 slice C — currency/cosmetics, Wrapped/seasonal, offline social
 * challenges, artist bio cards, achievement sharing. Self-contained: every value
 * lives in the existing "afrotap" SharedPreferences under v13_ keys, history
 * is read through HistoryDb, medals through StatMath (the one ladder), icons
 * are game-icons via icon()/ChunkyIcon, surfaces are the burgundy/glass Mat
 * material. No existing file needs to change for this file to compile; the
 * coordinator hooks each feature in with one call (see the entry points
 * marked HOOK below).
 *
 * HOOKS (one line each, coordinator-owned):
 *  - Results:      val coins = grantCoins(ctx, score, stars, medal, tier, key,
 *                      priorPlays, isFirstClear, isNewBest, medalUp, songKey)
 *                  (V16 economy: replay diminishing + bonuses; all new
 *                  params defaulted, so the old call still compiles)
 *  - Mission claim: grantCoinsForMission(ctx, period, missionId, xp)
 *  - Shop screen:  V13ShopScreen(sp)          (profile/collection tab)
 *  - Wrapped:      V13WrappedScreen(sp)       (profile tab)
 *  - Seasonal:     V13SeasonCard(sp)          (home or profile)
 *                  V35 calendar/missions/theme: v35SeasonCalendar(),
 *                  v35SeasonTheme(), v35ClaimSeasonMission(...)
 *  - Challenges:   V13ChallengesScreen(sp, songs, onPlay)
 *  - Song card:    V13SongFactCard(sp, file.name, title, artist, durSec)
 *                  (V35: artist bio carousel, lead+featured, strict-hide)
 *  - Achievement:  V13AchievementShareCard(sp, def, tier)
 *  - Avatar ring:  V13FramedAvatar(sp, avatarId, size) replaces Avatar(...)
 *  - Render note skin: in Render2D.drawGame right after each skinTile(...)
 *    call (tile body + swipe tile), add
 *        v13NoteSkinOverlay(v13NoteSkinId(sp), body, centre, r, sc, al)
 *    which needs `sp` (or the resolved skin id) threaded into drawGame —
 *    resolve once per Launch, not per frame.
 *  - Render combo fx: in Render2D.drawGame after the "${g.combo} COMBO"
 *    text, add v13ComboFx(v13ComboFxId(sp), Offset(W/2, hyb), g.combo, now, glow)
 *    with the fx id resolved once per Launch the same way.
 *
 * V35 interfaces for integrator-owned files:
 *  - Revive.kt: spendCoins -> v35SpendCoins(sp, amount),
 *    reviveCost -> v35ReviveCost(used) (one coin source, ledger-queued).
 *  - Every share -> vSplitShareImage(ctx, chooser,
 *    V35ShareSpec(...)) — the restored old split card (sharp
 *    cover / blurred panel, avatar on the seam ripple, vertical
 *    AFROTAP, category pill top-right). Daily shuffle (More.kt)
 *    and rhythm personality (ProfileMe.kt) still call Cover.kt's
 *    v35ShareImage; rerouting those two call sites to
 *    vSplitShareImage (same spec) puts them on the split card.
 *  - Screens.kt results share -> vSplitShareResults(ctx, name,
 *    title, artist, score, stars, tier, frame, medal).
 *  - Style/store price labels -> v13PriceLabel(item) (one price source).
 */

// ---------------------------------------------------------------- coins

/** Groove Coins balance, snapshot-backed exactly like xpState (Profile.kt)
 *  so every composed surface recomposes the moment coins move. */
object V13Coins {
    var state by mutableIntStateOf(-1)
}

fun v13Prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("afrotap", 0)

/**
 * V35 coin one-source audit. Every coin movement in the app goes
 * through [applyCoinDelta] (balance snapshot + "v13_coins" pref +
 * earned total + server ledger queue, in one place), every price
 * shown comes from [v13PriceNow]/[v13PriceLabel], and every claim is
 * checked against local grant marks AND the server-confirmed claim
 * list ([v35ServerClaimed]) so a restore can never re-pay it.
 * Surfaces audited: run grants (grantCoins/grantCoinsSp), mission
 * claims, season bonus + seasonal missions, shop purchase, and the
 * revive spend interface ([v35SpendCoins]/[v35ReviveCost] — Revive.kt
 * still carries its own copy until the integrator swaps its
 * spendCoins/reviveCost calls for these; behaviour is identical,
 * plus the revive delta is queued for the ledger directly instead
 * of being caught later by Backend reconciliation).
 */
private val v35CoinLock = Any()

fun coinBalance(sp: SharedPreferences): Int {
    // The pref is the source of truth; the snapshot only mirrors it
    // for recomposition. Reconciling here means a balance written by
    // restore/revive/another surface can never read stale.
    val stored = sp.getInt("v13_coins", 0).coerceAtLeast(0)
    if (V13Coins.state != stored) V13Coins.state = stored
    return stored
}

private fun setCoins(sp: SharedPreferences, v: Int) {
    V13Coins.state = v.coerceAtLeast(0)
    sp.edit().putInt("v13_coins", V13Coins.state).commit()
}

/** THE coin movement: balance + earned + ledger queue, atomically
 *  under one lock. Returns the new balance. */
private fun applyCoinDelta(
    sp: SharedPreferences, delta: Int, reason: String, claim: String?,
    countsEarned: Boolean = delta > 0,
): Int = synchronized(v35CoinLock) {
    setCoins(sp, coinBalance(sp) + delta)
    if (countsEarned && delta > 0)
        sp.edit().putInt("v13_coins_earned",
            sp.getInt("v13_coins_earned", 0) + delta).apply()
    Backend.queueCoinDelta(sp, delta, reason, claim)
    V13Coins.state
}

/** True if the server ledger has already confirmed [claim] (restored
 *  claims land in "sb_coin_claims" via Backend.applyCoinClaims).
 *  Checked before every claim so clear-data + restore + re-claim
 *  cannot pay twice, even before the local markers are rebuilt. */
fun v35ServerClaimed(sp: SharedPreferences, claim: String): Boolean {
    val raw = sp.getString("sb_coin_claims", null) ?: return false
    return runCatching {
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).any { arr.optString(it) == claim }
    }.getOrDefault(false)
}

/** Spend coins if affordable (revive interface). False = nothing
 *  deducted. Queues the delta for the server ledger directly. */
fun v35SpendCoins(
    sp: SharedPreferences, amount: Int,
    reason: String = "revive", claim: String? = null,
): Boolean {
    if (amount <= 0) return true
    synchronized(v35CoinLock) {
        if (coinBalance(sp) < amount) return false
        applyCoinDelta(sp, -amount, reason, claim, countsEarned = false)
        return true
    }
}

/** Canonical revive cost ladder (50, doubling, capped 6,400). */
fun v35ReviveCost(revivesUsedThisRun: Int): Int {
    var cost = 50
    repeat(revivesUsedThisRun.coerceIn(0, 20)) { cost = (cost * 2).coerceAtMost(6_400) }
    return cost
}

/** Idempotent generic grant: with a [claim] key it pays once ever
 *  (local mark + server-confirmed claims both honoured). */
fun v35GrantCoins(
    sp: SharedPreferences, amount: Int, reason: String, claim: String? = null,
): Int {
    if (amount <= 0) return 0
    if (claim != null && (v35ServerClaimed(sp, claim) ||
            !v13MarkGrant(sp, "claim_$claim"))) return 0
    applyCoinDelta(sp, amount, reason, claim)
    return amount
}

/**
 * V16 replay diminishing, shared by coins and XP. [priorPlays] is how many
 * times THIS song was already finished today (daily reset: farming one
 * song in a session decays, tomorrow it pays full again, and variety is
 * always the best earner). 1st play today 100%, 2nd 50%, 3rd+ 25%.
 * Unknown (-1, old call sites) pays full — pass priorPlays or songKey to
 * opt in. Achievement bonuses below are never diminished: they cannot be
 * farmed, and they are what makes exploring a new song pay best.
 */
fun replayMultiplier(priorPlays: Int): Float = when {
    priorPlays <= 0 -> 1f
    priorPlays == 1 -> 0.5f
    else -> 0.25f
}

/** Undiminished achievement bonuses, coins. */
fun coinBonuses(isFirstClear: Boolean, isNewBest: Boolean, medalUp: Boolean): Int =
    (if (isFirstClear) 50 else 0) + (if (isNewBest) 30 else 0) + (if (medalUp) 40 else 0)

/**
 * Base coins a finished run is worth, before diminishing/bonuses. Pure, so
 * results can preview it. V16 rebalance (was 5 + 5/star + medal to 60 +
 * score/5000 to 20, a good run ~79 every replay): a good first play today
 * (4 stars, Gold, ~45k) is now ~40, its replay ~20, then ~10; a Diamond
 * Perfect on Extreme tops out at 90 before bonuses.
 */
fun coinsForRun(score: Int, stars: Int, medal: Int): Int {
    val medalBonus = intArrayOf(0, 10, 18, 28, 45)[medal.coerceIn(0, 4)]
    return 4 + stars.coerceIn(0, 5) * 4 + medalBonus + (score / 6000).coerceIn(0, 15)
}

/** Full V16 payout preview: diminished base (+ tier) plus bonuses. */
fun coinsForRun(
    score: Int, stars: Int, medal: Int, tier: Int = 0,
    priorPlays: Int = -1, isFirstClear: Boolean = false,
    isNewBest: Boolean = false, medalUp: Boolean = false,
): Int {
    val base = coinsForRun(score, stars, medal) + tier.coerceIn(0, 2) * 3
    val diminished = (base * replayMultiplier(priorPlays)).toInt().coerceAtLeast(2)
    return diminished + coinBonuses(isFirstClear, isNewBest, medalUp)
}

/**
 * XP for a finished run, V16. Same base as before (20 + pct*80) and the
 * same diminishing/bonus shape as coins; fever bonus XP is added whole
 * (it was earned in-run, not farmable by replaying). Integrator (More.kt
 * record): replace `grantXp(sp, 20 + (pct * 80).toInt() + g.feverBonusXp)`
 * with `grantXp(sp, xpForRun(pct, priorPlays, isFirstClear, isNewBest,
 * medalUp, g.feverBonusXp))`, computing the flags before record() runs.
 */
fun xpForRun(
    pct: Double, priorPlays: Int = -1, isFirstClear: Boolean = false,
    isNewBest: Boolean = false, medalUp: Boolean = false, feverBonusXp: Int = 0,
): Int {
    val base = 20 + (pct.coerceIn(0.0, 1.0) * 80).toInt()
    val diminished = (base * replayMultiplier(priorPlays)).toInt().coerceAtLeast(5)
    val bonuses = (if (isFirstClear) 30 else 0) + (if (isNewBest) 20 else 0) +
        (if (medalUp) 25 else 0)
    return diminished + bonuses + feverBonusXp.coerceAtLeast(0)
}

// Per-song plays today, tracked here so a caller that only knows the song
// name still gets diminishing: one prefs string "day|song=count,..." that
// resets itself when the day rolls over (no key-per-song-per-day bloat).
private fun v16SongPlays(sp: SharedPreferences): Pair<Long, MutableMap<String, Int>> {
    val raw = sp.getString("v16_songplays", "") ?: ""
    val day = raw.substringBefore('|').toLongOrNull() ?: -1L
    if (day != today()) return today() to mutableMapOf()
    val map = mutableMapOf<String, Int>()
    raw.substringAfter('|', "").split(',').forEach { part ->
        val k = part.substringBefore('='); val v = part.substringAfter('=', "").toIntOrNull()
        if (k.isNotEmpty() && v != null) map[k] = v
    }
    return day to map
}

/** Finished plays of [songKey] already granted today (0 = first today). */
fun v16PlaysToday(sp: SharedPreferences, songKey: String): Int =
    v16SongPlays(sp).second[URLEncoder.encode(songKey, "UTF-8")] ?: 0

private fun v16BumpPlaysToday(sp: SharedPreferences, songKey: String) {
    val (day, map) = v16SongPlays(sp)
    val k = URLEncoder.encode(songKey, "UTF-8")
    map[k] = (map[k] ?: 0) + 1
    sp.edit().putString("v16_songplays",
        "$day|" + map.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
}

/** Resolve prior plays: explicit count wins, else today's tracked count
 *  for [songKey], else 0 (full pay, old call sites). */
private fun v16PriorPlays(sp: SharedPreferences, priorPlays: Int, songKey: String?): Int = when {
    priorPlays >= 0 -> priorPlays
    songKey != null -> v16PlaysToday(sp, songKey)
    else -> 0
}

/**
 * HOOK (results): grant Groove Coins for a finished run. Returns coins
 * granted (0 if [key] was already granted). Idempotent when the caller
 * passes a stable [key] for the run (e.g. "run_<attemptTs>_<song>_<tier>");
 * with no key every call grants, so call it exactly once per results screen.
 * V16: pass [priorPlays] (same-song finishes today before this run) or
 * [songKey] (file name — tracked here) for replay diminishing, and the
 * achievement flags for bonuses. All defaulted: old calls compile and pay
 * the new base at full rate until the integrator passes the flags.
 */
fun grantCoins(
    ctx: Context, score: Int, stars: Int, medal: Int,
    tier: Int = 0, key: String? = null,
    priorPlays: Int = -1, isFirstClear: Boolean = false,
    isNewBest: Boolean = false, medalUp: Boolean = false,
    songKey: String? = null,
): Int {
    val sp = v13Prefs(ctx)
    if (key != null && !v13MarkGrant(sp, "run_$key")) return 0
    val amount = coinsForRun(score, stars, medal, tier,
        v16PriorPlays(sp, priorPlays, songKey), isFirstClear, isNewBest, medalUp)
    applyCoinDelta(sp, amount, "run", key?.let { "run:$it" })
    if (songKey != null) v16BumpPlaysToday(sp, songKey)
    return amount
}

/** Songs with a medal (Gold or better) on their best stored result,
 *  counted from the s5_ best prefs — no file list or DB needed, so shop
 *  and avatar medal gates can check it anywhere sp is available. */
private var v36MedalCacheAt = 0L
private var v36MedalCache = -1

fun v13MedalCount(sp: SharedPreferences): Int {
    // V36: ownership checks call this per medal-gated item per recompose;
    // the scan copies every pref, so cache it briefly.
    val nowMs = System.currentTimeMillis()
    if (v36MedalCache >= 0 && nowMs - v36MedalCacheAt < 2000L)
        return v36MedalCache
    val counted = v13MedalCountScan(sp)
    v36MedalCache = counted; v36MedalCacheAt = nowMs
    return counted
}

private fun v13MedalCountScan(sp: SharedPreferences): Int {
    val bestPct = mutableMapOf<String, Double>()
    for ((k, v) in sp.all) {
        if (!k.startsWith("s5_") || v !is String) continue
        val tier = k.substringAfterLast('#').toIntOrNull() ?: continue
        if (tier !in 0..2) continue
        val score = v.split('|').getOrNull(1)?.toDoubleOrNull() ?: continue
        val song = k.removePrefix("s5_").substringBeforeLast('#')
        val pct = score / tierMax(tier)
        if (pct > (bestPct[song] ?: 0.0)) bestPct[song] = pct
    }
    return bestPct.values.count { StatMath.medalOf(it) > 0 }
}

/** HOOK (missions): coins alongside a mission XP claim. Idempotent per
 *  (period, missionId) — safe to call next to db.claimMission/grantXp. */
fun grantCoinsForMission(ctx: Context, period: String, missionId: String, xp: Int): Int =
    grantCoinsForMission(v13Prefs(ctx), period, missionId, xp)

/** True the first time [key] is marked. Grant keys are capped so the set
 *  cannot grow without bound over years of plays. */
fun v13MarkGrant(sp: SharedPreferences, key: String): Boolean =
    synchronized(v35CoinLock) {
        val keys = sp.getStringSet("v13_grants", emptySet()).orEmpty().toMutableSet()
        if (key in keys) return@synchronized false
        keys.add(key)
        // V36: cap by dropping run marks first — claim/ownership marks
        // (mission_/v36_/artist_/claim_/season_) must never be evicted,
        // or a restore could re-pay a claim whose mark fell off.
        val capped = if (keys.size > 600) {
            val keep = keys.filter { !it.startsWith("run_") }
            (keep + keys.filter { it.startsWith("run_") }
                .takeLast((600 - keep.size).coerceAtLeast(0))).toSet()
        } else keys
        sp.edit().putStringSet("v13_grants", capped).commit()
        true
    }

fun v13GrantMarked(sp: SharedPreferences, key: String): Boolean =
    key in sp.getStringSet("v13_grants", emptySet()).orEmpty()

fun v13CoinsEarned(sp: SharedPreferences): Int = sp.getInt("v13_coins_earned", 0)

/** Small balance pill for headers. */
@Composable fun V13CoinPill(sp: SharedPreferences, modifier: Modifier = Modifier) {
    Row(
        modifier.gameSurface(Mat.Burgundy, radius = 999.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ChunkyIcon("gem", Color(0xFFFFC53D), 16.dp)
        Text("%,d".format(coinBalance(sp)), color = Mat.OnAccent, fontFamily = Display, fontSize = 13.sp)
    }
}

// ---------------------------------------------------------------- catalog

/**
 * V38: only premium cosmetics survive — profile frames plus the
 * Note / Combo / Judgement effects. Trophy decor, lane themes,
 * gameplay backgrounds and themed sets are removed as kinds: no
 * catalog items, no shop/Style sections. A stored equip pref for a
 * removed kind/item is simply never read again, and an equipped
 * removed item of a surviving kind resolves to that kind's default
 * in [v13EquippedId] (the owned set itself is left untouched, so
 * restore/ownership union-merge and server claim validation keep
 * working exactly as before).
 */
enum class V13Kind(val label: String, val icon: String) {
    FRAME("Frames", "ring"),
    NOTE("Note skins", "note"),
    COMBO("Combo fx", "sparks"),
    // V36 judgement styles (star/level/medal-gated, price 0)
    JUDGE("Judgement styles", "target"),
}

/**
 * One shop cosmetic. V16 gates: [needStars] is GATE stars (earned, no
 * legacy bonus), [needLevel]/[needMedals] the player level / medal-song
 * count, [season] a V13_SEASONS id — seasonal stock is only buyable in
 * its season. All defaulted, so old constructions compile unchanged.
 * Gates only ever block a NEW purchase: owned items equip forever.
 */
class V13Item(
    val id: String, val kind: V13Kind, val name: String, val icon: String,
    val price: Int, val colors: List<Color>,
    val needStars: Int = 0, val needLevel: Int = 0, val needMedals: Int = 0,
    val season: String? = null,
)

/**
 * V38 premium-only catalog. Note skins: Moon / Drum / Crown over the
 * free Classic. Combo fx: Spark / Flame / Star Swirl / First Rains
 * over Classic. Judgement: Neon / Gold / Ripple / Mic Drop over
 * Classic. Frames keep their ladder minus Diamond. Everything else
 * (Star Stamp, Hearts, Bolts, Sunset/Pixel/Splatter-class filler and
 * the removed kinds) is gone from the catalog — old owned ids stay in
 * the stored owned set untouched for restore, they just resolve to
 * the kind default and can no longer be bought or equipped. Weekly
 * featured rotation discounts 4 core items by 25% — see
 * v13FeaturedItems.
 */
val V13_CATALOG: List<V13Item> = listOf(
    // profile frames (ring around the avatar)
    V13Item("frame_plain", V13Kind.FRAME, "Plain", "ring", 0, listOf(Color.White)),
    V13Item("frame_burgundy", V13Kind.FRAME, "Burgundy Ring", "ring", 250, listOf(Mat.BurgundyHi, Mat.Rose), needStars = 35),
    V13Item("frame_rose", V13Kind.FRAME, "Rose Halo", "heart", 500, listOf(Mat.Rose, Blush), needStars = 80),
    V13Item("frame_laurel", V13Kind.FRAME, "Gold Laurel", "laureltrophy", 900, listOf(Mat.Gold, Color(0xFFFFE08A)), needStars = 145, needLevel = 5),
    V13Item("frame_wings", V13Kind.FRAME, "Wings", "wings", 1600, listOf(Color(0xFF9FE2D6), Color.White), needStars = 235, needLevel = 8),
    V13Item("frame_ember", V13Kind.FRAME, "Ember Halo", "flame", 2400, listOf(Color(0xFFFF8A4C), Mat.Gold), needStars = 220, needLevel = 8, season = "ember"),
    // V36 animated frames: gate- or reward-unlocked (Ripple = day-7 chest,
    // Electric = season event missions, Living Gold = Wild set complete)
    V13Item("frame_ripple", V13Kind.FRAME, "Ripple", "wave", 0, listOf(Color(0xFF7FE7FF), Color(0xFF2CFFB0)), needStars = 180, needLevel = 6),
    V13Item("frame_electric", V13Kind.FRAME, "Electric", "bolt", 0, listOf(Color(0xFF7FE7FF), Color(0xFF8A7CFF)), needStars = 300, needLevel = 9, needMedals = 1),
    V13Item("frame_goldanim", V13Kind.FRAME, "Living Gold", "crown", 0, listOf(Mat.Gold, Color(0xFFFFE08A)), needStars = 500, needLevel = 12, needMedals = 3),
    // note skins: glyph stamped into the tile face itself (overlay below)
    V13Item("note_classic", V13Kind.NOTE, "Classic", "note", 0, listOf(Color.White)),
    V13Item("note_moon", V13Kind.NOTE, "Moon", "moon", 0, listOf(Color(0xFFBFE3EE)), needStars = 150, needLevel = 5),
    V13Item("note_drum", V13Kind.NOTE, "Drum", "drum", 0, listOf(Color(0xFFFF8A4C)), needStars = 260, needLevel = 7),
    V13Item("note_crown", V13Kind.NOTE, "Crown", "crown", 2800, listOf(Mat.Gold), needStars = 330, needLevel = 10, needMedals = 2),
    // combo effects: applied to the combo digits/letters themselves
    // (v13ComboFx), never an orbit ring around the counter
    V13Item("combo_classic", V13Kind.COMBO, "Classic", "sparks", 0, listOf(Mat.Rose)),
    V13Item("combo_sparks", V13Kind.COMBO, "Spark", "sparks", 350, listOf(Mat.Gold), needStars = 55),
    V13Item("combo_flame", V13Kind.COMBO, "Flame", "flame", 900, listOf(Color(0xFFFF8A4C)), needStars = 135, needLevel = 6),
    V13Item("combo_swirl", V13Kind.COMBO, "Star Swirl", "starswirl", 2500, listOf(Color(0xFFB58CFF)), needStars = 290, needLevel = 9, needMedals = 2),
    V13Item("combo_firstrains", V13Kind.COMBO, "First Rains", "bigwave", 2400, listOf(Color(0xFF7FE7FF)), needStars = 220, needLevel = 8, season = "firstrains"),
    // judgement styles: applied per letter of the judgement word
    // (v13JudgeLetterColor), never rings behind it
    V13Item("judge_classic", V13Kind.JUDGE, "Classic", "target", 0, listOf(Color(0xFF5CFF9D))),
    V13Item("judge_neon", V13Kind.JUDGE, "Neon", "bolt", 0, listOf(Color(0xFF2CFFB0), Color(0xFF2CE4FF)), needStars = 120, needLevel = 4),
    V13Item("judge_gold", V13Kind.JUDGE, "Gold", "crown", 0, listOf(Mat.Gold), needStars = 280, needLevel = 8),
    V13Item("judge_ripple", V13Kind.JUDGE, "Ripple", "wave", 0, listOf(Color(0xFF7FE7FF)), needStars = 420, needLevel = 11, needMedals = 2),
    V13Item("judge_mic", V13Kind.JUDGE, "Mic Drop", "mic", 0, listOf(Mat.Rose), needStars = 520, needLevel = 12, needMedals = 3),
)

fun v13Item(id: String): V13Item? = V13_CATALOG.firstOrNull { it.id == id }
fun v13Items(kind: V13Kind): List<V13Item> = V13_CATALOG.filter { it.kind == kind }

private fun v13DefaultId(kind: V13Kind): String =
    v13Items(kind).firstOrNull()?.id ?: ""

/** Owned item ids. The free default of each kind is always owned. */
fun v13Owned(sp: SharedPreferences): Set<String> {
    val stored = sp.getStringSet("v13_owned", emptySet()).orEmpty()
    return stored + V13Kind.values().map { v13DefaultId(it) }
}

/** Gate met for a price-0 (V36) item: canonical gate stars / level /
 *  medals, the same sources v13ItemUnlocked reads. */
private fun v36GateMet(sp: SharedPreferences, item: V13Item): Boolean {
    if (gateStarsStored(sp).coerceAtLeast(0) < item.needStars) return false
    if (item.needLevel > 0 && level(sp) < item.needLevel) return false
    if (item.needMedals > 0 && v13MedalCount(sp) < item.needMedals) return false
    return true
}

/**
 * Owned = bought/stored, the kind's free default, reward-granted
 * (v36_own_ mark, restore-safe via the grants union), currently equipped
 * (grandfathered — an equip is never revoked), or a price-0 item whose
 * gate is met. Paid items are never owned by gate alone.
 */
fun v13IsOwned(sp: SharedPreferences, item: V13Item): Boolean =
    TempUnlock.allows(v13IsOwnedReal(sp, item))

/** Real catalog ownership, ignoring the V37 temp unlock. Completion
 *  rewards count this; equipping under the flag never writes it. */
fun v13IsOwnedReal(sp: SharedPreferences, item: V13Item): Boolean {
    if (item.id in v13Owned(sp)) return true
    if (v13GrantMarked(sp, "v36_own_${item.id}")) return true
    if (sp.getString("v13_equip_${item.kind.name.lowercase()}", null) == item.id)
        return true
    return item.price == 0 && item.season == null && v36GateMet(sp, item)
}

/** Everything owned, catalog order — the inventory. */
fun v13Inventory(sp: SharedPreferences): List<V13Item> =
    V13_CATALOG.filter { v13IsOwned(sp, it) }

fun v13EquippedId(sp: SharedPreferences, kind: V13Kind): String {
    val id = sp.getString("v13_equip_${kind.name.lowercase()}", null)
    val item = id?.let { v13Item(it) }
    // Temp-equipped items resolve while the flag is on; with it off an
    // item that was never really owned falls back to the default. An
    // equipped item removed from the catalog (V38) is unknown here, so
    // it falls back the same way — the stored pref/owned id is left
    // in place for restore, it just never resolves or renders again.
    return if (item != null && item.kind == kind && v13IsOwned(sp, item)) id
    else v13DefaultId(kind)
}

fun v13FrameId(sp: SharedPreferences): String = v13EquippedId(sp, V13Kind.FRAME)
fun v13NoteSkinId(sp: SharedPreferences): String = v13EquippedId(sp, V13Kind.NOTE)
fun v13ComboFxId(sp: SharedPreferences): String = v13EquippedId(sp, V13Kind.COMBO)
fun v13JudgeId(sp: SharedPreferences): String = v13EquippedId(sp, V13Kind.JUDGE)

// ---- V16 rotating stock -------------------------------------------------
// Weekly featured: 4 core (paid, non-seasonal) items at 25% off, rotating
// deterministically by week so every player sees the same shelf and the
// whole core catalog cycles through in 4 weeks. Seasonal items rotate by
// season instead and are never featured.

/** Week index for the featured rotation (days since epoch / 7). */
fun v13WeekIndex(now: Long = System.currentTimeMillis()): Long =
    (now + java.util.TimeZone.getDefault().getOffset(now)) / 604800000L

/** This week's featured items (25% off via [v13PriceNow]). */
fun v13FeaturedItems(now: Long = System.currentTimeMillis()): List<V13Item> {
    val pool = V13_CATALOG.filter { it.price > 0 && it.season == null }
    if (pool.isEmpty()) return emptyList()
    val start = ((v13WeekIndex(now) * 4) % pool.size).toInt()
    return (0 until minOf(4, pool.size)).map { pool[(start + it) % pool.size] }
}

fun v13IsFeatured(item: V13Item, now: Long = System.currentTimeMillis()): Boolean =
    v13FeaturedItems(now).any { it.id == item.id }

/** Price to charge right now: featured items 25% off, else list price.
 *  Surfaces should display this, not item.price (Style hub included). */
fun v13PriceNow(item: V13Item, now: Long = System.currentTimeMillis()): Int =
    if (v13IsFeatured(item, now)) (item.price * 3 + 3) / 4 else item.price

/**
 * Can this item be bought right now (ignoring balance)? Owned items are
 * always usable. [gateStars]/[lv]/[medals] default to -1 = read from
 * prefs (stored gate stars, level(sp), v13MedalCount(sp)); gate stars
 * unknown yet counts as 0, so a gate can never pass on the legacy bonus.
 */
fun v13ItemUnlocked(
    sp: SharedPreferences, item: V13Item,
    gateStars: Int = -1, lv: Int = -1, medals: Int = -1,
    now: Long = System.currentTimeMillis(),
): Boolean {
    if (v13IsOwned(sp, item)) return true
    if (item.season != null && item.season != v13SeasonNow(now).first.id) return false
    val gs = if (gateStars >= 0) gateStars else gateStarsStored(sp).coerceAtLeast(0)
    if (gs < item.needStars) return false
    if (item.needLevel > 0 && (if (lv >= 0) lv else level(sp)) < item.needLevel) return false
    if (item.needMedals > 0 && (if (medals >= 0) medals else v13MedalCount(sp)) < item.needMedals) return false
    return true
}

/** Why an item cannot be bought yet, e.g. "200 stars · Lv 10 · 3 medals"
 *  or "Ember Season only" (only the unmet parts). Null when buyable or
 *  owned. For shop/Style labels next to the price. */
fun v13GateLabel(
    sp: SharedPreferences, item: V13Item,
    gateStars: Int = -1, lv: Int = -1, medals: Int = -1,
    now: Long = System.currentTimeMillis(),
): String? {
    if (v13IsOwned(sp, item)) return null
    val parts = mutableListOf<String>()
    if (item.season != null && item.season != v13SeasonNow(now).first.id)
        parts.add("${V13_SEASONS.firstOrNull { it.id == item.season }?.name ?: item.season} only")
    val gs = if (gateStars >= 0) gateStars else gateStarsStored(sp).coerceAtLeast(0)
    if (gs < item.needStars) parts.add("★ ${item.needStars}")
    val l = if (lv >= 0) lv else level(sp)
    if (l < item.needLevel) parts.add("Lv ${item.needLevel}")
    val m = if (medals >= 0) medals else v13MedalCount(sp)
    if (m < item.needMedals) parts.add("${item.needMedals} medal${if (item.needMedals == 1) "" else "s"}")
    return parts.joinToString(" · ").ifEmpty { null }
}

/** Buy if unlocked, in season, and affordable at today's price. Equips on
 *  purchase. Owned items just equip — gates/prices never revoke them. */
fun v13Buy(sp: SharedPreferences, item: V13Item): Boolean {
    // V37 temp unlock: equip for visual testing only — no coins move
    // and no ownership is written for an item not really owned.
    if (TempUnlock.ALL && !v13IsOwnedReal(sp, item) &&
        !v35ServerClaimed(sp, "shop:${item.id}")) return v13Equip(sp, item)
    // V36: price-0 gated/reward items equip without a coin delta — the
    // ledger has no price for them and would reject a shop claim.
    if (item.price == 0) {
        if (!v13IsOwned(sp, item)) return false
        val owned = sp.getStringSet("v13_owned", emptySet()).orEmpty().toMutableSet()
        if (owned.add(item.id)) sp.edit().putStringSet("v13_owned", owned).commit()
        return v13Equip(sp, item)
    }
    // V35: server-confirmed ownership (restore) equips free, never
    // re-charges, even before the local owned set is rebuilt.
    if (v13IsOwned(sp, item) || v35ServerClaimed(sp, "shop:${item.id}")) {
        val owned = sp.getStringSet("v13_owned", emptySet()).orEmpty().toMutableSet()
        if (owned.add(item.id)) sp.edit().putStringSet("v13_owned", owned).commit()
        return v13Equip(sp, item)
    }
    if (!v13ItemUnlocked(sp, item)) return false
    val price = v13PriceNow(item)
    synchronized(v35CoinLock) {
        if (coinBalance(sp) < price) return false
        applyCoinDelta(sp, -price, "shop", "shop:${item.id}", countsEarned = false)
    }
    val owned = sp.getStringSet("v13_owned", emptySet()).orEmpty().toMutableSet()
    owned.add(item.id)
    sp.edit().putStringSet("v13_owned", owned).commit()
    v13Equip(sp, item)
    return true
}

/** One price label for every surface (shop, Style hub, store). */
fun v13PriceLabel(item: V13Item, now: Long = System.currentTimeMillis()): String =
    if (item.price == 0) {
        val parts = mutableListOf<String>()
        if (item.needStars > 0) parts.add("★ ${item.needStars}")
        if (item.needLevel > 0) parts.add("Lv ${item.needLevel}")
        if (item.needMedals > 0) parts.add("${item.needMedals} medals")
        parts.joinToString(" · ").ifEmpty { "Free" }
    } else "%,d coins".format(v13PriceNow(item, now))

/** Equip an owned item. True on success. Ownership is persisted on equip
 *  so a gate/reward item stays owned (and restores) forever. Only
 *  catalog items can reach here, so a removed item can never be
 *  re-equipped. */
fun v13Equip(sp: SharedPreferences, item: V13Item): Boolean {
    if (!v13IsOwned(sp, item)) return false
    // V37: an item only usable via the temp flag equips by preference
    // alone — ownership and grants are not written, so locking the
    // flag back restores the real collection exactly.
    val tempOnly = TempUnlock.ALL && !v13IsOwnedReal(sp, item)
    val owned = sp.getStringSet("v13_owned", emptySet()).orEmpty().toMutableSet()
    val e = sp.edit().putString("v13_equip_${item.kind.name.lowercase()}", item.id)
    if (!tempOnly && owned.add(item.id)) e.putStringSet("v13_owned", owned)
    e.commit()
    return true
}

// ---------------------------------------------------------------- frame rendering

/**
 * Draws the equipped profile frame around [content] (an Avatar). The frame
 * is a ring + small game-icons ornaments; plain draws nothing extra.
 * HOOK: swap Avatar(id, size) for V13FramedAvatar(sp, id, size).
 */
@Composable fun V13ProfileFrame(
    sp: SharedPreferences, size: Dp, modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val item = v13Item(v13FrameId(sp)) ?: V13_CATALOG[0]
    V13FrameRing(item, size, modifier, content)
}

@Composable fun V13FrameRing(
    item: V13Item, size: Dp, modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val pad = size * 0.14f
    // V36 animated frames (ripple/electric/gold) run on the frame clock;
    // every other frame stays static and never recomposes per frame.
    val animated = item.id in listOf("frame_ripple", "frame_electric", "frame_goldanim")
    val ms = if (animated) frameMs() else 0L
    Box(modifier.size(size + pad * 2), Alignment.Center) {
        content()
        if (item.id != "frame_plain") Canvas(Modifier.size(size + pad * 2)) {
            val c = center
            val r = this.size.minDimension / 2 - pad.toPx() * 0.45f
            val cols = item.colors
            if (item.id == "frame_goldanim") {
                // living gold: the sweep itself rotates
                rotate((ms / 24f) % 360f, c) {
                    drawCircle(
                        Brush.sweepGradient(
                            listOf(Mat.Gold, Color(0xFFFFF3B0), Color(0xFF8A5A00),
                                Color(0xFFFFE08A), Mat.Gold), c),
                        r, c, style = Stroke(pad.toPx() * 0.62f))
                }
                for (i in 0 until 6) {
                    // sparkles sit ON the ring and twinkle in place —
                    // nothing orbits the avatar
                    val a = i * Math.PI / 3 + Math.PI / 6
                    val o = Offset(c.x + (r * cos(a)).toFloat(),
                        c.y + (r * sin(a)).toFloat())
                    val k = pad.toPx() * .22f *
                        (.6f + .4f * sin(ms / 300.0 + i * 2).toFloat())
                    drawLine(Color(0xFFFFF3B0), Offset(o.x - k, o.y),
                        Offset(o.x + k, o.y), 2.4f)
                    drawLine(Color(0xFFFFF3B0), Offset(o.x, o.y - k),
                        Offset(o.x, o.y + k), 2.4f)
                }
            } else drawCircle(
                Brush.sweepGradient(cols + cols.first(), c), r, c,
                style = Stroke(pad.toPx() * 0.62f),
            )
            drawCircle(
                Color.White.copy(alpha = .35f), r + pad.toPx() * 0.42f, c,
                style = Stroke(1.6f),
            )
            when (item.id) {
                "frame_ripple" -> {
                    // expanding ripple rings breathing out from the avatar
                    for (i in 0..2) {
                        val phase = ((ms / 1600f) + i / 3f) % 1f
                        drawCircle(
                            cols.first().copy(alpha = .55f * (1f - phase)),
                            r + pad.toPx() * (.25f + .75f * phase), c,
                            style = Stroke(pad.toPx() * .16f * (1f - phase) + 1f))
                    }
                    icon(item.icon, Offset(c.x, c.y - r), pad.toPx() * 0.8f, cols.first())
                }
                "frame_electric" -> {
                    // crackling arcs re-rolled every ~110ms around the ring
                    val seed = ms / 110
                    for (i in 0 until 10) {
                        var h = seed * 2654435761L + i * 40503L
                        h = h xor (h shr 13); h *= 1274126177L
                        val rnd = ((h shr 8) % 1000) / 1000f
                        val a0 = i * Math.PI / 5 + rnd * .3
                        var prev = Offset(c.x + (r * cos(a0)).toFloat(),
                            c.y + (r * sin(a0)).toFloat())
                        for (seg in 1..3) {
                            val a = a0 + seg * .16
                            val rr = r + pad.toPx() * (.18f + .3f * ((rnd * (seg + 2)) % 1f))
                            val next = Offset(c.x + (rr * cos(a)).toFloat(),
                                c.y + (rr * sin(a)).toFloat())
                            drawLine(cols[seg % cols.size].copy(alpha = .85f),
                                prev, next, 2.6f)
                            prev = next
                        }
                    }
                    icon("bolt", Offset(c.x, c.y - r),
                        pad.toPx() * 0.8f, cols.first())
                }
                "frame_laurel", "frame_wings" -> {
                    // ornaments at lower-left / lower-right of the ring
                    for (s in listOf(-1f, 1f)) {
                        val a = Math.toRadians(if (s < 0) 125.0 else 55.0)
                        icon(
                            item.icon,
                            Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()),
                            pad.toPx() * 0.85f, cols.first(),
                        )
                    }
                }
                "frame_rose", "frame_ember" -> {
                    icon(item.icon, Offset(c.x, c.y - r), pad.toPx() * 0.8f, cols.first())
                    for (i in 0 until 8) {
                        val a = i * Math.PI / 4 + Math.PI / 8
                        drawCircle(
                            cols.first().copy(alpha = .8f), pad.toPx() * 0.16f,
                            Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()),
                        )
                    }
                }
                else -> Unit // burgundy: ring only
            }
        }
    }
}

@Composable fun V13FramedAvatar(
    sp: SharedPreferences, avatarId: Int, size: Dp, modifier: Modifier = Modifier,
) {
    V13ProfileFrame(sp, size, modifier) { Avatar(avatarId, size) }
}

// ---------------------------------------------------------------- render overlays

/**
 * Note-skin overlay for Render2D: the premium glyph (Moon / Drum /
 * Crown) is stamped INTO the tile face — a tint wash clipped to the
 * tile [face] itself with the glyph centred on it, nothing floating
 * around the tile. Classic (and any removed/unknown id) draws
 * nothing, which is exactly the safe fallback. [centre]/[r] are the
 * tile centre and glyph radius.
 * HOOK: after each skinTile(...) in drawGame — see file header.
 */
fun DrawScope.v13NoteSkinOverlay(
    skinId: String, face: Path, centre: Offset, r: Float, col: Color, alpha: Float = 1f,
) {
    val item = v13Item(skinId) ?: return
    if (item.kind != V13Kind.NOTE || item.id == "note_classic" || r <= 0f) return
    val tint = item.colors.firstOrNull() ?: col
    val a = alpha.coerceIn(0f, 1f)
    clipPath(face) {
        drawPath(face, tint.copy(alpha = a * .16f))
        icon(item.icon, centre, r, tint.copy(alpha = a * .92f))
    }
}

/**
 * Combo effect for Render2D, applied to the combo digits/letters
 * themselves — sparks rise off the letter tops, flames lick up from
 * the baseline through the digits, stars sweep left-to-right across
 * the word, rain falls onto it. No orbit ring around the counter.
 * [centre] is the combo-line centre drawGame already passes (text
 * baseline sits ~12px below it at the 38px combo size); the row
 * width is estimated from the digit count and clamped to the canvas
 * so shop previews stay inside their card. Intensity steps at the
 * existing 25/50/100 milestones; below 10 combo it stays quiet.
 * Classic and removed/unknown ids draw nothing (safe fallback).
 * HOOK: after the combo text in drawGame — see file header.
 */
fun DrawScope.v13ComboFx(
    fxId: String, centre: Offset, combo: Int, nowMs: Long, col: Color,
) {
    val item = v13Item(fxId) ?: return
    if (item.kind != V13Kind.COMBO || item.id == "combo_classic" || combo < 10) return
    val tier = when { combo >= 100 -> 3; combo >= 50 -> 2; combo >= 25 -> 1; else -> 0 }
    val tint = item.colors.firstOrNull() ?: col
    val digits = combo.toString().length
    val rowW = minOf(132f + digits * 24f, size.width * .92f)
    val left = centre.x - rowW / 2
    val base = centre.y + 12f          // combo text baseline
    val cap = 30f + tier * 4f          // letter height the fx plays over
    val slots = 5 + tier * 2
    when (item.id) {
        "combo_sparks" -> for (i in 0 until slots) {
            // a spark born at a letter top, rising and fading in place
            val phase = ((nowMs / 700f) + i * .618f) % 1f
            val x = left + rowW * (i + .5f) / slots
            val y = base - cap - phase * (16f + tier * 6f)
            val k = (5f + tier * 1.6f) * (1f - phase * .6f)
            val c = tint.copy(alpha = (.9f - phase * .75f).coerceIn(0f, 1f))
            drawLine(c, Offset(x - k, y), Offset(x + k, y), 2.6f)
            drawLine(c, Offset(x, y - k), Offset(x, y + k), 2.6f)
        }
        "combo_flame" -> for (i in 0 until slots) {
            // flame tongues rooted on the baseline, behind the digits
            val x = left + rowW * (i + .5f) / slots
            val flick = .72f + .28f * sin(nowMs / 130.0 + i * 2.1).toFloat()
            val h = (cap + 10f + tier * 7f) * flick
            val w = rowW / slots * .42f
            val tongue = Path().apply {
                moveTo(x - w, base + 2f)
                quadraticTo(x - w * .7f, base - h * .55f, x, base - h)
                quadraticTo(x + w * .7f, base - h * .55f, x + w, base + 2f)
                close()
            }
            // drawn after the combo text, so keep it a veil the
            // digits read through, not a cover over them
            drawPath(tongue, Brush.verticalGradient(
                listOf(Color(0xFFFFD166).copy(alpha = .42f),
                    tint.copy(alpha = .30f), tint.copy(alpha = 0f)),
                base - h, base + 2f))
        }
        "combo_swirl" -> for (i in 0 until slots) {
            // stars travelling ACROSS the word, weaving through the
            // letters left to right — a sweep, not a ring
            val phase = ((nowMs / 1600f) + i.toFloat() / slots) % 1f
            val x = left + rowW * phase
            val y = base - cap * .5f + sin(phase * Math.PI * 4).toFloat() * cap * .38f
            val fade = sin(phase * Math.PI).toFloat().coerceIn(0f, 1f)
            icon("star", Offset(x, y), 7f + tier * 2f,
                tint.copy(alpha = .25f + .7f * fade))
        }
        "combo_firstrains" -> for (i in 0 until slots + 3) {
            // rain falling onto the digits, splash tick at the baseline
            val phase = ((nowMs / 620f) + i * .381f) % 1f
            val x = left + rowW * ((i * .618f) % 1f)
            val y = base - cap - 14f + phase * (cap + 12f)
            drawLine(tint.copy(alpha = .8f * (1f - phase * .5f)),
                Offset(x, y), Offset(x - 3f, y + 11f + tier * 2f), 2.4f)
            if (phase > .82f) {
                val k = (phase - .82f) / .18f * 7f
                drawLine(tint.copy(alpha = .7f * (1f - (phase - .82f) / .18f)),
                    Offset(x - k, base + 3f), Offset(x + k, base + 3f), 2.2f)
            }
        }
        else -> Unit
    }
}

/**
 * Judgement style definition: the colour of ONE letter of the
 * judgement word, so the effect lives in the letters themselves
 * (neon hue sweep, gold shine travelling across, ripple wave of
 * brightness, mic-drop rose pulse) — never rings behind the word.
 * Render2D calls this per letter with the word's age; [base] is the
 * classic judgement colour, returned unchanged for Classic and for
 * removed/unknown ids (safe fallback). Non-Perfect words keep
 * [base] except Neon, which recolours every judgement.
 */
fun v13JudgeLetterColor(
    judgeId: String, word: String, index: Int, count: Int,
    ageMs: Float, light: Boolean, base: Color,
): Color {
    val item = v13Item(judgeId) ?: return base
    if (item.kind != V13Kind.JUDGE || count <= 0) return base
    val t = if (count == 1) 0f else index.toFloat() / (count - 1)
    val perfect = word.startsWith("Perfect")
    return when (item.id) {
        "judge_neon" -> when {
            perfect -> lerp(Color(0xFF2CFFB0), Color(0xFF2CE4FF),
                (t + ageMs / 900f) % 1f)
            word.startsWith("Great") -> Color(0xFF2CE4FF)
            word.startsWith("Too") -> Color(0xFFFFD166)
            else -> Color(0xFFFF4F9A)
        }
        "judge_gold" -> {
            if (!perfect) base else {
                val gold = if (light) Color(0xFF9A6A00) else Color(0xFFFFC53D)
                val shine = (ageMs / 520f) * 1.6f - .3f
                val near = (1f - kotlin.math.abs(t - shine) * 3f)
                    .coerceIn(0f, 1f)
                lerp(gold, Color(0xFFFFF3B0), near * .85f)
            }
        }
        "judge_ripple" -> {
            if (!perfect) base else {
                val wave = .5f + .5f *
                    sin(ageMs / 160.0 - index * 1.1).toFloat()
                lerp(Color(0xFF2C7CFF), Color(0xFF7FE7FF), wave)
            }
        }
        "judge_mic" -> {
            if (!perfect) base else {
                val pulse = .5f + .5f *
                    sin(ageMs / 200.0 - index * .9).toFloat()
                lerp(Mat.Rose, Color(0xFFFF8FB5), pulse)
            }
        }
        else -> base
    }
}

// ---------------------------------------------------------------- shop

@Composable private fun V13ItemPreview(sp: SharedPreferences, item: V13Item) {
    Box(Modifier.size(84.dp), Alignment.Center) {
        when (item.kind) {
            V13Kind.FRAME -> V13FrameRing(item, 58.dp) { Avatar(sp.getInt("avatar", 0), 58.dp) }
            V13Kind.NOTE -> Canvas(Modifier.size(76.dp, 52.dp)) {
                val face = Path().apply {
                    addRoundRect(RoundRect(3f, 3f, size.width - 3f, size.height - 3f, CornerRadius(16f)))
                }
                drawPath(face, Brush.verticalGradient(listOf(Mat.Rose, Mat.Burgundy)))
                v13NoteSkinOverlay(item.id, face, center, size.minDimension * .30f, Color.White)
                if (item.id == "note_classic") icon("note", center, size.minDimension * .30f, Mat.Cream)
            }
            // V40: combo previews are the Style icon everywhere
            // (Store included) — Flame/First Rains/all read as
            // the same item on every surface.
            V13Kind.COMBO -> ChunkyIcon(
                item.icon, item.colors.firstOrNull() ?: Mat.Rose, 48.dp)
            // judgement preview: the word itself, letter colours applied
            V13Kind.JUDGE -> Row {
                "PERFECT".forEachIndexed { i, ch ->
                    Text(
                        ch.toString(), fontFamily = Display, fontSize = 16.sp,
                        color = v13JudgeLetterColor(
                            item.id, "Perfect", i, 7, 260f, Mat.light,
                            Color(0xFF5CFF9D)),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Groove Coins shop: balance, kind chips, carousel of cosmetics per kind.
 * Buy equips immediately; owned items equip on tap. HOOK: one tab/section.
 */
@Composable fun V13ShopScreen(sp: SharedPreferences) {
    var kind by remember { mutableStateOf(V13Kind.FRAME) }
    var rev by remember { mutableIntStateOf(0) }
    // Purchase confirmation: coins never move on the first tap.
    // (Revive/rewind is exempt by design — no confirm there.)
    var confirmBuy by remember { mutableStateOf<V13Item?>(null) }
    val bal = coinBalance(sp)
    Section("Groove Coins", "gem")
    GameCard(glow = true) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChunkyIcon("gem", Mat.Gold, 30.dp)
                Text("%,d".format(bal), color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 30.sp)
            }
            Text(
                "%,d earned".format(v13CoinsEarned(sp)),
                color = Mat.Cream.copy(alpha = .6f), fontFamily = Display, fontSize = 12.sp,
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (k in V13Kind.values())
            GameChip(k.label, selected = k == kind, iconKind = k.icon) { kind = k }
    }
    // V16 rotating stock: this week's featured shelf, 25% off
    val featured = remember(rev) { v13FeaturedItems() }
    Text(
        "Featured this week · 25% off: " + featured.joinToString(" · ") { it.name },
        color = Mat.Rose, fontFamily = Display, fontSize = 12.sp,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    val items = remember(kind, rev) { v13Items(kind) }
    CardCarousel(items, height = 252.dp, sidePadding = 44.dp) { item, _ ->
        val owned = v13IsOwned(sp, item)
        val equipped = v13EquippedId(sp, item.kind) == item.id
        val priceNow = v13PriceNow(item)
        val gateLabel = v13GateLabel(sp, item)
        GameCard(Modifier.fillMaxWidth(), glow = equipped) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                V13ItemPreview(sp, item)
                NoClipTitle(
                    item.name, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                    maxLines = 2, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // one short line: featured discount, season, or the gate still to earn
                val note = when {
                    owned -> null
                    gateLabel != null -> gateLabel
                    priceNow < item.price -> "Featured · was %,d".format(item.price)
                    item.season != null -> V13_SEASONS.firstOrNull { it.id == item.season }?.name
                    else -> null
                }
                if (note != null) NoClipTitle(
                    note, color = Mat.Cream.copy(alpha = .65f), fontFamily = Display,
                    fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(10.dp))
                when {
                    equipped -> GameChip("EQUIPPED", selected = true, iconKind = "check") {}
                    owned -> GameChip("Equip", selected = false) { if (v13Equip(sp, item)) rev++ }
                    gateLabel != null -> GameChip(gateLabel, selected = false, locked = true) {}
                    item.price == 0 -> GameChip("Equip", selected = false) {
                        if (v13Buy(sp, item)) rev++
                    }
                    bal >= priceNow -> GameChip(v13PriceLabel(item), selected = true, iconKind = "gem") {
                        confirmBuy = item
                    }
                    else -> GameChip(v13PriceLabel(item), selected = false, locked = true) {}
                }
            }
        }
    }
    confirmBuy?.let { item ->
        val price = v13PriceNow(item)
        GameDialog(onDismiss = { confirmBuy = null }) {
            Text("BUY ${item.name.uppercase()}", color = Mat.Cream,
                fontFamily = Display, fontWeight = FontWeight.Medium,
                fontSize = 20.sp, maxLines = 2)
            Text("%,d coins · balance %,d".format(price, coinBalance(sp)),
                color = Mat.Cream.copy(alpha = .88f), fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(20.dp))
            GameButton("Buy · %,d coins".format(price),
                Modifier.fillMaxWidth(), iconKind = "gem") {
                confirmBuy = null
                if (v13Buy(sp, item)) rev++
            }
            Spacer(Modifier.height(10.dp))
            GameButton("Cancel", Modifier.fillMaxWidth(),
                color = Mat.PanelHi) { confirmBuy = null }
        }
    }
    Spacer(Modifier.height(24.dp))
}

// ---------------------------------------------------------------- sharing
//
// The OLD SPLIT share card, restored: left half sharp cover (or
// avatar art on player cards), right half the same art heavily
// blurred as the panel, avatar circle sitting on the seam with
// ripple rings crossing it, AFROTAP written vertically up the
// sharp half, category pill top-right of the panel. Composed,
// not piled: medal/star words become icons, the challenger /
// username appears once (footer), no "medal to match" tile, and
// every line auto-fits inside safe margins (ShareTextMath —
// shrink/wrap, never clip, never dangle, never ellipsise).
// Every share type in this file + Screens results goes through
// vSplitShareImage; Cover.kt's flat poster is no longer used
// by these surfaces.

private val splitIconCache = HashMap<String, android.graphics.Path>()

/** Draw a game-icons silhouette (GameIcons.PATHS, 512 viewBox)
 *  centred at (cx, cy) — the same pack ChunkyIcon draws. */
private fun drawSplitIcon(
    cv: android.graphics.Canvas, p: android.graphics.Paint,
    kind: String, cx: Float, cy: Float, size: Float, colour: Int,
) {
    val data = GameIcons.PATHS[kind] ?: return
    val path = splitIconCache.getOrPut(kind) {
        PathParser().parsePathString(data).toPath().asAndroidPath()
    }
    cv.save()
    cv.translate(cx - size / 2f, cy - size / 2f)
    cv.scale(size / 512f, size / 512f)
    p.style = android.graphics.Paint.Style.FILL
    p.shader = null; p.color = colour
    cv.drawPath(path, p)
    cv.restore()
}

private fun splitArgb(col: Color): Int = (0xFF shl 24) or
    ((col.red * 255).toInt() shl 16) or
    ((col.green * 255).toInt() shl 8) or (col.blue * 255).toInt()

/** The player's equipped banner as bitmap art (set art, or its
 *  gradient rendered) — the sharp half on player cards, so the
 *  avatar circle on the seam is not a repeat of the left half. */
private fun splitBannerArt(
    ctx: Context, sp: SharedPreferences,
): Bitmap? = runCatching {
    val id = equippedBanner(sp, sp.getInt("v35_stars", 0))
    if (id in 0 until BANNER_GRADIENT_BASE) {
        val res = ctx.resources.getIdentifier(
            "banner_$id", "drawable", ctx.packageName)
        if (res == 0) null
        else BitmapFactory.decodeResource(ctx.resources, res)
    } else {
        val g = GRADIENT_BANNERS[(id - BANNER_GRADIENT_BASE)
            .coerceIn(0, GRADIENT_BANNERS.size - 1)]
        val bmp = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(
            0f, 0f, 540f, 960f, splitArgb(g.a), splitArgb(g.b),
            android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, 540f, 960f, p)
        bmp
    }
}.getOrNull()

/** The challenged/results song's art, or null — never another
 *  song's cover standing in for a named song. */
private fun splitCoverArt(ctx: Context, coverName: String?): Bitmap? {
    if (coverName.isNullOrBlank()) return null
    val f = File(songDir(ctx), coverName)
    return (if (f.exists()) coverBitmap(f, 1024) else null)
        ?: thumbFile(ctx, coverName).takeIf { it.exists() }
            ?.let { BitmapFactory.decodeFile(it.absolutePath) }
}

/**
 * Share the split card. [spec] is the existing V35ShareSpec so
 * callers keep their shape; [medal] (StatMath ladder) and
 * [stars] draw as icons, [iconKind] is a game-icons badge
 * (achievement), [challenger] replaces the footer username so
 * the challenger is named exactly once, and [codeOnCard] prints
 * a short TAP-XXXXXX code on the panel (the long AT1 code in
 * spec.code stays caption-only, as before).
 */
fun vSplitShareImage(
    ctx: Context, chooser: String, spec: V35ShareSpec,
    extraText: String? = null, medal: Int = 0, stars: Int = -1,
    iconKind: String = "", challenger: String = "",
    codeOnCard: String = "",
) {
    if (android.os.Build.VERSION.SDK_INT < 29) {
        android.widget.Toast.makeText(
            ctx, "Sharing needs Android 10 or newer",
            android.widget.Toast.LENGTH_SHORT).show(); return
    }
    val tap = ShareTextMath.normalizeTapCode(codeOnCard)
        ?: ShareTextMath.tapCodeIn(extraText ?: "")
        ?: ShareTextMath.tapCodeIn(spec.code)
    var caption = when {
        spec.code.isBlank() || spec.code.startsWith("TAP") -> extraText
        extraText.isNullOrBlank() ->
            "Paste this code in AfroTap Challenges:\n${spec.code}"
        extraText.contains(spec.code) -> extraText
        else -> "$extraText\n${spec.code}"
    }
    if (tap != null && caption?.contains(tap) != true)
        caption = listOfNotNull(caption?.takeIf { it.isNotBlank() },
            "Enter this code in AfroTap Challenges: $tap")
            .joinToString("\n")
    try {
        sharePngBitmap(
            ctx,
            drawSplitShareCard(ctx, spec, medal, stars, iconKind,
                challenger, tap ?: ""),
            chooser, caption)
    } catch (e: Exception) {
        android.widget.Toast.makeText(
            ctx, plainError(e, "Could not share"),
            android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Split-card version of V36.kt's v38SharePoster, same spec —
 *  Profile.kt / V36.kt poster shares reroute by swapping the
 *  function name only. */
fun vSplitSharePoster(
    ctx: Context, chooser: String, spec: V38PosterSpec,
    extraText: String? = null,
) {
    vSplitShareImage(
        ctx, chooser,
        V35ShareSpec(
            kicker = spec.category,
            headline = spec.headline,
            heroValue = spec.heroValue,
            heroLabel = spec.heroLabel,
            tiles = spec.tiles,
            coverName = spec.coverName,
            footer = "",
            avatarHero = spec.coverName == null,
            colourFromSong = spec.coverName != null,
        ),
        extraText = extraText,
    )
}

/** Results share on the split card (Screens.kt hook): sharp
 *  cover left, score hero on the blurred panel, medal + stars
 *  as icons — no medal/star words anywhere on the card. */
fun vSplitShareResults(
    ctx: Context, name: String, title: String, artist: String,
    score: Int, stars: Int, tier: String, frame: Int = 0,
    medal: Int = 0,
) {
    vSplitShareImage(
        ctx, "Share score",
        V35ShareSpec(
            kicker = "Results",
            headline = title.ifBlank { "My score" },
            sub = artist,
            coverName = name,
            heroValue = "%,d".format(score),
            heroLabel = listOf("score", tier)
                .filter { it.isNotBlank() }.joinToString(" · "),
            avatarHero = false,
            colourFromSong = true,
            frame = frame,
        ),
        medal = medal, stars = stars.coerceIn(0, 5),
    )
}

private fun drawSplitShareCard(
    ctx: Context, spec: V35ShareSpec, medalIn: Int, starsIn: Int,
    iconKind: String, challenger: String, tapCode: String,
): Bitmap {
    val w = 1080; val h = 1920; val seam = 540f
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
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
    val xb = weight(600); val bold = weight(600)
    val medium = weight(500); val regular = weight(400)
    val agu = try { ctx.resources.getFont(R.font.agu_display) }
        catch (e: Exception) { archivo }
    val sp = v13Prefs(ctx)
    val cover = splitCoverArt(ctx, spec.coverName)
    val avatar = v35AvatarBitmap(ctx, sp)
    val headline = spec.headline.trim().ifBlank { "AfroTap" }
    val username = challenger.trim().removePrefix("@").ifBlank {
        spec.username.trim().removePrefix("@")
            .ifBlank { v35Username(sp) }
    }
    // Sharp half art: the song's cover; on player cards the
    // equipped banner (so the seam avatar is not a repeat);
    // else the designed fallback label — never a different
    // song's art.
    val heroArt = cover
        ?: if (spec.avatarHero) splitBannerArt(ctx, sp) ?: avatar
            ?: fallbackCoverBitmap(ctx, username, headline, 768)
        else fallbackCoverBitmap(ctx, headline, spec.sub, 768)
    val cream = 0xFFFFEFF3.toInt()
    val soft = (0xE6 shl 24) or (cream and 0xFFFFFF)
    val gold = 0xFFFFC53D.toInt()
    val medalColour = splitArgb(
        MEDAL_COLORS.getOrElse(medalIn.coerceIn(0, 4)) { Color(gold) })
    val rightX = seam + 52f
    val rightW = w - 52f - rightX

    fun setPaint(size: Float, face: android.graphics.Typeface,
                 col: Int, spacing: Float = 0f,
                 align: android.graphics.Paint.Align =
                     android.graphics.Paint.Align.LEFT) {
        p.style = android.graphics.Paint.Style.FILL; p.shader = null
        p.typeface = face; p.textSize = size; p.color = col
        p.letterSpacing = spacing; p.textAlign = align
        p.clearShadowLayer()
    }
    fun measure(text: String, size: Float,
                face: android.graphics.Typeface,
                spacing: Float = 0f): Float {
        setPaint(size, face, cream, spacing)
        val m = p.measureText(text); p.letterSpacing = 0f; return m
    }
    fun fit(text: String, start: Float, min: Float, maxW: Float,
            face: android.graphics.Typeface, maxLines: Int,
            spacing: Float = 0f): Pair<Float, List<String>> =
        ShareTextMath.fit(text, start, min, maxW, maxLines) { t, size ->
            measure(t, size, face, spacing)
        }
    fun drawLines(lines: List<String>, size: Float,
                  face: android.graphics.Typeface, col: Int,
                  x: Float, top: Float, spacing: Float = 0f): Float {
        setPaint(size, face, col, spacing)
        lines.forEachIndexed { i, line ->
            cv.drawText(line, x, top + size * 0.92f + i * size * 1.16f, p)
        }
        p.letterSpacing = 0f
        return top + lines.size * size * 1.16f
    }
    fun drawCrop(img: Bitmap, dst: android.graphics.RectF) {
        val dstAspect = dst.width() / dst.height()
        val srcAspect = img.width.toFloat() / img.height
        val src = if (srcAspect > dstAspect) {
            val sw = (img.height * dstAspect).toInt().coerceAtLeast(1)
            android.graphics.Rect((img.width - sw) / 2, 0,
                (img.width + sw) / 2, img.height)
        } else {
            val sh = (img.width / dstAspect).toInt().coerceAtLeast(1)
            android.graphics.Rect(0, (img.height - sh) / 2,
                img.width, (img.height + sh) / 2)
        }
        p.style = android.graphics.Paint.Style.FILL; p.shader = null
        p.isFilterBitmap = true
        cv.drawBitmap(img, src, dst, p)
        p.isFilterBitmap = false
    }

    // ---- compose the text first (dedupe, icons, auto-fit) ----
    val category = spec.kicker.trim()
        .replace(Regex("(?i)^afrotap\\s*[·\\-–—:]?\\s*"), "").trim()
        .ifEmpty { if (spec.avatarHero) "Player" else "Song" }
        .uppercase()
    var heroValue = spec.heroValue.trim()
    var heroLabel = spec.heroLabel.trim()
    var tiles = spec.tiles
    if (heroValue.isEmpty() && tiles.isNotEmpty()) {
        heroValue = tiles[0].first.trim()
        heroLabel = tiles[0].second.trim()
        tiles = tiles.drop(1)
    }
    var stars = starsIn
    val heroStars = ShareTextMath.starsIn(heroValue)
    if (heroStars >= 0) { if (stars < 0) stars = heroStars; heroValue = "" }
    tiles = tiles.filter { (v, _) ->
        val s = ShareTextMath.starsIn(v)
        if (s >= 0 && stars < 0) stars = s
        s < 0
    }
    val heroMedalIcon = medalIn > 0 ||
        ShareTextMath.labelWantsMedalIcon(heroLabel)
    val heroStarIcon = !heroMedalIcon && stars < 0 &&
        ShareTextMath.labelWantsStarIcon(heroLabel)
    val heroLabelClean = ShareTextMath.stripIconWords(heroLabel)
        .takeUnless {
            it.equals(category, true) || it.equals(headline, true) ||
                it.equals(username, true)
        } ?: ""
    if (heroValue.equals(headline, true) ||
        heroValue.equals(username, true)) heroValue = ""
    val subClean = spec.sub.lines().map { it.trim() }
        .filter { it.isNotEmpty() }.joinToString("\n")
        .takeUnless {
            it.equals(headline, true) || it.equals(username, true) ||
                it.equals(category, true)
        }?.let { if (it.length <= 200) it
            else it.take(200).substringBeforeLast(' ') } ?: ""
    tiles = ShareTextMath.dedupeTiles(tiles, listOf(
        headline, category, heroValue, username, challenger,
        heroLabelClean)).take(4)
    val dare = spec.footer.trim()
        .takeUnless {
            it.equals(headline, true) || it.equals(username, true)
        }?.uppercase() ?: ""

    val (headSize, headLines) = fit(headline, 84f, 42f, rightW, xb, 4)
    val (subSize, subLines) = if (subClean.isEmpty())
        0f to emptyList<String>()
        else fit(subClean, 40f, 27f, rightW, regular, 3)
    val heroIcon = heroMedalIcon || heroStarIcon
    val heroFace = if (heroValue.isNotEmpty() &&
        heroValue.all { it.isDigit() || it in ",.%+" }) agu else xb
    val (heroSize, heroLines) = if (heroValue.isEmpty())
        0f to emptyList<String>()
        else fit(heroValue, 124f, 54f,
            rightW - if (heroIcon) 92f else 0f, heroFace, 2)
    val (labelSize, labelLines) =
        if (heroValue.isEmpty() || heroLabelClean.isEmpty())
            0f to emptyList<String>()
        else fit(heroLabelClean.uppercase(), 30f, 21f, rightW,
            bold, 2, spacing = 0.14f)
    class TileRow(val value: String, val label: String,
                  val icon: String, val valueSize: Float,
                  val labelSize: Float, val labelLines: List<String>)
    fun tileRow(v: String, l: String): TileRow {
        val low = l.lowercase()
        val icon = when {
            ShareTextMath.labelWantsMedalIcon(l) -> "medal"
            ShareTextMath.labelWantsStarIcon(l) -> "star"
            "minute" in low || "clock" in low -> "clock"
            "artist" in low -> "mic"
            "genre" in low || "dna" in low -> "wave"
            "combo" in low || "streak" in low -> "flame"
            "clear" in low -> "check"
            "score" in low -> "trophy"
            "song" in low -> "disc"
            "play" in low -> "play"
            else -> "disc"
        }
        val label = ShareTextMath.stripIconWords(l)
            .takeUnless { it.equals(v, true) } ?: ""
        val textW = rightW - if (icon.isEmpty()) 0f else 58f
        val vs = ShareTextMath.fitSingleLine(v, 46f, 27f, textW) { t, s ->
            measure(t, s, xb)
        }
        val (ls, ll) = if (label.isEmpty()) 0f to emptyList<String>()
            else fit(label.uppercase(), 25f, 19f, textW, bold, 2,
                spacing = 0.12f)
        return TileRow(v, label, icon, vs, ls, ll)
    }
    var tileRows = tiles.map { tileRow(it.first, it.second) }
    fun stackHeight(): Float =
        (if (iconKind.isNotBlank()) 104f else 0f) +
            headLines.size * headSize * 1.16f +
            (if (subLines.isEmpty()) 0f
             else 18f + subLines.size * subSize * 1.16f) +
            (if (heroLines.isEmpty()) 0f
             else 46f + heroLines.size * heroSize * 1.16f) +
            (if (labelLines.isEmpty()) 0f
             else 14f + labelLines.size * labelSize * 1.16f) +
            (if (stars in 0..5) 68f else 0f) +
            (if (tileRows.isEmpty()) 0f else 38f + tileRows.sumOf {
                (22f + it.valueSize * 1.16f +
                    (if (it.labelLines.isEmpty()) 0f
                     else 6f + it.labelLines.size * it.labelSize * 1.16f) +
                    22f).toDouble()
            }.toFloat()) +
            (if (tapCode.isEmpty()) 0f else 44f + 34f + 88f)
    // Supporting tiles give way first; headline/hero never clip.
    while (tileRows.isNotEmpty() && stackHeight() > 1064f)
        tileRows = tileRows.dropLast(1)

    // ---- the split ground ----
    drawCrop(heroArt, android.graphics.RectF(0f, 0f, seam, h.toFloat()))
    val tiny = Bitmap.createScaledBitmap(heroArt, 18, 64, true)
    drawCrop(tiny, android.graphics.RectF(seam, 0f, w.toFloat(), h.toFloat()))
    if (tiny !== heroArt) tiny.recycle()
    // Frosted dark wash over the blur so cream type always clears
    // it — a wash over the art, never a flat burgundy slab.
    p.style = android.graphics.Paint.Style.FILL
    p.shader = android.graphics.LinearGradient(
        0f, 0f, 0f, h.toFloat(),
        intArrayOf(0x66000000, 0x8C000000.toInt(), 0xB3000000.toInt()),
        floatArrayOf(0f, 0.55f, 1f),
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(seam, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
    // Gentle foot shade on the sharp half for the vertical word.
    p.shader = android.graphics.LinearGradient(
        0f, h * 0.55f, 0f, h.toFloat(),
        intArrayOf(0x00000000, 0x59000000), null,
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(0f, h * 0.55f, seam, h.toFloat(), p); p.shader = null
    // Seam shadow + hairline.
    p.shader = android.graphics.LinearGradient(
        seam, 0f, seam + 64f, 0f,
        intArrayOf(0x59000000, 0x00000000), null,
        android.graphics.Shader.TileMode.CLAMP)
    cv.drawRect(seam, 0f, seam + 64f, h.toFloat(), p); p.shader = null
    p.color = (0x80 shl 24) or (cream and 0xFFFFFF)
    cv.drawRect(seam - 1.5f, 0f, seam + 1.5f, h.toFloat(), p)

    // ---- avatar circle on the seam, ripple crossing it ----
    val avCx = seam; val avCy = 452f; val avR = 150f
    p.style = android.graphics.Paint.Style.STROKE
    for (i in 0 until 4) {
        p.strokeWidth = 3.5f
        p.color = if (i == 1) v35ShareFrameAccent(spec.frame)
            else ((0x66 - i * 0x14) shl 24) or (cream and 0xFFFFFF)
        if (i == 1) p.color = (0xB3 shl 24) or (p.color and 0xFFFFFF)
        cv.drawCircle(avCx, avCy, avR + 26f + i * 62f, p)
    }
    p.style = android.graphics.Paint.Style.FILL
    val avImg = avatar
        ?: fallbackCoverBitmap(ctx, username, headline, 512)
    val disc = android.graphics.Path().apply {
        addCircle(avCx, avCy, avR, android.graphics.Path.Direction.CW)
    }
    // opaque disc behind the avatar: transparent avatar art
    // used to let the split ground wash through it
    p.color = cream; cv.drawCircle(avCx, avCy, avR, p)
    cv.save(); cv.clipPath(disc)
    drawCrop(avImg, android.graphics.RectF(
        avCx - avR, avCy - avR, avCx + avR, avCy + avR))
    cv.restore()
    p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 6f
    p.color = cream; cv.drawCircle(avCx, avCy, avR - 3f, p)
    p.style = android.graphics.Paint.Style.FILL

    // ---- vertical AFROTAP up the sharp half ----
    val vSize = ShareTextMath.fitSingleLine(
        "AFROTAP", 48f, 30f, 800f) { t, s -> measure(t, s, agu, 0.22f) }
    val vW = measure("AFROTAP", vSize, agu, 0.22f)
    cv.save()
    cv.translate(74f, 1460f); cv.rotate(-90f)
    p.color = 0x59000000
    cv.drawRoundRect(-vW / 2 - 34f, -44f, vW / 2 + 34f, 44f,
        44f, 44f, p)
    setPaint(vSize, agu, cream, 0.22f,
        android.graphics.Paint.Align.CENTER)
    cv.drawText("AFROTAP", vSize * 0.11f, vSize * 0.36f, p)
    p.letterSpacing = 0f
    cv.restore()

    // ---- category pill, top-right of the panel ----
    val pillTop = 36f; val pillH = 72f
    val catSize = ShareTextMath.fitSingleLine(
        category, 32f, 19f, rightW - 58f) { t, s ->
        measure(t, s, bold, 0.14f)
    }
    val pillW = (measure(category, catSize, bold, 0.14f) + 58f)
        .coerceAtMost(rightW)
    p.color = cream
    cv.drawRoundRect(w - 36f - pillW, pillTop, w - 36f,
        pillTop + pillH, pillH / 2, pillH / 2, p)
    setPaint(catSize, bold, 0xFF1D0B12.toInt(), 0.14f,
        android.graphics.Paint.Align.CENTER)
    cv.drawText(category, w - 36f - pillW / 2 + catSize * 0.07f,
        pillTop + pillH / 2 + catSize * 0.36f, p)
    p.letterSpacing = 0f

    // ---- panel text stack ----
    var y = 648f + maxOf(0f, minOf(300f, (1064f - stackHeight()) / 2f))
    if (iconKind.isNotBlank()) {
        p.color = (0x2E shl 24) or (cream and 0xFFFFFF)
        cv.drawCircle(rightX + 40f, y + 40f, 40f, p)
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 3f
        p.color = (0x59 shl 24) or (cream and 0xFFFFFF)
        cv.drawCircle(rightX + 40f, y + 40f, 40f, p)
        p.style = android.graphics.Paint.Style.FILL
        drawSplitIcon(cv, p, iconKind, rightX + 40f, y + 40f, 54f, gold)
        y += 104f
    }
    y = drawLines(headLines, headSize, xb, cream, rightX, y)
    if (subLines.isNotEmpty()) {
        y += 18f
        y = drawLines(subLines, subSize, regular, soft, rightX, y)
    }
    if (heroLines.isNotEmpty()) {
        y += 46f
        if (heroIcon) drawSplitIcon(
            cv, p, if (heroMedalIcon) "medal" else "star",
            rightX + 34f, y + heroSize * 0.54f, 68f,
            if (heroMedalIcon) medalColour else gold)
        y = drawLines(heroLines, heroSize, heroFace, cream,
            rightX + if (heroIcon) 92f else 0f, y)
        if (labelLines.isNotEmpty()) {
            y += 14f
            y = drawLines(labelLines, labelSize, bold, soft,
                rightX, y, spacing = 0.14f)
        }
    }
    if (stars in 0..5) {
        y += 10f
        for (i in 0 until 5) drawSplitIcon(
            cv, p, "star", rightX + 24f + i * 58f, y + 24f, 48f,
            if (i < stars) gold
            else (0x59 shl 24) or (cream and 0xFFFFFF))
        y += 58f
    }
    if (tileRows.isNotEmpty()) {
        y += 38f
        for (row in tileRows) {
            p.color = (0x33 shl 24) or (cream and 0xFFFFFF)
            cv.drawRect(rightX, y, rightX + rightW, y + 2f, p)
            y += 22f
            val tx = rightX + if (row.icon.isEmpty()) 0f else 58f
            if (row.icon.isNotEmpty()) drawSplitIcon(
                cv, p, row.icon, rightX + 20f,
                y + row.valueSize * 0.54f, 42f,
                if (row.icon == "medal") medalColour else gold)
            y = drawLines(listOf(row.value), row.valueSize, xb,
                cream, tx, y)
            if (row.labelLines.isNotEmpty()) {
                y += 6f
                y = drawLines(row.labelLines, row.labelSize, bold,
                    soft, tx, y, spacing = 0.12f)
            }
            y += 22f
        }
    }
    if (tapCode.isNotEmpty()) {
        y += 44f
        y = drawLines(listOf("CHALLENGE CODE"), 24f, bold, soft,
            rightX, y, spacing = 0.18f)
        y += 10f
        val codeSize = ShareTextMath.fitSingleLine(
            tapCode, 48f, 32f, rightW - 64f) { t, s ->
            measure(t, s, xb, 0.06f)
        }
        val chipW = (measure(tapCode, codeSize, xb, 0.06f) + 64f)
            .coerceAtMost(rightW)
        p.color = cream
        cv.drawRoundRect(rightX, y, rightX + chipW, y + 88f,
            26f, 26f, p)
        setPaint(codeSize, xb, 0xFF1D0B12.toInt(), 0.06f,
            android.graphics.Paint.Align.CENTER)
        cv.drawText(tapCode, rightX + chipW / 2 + codeSize * 0.03f,
            y + 44f + codeSize * 0.36f, p)
        p.letterSpacing = 0f
        y += 88f
    }

    // ---- footer: the player once, then the dare ----
    p.color = (0x40 shl 24) or (cream and 0xFFFFFF)
    cv.drawRect(rightX, 1748f, rightX + rightW, 1750f, p)
    val userText = "@$username"
    val userSize = ShareTextMath.fitSingleLine(
        userText, 38f, 23f, rightW) { t, s -> measure(t, s, medium) }
    setPaint(userSize, medium, cream)
    cv.drawText(userText, rightX, 1812f, p)
    if (dare.isNotEmpty()) {
        val dareSize = ShareTextMath.fitSingleLine(
            dare, 26f, 18f, rightW) { t, s -> measure(t, s, bold, 0.14f) }
        setPaint(dareSize, bold, soft, 0.14f)
        cv.drawText(dare, rightX, 1862f, p)
        p.letterSpacing = 0f
    }
    return bmp
}

/**
 * R14-1: every share is an image card. Signature kept for existing callers;
 * the text is rendered onto the split card (first line = headline; a
 * TAP-XXXXXX code in the text prints on the panel, a long AT1| code
 * stays caption-only) and also rides in EXTRA_TEXT so paste-import and
 * captions keep working. Prefer the structured shares below where the data
 * is known (Wrapped / challenge / achievement).
 */
fun v13ShareText(ctx: Context, text: String, title: String = "Share") {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val code = lines.firstOrNull { it.startsWith("AT1|") } ?: ""
    val headline = lines.firstOrNull { !it.startsWith("AT1|") } ?: title
    val body = lines.dropWhile { it == headline }
        .filter { !it.startsWith("AT1|") }
        .joinToString("\n")
    vSplitShareImage(
        ctx, title,
        V35ShareSpec(
            kicker = title.takeUnless { it.equals("Share", true) }
                ?: "Player",
            headline = headline,
            sub = body,
            code = code,
            footer = if (body.contains("beat it", ignoreCase = true)) "" else "Can you beat it?",
            avatarHero = true,
        ),
        extraText = text,
    )
}

// ---------------------------------------------------------------- wrapped
//
// V36 Wrapped story cards: one stat per tall card, loud colour,
// avatar centre stage — Spotify Wrapped's principles (one hero
// per card, bold type, shareable story format) in AfroTap's own
// identity (ripple rings, Agu Display, avatar/banner colour).
// Cards: rhythm personality, minutes/plays, Top Artist, Top
// Song, Top Genre, peak month/time, Top 5, stars summary. Every
// card shares as its own V36 share card with one hero stat.

class V13WrappedData(
    val plays: Int, val completed: Int, val songs: Int, val secs: Double,
    val topSong: String, val topSongPlays: Int, val topArtist: String,
    // Top song's file, so its album art can colour the Top Song
    // story/share card (title alone cannot find the cover).
    val topSongFile: String = "",
    val stars: Int, val medals: IntArray, val perfectRuns: Int,
    val longestCombo: Int, val bestScore: Int, val bestSong: String,
    val streakNow: Int, val streakBest: Long, val dnaTop: String, val level: Int,
    // V36 story-card fields (defaulted: old constructors still work)
    val topSongArtist: String = "",
    val topArtistPlays: Int = 0,
    val topGenre: String = "",
    val topGenrePlays: Int = 0,
    val topSongs: List<Pair<String, Int>> = emptyList(),
    val topArtists: List<Pair<String, Int>> = emptyList(),
    val topGenres: List<Pair<String, Int>> = emptyList(),
    val peakMonth: String = "",
    val peakMonthPlays: Int = 0,
    val peakMonthSecs: Double = 0.0,
    val peakHour: Int = -1,
    val peakHourPlays: Int = 0,
    val personality: Identity = Identity("Newcomer", "", emptyList()),
) {
    val minutes: Long get() = (secs / 60.0).toLong()
}

private fun v13TitleOf(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).first } catch (e: Exception) {
        song.substringBeforeLast('.')
    }

private fun v13ArtistOf(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).second } catch (e: Exception) { "" }

/**
 * V35 canonical star total: the SAME number home/profile display
 * ([totalStars] over the song files, legacy bonus + floor included),
 * never a second sum over history bests (Wrapped used to disagree
 * with the profile). The value is stored under "v35_stars" whenever
 * the library is available, so a surface without the file list (or a
 * transient empty library) reads the stored canonical total instead
 * of dropping to zero / a different count.
 */
fun v35CanonicalStars(
    ctx: Context, sp: SharedPreferences, files: List<File>? = null,
): Int {
    val lib = files ?: runCatching { listSongs(ctx) }.getOrDefault(emptyList())
    if (lib.isNotEmpty()) {
        val total = totalStars(sp, lib)
        sp.edit().putInt("v35_stars", total)
            .putInt("v35_canonical_stars", total).apply()
        return total
    }
    return listOf(
        sp.getInt("v35_stars", 0),
        sp.getInt("v35_canonical_stars", 0),
        sp.getInt("stars_total_floor", 0),
    ).max()
}

/** Deterministic ranking: plays desc, name asc on ties — the same
 *  history always crowns the same Top Artist/Genre/DNA. */
private fun v36Ranked(counts: Map<String, Int>): List<Pair<String, Int>> =
    counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
            .thenBy { it.key.lowercase() })
        .map { it.key to it.value }

private fun v36MonthLabel(yyyyMm: String): String = try {
    val parsed = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US)
        .parse(yyyyMm)
    if (parsed == null) yyyyMm else java.text.SimpleDateFormat(
        "MMMM yyyy", java.util.Locale.getDefault()).format(parsed)
} catch (e: Exception) { yyyyMm }

private fun v36HourLabel(hour: Int): String {
    if (hour !in 0..23) return ""
    fun h12(h: Int): String {
        val x = h % 24
        val suffix = if (x < 12) "am" else "pm"
        val shown = when (val m = x % 12) { 0 -> 12; else -> m }
        return "$shown $suffix"
    }
    val daypart = when (hour) {
        in 5..11 -> "mornings"
        in 12..16 -> "afternoons"
        in 17..21 -> "evenings"
        else -> "late nights"
    }
    return "${h12(hour)}–${h12(hour + 1)} · $daypart"
}

/** AfroTap Wrapped numbers, all from the existing history/prefs. */
fun v13Wrapped(ctx: Context, sp: SharedPreferences): V13WrappedData {
    val db = HistoryDb.get(ctx)
    db.backfillOnce(sp)
    val tot = db.totals()
    val plays = db.songPlays()
    val byArtist = HashMap<String, Int>()
    val byGenre = HashMap<String, Int>()
    val dnaCounts = HashMap<String, Int>()
    for ((song, n) in plays) {
        val artist = v13ArtistOf(ctx, song).trim()
        if (artist.isNotEmpty()) {
            val lead = firstArtist(artist).ifEmpty { artist }
            byArtist[lead] = (byArtist[lead] ?: 0) + n
        }
        genreOf(sp, song, artist)?.canonical?.let { g ->
            byGenre[g] = (byGenre[g] ?: 0) + n
        }
        for (tag in dnaOf(sp, song))
            dnaCounts[tag] = (dnaCounts[tag] ?: 0) + n
    }
    if (byGenre.isEmpty()) for ((g, n) in db.genrePlayCounts())
        byGenre[g] = n
    val topArtists = v36Ranked(byArtist)
    val topGenres = v36Ranked(byGenre)
    val bests = db.medalBests()
    val best = db.best("score DESC")
    // peak month: most counted plays, then most seconds, then latest
    val peak = db.periods("yyyy-MM", 240).maxWithOrNull(
        compareBy<Period> { it.plays }.thenBy { it.secs }.thenBy { it.label })
    val peakHour = db.peakHour()
    return V13WrappedData(
        plays = tot.attempts, completed = tot.completed, songs = tot.songs, secs = tot.secs,
        topSong = plays.firstOrNull()?.let { v13TitleOf(ctx, it.first) } ?: "",
        topSongPlays = plays.firstOrNull()?.second ?: 0,
        topSongFile = plays.firstOrNull()?.first ?: "",
        topArtist = topArtists.firstOrNull()?.first ?: "",
        stars = v35CanonicalStars(ctx, sp), // canonical totalStars, not a history re-sum
        medals = StatMath.medalCounts(bests.map { it.third }),
        perfectRuns = tot.fullCombos,
        longestCombo = db.longestCombo(),
        bestScore = best?.score ?: 0,
        bestSong = best?.let { v13TitleOf(ctx, it.song) } ?: "",
        streakNow = streak(sp),
        streakBest = AchEngine.metrics(db, sp).streakDays,
        dnaTop = v36Ranked(dnaCounts).firstOrNull()?.first ?: "",
        level = level(sp),
        topSongArtist = plays.firstOrNull()
            ?.let { v13ArtistOf(ctx, it.first).trim() } ?: "",
        topArtistPlays = topArtists.firstOrNull()?.second ?: 0,
        topGenre = topGenres.firstOrNull()?.first ?: "",
        topGenrePlays = topGenres.firstOrNull()?.second ?: 0,
        topSongs = plays.take(5).map { v13TitleOf(ctx, it.first) to it.second },
        topArtists = topArtists.take(5),
        topGenres = topGenres.take(5),
        peakMonth = peak?.let { v36MonthLabel(it.label) } ?: "",
        peakMonthPlays = peak?.plays ?: 0,
        peakMonthSecs = peak?.secs ?: 0.0,
        peakHour = peakHour?.first ?: -1,
        peakHourPlays = peakHour?.second ?: 0,
        personality = IdentityMath.classify(db.identityInput()),
    )
}

fun v13WrappedText(sp: SharedPreferences, d: V13WrappedData): String {
    val name = v35Username(sp)
    val medalLine = (4 downTo 1).filter { d.medals[it] > 0 }
        .joinToString(" · ") { "${d.medals[it]} ${StatMath.medalName(it)}" }
    return buildString {
        append("My AfroTap Wrapped\n")
        append("$name · Lv ${d.level} · ${d.personality.name}\n")
        append("${"%,d".format(d.minutes)} minutes · ${d.plays} plays · ${d.songs} songs\n")
        if (d.topArtist.isNotEmpty())
            append("Top artist: ${d.topArtist} (${d.topArtistPlays} plays)\n")
        if (d.topSong.isNotEmpty())
            append("Top song: ${d.topSong} (${d.topSongPlays} plays)\n")
        if (d.topGenre.isNotEmpty())
            append("Top genre: ${d.topGenre} (${d.topGenrePlays} plays)\n")
        if (d.peakMonth.isNotEmpty())
            append("Peak month: ${d.peakMonth} (${d.peakMonthPlays} plays)\n")
        if (d.peakHour >= 0)
            append("Peak time: ${v36HourLabel(d.peakHour)}\n")
        if (d.topSongs.isNotEmpty()) {
            append("Top 5:\n")
            d.topSongs.forEachIndexed { i, (title, n) ->
                append("${i + 1}. $title ($n plays)\n")
            }
        }
        append("${d.stars} stars · ${d.perfectRuns} Perfect Runs · best combo ${d.longestCombo}\n")
        if (medalLine.isNotEmpty()) append("Medals: $medalLine\n")
        if (d.bestScore > 0) append("Best score: ${"%,d".format(d.bestScore)} on ${d.bestSong}\n")
        append("Streak: ${d.streakNow} days (best ${d.streakBest})\n")
        if (d.dnaTop.isNotEmpty()) append("Music DNA: ${d.dnaTop}\n")
        append("Can you beat it?")
    }
}

/**
 * Wrapped share on the split card: personality as the
 * headline, minutes as the one hero stat, plays / star-count
 * (star icon, not the word) / top genre supporting, username
 * once in the footer. Caption carries the full Wrapped text
 * including the Top 5.
 */
fun v13ShareWrapped(ctx: Context, sp: SharedPreferences, d: V13WrappedData) {
    val tiles = ArrayList<Pair<String, String>>()
    tiles.add("%,d".format(d.plays) to "plays · ${d.songs} songs")
    tiles.add("%,d".format(d.stars) to "stars")
    if (d.topGenre.isNotEmpty()) tiles.add(d.topGenre to "top genre")
    else if (d.topArtist.isNotEmpty()) tiles.add(d.topArtist to "top artist")
    vSplitShareImage(
        ctx, "Share Wrapped",
        V35ShareSpec(
            kicker = "AfroTap Wrapped",
            headline = if (d.plays >= 10) d.personality.name
                else "My Wrapped",
            tiles = tiles.take(3),
            heroValue = "%,d".format(d.minutes),
            heroLabel = "minutes played",
            avatarHero = true,
        ),
        extraText = v13WrappedText(sp, d),
    )
}

/** Share one Wrapped story card as its own split card: one
 *  hero stat (Top Song's sharp half is its cover). */
fun v36ShareWrappedCard(
    ctx: Context, sp: SharedPreferences, d: V13WrappedData, kind: String,
) {
    val spec = when (kind) {
        "personality" -> V35ShareSpec(
            kicker = "Wrapped · Rhythm personality",
            headline = d.personality.name,
            heroValue = d.personality.traits
                .firstOrNull { it.startsWith("Average accuracy") }
                ?.substringAfter("Average accuracy")?.trim() ?: "",
            heroLabel = "average accuracy",
            avatarHero = true,
        )
        "artist" -> V35ShareSpec(
            kicker = "Wrapped · Top artist",
            headline = d.topArtist.ifEmpty { "Top artist" },
            heroValue = "%,d".format(d.topArtistPlays),
            heroLabel = "plays · top artist",
            avatarHero = true,
        )
        "song" -> V35ShareSpec(
            kicker = "Wrapped · Top song",
            headline = d.topSong.ifEmpty { "Top song" },
            sub = d.topSongArtist,
            coverName = d.topSongFile.ifEmpty { null },
            heroValue = "%,d".format(d.topSongPlays),
            heroLabel = "plays · top song",
            avatarHero = true, colourFromSong = true,
        )
        "genre" -> V35ShareSpec(
            kicker = "Wrapped · Top genre",
            headline = d.topGenre.ifEmpty { "Top genre" },
            heroValue = "%,d".format(d.topGenrePlays),
            heroLabel = "plays · top genre",
            avatarHero = true,
        )
        "peak" -> V35ShareSpec(
            kicker = "Wrapped · Peak month",
            headline = d.peakMonth.ifEmpty { "Peak month" },
            heroValue = "%,d".format(d.peakMonthPlays),
            heroLabel = "plays · peak month",
            avatarHero = true,
        )
        "top5" -> V35ShareSpec(
            kicker = "Wrapped · Top 5",
            headline = d.topSong.ifEmpty { "Your Top 5" },
            coverName = d.topSongFile.ifEmpty { null },
            heroValue = "%,d".format(d.topSongPlays),
            heroLabel = "plays · number 1",
            avatarHero = true, colourFromSong = true,
        )
        "summary" -> V35ShareSpec(
            kicker = "Wrapped · Stars",
            headline = "My Wrapped",
            heroValue = "%,d".format(d.stars),
            heroLabel = "stars",
            avatarHero = true,
        )
        else -> V35ShareSpec(
            kicker = "Wrapped · Minutes",
            headline = "My Wrapped",
            heroValue = "%,d".format(d.minutes),
            heroLabel = "minutes played",
            avatarHero = true,
        )
    }
    vSplitShareImage(ctx, "Share Wrapped card", spec,
        extraText = v13WrappedText(sp, d))
}

/** Loud story-card colour pairs, rotated by the player's avatar
 *  so the sequence is personal but deterministic. Cream text
 *  clears every pair; no burgundy, no pastel wash. */
private val V36_STORY_COLOURS = listOf(
    Color(0xFF0E7C66) to Color(0xFF073B4C),
    Color(0xFFC2410C) to Color(0xFF7C2D12),
    Color(0xFF6D28D9) to Color(0xFF1E1B4B),
    Color(0xFFBE185D) to Color(0xFF500724),
    Color(0xFF15803D) to Color(0xFF052E16),
    Color(0xFF0369A1) to Color(0xFF082F49),
    Color(0xFFB45309) to Color(0xFF451A03),
    Color(0xFF0F766E) to Color(0xFF042F2E),
)

private class V36Story(
    val kind: String, val kicker: String, val hero: String,
    val label: String, val sub: String,
    val rows: List<Pair<String, String>> = emptyList(),
    val coverFile: String = "",
)

@Composable private fun V36WrappedStoryCard(
    sp: SharedPreferences, d: V13WrappedData,
    story: V36Story, index: Int, onShare: () -> Unit,
) {
    val ctx = LocalContext.current
    val avatarId = remember {
        runCatching { equippedAvatar(sp, d.stars) }.getOrDefault(0)
    }
    val colours = if (index == 0) {
        // first card wears the player's own banner gradient,
        // deepened so cream type stays loud and readable
        val bannerId = runCatching { equippedBanner(sp, d.stars) }
            .getOrDefault(BANNER_GRADIENT_BASE)
        if (bannerId >= BANNER_GRADIENT_BASE) {
            val g = GRADIENT_BANNERS[(bannerId - BANNER_GRADIENT_BASE)
                .coerceIn(0, GRADIENT_BANNERS.size - 1)]
            lerp(g.b, Color.Black, 0.38f) to lerp(g.a, Color.Black, 0.30f)
        } else V36_STORY_COLOURS[avatarId % V36_STORY_COLOURS.size]
    } else V36_STORY_COLOURS[(avatarId + index) % V36_STORY_COLOURS.size]
    val cream = Color(0xFFFFEFF3)
    val thumb = remember(story.coverFile) {
        if (story.coverFile.isNotEmpty()) loadThumb(ctx, story.coverFile)
        else null
    }
    Box(
        Modifier.fillMaxWidth().height(528.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(
                listOf(colours.first, colours.second))),
    ) {
        // AfroTap ripple rings behind the hero
        Canvas(Modifier.fillMaxWidth().height(300.dp)) {
            val c = Offset(size.width / 2, size.height * 0.62f)
            for (i in 0 until 4) {
                drawCircle(
                    cream.copy(alpha = 0.20f - i * 0.04f),
                    size.width * (0.30f + i * 0.11f), c,
                    style = Stroke(if (i == 0) 3f else 2f),
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().fillMaxHeight().padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // V37: AFROTAP + category pill, one row, same margins
            Row(Modifier.fillMaxWidth().height(32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("AFROTAP", color = cream, fontFamily = Display,
                    fontWeight = FontWeight.Medium, fontSize = 13.sp,
                    letterSpacing = 3.sp, maxLines = 1,
                    modifier = Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(999.dp))
                    .background(cream)
                    .padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(story.kicker.uppercase(), color = colours.second,
                        fontFamily = Display, fontWeight = FontWeight.Medium,
                        fontSize = 10.sp, letterSpacing = 1.sp, maxLines = 1)
                }
            }
            if (story.rows.isEmpty()) {
                Spacer(Modifier.height(26.dp))
                if (thumb != null) {
                    androidx.compose.foundation.Image(
                        thumb, null,
                        Modifier.size(148.dp).clip(CircleShape)
                            .border(3.dp, cream, CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    // V37: circular centred avatar, unwashed
                    androidx.compose.foundation.Image(
                        painterResource(avatarRes(avatarId)), null,
                        Modifier.size(148.dp).clip(CircleShape)
                            .border(3.dp, cream, CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                }
                Spacer(Modifier.height(22.dp))
                NoClipTitle(
                    story.hero, color = cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 42.sp, minSize = 22.sp,
                    textAlign = TextAlign.Center, maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                NoClipTitle(
                    story.label.uppercase(), color = cream.copy(alpha = .92f),
                    fontFamily = Display, fontWeight = FontWeight.Medium,
                    fontSize = 12.sp, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center, maxLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (story.sub.isNotEmpty()) NoClipTitle(
                    story.sub, color = cream.copy(alpha = .88f),
                    fontSize = 14.sp, minSize = 11.sp,
                    textAlign = TextAlign.Center, maxLines = 3,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            } else {
                Spacer(Modifier.height(18.dp))
                NoClipTitle(
                    story.hero, color = cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 38.sp, minSize = 22.sp,
                    textAlign = TextAlign.Center, maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                NoClipTitle(
                    story.label.uppercase(), color = cream.copy(alpha = .92f),
                    fontFamily = Display, fontWeight = FontWeight.Medium,
                    fontSize = 12.sp, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center, maxLines = 1,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Spacer(Modifier.height(14.dp))
                // V37: ranked secondary entries as readable opaque rows
                story.rows.forEachIndexed { i, (title, note) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(colours.second)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}", color = cream,
                            fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp,
                            modifier = Modifier.size(width = 36.dp, height = 30.dp))
                        NoClipTitle(
                            title, color = cream, fontFamily = Display,
                            fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                            minSize = 12.sp, maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(note, color = cream,
                            fontFamily = Display, fontWeight = FontWeight.Medium,
                            fontSize = 13.sp, maxLines = 1,
                            modifier = Modifier.padding(start = 10.dp))
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(999.dp))
                    .background(cream)
                    .clickable { onShare() }
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChunkyIcon("share", colours.second, 17.dp)
                Text("  SHARE THIS CARD", color = colours.second,
                    fontFamily = Display, fontWeight = FontWeight.Medium,
                    fontSize = 12.sp, letterSpacing = 1.sp, maxLines = 1)
            }
            Text(
                "@${v35Username(sp)} · AfroTap Wrapped",
                color = cream.copy(alpha = .85f), fontSize = 11.sp,
                maxLines = 1, modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** Wrapped screen: story-card carousel + share. HOOK: Journey. */
@Composable fun V13WrappedScreen(sp: SharedPreferences) {
    val ctx = LocalContext.current
    val d = remember { v13Wrapped(ctx, sp) }
    Section("AfroTap Wrapped", "party")
    if (d.plays == 0) {
        Entry("party", "Nothing to wrap yet")
        return
    }
    val stories = ArrayList<V36Story>()
    if (d.plays >= 10) stories.add(V36Story(
        "personality", "Rhythm personality", d.personality.name,
        "your rhythm personality",
        d.personality.traits.take(2).joinToString(" · "),
    ))
    stories.add(V36Story(
        "minutes", "Minutes", "%,d".format(d.minutes),
        "minutes played",
        "${"%,d".format(d.plays)} plays · ${d.songs} songs · ${d.completed} clears",
    ))
    if (d.topArtist.isNotEmpty()) stories.add(V36Story(
        "artist", "Top artist", d.topArtist,
        "top artist · ${d.topArtistPlays} plays", "",
        rows = d.topArtists.map { it.first to "${it.second} plays" },
    ))
    if (d.topSong.isNotEmpty()) stories.add(V36Story(
        "song", "Top song", d.topSong,
        "top song · ${d.topSongPlays} plays", "",
        rows = d.topSongs.map { it.first to "${it.second} plays" },
    ))
    if (d.topGenre.isNotEmpty()) stories.add(V36Story(
        "genre", "Top genre", d.topGenre,
        "top genre · ${d.topGenrePlays} plays", "",
        rows = d.topGenres.map { it.first to "${it.second} plays" },
    ))
    if (d.peakMonth.isNotEmpty()) stories.add(V36Story(
        "peak", "Peak month", d.peakMonth,
        "${d.peakMonthPlays} plays · ${StatMath.duration(d.peakMonthSecs)}",
        if (d.peakHour >= 0)
            "Peak time ${v36HourLabel(d.peakHour)} (${d.peakHourPlays} plays)"
        else "",
    ))
    // V37: no separate Top 5 card — the Top song card is the ranked list.
    stories.add(V36Story(
        "summary", "Stars", "%,d".format(d.stars), "stars",
        "${d.perfectRuns} Perfect Runs · best combo ${d.longestCombo} · " +
            "Lv ${d.level}",
    ))
    CardCarousel(stories, height = 544.dp, sidePadding = 36.dp) { story, _ ->
        V36WrappedStoryCard(
            sp, d, story, stories.indexOf(story),
        ) { v36ShareWrappedCard(ctx, sp, d, story.kind) }
    }
    Spacer(Modifier.height(12.dp))
    Pill("Share Wrapped", Modifier.fillMaxWidth()) {
        v13ShareWrapped(ctx, sp, d)
    }
    Spacer(Modifier.height(24.dp))
}

// ---------------------------------------------------------------- seasonal

/** One seasonal mission. [metric] uses MissionMath's metric names
 *  (plays/clears/days/songs/fc/hard) so progress is the same maths as
 *  weekly/monthly missions; rewards are XP + coins (coins = xp/2 via
 *  grantCoinsForMission, the one mission-claim path). */
class V35SeasonMission(
    val id: String, val title: String, val metric: String,
    val goal: Long, val xp: Int, val minPct: Double = 0.0,
) {
    // V36: event missions pay XP only (xp already includes the old coin
    // value). The ledger validates mission coins by exact id/amount and
    // has no seasonal ids, so seasonal coin grants were rejected on sync
    // and reversed; XP is a max-merged counter and cannot double-pay.
    val coins: Int get() = 0
}

/** Theme hook for the current season: surfaces (home backdrop, season
 *  card, shop shelf) tint from this instead of hard-coding a season. */
class V35SeasonTheme(
    val seasonId: String, val name: String, val icon: String,
    val accent: Color, val deep: Color, val tagline: String,
)

class V13Season(
    val id: String, val name: String, val icon: String, val bonus: Int,
    val months: String = "", val accent: Color = Mat.Rose,
    val deep: Color = Mat.Burgundy, val tagline: String = "",
    val missions: List<V35SeasonMission> = emptyList(),
) {
    fun theme() = V35SeasonTheme(id, name, icon, accent, deep, tagline)
}

/**
 * V35 integrated seasonal calendar: four seasons tiling the year
 * (Harmattan Dec-Feb across the year turn, First Rains Mar-May,
 * Rainy Jun-Aug, Ember Sep-Nov), each with its bonus, three missions,
 * a seasonal shop item (V13_CATALOG, season = id) and a theme hook.
 * Currently (December) Harmattan Groove is live.
 */
val V13_SEASONS = listOf(
    V13Season(
        "harmattan", "Harmattan Groove", "sun", 150,
        months = "Dec – Feb", accent = Color(0xFFFFC53D),
        deep = Color(0xFF7A4A00), tagline = "Dry-season dust, warm grooves",
        missions = listOf(
            V35SeasonMission("harm_plays", "Play 25 songs in the Harmattan", "plays", 25, 120),
            V35SeasonMission("harm_days", "Play on 7 different days", "days", 7, 150),
            V35SeasonMission("harm_fc", "Get a Perfect Run", "fc", 1, 180),
            V35SeasonMission("harm_clears", "Clear 18 songs", "clears", 18, 135),
            V35SeasonMission("harm_acc", "Clear 6 songs with 85%+ accuracy", "clearsAcc", 6, 165, minPct = .85),
        ),
    ),
    V13Season(
        "firstrains", "First Rains", "bigwave", 150,
        months = "Mar – May", accent = Color(0xFF7FE7FF),
        deep = Color(0xFF0B4A5E), tagline = "The first rain breaks the dust",
        missions = listOf(
            V35SeasonMission("rains_clears", "Clear 20 songs", "clears", 20, 120),
            V35SeasonMission("rains_songs", "Clear 12 different songs", "songs", 12, 150),
            V35SeasonMission("rains_hard", "Clear 5 songs on Hard or Extreme", "hard", 5, 180),
            V35SeasonMission("rains_plays", "Play 30 songs in the first rains", "plays", 30, 135),
            V35SeasonMission("rains_fc", "Get a Perfect Run", "fc", 1, 165),
        ),
    ),
    V13Season(
        "rainy", "Rainy Season", "wave", 200,
        months = "Jun – Aug", accent = Color(0xFF7DE3FF),
        deep = Color(0xFF0B3C5D), tagline = "Rain on the roof, rhythm inside",
        missions = listOf(
            V35SeasonMission("rainy_plays", "Play 30 songs in the rains", "plays", 30, 135),
            V35SeasonMission("rainy_days", "Play on 10 different days", "days", 10, 165),
            V35SeasonMission("rainy_fc", "Get 2 Perfect Runs", "fc", 2, 210),
            V35SeasonMission("rainy_songs", "Clear 15 different songs", "songs", 15, 150),
            V35SeasonMission("rainy_acc", "Clear 8 songs with 85%+ accuracy", "clearsAcc", 8, 180, minPct = .85),
        ),
    ),
    V13Season(
        "ember", "Ember Season", "flame", 200,
        months = "Sep – Nov", accent = Color(0xFFFF8A4C),
        deep = Color(0xFF6E2400), tagline = "Embers before the harmattan",
        missions = listOf(
            V35SeasonMission("ember_clears", "Clear 25 songs", "clears", 25, 135),
            V35SeasonMission("ember_songs", "Clear 15 different songs", "songs", 15, 165),
            V35SeasonMission("ember_hard", "Clear 8 songs on Hard or Extreme", "hard", 8, 210),
            V35SeasonMission("ember_days", "Play on 10 different days", "days", 10, 150),
            V35SeasonMission("ember_fc", "Get 2 Perfect Runs", "fc", 2, 195),
        ),
    ),
)

/** Current season + its claim key (e.g. "2026-ember"). Harmattan spans the
 *  year turn (Dec–Feb), so Jan/Feb belong to the season that began in Dec. */
fun v13SeasonNow(now: Long = System.currentTimeMillis()): Pair<V13Season, String> {
    val cal = Calendar.getInstance().apply { timeInMillis = now }
    val month = cal.get(Calendar.MONTH) + 1
    val year = cal.get(Calendar.YEAR)
    return when (month) {
        12 -> V13_SEASONS[0] to "$year-harmattan"
        1, 2 -> V13_SEASONS[0] to "${year - 1}-harmattan"
        3, 4, 5 -> V13_SEASONS[1] to "$year-firstrains"
        6, 7, 8 -> V13_SEASONS[2] to "$year-rainy"
        else -> V13_SEASONS[3] to "$year-ember"
    }
}

/** [start, end) millis of the season instance named by [key]
 *  ("2026-harmattan" = 1 Dec 2026 to 1 Mar 2027). */
fun v35SeasonWindow(key: String): Pair<Long, Long> {
    val year = key.substringBefore('-').toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
    val id = key.substringAfter('-', "")
    fun at(y: Int, month1: Int): Long = Calendar.getInstance().apply {
        set(y, month1 - 1, 1, 0, 0, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return when (id) {
        "harmattan" -> at(year, 12) to at(year + 1, 3)
        "firstrains" -> at(year, 3) to at(year, 6)
        "rainy" -> at(year, 6) to at(year, 9)
        else -> at(year, 9) to at(year, 12)
    }
}

class V35SeasonSlot(
    val season: V13Season, val key: String,
    val start: Long, val end: Long, val current: Boolean,
) {
    fun daysLeft(now: Long = System.currentTimeMillis()): Long =
        ((end - now) / 86400000L).coerceAtLeast(0)
}

/** The integrated calendar around [now]: the live season first, then
 *  the next three in order, each with its window. */
fun v35SeasonCalendar(now: Long = System.currentTimeMillis()): List<V35SeasonSlot> {
    val (cur, curKey) = v13SeasonNow(now)
    val idx = V13_SEASONS.indexOf(cur)
    val out = ArrayList<V35SeasonSlot>()
    var (start, end) = v35SeasonWindow(curKey)
    for (off in 0 until V13_SEASONS.size) {
        val season = V13_SEASONS[(idx + off) % V13_SEASONS.size]
        if (off > 0) {
            // each season starts the day the previous one ends
            start = end
            val y = Calendar.getInstance().apply { timeInMillis = start }
                .get(Calendar.YEAR)
            val key = "$y-${season.id}"
            end = v35SeasonWindow(key).second
            out.add(V35SeasonSlot(season, key, start, end, current = false))
        } else {
            out.add(V35SeasonSlot(season, curKey, start, end, current = true))
        }
    }
    return out
}

/** Theme hook: tint for the live season (home/shop/card surfaces). */
fun v35SeasonTheme(now: Long = System.currentTimeMillis()): V35SeasonTheme =
    v13SeasonNow(now).first.theme()

/** The live season's shop item, if any (rotating seasonal stock). */
fun v35SeasonShopItem(now: Long = System.currentTimeMillis()): V13Item? =
    V13_CATALOG.firstOrNull { it.season == v13SeasonNow(now).first.id }

fun v13SeasonClaimed(sp: SharedPreferences, now: Long = System.currentTimeMillis()): Boolean {
    val key = v13SeasonNow(now).second
    // V35 no-duplicate-restore: local pref, local grant mark, or the
    // server-confirmed claim list — any one means already claimed.
    return sp.getString("v13_season_claimed", "") == key ||
        v13GrantMarked(sp, "season_$key") ||
        v35ServerClaimed(sp, "season:$key")
}

/** Claim this season's coin bonus. Once per season; 0 if already claimed. */
fun v13ClaimSeason(sp: SharedPreferences, now: Long = System.currentTimeMillis()): Int {
    val (season, key) = v13SeasonNow(now)
    if (v13SeasonClaimed(sp, now)) {
        // heal the local marker from the confirmed claim, pay nothing
        sp.edit().putString("v13_season_claimed", key).apply()
        return 0
    }
    if (!v13MarkGrant(sp, "season_$key")) return 0
    sp.edit().putString("v13_season_claimed", key).commit()
    // V31: one-time claim, server-guarded -- a data clear +
    // re-claim is rejected already_claimed and reversed on sync
    applyCoinDelta(sp, season.bonus, "season", "season:$key")
    return season.bonus
}

/** Seasonal mission progress from this season's own plays (same
 *  metric maths as MissionMath.progress). */
fun v35SeasonMissionProgress(
    ctx: Context, mission: V35SeasonMission,
    now: Long = System.currentTimeMillis(),
): Long {
    val key = v13SeasonNow(now).second
    val (start, end) = v35SeasonWindow(key)
    val rows = try { HistoryDb.get(ctx).attemptRows() } catch (e: Exception) { emptyList() }
        .filter { it.ts in start until end }
    return MissionMath.progress(
        Mission(mission.id, mission.title, mission.metric, mission.goal,
            mission.xp, mission.minPct), rows)
}

fun v35SeasonMissionClaimed(
    ctx: Context, sp: SharedPreferences, mission: V35SeasonMission,
    now: Long = System.currentTimeMillis(),
): Boolean {
    val key = v13SeasonNow(now).second
    val period = "s:$key"
    return mission.id in (try { HistoryDb.get(ctx).claimedIds(period) }
        catch (e: Exception) { emptySet() }) ||
        v13GrantMarked(sp, "mission_${period}_${mission.id}") ||
        v36Claimed(sp, "v36_event_${key}_${mission.id}") ||
        v35ServerClaimed(sp, "mission:$period:${mission.id}")
}

/** Claim a finished seasonal mission: XP + coins, once ever. The
 *  claim key rides the normal mission ledger format
 *  ("mission:s:<seasonKey>:<id>") so Backend restore rebuilds the
 *  local markers and a restored account cannot claim it again. */
fun v35ClaimSeasonMission(
    ctx: Context, sp: SharedPreferences, mission: V35SeasonMission,
    now: Long = System.currentTimeMillis(),
): Boolean {
    if (v35SeasonMissionClaimed(ctx, sp, mission, now)) return false
    if (v35SeasonMissionProgress(ctx, mission, now) < mission.goal) return false
    val seasonKey = v13SeasonNow(now).second
    val period = "s:$seasonKey"
    // V36 claim-once: grant mark first (state-blob union), then the
    // history row (also union-merged); either one blocks a re-claim
    // after clear-data + restore. XP only — see V35SeasonMission.coins.
    if (!v13MarkGrant(sp, "v36_event_${seasonKey}_${mission.id}")) return false
    val db = HistoryDb.get(ctx)
    if (!db.claimMission(period, mission.id, now, mission.xp, mission.title))
        return false
    grantXp(sp, mission.xp)
    return true
}

/**
 * Seasonal event card: live season (currently Harmattan), its bonus
 * claim, the four-season calendar strip, this season's missions with
 * progress/rewards. Themed from
 * [v35SeasonTheme]. HOOK unchanged: V13SeasonCard(sp) in Missions hub.
 */
@Composable fun V13SeasonCard(sp: SharedPreferences) {
    val ctx = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    val (season, _) = remember(rev) { v13SeasonNow() }
    val theme = remember(rev) { v35SeasonTheme() }
    val claimed = remember(rev) { v13SeasonClaimed(sp) }
    val calendar = remember(rev) { v35SeasonCalendar() }
    GameCard(glow = !claimed) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).gameSurface(theme.deep, radius = 15.dp),
                Alignment.Center,
            ) { ChunkyIcon(season.icon, theme.accent, 28.dp) }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                NoClipTitle(season.name, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp, maxLines = 1)
                Text(
                    (if (claimed) "Bonus claimed" else "+${season.bonus} Groove Coins") +
                        " · ${season.months} · ${calendar.first().daysLeft()} days left",
                    color = Mat.Cream.copy(alpha = .65f), fontFamily = Display, fontSize = 12.sp,
                    maxLines = 2,
                )
            }
            if (claimed) ChunkyIcon("check", Mat.Rose, 24.dp)
            else GameChip("Claim", selected = true, iconKind = "gem") {
                if (v13ClaimSeason(sp) > 0) rev++
            }
        }
        // integrated calendar: all four seasons, live one lit
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            calendar.forEach { slot ->
                Column(
                    Modifier.gameSurface(
                        if (slot.current) theme.deep else Mat.PanelHi, radius = 14.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ChunkyIcon(slot.season.icon,
                        if (slot.current) theme.accent else Mat.Cream.copy(alpha = .55f), 20.dp)
                    Text(slot.season.name.substringBefore(" Groove").substringBefore(" Season"),
                        color = Mat.Cream, fontFamily = Display, fontSize = 11.sp, maxLines = 1)
                    Text(slot.season.months, color = Mat.Cream.copy(alpha = .6f),
                        fontFamily = Display, fontSize = 10.sp, maxLines = 1)
                }
            }
        }
        // this season's missions: progress + XP/coin rewards
        Spacer(Modifier.height(10.dp))
        season.missions.forEach { mission ->
            val progress = remember(rev, mission.id) {
                v35SeasonMissionProgress(ctx, mission) }
            val done = progress >= mission.goal
            val mClaimed = remember(rev, mission.id) {
                v35SeasonMissionClaimed(ctx, sp, mission) }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChunkyIcon(season.icon,
                    if (done) theme.accent else Mat.Cream.copy(alpha = .45f), 20.dp)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    NoClipTitle(mission.title, color = Mat.Cream,
                        fontFamily = Display, fontSize = 13.sp, maxLines = 2)
                    Text(
                        "${minOf(progress, mission.goal)} / ${mission.goal}" +
                            " · +${mission.xp} XP",
                        color = Mat.Cream.copy(alpha = .65f),
                        fontFamily = Display, fontSize = 11.sp, maxLines = 1,
                    )
                }
                when {
                    mClaimed -> ChunkyIcon("check", Mat.Rose, 20.dp)
                    done -> GameChip("Claim", selected = true, iconKind = "gem") {
                        if (v35ClaimSeasonMission(ctx, sp, mission)) rev++
                    }
                    else -> Text("+${mission.xp} XP", color = theme.accent,
                        fontFamily = Display, fontSize = 12.sp)
                }
            }
        }
        // V36 event bonus: every event mission claimed this season
        val seasonKey = calendar.first().key
        val allClaimed = remember(rev) { season.missions.all {
            v35SeasonMissionClaimed(ctx, sp, it) } }
        val bonusClaimed = v36EventBonusClaimed(sp, seasonKey)
        if (allClaimed || bonusClaimed) Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChunkyIcon("bolt", theme.accent, 20.dp)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                NoClipTitle("Event complete", color = Mat.Cream,
                    fontFamily = Display, fontSize = 13.sp, maxLines = 1)
                Text(if (bonusClaimed) "Bonus claimed"
                    else "+200 XP · Electric frame",
                    color = Mat.Cream.copy(alpha = .65f),
                    fontFamily = Display, fontSize = 11.sp, maxLines = 1)
            }
            if (bonusClaimed) ChunkyIcon("check", Mat.Rose, 20.dp)
            else GameChip("Claim", selected = true, iconKind = "gem") {
                if (v36ClaimEventBonus(sp, seasonKey)) rev++
            }
        }
    }
}

// ---------------------------------------------------------------- challenges
//
// Two code forms for the same challenge: a short server code
// TAP-XXXXXX (CHALLENGE_CODES.sql via Backend.createChallengeCode
// / resolveChallengeCode, printed on the share card) and the
// original offline AT1| code, which stays the fallback whenever
// the server code cannot be made (offline, SQL not run yet) and
// stays importable forever. Accepted challenges still persist
// locally as AT1 codes, so nothing about storage changes.

class V13SongRef(val fileName: String, val title: String, val artist: String)

/** A friend challenge: beat this score/medal on this song+tier. */
class V13Challenge(
    val song: String, val title: String, val artist: String, val tier: Int,
    val targetScore: Int, val targetMedal: Int, val from: String,
)

/**
 * V35: a challenge's medal is DERIVED from its target score and tier
 * (the one StatMath ladder over tierMax), never picked independently
 * — a 40%-of-max target cannot demand a Diamond medal, and a Gold
 * score always carries its Gold medal. Encoding, decoding, sharing,
 * status and the create UI all go through this.
 */
fun v35ChallengeMedal(targetScore: Int, tier: Int): Int {
    val max = tierMax(tier.coerceIn(0, 2))
    return if (max > 0) StatMath.medalOf(targetScore.coerceAtLeast(0).toDouble() / max) else 0
}

private fun v13Enc(s: String): String =
    s.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A")

private fun v13Dec(s: String): String =
    s.replace("%7C", "|").replace("%0A", "\n").replace("%25", "%")

fun v13ChallengeCode(ch: V13Challenge): String = listOf(
    "AT1", v13Enc(ch.song), v13Enc(ch.title), v13Enc(ch.artist),
    ch.tier.coerceIn(0, 2).toString(), ch.targetScore.coerceAtLeast(0).toString(),
    v35ChallengeMedal(ch.targetScore, ch.tier).toString(), v13Enc(ch.from),
).joinToString("|")

/** Parses a code, tolerating surrounding share text. Null if not a code. */
fun v13DecodeChallenge(text: String): V13Challenge? {
    val line = text.lines().map { it.trim() }.firstOrNull { it.startsWith("AT1|") } ?: return null
    val p = line.split("|")
    if (p.size < 8) return null
    val tier = p[4].toIntOrNull() ?: return null
    val score = p[5].toIntOrNull() ?: return null
    val medal = p[6].toIntOrNull() ?: return null
    if (p[1].isBlank()) return null
    // medal in the code is ignored: re-derived from score/tier so an
    // old/hand-edited code can never demand the wrong medal
    @Suppress("UNUSED_EXPRESSION") medal
    return V13Challenge(
        v13Dec(p[1]), v13Dec(p[2]), v13Dec(p[3]),
        tier.coerceIn(0, 2), score.coerceAtLeast(0),
        v35ChallengeMedal(score, tier), v13Dec(p[7]),
    )
}

/**
 * Share caption. With a server [tapCode] the short code is the
 * whole ask; without one (offline / SQL not run) the original
 * AT1 code rides along exactly as before, so the challenge
 * still travels and imports with no backend at all.
 */
fun v13ChallengeShareText(
    ch: V13Challenge, tapCode: String? = null,
): String {
    val tier = TIER_NAMES.getOrNull(ch.tier)?.lowercase()
        ?.replaceFirstChar { it.uppercase() } ?: "Normal"
    val head = "AfroTap challenge from ${ch.from}: " +
        "score ${"%,d".format(ch.targetScore)} " +
        "on \"${ch.title}\"" +
        "${if (ch.artist.isNotEmpty()) " by ${ch.artist}" else ""} ($tier)."
    val tap = tapCode?.let { ShareTextMath.normalizeTapCode(it) }
    return if (tap != null)
        "$head\nEnter this code in AfroTap Challenges: $tap"
    else
        "$head\nPaste this code in AfroTap Challenges:\n" +
            v13ChallengeCode(ch)
}

/**
 * Challenge share on the split card: sharp cover left, score to
 * beat on the blurred panel with the medal as an icon, the
 * challenger named once (footer), no "medal to match" tile.
 * Online, a TAP-XXXXXX code is created first and printed on
 * the card + caption; offline or before CHALLENGE_CODES.sql is
 * run, the share goes out immediately with the AT1 fallback
 * text instead — sharing never waits on or fails for the server
 * beyond one quick attempt while there is a network.
 */
fun v13ShareChallenge(ctx: Context, ch: V13Challenge) {
    val sp = v13Prefs(ctx)
    fun share(tapCode: String?) {
        // R15-1: the song's single difficulty badge, shown once.
        val tier = TIER_NAMES.getOrNull(ch.tier)?.lowercase()
            ?.replaceFirstChar { it.uppercase() } ?: "Normal"
        vSplitShareImage(
            ctx, "Share challenge",
            V35ShareSpec(
                kicker = "Challenge",
                headline = ch.title,
                sub = if (ch.artist.isNotEmpty()) "by ${ch.artist}" else "",
                code = if (tapCode == null) v13ChallengeCode(ch) else "",
                footer = "Beat it if you can",
                coverName = ch.song,
                heroValue = "%,d".format(ch.targetScore),
                heroLabel = "score to beat · $tier",
                avatarHero = true,
                colourFromSong = true,
            ),
            extraText = v13ChallengeShareText(ch, tapCode),
            medal = v35ChallengeMedal(ch.targetScore, ch.tier),
            challenger = ch.from,
            codeOnCard = tapCode ?: "",
        )
    }
    if (!v35Online(ctx)) { share(null); return }
    Thread {
        val tap = runCatching {
            Backend.createChallengeCode(
                sp, ch.song, ch.title, ch.artist, ch.tier,
                ch.targetScore, ch.from)
                .optString("code")
                .let { ShareTextMath.normalizeTapCode(it) }
        }.getOrNull()
        Handler(Looper.getMainLooper()).post { share(tap) }
    }.start()
}

/**
 * Resolve a TAP-XXXXXX code to a challenge. Blocking — call off
 * the main thread. Throws the Backend error (friendlyError /
 * isNotSetup turn it into plain text) when the code is unknown,
 * expired, or CHALLENGE_CODES.sql has not been run yet.
 */
fun v13ResolveTapChallenge(
    sp: SharedPreferences, code: String,
): V13Challenge {
    val tap = ShareTextMath.normalizeTapCode(code)
        ?: throw Backend.BackendException("challenge_code_invalid")
    val j = Backend.resolveChallengeCode(sp, tap)
    val song = j.optString("song")
    val title = j.optString("title")
    if (song.isBlank() || title.isBlank())
        throw Backend.BackendException("challenge_code_invalid")
    val tier = j.optInt("tier", 0).coerceIn(0, 2)
    val score = j.optInt("target_score", 0).coerceAtLeast(0)
    return V13Challenge(
        song, title, j.optString("artist"), tier, score,
        v35ChallengeMedal(score, tier), j.optString("from_name"),
    )
}

/** Accepted challenges, persisted as their codes. */
fun v13Challenges(sp: SharedPreferences): List<V13Challenge> =
    sp.getStringSet("v13_challenges", emptySet()).orEmpty()
        .mapNotNull { v13DecodeChallenge(it) }
        .sortedBy { it.title.lowercase() }

/** Accept (import) a challenge. False if already accepted. */
fun v13AcceptChallenge(sp: SharedPreferences, ch: V13Challenge): Boolean {
    val codes = sp.getStringSet("v13_challenges", emptySet()).orEmpty().toMutableSet()
    if (!codes.add(v13ChallengeCode(ch))) return false
    sp.edit().putStringSet("v13_challenges", codes).commit()
    return true
}

fun v13RemoveChallenge(sp: SharedPreferences, ch: V13Challenge) {
    val codes = sp.getStringSet("v13_challenges", emptySet()).orEmpty().toMutableSet()
    codes.remove(v13ChallengeCode(ch))
    sp.edit().putStringSet("v13_challenges", codes).commit()
}

class V13ChallengeStatus(val bestScore: Int, val bestMedal: Int, val done: Boolean)

/** Progress vs the player's own best on that song+tier (readBest, the same
 *  source song cards use). Done = score and medal targets both met. */
fun v13ChallengeStatus(sp: SharedPreferences, ch: V13Challenge): V13ChallengeStatus {
    val max = tierMax(ch.tier.coerceIn(0, 2))
    // V43: best percentage across every slot, scaled to this
    // challenge's cap — a best stored under another tier slot
    // (or before tier prefs were purged) still counts, so the
    // card never reads "Not played yet" over a real best.
    val best = songBestPct(sp, ch.song)
        ?.let { kotlin.math.round(it * max).toInt() } ?: 0
    val medal = if (max > 0) StatMath.medalOf(best.toDouble() / max) else 0
    return V13ChallengeStatus(
        best, medal,
        best >= ch.targetScore &&
            medal >= v35ChallengeMedal(ch.targetScore, ch.tier) && best > 0,
    )
}

@Composable fun V13ChallengeCard(
    sp: SharedPreferences, ch: V13Challenge,
    onPlay: ((V13Challenge) -> Unit)? = null,
    onRemove: ((V13Challenge) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val st = remember(ch.song, ch.tier) { v13ChallengeStatus(sp, ch) }
    val tier = TIER_NAMES.getOrNull(ch.tier)?.lowercase()
        ?.replaceFirstChar { it.uppercase() } ?: "Normal"
    GameCard(glow = st.done) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).gameSurface(if (st.done) Mat.Gold else Mat.Burgundy, radius = 15.dp),
                Alignment.Center,
            ) {
                ChunkyIcon(
                    if (st.done) "check" else "target",
                    if (st.done) Mat.Plum else Mat.Cream, 28.dp,
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                NoClipTitle(ch.title, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp, maxLines = 2)
                // The target medal is its icon in medal colour,
                // never the medal's name in text.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "$tier · beat ",
                        color = Mat.Cream.copy(alpha = .65f), fontSize = 12.sp, maxLines = 1,
                    )
                    Text(
                        "%,d".format(ch.targetScore),
                        color = Mat.Cream, fontFamily = Display,
                        fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1,
                    )
                    val m = v35ChallengeMedal(ch.targetScore, ch.tier)
                    if (m > 0) ChunkyIcon(
                        "medal", MEDAL_COLORS[m], 17.dp,
                        Modifier.padding(start = 5.dp),
                    )
                    if (ch.from.isNotEmpty()) Text(
                        " · from ${ch.from}",
                        color = Mat.Cream.copy(alpha = .65f), fontSize = 12.sp, maxLines = 1,
                    )
                }
                Text(
                    when {
                        st.done -> "Cleared · your best ${"%,d".format(st.bestScore)}"
                        st.bestScore > 0 -> "Your best ${"%,d".format(st.bestScore)}"
                        else -> "Not played yet"
                    },
                    color = if (st.done) Mat.Gold else Mat.Rose,
                    fontFamily = Display, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onPlay != null) GameChip("Play", selected = true, iconKind = "play") { onPlay(ch) }
            GameChip("Share", selected = false, iconKind = "share") {
                v13ShareChallenge(ctx, ch)
            }
            if (onRemove != null) GameChip("Remove", selected = false, iconKind = "x") { onRemove(ch) }
        }
    }
}

/**
 * Challenges screen: create from the player's songs, import a pasted code,
 * accepted list with live status. [songs] empty hides the create section.
 * HOOK: V13ChallengesScreen(sp, files.map { V13SongRef(it.name, title, artist) }, onPlay)
 */
@Composable fun V13ChallengesScreen(
    sp: SharedPreferences,
    songs: List<V13SongRef> = emptyList(),
    onPlay: ((String, Int) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    var codeText by remember { mutableStateOf("") }
    var importMsg by remember { mutableStateOf("") }
    var importBusy by remember { mutableStateOf(false) }
    val accepted = remember(rev) { v13Challenges(sp) }
    val myName = v35Username(sp)

    Section("Challenges", "target")
    if (songs.isNotEmpty()) {
        // R15-1 single difficulty: no Normal/Hard/Extreme selector — each
        // challenge carries its song's own natural tier badge (below).
        // V35: no medal selector either — the medal is derived from the
        // target score/tier on each card, so it is always correct.
        CardCarousel(songs, height = 156.dp, sidePadding = 44.dp) { s, _ ->
            // V43: real best at real tier (challengeTarget) —
            // never the Normal/20,000 fallback after an update.
            // 1.0: score gets its own full-width row. The old
            // one-row layout let the Challenge button squeeze
            // "Beat 74,680" down to "Beat 74,".
            val (tier, target) = challengeTarget(sp, s.fileName)
            val medal = v35ChallengeMedal(target, tier)
            GameCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(46.dp).gameSurface(Mat.Burgundy, radius = 15.dp),
                            Alignment.Center,
                        ) { ChunkyIcon("note", Mat.OnAccent, 28.dp) }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            NoClipTitle(s.title, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp, maxLines = 2)
                            if (s.artist.isNotBlank()) Text(
                                s.artist, color = Mat.Cream.copy(alpha = .7f),
                                fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            TIER_NAMES[tier].lowercase()
                                .replaceFirstChar { it.uppercase() } + " · Beat",
                            color = Mat.Cream.copy(alpha = .65f),
                            fontSize = 12.sp, maxLines = 1,
                        )
                        Text(
                            " %,d".format(target),
                            color = Mat.Cream, fontFamily = Display,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1, softWrap = false,
                        )
                        if (medal > 0) ChunkyIcon(
                            "medal", MEDAL_COLORS[medal], 18.dp,
                            Modifier.padding(start = 6.dp),
                        )
                        Spacer(Modifier.weight(1f))
                        GameChip("Challenge", selected = true, iconKind = "share") {
                            val ch = V13Challenge(s.fileName, s.title, s.artist, tier, target, medal, myName)
                            v13ShareChallenge(ctx, ch)
                        }
                    }
                }
            }
        }
    }
    GameCard {
        Text("IMPORT A CODE", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(10.dp))
        BasicTextField(
            codeText, { codeText = it.take(600) }, singleLine = false,
            textStyle = TextStyle(color = Mat.Cream, fontSize = 13.sp, fontFamily = Display),
            cursorBrush = SolidColor(Mat.Rose),
            // V33: multiline field is internally vertically
            // scrollable; unbounded inside the hub's verticalScroll
            // it crashed with infinite max height. Bound it.
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 52.dp, max = 120.dp),
            maxLines = 5,
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().gameSurface(Color(0xFF160A10), radius = 14.dp)
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                ) {
                    if (codeText.isEmpty())
                        Text("TAP-XXXXXX or paste a challenge code", color = if (Mat.light) Mat.Muted else Mat.Cream.copy(alpha = .4f), fontSize = 13.sp)
                    inner()
                }
            },
        )
        if (importMsg.isNotEmpty())
            Text(importMsg, color = Mat.Rose, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(10.dp))
        Pill(
            if (importBusy) "Checking code…" else "Accept challenge",
            Modifier.fillMaxWidth(),
        ) {
            if (!importBusy) {
                // Old AT1 codes import instantly, offline, as
                // always. A TAP-XXXXXX code (in shared text, or
                // typed bare) resolves on the server.
                val offline = v13DecodeChallenge(codeText)
                val tap = ShareTextMath.tapCodeIn(codeText)
                    ?: ShareTextMath.normalizeTapCode(codeText)
                when {
                    offline != null -> importMsg =
                        if (v13AcceptChallenge(sp, offline)) {
                            codeText = ""; rev++
                            "Accepted: ${offline.title}"
                        } else "Already accepted."
                    tap == null ->
                        importMsg = "That is not an AfroTap challenge code."
                    !v35Online(ctx) -> importMsg = "Offline"
                    else -> {
                        importBusy = true
                        importMsg = ""
                        Thread {
                            val result = runCatching {
                                v13ResolveTapChallenge(sp, tap)
                            }
                            Handler(Looper.getMainLooper()).post {
                                importBusy = false
                                result.fold(
                                    onSuccess = { ch ->
                                        importMsg =
                                            if (v13AcceptChallenge(sp, ch)) {
                                                codeText = ""; rev++
                                                "Accepted: ${ch.title}"
                                            } else "Already accepted."
                                    },
                                    onFailure = { e ->
                                        importMsg =
                                            if (Backend.isNotSetup(e))
                                                "Challenge codes not set up yet"
                                            else Backend.friendlyError(e)
                                    },
                                )
                            }
                        }.start()
                    }
                }
            }
        }
    }
    if (accepted.isEmpty())
        Entry("target", "No challenges yet")
    else accepted.forEach { ch ->
        V13ChallengeCard(
            sp, ch,
            onPlay = onPlay?.let { play -> { c: V13Challenge -> play(c.song, c.tier) } },
            onRemove = { v13RemoveChallenge(sp, it); rev++ },
        )
    }
    Spacer(Modifier.height(24.dp))
}

// ---------------------------------------------------------------- artist bios
//
// V35: song-fact cards are replaced by ARTIST BIO cards — one card per
// credited artist (lead first, then featured), in a carousel. Strict:
// a bio is shown only when the source page/record name matches the
// credit exactly (diacritic-insensitive) and is clearly about a
// musician. Anything uncertain is hidden entirely — no loading card,
// no "no fact found" card, no filler. Lookups are Wikipedia +
// MusicBrainz, cached in prefs (positive 30 days; misses only a 60s
// in-memory guard so reopening retries).

/** One looked-up fact with where it came from, for the card's source line. */
class V13SongFact(val text: String, val source: String)

/** Diacritic-insensitive norm: "Aṣa" and "Asa", "Ayọ" and "Ayo" match. */
private fun v13FactNorm(s: String): String =
    java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "")
        .replace(Regex("""[^a-z0-9 ]"""), " ")
        .replace(Regex("""\s+"""), " ").trim()

private fun v13HttpGet(url: String, failed: java.util.concurrent.atomic.AtomicBoolean): String? {
    // V17: every MusicBrainz call (facts + genre) shares the >=1.1s queue
    // with 503 backoff — unthrottled fact lookups were 503ing genre calls.
    if (url.contains("musicbrainz.org")) {
        val r = mbHttpGet(url)
        if (r.code != 200) failed.set(true)
        return r.body
    }
    return try {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 4000; conn.readTimeout = 4000
    conn.instanceFollowRedirects = true
    // MusicBrainz and Wikipedia both require an identifying User-Agent
    conn.setRequestProperty("User-Agent", "AfroTap/1.0 (Android rhythm game)")
    conn.setRequestProperty("Accept", "application/json")
    if (conn.responseCode != 200) { conn.disconnect(); failed.set(true); null }
    else conn.inputStream.use { input ->
        val buf = ByteArray(256 * 1024); var n = 0
        while (true) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0 || n >= buf.size) break
            n += r
        }
        String(buf, 0, n, Charsets.UTF_8)
    }.also { conn.disconnect() }
} catch (e: Exception) { failed.set(true); null }
}

private fun v13EncUrl(s: String): String = URLEncoder.encode(s, "UTF-8")

/**
 * MusicBrainz recording search: release year + album for a matched song.
 * Tries recording+artist first, then recording alone (tag artist spellings
 * differ from MusicBrainz credits); a high search score with a token-matched
 * title is accepted even when the credit spelling does not line up, and a
 * release-group/album title counts even with no date.
 */
private fun v13WikiSummary(page: String, failed: java.util.concurrent.atomic.AtomicBoolean): JSONObject? {
    val json = v13HttpGet(
        "https://en.wikipedia.org/api/rest_v1/page/summary/" +
            v13EncUrl(page.replace(' ', '_')).replace("+", "%20"), failed
    ) ?: return null
    val sum = try { JSONObject(json) } catch (e: Exception) { null } ?: return null
    return if (sum.optString("type") == "disambiguation") null else sum
}

private fun v13WikiExtractText(sum: JSONObject): String {
    // V36: the WHOLE summary extract — the old 2-sentence/300-char
    // cut is what made bios feel truncated. Paragraph breaks are
    // kept so the expanded card reads as a story, not a slab.
    val extract = sum.optString("extract")
        .replace(Regex("""[ \t]+"""), " ")
        .replace(Regex("""\n\s*\n+"""), "\n\n").trim()
    return if (extract.length < 40) "" else extract
}

/**
 * V36 full story: the complete Wikipedia intro (lead section, all
 * paragraphs) for an already strict-matched page. The redirect
 * target's title must still be that exact page, and the text must
 * still name the artist — anything else returns "" and the caller
 * falls back to the summary extract, never to a guess.
 */
private fun v36WikiFullIntro(
    page: String, name: String,
    failed: java.util.concurrent.atomic.AtomicBoolean,
): String {
    val json = v13HttpGet(
        "https://en.wikipedia.org/w/api.php?action=query&prop=extracts" +
            "&explaintext=1&exintro=1&redirects=1&format=json&titles=" +
            v13EncUrl(page), failed
    ) ?: return ""
    val pages = try {
        JSONObject(json).optJSONObject("query")?.optJSONObject("pages")
    } catch (e: Exception) { null } ?: return ""
    val keys = pages.keys()
    while (keys.hasNext()) {
        val pg = pages.optJSONObject(keys.next()) ?: continue
        if (v13FactNorm(pg.optString("title")) != v13FactNorm(page)) continue
        var text = pg.optString("extract")
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n\s*\n+"""), "\n\n").trim()
        if (text.length < 40) continue
        if (v13FactNorm(name) !in v13FactNorm(text)) continue
        if (text.length > 6000)
            text = text.take(6000).substringBeforeLast("\n\n")
                .ifBlank { text.take(6000).substringBeforeLast(' ') }
        return text
    }
    return ""
}

/**
 * Wikipedia song page: several search phrasings, token-matched page title,
 * and the extract must be about a song/single/track by this artist (any
 * significant artist token, diacritic-insensitive).
 */

/** One credited artist: [role] is "Lead artist" or "Featured". */
class V35ArtistCredit(val name: String, val role: String)

/** A certain bio for one credit, with its source. */
class V35ArtistBio(val name: String, val role: String, val text: String, val source: String)

/**
 * Lead + featured credits from the artist string (and a feat. credit
 * hiding in the title). Billing rules (V36):
 *  - an explicit feat./ft./featuring credit (artist string or title)
 *    is always Featured, even if the name also appears in the lead
 *    list — "Asake, BNXN" + "(feat. Asake)" is BNXN lead;
 *  - a comma/slash list is first-named lead, the rest Featured —
 *    tag order is primary first, so "BNXN, Asake" (Eja Meja) is
 *    BNXN lead, Asake featured, never two leads;
 *  - "A x B" is co-billing: both lead (each side may still carry a
 *    comma list of featured names);
 *  - "&"/"and" in the lead part never splits (duos/bands stay one
 *    credit and hide if no exact bio exists).
 * Leads come first, then featured, billing order within each.
 */
fun v35ArtistCredits(artist: String, title: String = ""): List<V35ArtistCredit> {
    fun cleanName(s: String) = s.replace(Regex("""[\[(].*?[\])]"""), " ")
        // "BNXN fka Buju" is credited under the current name
        .replace(Regex("""(?i)\s+(?:fka|formerly known as)\s+.*$"""), "")
        .replace(Regex("""\s+"""), " ").trim(' ', '-', '–', '—', '|', ',')
    val featRe = Regex("""(?i)\b(?:feat\.?|ft\.?|featuring)\b\.?\s*""")
    fun splitNames(part: String, seps: Regex): List<String> =
        part.split(seps).map { cleanName(it) }
            .filter { it.length >= 2 && !it.all { c -> c.isDigit() || c == ' ' } }
    val artistParts = featRe.split(artist, limit = 2)
    val featuredParts = ArrayList<String>()
    artistParts.getOrNull(1)?.let { featuredParts.add(it) }
    featRe.find(title)?.let { m ->
        featuredParts.add(title.substring(m.range.last + 1)
            .substringBefore(')').substringBefore(']')
            .substringBefore(" - "))
    }
    val explicitFeatured = featuredParts.flatMap {
        splitNames(it, Regex("""(?i)\s*(,|&|\band\b|\bx\b|/)\s*"""))
    }
    val featuredNorms = explicitFeatured.map { v13FactNorm(it) }.toSet()
    val out = ArrayList<V35ArtistCredit>()
    val seen = HashSet<String>()
    fun add(name: String, role: String) {
        if (seen.add(v13FactNorm(name))) out.add(V35ArtistCredit(name, role))
    }
    artistParts.getOrNull(0).orEmpty()
        .split(Regex("""\s+\bx\b\s+""", RegexOption.IGNORE_CASE))
        .forEach { chunk ->
            // first name that is not an explicit featured credit
            // leads this chunk; the rest of the list is featured
            var leadTaken = false
            splitNames(chunk, Regex("""\s*(,|/)\s*"""))
                .forEach { n ->
                    val featured = v13FactNorm(n) in featuredNorms || leadTaken
                    if (!featured) leadTaken = true
                    add(n, if (featured) "Featured" else "Lead artist")
                }
        }
    explicitFeatured.forEach { add(it, "Featured") }
    return (out.filter { it.role == "Lead artist" } +
        out.filter { it.role != "Lead artist" }).take(6)
}

/** Strict name equality for bios: exact after norm (diacritics and
 *  punctuation aside). Containment/token overlap is NOT enough —
 *  "Falz" must not inherit a bio for a different longer name. */
private fun v35BioNameExact(want: String, got: String): Boolean {
    val a = v13FactNorm(want); val b = v13FactNorm(got)
    return a.isNotEmpty() && a == b
}

private fun v35Online(ctx: Context): Boolean = try {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
        as android.net.ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
} catch (e: Exception) { true }

/** Wikipedia bio, strict: exact page name + clearly a musician +
 *  the extract itself names the artist. */
private fun v35WikipediaBio(
    name: String, failed: java.util.concurrent.atomic.AtomicBoolean,
): V13SongFact? {
    val json = v13HttpGet(
        "https://en.wikipedia.org/w/api.php?action=query&list=search" +
            "&srsearch=${v13EncUrl("$name musician singer")}&srlimit=5&format=json", failed
    ) ?: return null
    val hits = try {
        JSONObject(json).optJSONObject("query")?.optJSONArray("search")
    } catch (e: Exception) { null } ?: return null
    for (i in 0 until hits.length()) {
        val page = hits.optJSONObject(i)?.optString("title").orEmpty()
        if (page.isEmpty()) continue
        if (!v35BioNameExact(name, page.substringBefore(" (").trim())) continue
        val sum = v13WikiSummary(page, failed) ?: continue
        // the summary's own title must also be the exact artist
        if (!v35BioNameExact(name, sum.optString("title").substringBefore(" (").trim()))
            continue
        val text = v13WikiExtractText(sum)
        if (text.isEmpty()) continue
        val about = v13FactNorm("${sum.optString("description")} $text")
        // the extract itself must name the artist — a description
        // line alone is not proof this page is about them
        val musician = listOf(
            "singer", "rapper", "musician", "songwriter", "record producer",
            "afrobeats", "recording artist", "musical artist", "disc jockey",
            "band", "duo",
        ).any { it in about }
        if (!musician) continue
        if (v13FactNorm(name) !in v13FactNorm(text)) continue
        val full = v36WikiFullIntro(page, name, failed)
        return V13SongFact(full.ifBlank { text }, "Wikipedia")
    }
    return null
}

/** MusicBrainz bio, strict: exact artist name at high search score. */
private fun v35MusicBrainzBio(
    name: String, failed: java.util.concurrent.atomic.AtomicBoolean,
): V13SongFact? {
    val q = "artist:\"${name.replace("\"", "")}\""
    val json = v13HttpGet(
        "https://musicbrainz.org/ws/2/artist/?query=${v13EncUrl(q)}&fmt=json&limit=5", failed
    ) ?: return null
    val artists = try { JSONObject(json).optJSONArray("artists") }
        catch (e: Exception) { null } ?: return null
    for (i in 0 until artists.length()) {
        val a = artists.optJSONObject(i) ?: continue
        if (!v35BioNameExact(name, a.optString("name"))) continue
        if (a.optInt("score", 0) < 90) continue
        val type = a.optString("type")
        val area = a.optJSONObject("area")?.optString("name").orEmpty()
            .ifEmpty { a.optJSONObject("begin-area")?.optString("name").orEmpty() }
        val begin = a.optJSONObject("life-span")?.optString("begin").orEmpty()
        val dis = a.optString("disambiguation")
        val genre = (0 until (a.optJSONArray("tags")?.length() ?: 0))
            .mapNotNull { a.optJSONArray("tags")?.optJSONObject(it)?.optString("name") }
            .firstNotNullOfOrNull { canonicalGenre(it) }.orEmpty()
        val bits = ArrayList<String>()
        if (dis.isNotEmpty()) bits.add(dis)
        else if (type.isNotEmpty()) bits.add(
            when (type) {
                "Person" -> "a recording artist"
                "Group" -> "a music group"
                else -> "a $type artist"
            }
        )
        if (area.isNotEmpty()) bits.add("from $area")
        if (genre.isNotEmpty()) bits.add("known for $genre")
        if (begin.length >= 4) bits.add("active since ${begin.take(4)}")
        // one thin bit is not a bio worth showing
        if (bits.size < 2) continue
        return V13SongFact("${a.optString("name")} is ${bits.joinToString(", ")}.",
            "MusicBrainz")
    }
    return null
}

private val v35BioMissAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

/** Certain bios only, lead first. Uncertain/offline credits are
 *  simply absent — the caller hides the whole section if empty. */
fun v35ArtistBios(
    ctx: Context, sp: SharedPreferences, artist: String, title: String = "",
): List<V35ArtistBio> {
    val credits = v35ArtistCredits(artist, title)
    if (credits.isEmpty()) return emptyList()
    val online = v35Online(ctx)
    val out = ArrayList<V35ArtistBio>()
    for (credit in credits) {
        // V36 cache: full multi-paragraph text, so the format is
        // "#<fetchedAt>\n<source>\n<text...>" under a new key —
        // old truncated V35 entries are simply never read again.
        val key = "v36_bio_" + v13FactNorm(credit.name).hashCode()
        var bio: V13SongFact? = null
        sp.getString(key, null)?.let { cached ->
            val lines = cached.lines()
            val fetchedAt = lines.firstOrNull()?.removePrefix("#")?.toLongOrNull() ?: 0L
            val source = lines.getOrNull(1).orEmpty()
            val text = lines.drop(2).joinToString("\n").trim()
            if (source in listOf("Wikipedia", "MusicBrainz") &&
                text.length >= 40 &&
                System.currentTimeMillis() - fetchedAt < 30L * 24 * 3600 * 1000)
                bio = V13SongFact(text, source)
        }
        if (bio == null && online) {
            val missAt = v35BioMissAt[key] ?: 0L
            if (missAt == 0L || System.currentTimeMillis() - missAt >= 60_000L) {
                val failed = java.util.concurrent.atomic.AtomicBoolean(false)
                bio = v35WikipediaBio(credit.name, failed)
                    ?: v35MusicBrainzBio(credit.name, failed)
                if (bio != null) {
                    v35BioMissAt.remove(key)
                    sp.edit().putString(key,
                        "#${System.currentTimeMillis()}\n${bio.source}\n${bio.text}").apply()
                } else if (!failed.get()) {
                    v35BioMissAt[key] = System.currentTimeMillis()
                }
            }
        }
        bio?.let { out.add(V35ArtistBio(credit.name, credit.role, it.text, it.source)) }
    }
    return out
}

/**
 * Kept for signature compatibility only. Song facts are replaced by
 * artist bios (V35), so this returns nothing.
 */
@Suppress("UNUSED_PARAMETER")
fun v13SongFacts(
    title: String, artist: String, bpm: Double, durSec: Double,
    tags: List<String> = emptyList(), plays: Int = 0, bestStars: Int = 0, notes: Int = 0,
): List<String> = emptyList()

/** Bio card header: icon, name, role · source. */
@Composable private fun V36BioHeader(bio: V35ArtistBio) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp),
            Alignment.Center,
        ) { ChunkyIcon("mic", Mat.OnAccent, 26.dp) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            NoClipTitle(bio.name, color = Mat.Cream, fontFamily = Display,
                fontSize = 16.sp, maxLines = 2)
            Text("${bio.role} · ${bio.source}".uppercase(),
                color = Mat.Rose, fontFamily = Display,
                fontSize = 10.sp, letterSpacing = 1.sp, maxLines = 1)
        }
    }
}

/**
 * Artist bio carousel: lead + featured cards. Renders NOTHING while
 * loading or when no bio is certain (strict hide). Signature kept
 * from the old song-fact card so existing hooks compile unchanged.
 *
 * V36: the card is a preview of the full story — "Read more" opens
 * the complete bio in place (scrollable, readable size, paragraph
 * breaks kept), "Show less" returns to the carousel. Short bios
 * (MusicBrainz one-liners) show whole with no expander.
 */
@Composable fun V13SongFactCard(
    title: String, artist: String, bpm: Double, durSec: Double,
    tags: List<String> = emptyList(), plays: Int = 0, bestStars: Int = 0, notes: Int = 0,
    modifier: Modifier = Modifier,
) {
    @Suppress("UNUSED_EXPRESSION") bpm; @Suppress("UNUSED_EXPRESSION") durSec
    @Suppress("UNUSED_EXPRESSION") tags; @Suppress("UNUSED_EXPRESSION") plays
    @Suppress("UNUSED_EXPRESSION") bestStars; @Suppress("UNUSED_EXPRESSION") notes
    val ctx = LocalContext.current
    val sp = remember { v13Prefs(ctx) }
    var bios by remember(title, artist) { mutableStateOf<List<V35ArtistBio>>(emptyList()) }
    var expanded by remember(title, artist) { mutableStateOf<String?>(null) }
    LaunchedEffect(title, artist) {
        bios = withContext(Dispatchers.IO) { v35ArtistBios(ctx, sp, artist, title) }
    }
    if (bios.isEmpty()) return
    Column(modifier.animateContentSize()) {
        Text("ARTIST BIO", color = Mat.Rose, fontFamily = Display,
            fontSize = 10.sp, letterSpacing = 1.sp,
            modifier = Modifier.padding(bottom = 4.dp))
        val open = bios.firstOrNull { it.name == expanded }
        if (open != null) {
            GameCard(Modifier.fillMaxWidth(), glow = true) {
                V36BioHeader(open)
                Column(
                    Modifier.padding(top = 10.dp).heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        open.text, color = Mat.Cream.copy(alpha = .92f),
                        fontSize = 14.sp, lineHeight = 20.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                GameChip("Show less", selected = false) { expanded = null }
            }
        } else {
            CardCarousel(bios, height = 168.dp, sidePadding = 36.dp) { bio, _ ->
                val long = bio.text.length > 240
                GameCard(Modifier.fillMaxWidth(), glow = true) {
                    V36BioHeader(bio)
                    Text(
                        bio.text.replace("\n", " "),
                        color = Mat.Cream.copy(alpha = .9f), fontSize = 13.sp,
                        lineHeight = 17.sp, maxLines = if (long) 3 else 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (long) {
                        Spacer(Modifier.height(8.dp))
                        GameChip("Read more", selected = false) {
                            expanded = bio.name
                        }
                    }
                }
            }
        }
    }
}

/** Convenience overload for a library song (unchanged signature). */
@Composable fun V13SongFactCard(
    sp: SharedPreferences, fileName: String, title: String, artist: String,
    durSec: Double = 0.0, modifier: Modifier = Modifier,
) {
    @Suppress("UNUSED_EXPRESSION") fileName
    V13SongFactCard(title, artist, bpm = 0.0, durSec = durSec, modifier = modifier)
}

// ---------------------------------------------------------------- achievement sharing

fun v13AchievementShareText(
    sp: SharedPreferences, def: Ach.Def, tier: Int, value: Long? = null,
): String {
    val name = v35Username(sp)
    val label = Ach.labelOf(def, tier)
    return buildString {
        append("AfroTap achievement unlocked\n")
        append("${def.name}${if (label.isNotEmpty()) " · $label" else ""}\n")
        append("${def.desc}\n")
        if (value != null) append("Progress: ${def.show(value)}\n")
        append("$name · Lv ${level(sp)} — can you match it?")
    }
}

/** Achievement card with share. [tier] is the unlocked tier index (0-based,
 *  as stored in HistoryDb unlocks). HOOK: trophies row / unlock moment. */
@Composable fun V13AchievementShareCard(sp: SharedPreferences, def: Ach.Def, tier: Int) {
    val ctx = LocalContext.current
    val value = remember(def.id) {
        try { def.value(AchEngine.metrics(HistoryDb.get(ctx), v13Prefs(ctx))) } catch (e: Exception) { null }
    }
    val tint = Ach.colorOf(def, tier)
    GameCard(glow = true) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(52.dp).gameSurface(tint, radius = 16.dp),
                Alignment.Center,
            ) { ChunkyIcon(def.icon, Mat.Plum, 32.dp) }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                NoClipTitle(def.name, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, maxLines = 2)
                val label = Ach.labelOf(def, tier)
                if (label.isNotEmpty())
                    Text(label.uppercase(), color = tint, fontFamily = Display, fontSize = 11.sp, letterSpacing = 1.sp)
                if (value != null)
                    Text(
                        def.show(value), color = Mat.Cream.copy(alpha = .65f),
                        fontFamily = Display, fontSize = 12.sp,
                    )
            }
        }
        Spacer(Modifier.height(10.dp))
        Pill("Share achievement", Modifier.fillMaxWidth()) {
            // R14-2: the unlock moment is the shareable one — as
            // an image. Split card: achievement icon as the badge,
            // progress the one hero stat, username once (footer).
            // No badge/level tiles repeating the hero or footer.
            val label = Ach.labelOf(def, tier)
            vSplitShareImage(
                ctx, "Share achievement",
                V35ShareSpec(
                    kicker = "Achievement unlocked",
                    headline = def.name,
                    sub = def.desc,
                    heroValue = value?.let { def.show(it) }
                        ?: label.ifEmpty { "Unlocked" },
                    heroLabel = if (value != null) "progress" else "",
                    footer = "Can you match it?",
                    avatarHero = true,
                ),
                extraText = v13AchievementShareText(sp, def, tier, value),
                iconKind = def.icon,
            )
        }
    }
}

// sp-based overloads for existing call sites (same prefs file).
// V16: same diminishing/bonus params as grantCoins, all defaulted — the
// existing More.record call compiles unchanged; the integrator passes
// priorPlays/isFirstClear/isNewBest/medalUp/songKey there (see xpForRun).
fun grantCoinsSp(
    sp: SharedPreferences, score: Int, stars: Int, medal: Int, tier: Int = 0,
    priorPlays: Int = -1, isFirstClear: Boolean = false,
    isNewBest: Boolean = false, medalUp: Boolean = false,
    songKey: String? = null,
): Int {
    val amount = coinsForRun(score, stars, medal, tier,
        v16PriorPlays(sp, priorPlays, songKey), isFirstClear, isNewBest, medalUp)
    applyCoinDelta(sp, amount, "run", null)
    if (songKey != null) v16BumpPlaysToday(sp, songKey)
    return amount
}
fun grantCoinsForMission(sp: SharedPreferences, period: String, missionId: String, xp: Int): Int {
    // V35: a server-confirmed mission claim (restore) never re-pays,
    // even if the local grant mark was cleared with the data.
    if (v35ServerClaimed(sp, "mission:$period:$missionId")) {
        v13MarkGrant(sp, "mission_${period}_$missionId"); return 0
    }
    if (!v13MarkGrant(sp, "mission_${period}_$missionId")) return 0
    val amount = (xp / 2).coerceAtLeast(5)
    applyCoinDelta(sp, amount, "mission", "mission:$period:$missionId")
    return amount
}
object V13Render {
    var noteSkin = "note_classic"; var comboFx = "combo_classic"
    // V36 judgement style (lane themes / backgrounds removed in V38)
    var judge = "judge_classic"
}
