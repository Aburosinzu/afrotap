package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

// v15 visual language: Rose accent, blush-cream text, deep-plum ink, frosted glass over AdaptiveBackdrop.
private val AGold: Color get() = Mat.Rose
private val ACream: Color get() = Mat.Cream
private val AInk = Color(0xFF3A0A17); private val ACard = Color.White.copy(alpha = .08f)

/** Avatar sets: 30 avatars in 5 sets of 6. Completing a set unlocks its
 *  banner. Ids are flat: set * 6 + index.
 *  V35: star gates are priced in CANONICAL stars (Extras.canonicalStars
 *  — the same number every surface displays, restored floors included),
 *  with level gates from
 *  Pixel on and medal gates on the last Paper-cut/Wild avatars, so stars
 *  alone no longer finish the collection. Anyone who had an avatar (or a
 *  completed set banner) under the V15 gates keeps it forever via the
 *  grandfather snapshot — see [avatarUnlocked] / [bannerUnlocked]. */
class AvatarSet(
    val name: String, val gates: List<Int>, val avatars: List<Int>, val banner: Int,
    val levelGates: List<Int> = List(6) { 0 },
    val medalGates: List<Int> = List(6) { 0 },
)

val AVATAR_SETS = listOf(
    AvatarSet("Mascot", listOf(0, 15, 32, 52, 75, 100),
        listOf(R.drawable.avatar_0, R.drawable.avatar_1, R.drawable.avatar_2,
            R.drawable.avatar_3, R.drawable.avatar_4, R.drawable.avatar_5),
        R.drawable.banner_0),
    AvatarSet("Pixel", listOf(122, 145, 168, 192, 218, 245),
        listOf(R.drawable.avatar_6, R.drawable.avatar_7, R.drawable.avatar_8,
            R.drawable.avatar_9, R.drawable.avatar_10, R.drawable.avatar_11),
        R.drawable.banner_1,
        levelGates = listOf(0, 0, 0, 3, 3, 4)),
    AvatarSet("Linocut", listOf(272, 300, 328, 358, 390, 422),
        listOf(R.drawable.avatar_12, R.drawable.avatar_13, R.drawable.avatar_14,
            R.drawable.avatar_15, R.drawable.avatar_16, R.drawable.avatar_17),
        R.drawable.banner_2,
        levelGates = listOf(4, 5, 5, 6, 6, 7)),
    AvatarSet("Paper-cut", listOf(455, 488, 522, 558, 595, 635),
        listOf(R.drawable.avatar_18, R.drawable.avatar_19, R.drawable.avatar_20,
            R.drawable.avatar_21, R.drawable.avatar_22, R.drawable.avatar_23),
        R.drawable.banner_3,
        levelGates = listOf(7, 7, 8, 8, 9, 9),
        medalGates = listOf(0, 0, 0, 0, 0, 1)),
    AvatarSet("Wild", listOf(675, 715, 758, 802, 848, 900),
        listOf(R.drawable.avatar_24, R.drawable.avatar_25, R.drawable.avatar_26,
            R.drawable.avatar_27, R.drawable.avatar_28, R.drawable.avatar_29),
        R.drawable.banner_4,
        levelGates = listOf(9, 10, 10, 11, 11, 12),
        medalGates = listOf(0, 0, 1, 1, 2, 3)))

fun avatarGate(id: Int) = AVATAR_SETS[id.coerceIn(0, 29) / 6].gates[id.coerceIn(0, 29) % 6]
fun avatarLevelGate(id: Int) = AVATAR_SETS[id.coerceIn(0, 29) / 6].levelGates[id.coerceIn(0, 29) % 6]
fun avatarMedalGate(id: Int) = AVATAR_SETS[id.coerceIn(0, 29) / 6].medalGates[id.coerceIn(0, 29) % 6]
fun avatarRes(id: Int) = AVATAR_SETS[id.coerceIn(0, 29) / 6].avatars[id.coerceIn(0, 29) % 6]

/** Pure star-gate count for a set. [stars] must be GATE stars here; for a
 *  real unlock check (grandfathering + level/medal gates) use
 *  [setUnlockedCount]. Kept for callers that only have a star count. */
fun setUnlocked(set: Int, stars: Int) = AVATAR_SETS[set].gates.count { stars >= it }

/**
 * The one avatar unlock check. [displayStars] is the canonical
 * totalStars value callers already pass; enforcement uses
 * effectiveGateStars (stored canonical, restored floors included), so
 * a displayed 84 unlocks the 75-star avatar. Grandfathered avatars
 * and the currently equipped avatar are always unlocked — raising gates
 * never takes a face away. [lv]/[medals] default to -1 = read from prefs
 * (level(sp) / v13MedalCount(sp)) only if the gate needs them; pass them
 * when checking many avatars at once (the picker does).
 */
fun avatarUnlocked(
    sp: SharedPreferences, id: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): Boolean = TempUnlock.allows(avatarUnlockedReal(sp, id, displayStars, lv, medals))

/** Real avatar ownership, ignoring the V37 temp unlock. Reward and
 *  completion counts read this, never the temp override. */
fun avatarUnlockedReal(
    sp: SharedPreferences, id: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): Boolean {
    val i = id.coerceIn(0, 29)
    if (i in v16Grandfathered(sp, "avatars") || i in v17Grandfathered(sp, "avatars") ||
        i in v35Grandfathered(sp, "avatars")) return true
    if (sp.getInt("avatar", 0) == i) return true // equipped is never revoked
    if (effectiveGateStars(sp, displayStars) < avatarGate(i)) return false
    if (avatarLevelGate(i) > 0 && (if (lv >= 0) lv else level(sp)) < avatarLevelGate(i)) return false
    if (avatarMedalGate(i) > 0 && (if (medals >= 0) medals else v13MedalCount(sp)) < avatarMedalGate(i)) return false
    return true
}

/** Why an avatar is still locked, e.g. "320 stars · Lv 12 · 3 medals"
 *  (only the unmet parts). Null when unlocked. For picker/store labels. */
fun avatarGateLabel(
    sp: SharedPreferences, id: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): String? {
    if (avatarUnlocked(sp, id, displayStars, lv, medals)) return null
    val i = id.coerceIn(0, 29)
    val parts = mutableListOf<String>()
    if (effectiveGateStars(sp, displayStars) < avatarGate(i)) parts.add("${avatarGate(i)} stars")
    val l = if (lv >= 0) lv else level(sp)
    if (l < avatarLevelGate(i)) parts.add("Lv ${avatarLevelGate(i)}")
    val m = if (medals >= 0) medals else v13MedalCount(sp)
    if (m < avatarMedalGate(i)) parts.add("${avatarMedalGate(i)} medal${if (avatarMedalGate(i) == 1) "" else "s"}")
    return parts.joinToString(" · ").ifEmpty { null }
}

/** Avatars of [set] actually unlocked (grandfathering included). */
fun setUnlockedCount(
    sp: SharedPreferences, set: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): Int = (0 until 6).count { avatarUnlocked(sp, set * 6 + it, displayStars, lv, medals) }

/** Real set count for completion rewards (temp unlock excluded). */
fun setUnlockedCountReal(
    sp: SharedPreferences, set: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): Int = (0 until 6).count {
    avatarUnlockedReal(sp, set * 6 + it, displayStars, lv, medals)
}

/** Set complete by the NEW gates alone (no grandfathering) — drives the
 *  set-complete celebration, so a grandfathered set never celebrates late. */
fun setCompleteByGates(
    sp: SharedPreferences, set: Int, displayStars: Int,
    lv: Int = -1, medals: Int = -1,
): Boolean = (0 until 6).all {
    val i = set * 6 + it
    effectiveGateStars(sp, displayStars) >= avatarGate(i) &&
        (if (lv >= 0) lv else level(sp)) >= avatarLevelGate(i) &&
        (avatarMedalGate(i) == 0 || (if (medals >= 0) medals else v13MedalCount(sp)) >= avatarMedalGate(i))
}

/** Set banner unlocked: whole set unlocked (grandfathering included), or
 *  the banner itself was grandfathered/equipped under the old gates. */
fun bannerUnlocked(sp: SharedPreferences, set: Int, displayStars: Int): Boolean =
    TempUnlock.allows(bannerUnlockedReal(sp, set, displayStars))

/** Real set-banner ownership, ignoring the V37 temp unlock. */
fun bannerUnlockedReal(sp: SharedPreferences, set: Int, displayStars: Int): Boolean =
    set in v16Grandfathered(sp, "banners") || set in v17Grandfathered(sp, "banners") ||
        set in v35Grandfathered(sp, "banners") ||
        setUnlockedCountReal(sp, set, displayStars) == 6

/** Equipped avatar id from the existing "avatar" key. Old icon-disc values
 *  (0-7) land on the first new avatars; anything still locked falls back
 *  to the first mascot so a new player always has a face. */
fun equippedAvatar(sp: SharedPreferences, stars: Int): Int {
    val id = sp.getInt("avatar", 0).coerceIn(0, 29)
    // V16: grandfathered/equipped faces are kept even under the wider gates
    return if (avatarUnlocked(sp, id, stars)) id else 0
}

/**
 * R13-1: ONE equipped banner. Ids 0..4 are the set banners (set-completion
 * unlock, as before); ids 5..10 are the gradient banners
 * (GRADIENT_BANNERS, all unlocked) that replaced the old pill behind the
 * name — a gradient now covers the whole header/home banner.
 *
 * Stored under "banner_id". Migration from the old pair of keys ("banner"
 * = set, "nameplate" = pill gradient), run once and then persisted:
 *  - an equipped set banner that is actually unlocked wins (it was already
 *    the full header background; the pill was only an accent on it);
 *  - otherwise the old pill gradient becomes the full banner, so a player
 *    with no completed set keeps the colour they picked, now full-header;
 *  - no old keys at all -> Classic gradient (close to the old default).
 * A locked stored set banner is NOT persisted over: the gradient shows for
 * now and the set banner takes over if/when its set completes.
 * Snapshot-backed like xpState, so header/home redraw the moment the
 * picker changes it (plain prefs reads are invisible to Compose).
 */
val BANNER_GRADIENT_BASE = AVATAR_SETS.size
var bannerState by mutableIntStateOf(-1)
fun equippedBanner(sp: SharedPreferences, stars: Int): Int {
    if (bannerState < 0) {
        bannerState = if (sp.contains("banner_id")) {
            sp.getInt("banner_id", BANNER_GRADIENT_BASE)
                .coerceIn(0, BANNER_GRADIENT_BASE + GRADIENT_BANNERS.size - 1)
        } else {
            val oldSet = sp.getInt("banner", 0).coerceIn(0, AVATAR_SETS.size - 1)
            val migrated = when {
                bannerUnlocked(sp, oldSet, stars) -> oldSet
                sp.contains("banner") -> -1 // stored set still locked: don't persist yet
                else -> BANNER_GRADIENT_BASE +
                    sp.getInt("nameplate", 0).coerceIn(0, GRADIENT_BANNERS.size - 1)
            }
            if (migrated >= 0) sp.edit().putInt("banner_id", migrated).apply()
            if (migrated >= 0) migrated
            else BANNER_GRADIENT_BASE +
                sp.getInt("nameplate", 0).coerceIn(0, GRADIENT_BANNERS.size - 1)
        }
    }
    // A stored set banner whose set is not complete (e.g. stars undercounted
    // on a transient call) shows its gradient fallback, never a locked banner.
    val id = bannerState
    return if (id < BANNER_GRADIENT_BASE && !bannerUnlocked(sp, id, stars))
        BANNER_GRADIENT_BASE + sp.getInt("nameplate", 0).coerceIn(0, GRADIENT_BANNERS.size - 1)
    else id
}
fun setBanner(sp: SharedPreferences, id: Int) {
    bannerState = id.coerceIn(0, BANNER_GRADIENT_BASE + GRADIENT_BANNERS.size - 1)
    sp.edit().putInt("banner_id", bannerState).remove("nameplate").apply()
    Backend.syncProfileSnapshotAsync(sp) // friend profile banner
}

@Composable fun AvatarImage(id: Int, size: Dp, modifier: Modifier = Modifier) {
    Image(painterResource(avatarRes(id)), null,
        modifier.size(size).clip(RoundedCornerShape(size / 4)), contentScale = ContentScale.Crop)
}

/** Full-header banner background (R13-1): set art, or a gradient covering
 *  the whole header edge to edge — never a small pill behind the name.
 *  Caller clips to its own corner radius; a bottom veil keeps the name,
 *  subtitle and showcase icons readable on bright gradients. */
@Composable fun BannerBackground(bannerId: Int, modifier: Modifier = Modifier) {
    Box(modifier) {
        if (bannerId in 0 until BANNER_GRADIENT_BASE) {
            Image(painterResource(AVATAR_SETS[bannerId].banner), null,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = .18f), Color(0xB314060B)))))
        } else {
            val g = GRADIENT_BANNERS[(bannerId - BANNER_GRADIENT_BASE)
                .coerceIn(0, GRADIENT_BANNERS.size - 1)]
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(
                listOf(g.a, g.b),
                start = androidx.compose.ui.geometry.Offset(0f, 0f),
                end = androidx.compose.ui.geometry.Offset(
                    Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)))) {
                // faint ripple rings, same motif as the old default banner
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val c = androidx.compose.ui.geometry.Offset(size.width * .92f, size.height * .5f)
                    for (i in 1..4) drawCircle(Color.White.copy(alpha = .13f - i * .02f),
                        size.height * .34f * i, c,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
                }
            }
            Box(Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Transparent, Color(0x9914060B)))))
        }
    }
}

@Composable fun AvatarPickerScreen(sp: SharedPreferences, stars: Int, name: String, subtitle: String,
    onClose: () -> Unit, onChanged: (Int, Int) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var claimRev by remember { mutableIntStateOf(0) } // V36 set rewards
    var av by remember { mutableIntStateOf(equippedAvatar(sp, stars)) }
    var ban by remember { mutableIntStateOf(equippedBanner(sp, stars)) }
    // V11 set completion moment: first picker open after a set completes
    val lvNow = level(sp); val medalsNow = remember { v13MedalCount(sp) }
    var celebrate by remember { mutableIntStateOf(AVATAR_SETS.indices.firstOrNull { setCompleteByGates(sp, it, stars, lvNow, medalsNow) && !sp.getBoolean("set_seen_$it", false) } ?: -1) }
    if (celebrate >= 0) {
        val set = AVATAR_SETS[celebrate]
        LaunchedEffect(celebrate) { Sfx.play("unlock", .6f) }
        GameDialog(onDismiss = { sp.edit().putBoolean("set_seen_$celebrate", true).apply(); celebrate = -1 }) {
            Box(Modifier.fillMaxWidth()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    ChunkyIcon("trophy", Mat.Gold, 44.dp)
                    Text("SET COMPLETE", color = Mat.OnAccent, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 30.sp, modifier = Modifier.padding(top = 8.dp))
                    Text("${set.name} · 6/6", color = Mat.Rose, fontFamily = Display, fontSize = 14.sp, letterSpacing = 2.sp)
                    Image(painterResource(set.banner), null, Modifier.fillMaxWidth().padding(top = 16.dp).aspectRatio(3f).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Crop)
                    Text("${set.name} banner unlocked", color = Mat.OnAccent.copy(alpha = .85f), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
                    GameButton("Equip banner", Modifier.fillMaxWidth(), iconKind = "check") {
                        ban = celebrate; setBanner(sp, celebrate); sp.edit().putBoolean("set_seen_$celebrate", true).apply(); onChanged(av, ban); celebrate = -1
                    }
                    Spacer(Modifier.height(8.dp))
                    GameButton("Later", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) {
                        sp.edit().putBoolean("set_seen_$celebrate", true).apply(); celebrate = -1
                    }
                }
                ParticleBurst(Modifier.matchParentSize(), seed = celebrate + 3)
            }
        }
    }
    // Hosted inside the profile scroll over AdaptiveBackdrop: no own background,
    // no own scroll (the profile column scrolls), bottom padding clears AppTabBar.
    Column(Modifier.fillMaxWidth().padding(bottom = 96.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Back", color = AInk, fontFamily = Display, fontSize = 12.sp,
                modifier = Modifier.clip(CircleShape).background(Blush)
                    .clickable { onClose() }.padding(horizontal = 14.dp, vertical = 8.dp))
            Text("Avatar & banner", color = ACream, fontFamily = Display, fontSize = 16.sp,
                modifier = Modifier.padding(start = 12.dp))
        }
        Spacer(Modifier.height(14.dp))
        // header preview: banner, avatar, name, stars
        // R3-6: avatar, name and stars sit ON the banner card
        Box(Modifier.fillMaxWidth().height(156.dp).clip(RoundedCornerShape(22.dp))) {
            BannerBackground(ban, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                listOf(Color.Transparent, Color(0xCC14060B)))))
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.border(1.5.dp, Color.White.copy(alpha = .55f), RoundedCornerShape(19.dp))) {
                    AvatarImage(av, 76.dp)
                }
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    // R13-1: no pill behind the name — the banner itself
                    // (set art or gradient) covers the whole preview header
                    Text(name, color = Mat.OnAccent, fontFamily = Display, fontSize = 20.sp, maxLines = 1)
                    Text(subtitle, color = Mat.OnAccent.copy(alpha = .85f), fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp))
                    Box(Modifier.padding(top = 6.dp, start = 2.dp)) { ShowcaseIcons(sp, 26.dp) }
                }
                Row(Modifier.clip(CircleShape).background(Blush)
                    .padding(horizontal = 11.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Ico("star", AInk, 16.dp)
                    // V35 canonical stars: the pill and the gates read one source
                    Text(" ${effectiveGateStars(sp, stars)}", color = AInk, fontFamily = Display, fontSize = 14.sp)
                }
            }
        }
        // Avatar | Banner tabs
        Row(Modifier.fillMaxWidth().padding(top = 16.dp)
            .gameSurface(Color(0xFF1E0E16), radius = 999.dp).padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Avatar", "Banner").forEachIndexed { i, n ->
                Text(n, color = if (tab == i) Mat.Cream else ACream.copy(alpha = .65f),
                    fontFamily = Display, fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                        .then(if (tab == i) Modifier.gameSurface(Mat.Burgundy, radius = 999.dp) else Modifier)
                        .clickable { tab = i }.padding(vertical = 9.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        if (tab == 0) {
            AVATAR_SETS.forEachIndexed { si, set ->
                val got = setUnlockedCount(sp, si, stars, lvNow, medalsNow)
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(set.name, color = ACream, fontFamily = Display, fontSize = 15.sp)
                    Text("  $got/6", color = ACream.copy(alpha = .6f), fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (got == 6) "Banner unlocked" else "Complete for banner",
                        color = if (got == 6) AGold else ACream.copy(alpha = .7f), fontSize = 11.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 7.dp))
                    Image(painterResource(set.banner), null,
                        Modifier.size(width = 54.dp, height = 18.dp).clip(RoundedCornerShape(6.dp)),
                        contentScale = ContentScale.Crop)
                }
                Box(Modifier.padding(top = 9.dp, bottom = 11.dp).fillMaxWidth().height(5.dp)
                    .clip(CircleShape).background(Color.White.copy(alpha = .14f))) {
                    Box(Modifier.fillMaxWidth(got / 6f).fillMaxHeight().background(Rose))
                }
                // V36 set-completion reward: claim once (same claim as the
                // Style collection-rewards card; Wild also unlocks Living Gold)
                // Real completion only: under the V37 temp unlock got
                // reads 6/6 for visual testing, but the reward row (and
                // its claim) follows real ownership.
                val group = remember(si, claimRev) { v36AvatarSetGroup(sp, stars, si) }
                if (group.complete || v36GroupClaimed(sp, group)) {
                    val claimed = v36GroupClaimed(sp, group)
                    Row(Modifier.fillMaxWidth().padding(bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ChunkyIcon("chest", Mat.Gold, 20.dp)
                        Text(
                            if (claimed) "  Set reward claimed"
                            else "  Set complete · ${group.xp} XP" +
                                (group.grantItem?.let {
                                    " · ${v13Item(it)?.name ?: it} frame" } ?: ""),
                            color = ACream, fontFamily = Display, fontSize = 12.sp,
                            modifier = Modifier.weight(1f))
                        if (claimed) ChunkyIcon("check", Mat.Rose, 20.dp)
                        else GameChip("Claim", selected = true, iconKind = "gem") {
                            if (v36ClaimGroup(sp, group)) {
                                Sfx.play("unlock", .55f); claimRev++
                            }
                        }
                    }
                }
                set.avatars.chunked(3).forEachIndexed { row, tiles ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), Arrangement.spacedBy(10.dp)) {
                        tiles.forEachIndexed { col, res ->
                            val id = si * 6 + row * 3 + col
                            val locked = !avatarUnlocked(sp, id, stars, lvNow, medalsNow)
                            Box(Modifier.weight(1f).aspectRatio(1f)
                                .gameSurface(if (id == av) Rose.copy(alpha = .38f) else ACard, radius = 20.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(enabled = !locked) {
                                    Sfx.play("equip", .55f); av = id; sp.edit().putInt("avatar", id).apply(); Backend.syncProfileSnapshotAsync(sp); onChanged(av, ban)
                                }) {
                                Image(painterResource(res), null, Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop)
                                if (id == av) Box(Modifier.align(Alignment.TopEnd).padding(7.dp)
                                    .size(26.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                                    ChunkyIcon("check", Mat.OnAccent, 16.dp)
                                }
                                if (locked) Column(Modifier.fillMaxSize()
                                    .background(Color(0x9414060B)),
                                    Arrangement.Center, Alignment.CenterHorizontally) {
                                    ChunkyIcon("lock", ACream, 22.dp)
                                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                        ChunkyIcon("star", Mat.Gold, 15.dp)
                                        Text("${set.gates[row * 3 + col]}", color = ACream, fontFamily = Display, fontSize = 13.sp)
                                    }
                                    // V16 late sets also gate on level/medals — say so on the tile
                                    val extra = listOfNotNull(
                                        if (lvNow < set.levelGates[row * 3 + col]) "Lv ${set.levelGates[row * 3 + col]}" else null,
                                        if (medalsNow < set.medalGates[row * 3 + col]) "${set.medalGates[row * 3 + col]} medal${if (set.medalGates[row * 3 + col] == 1) "" else "s"}" else null,
                                    ).joinToString(" · ")
                                    if (extra.isNotEmpty()) Text(extra, color = ACream.copy(alpha = .85f),
                                        fontFamily = Display, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
            AVATAR_SETS.forEachIndexed { si, set ->
                val got = setUnlockedCount(sp, si, stars, lvNow, medalsNow); val locked = !bannerUnlocked(sp, si, stars)
                Box(Modifier.fillMaxWidth().padding(top = 12.dp).aspectRatio(3f)
                    .gameSurface(if (si == ban) Rose.copy(alpha = .38f) else ACard, radius = 20.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(enabled = !locked) {
                        Sfx.play("equip", .55f); ban = si; setBanner(sp, si); onChanged(av, ban)
                    }) {
                    Image(painterResource(set.banner), null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop)
                    Text("${set.name} banner", color = ACream, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .clip(CircleShape).background(Color(0xB314060B))
                            .padding(horizontal = 9.dp, vertical = 5.dp))
                    if (si == ban) Box(Modifier.align(Alignment.TopEnd).padding(9.dp)
                        .size(26.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                        ChunkyIcon("check", Mat.OnAccent, 16.dp)
                    }
                    if (locked) Column(Modifier.fillMaxSize().background(Color(0x9414060B)),
                        Arrangement.Center, Alignment.CenterHorizontally) {
                        ChunkyIcon("lock", ACream, 22.dp)
                        Text("Complete the ${set.name} set · $got/6", color = ACream,
                            fontFamily = Display, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
            // R13-1: gradient banners — full-header gradients, every one
            // unlocked. Set banners above stay the special set-completion
            // unlock. Same tile shape/check as set banners: one list, one
            // equipped selection.
            Section("Gradient banners", "layers")
            GRADIENT_BANNERS.forEachIndexed { i, g ->
                val id = BANNER_GRADIENT_BASE + i
                val equipped = id == ban
                Box(Modifier.fillMaxWidth().padding(top = 12.dp).aspectRatio(3f)
                    .gameSurface(if (equipped) Rose.copy(alpha = .38f) else ACard, radius = 20.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable {
                        Sfx.play("equip", .55f); ban = id; setBanner(sp, id); onChanged(av, ban)
                    }) {
                    BannerBackground(id, Modifier.fillMaxSize())
                    Text("${g.name} banner", color = ACream, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .clip(CircleShape).background(Color(0xB314060B))
                            .padding(horizontal = 9.dp, vertical = 5.dp))
                    if (equipped) Box(Modifier.align(Alignment.TopEnd).padding(9.dp)
                        .size(26.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                        ChunkyIcon("check", Mat.OnAccent, 16.dp)
                    }
                }
            }
        }
    }
}
