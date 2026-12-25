package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

/**
 * V41 style surfaces: medal icons (never medal words) on the
 * profile / friend / records surfaces, themed sets as one-tap
 * linked bundles over the existing collection prefs, and trophy
 * decor back around the showcase. Everything equips through the
 * prefs that already exist (skin / vinyl / cassette+hero / tap /
 * trail / frame, combo + profile frame via v13Equip), so restore
 * and the temp unlock behave exactly as before: collUnlocked /
 * v13IsOwned already honour TempUnlock, and a part that is really
 * locked is skipped, never force-equipped.
 */

// ---------------------------------------------------------------- medals

/** Distinct game-icons silhouette per song medal (1 Gold .. 4 DP). */
fun medalIconKind(medal: Int): String = when (medal) {
    4 -> "starmedal"; 3 -> "gem"; 2 -> "ribbonmedal"; else -> "medal"
}

/** A song medal as an icon disc in its medal colour — no word. */
@Composable fun MedalIcon(medal: Int, size: Dp = 28.dp, modifier: Modifier = Modifier) {
    if (medal !in 1..4) return
    Box(modifier.size(size)
        .gameSurface(MEDAL_COLORS[medal], radius = size / 2)
        .border(1.dp, Color.White.copy(alpha = .35f), RoundedCornerShape(size / 2)),
        Alignment.Center) {
        ChunkyIcon(medalIconKind(medal), Color(0xFF3A0A17), size * .62f)
    }
}

/** Server medal field ("gold".."diamond_perfect") -> 1..4, else 0. */
fun v41MedalFromName(name: String?): Int = when (name?.trim()?.lowercase()) {
    "gold" -> 1; "platinum" -> 2; "diamond" -> 3
    "diamond_perfect", "diamond perfect" -> 4
    else -> 0
}

/** Best song medal held: stored bests (s5_) floored by the restored
 *  medal counts (index 0 = Gold .. 3 = Diamond Perfect). */
fun v41BestMedal(sp: SharedPreferences): Int {
    var best = 0
    sp.getString("sb_restored_medals", null)?.split(",")
        ?.forEachIndexed { i, v ->
            if ((v.toIntOrNull() ?: 0) > 0 && i + 1 > best) best = i + 1
        }
    if (best == 4) return 4
    val bestPct = HashMap<String, Double>()
    for ((k, v) in sp.all) {
        if (!k.startsWith("s5_") || v !is String) continue
        val tier = k.substringAfterLast('#').toIntOrNull() ?: continue
        if (tier !in 0..2) continue
        val score = v.split('|').getOrNull(1)?.toDoubleOrNull() ?: continue
        val song = k.removePrefix("s5_").substringBeforeLast('#')
        val pct = score / tierMax(tier)
        if (pct > (bestPct[song] ?: 0.0)) bestPct[song] = pct
    }
    for (pct in bestPct.values) {
        val m = StatMath.medalOf(pct)
        if (m > best) best = m
    }
    return best
}

/** Medal counts as icon tiles, Diamond Perfect down to Gold.
 *  [countOf] takes the medal (1..4). No medal words anywhere. */
@Composable fun MedalCountTiles(countOf: (Int) -> Int) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp),
        Arrangement.spacedBy(8.dp)) {
        for (medal in 4 downTo 1) {
            Column(Modifier.weight(1f).gameSurface(Mat.Panel, radius = 14.dp)
                .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                MedalIcon(medal, 30.dp)
                Text("%,d".format(countOf(medal)), color = Mat.Cream,
                    fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp, modifier = Modifier.padding(top = 5.dp))
            }
        }
    }
}

/** One list row led by a medal icon instead of a medal word. */
@Composable fun MedalEntry(medal: Int, title: String, note: String = "") {
    GameCard(glow = medal >= 3) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MedalIcon(medal, 42.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, color = Mat.Cream, fontFamily = Display,
                    fontSize = 15.sp, maxLines = 2)
                if (note.isNotEmpty()) Text(note,
                    color = if (Mat.light) Mat.Muted else Mat.Cream.copy(alpha = .75f),
                    fontSize = 12.sp, maxLines = 2,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

// ------------------------------------------------------------ trophy decor

class TrophyDecor(val name: String, val icon: String, val color: Color, val need: Int)

val TROPHY_DECORS = listOf(
    TrophyDecor("None", "x", Mat.Cream, 0),
    TrophyDecor("Laurel", "laureltrophy", Color(0xFFFFC53D), 0),
    TrophyDecor("Wings", "wings", Color(0xFF9FE2D6), 25),
    TrophyDecor("Stars", "starswirl", Color(0xFFFFE066), 50),
    TrophyDecor("Flames", "flame", Color(0xFFFF8A4C), 100),
    TrophyDecor("Ripple", "wave", Color(0xFF7FE7FF), 175),
    TrophyDecor("Crown", "crown", Color(0xFFFFC53D), 300),
)

// Snapshot-backed like showcaseState, so equipping decor in Style
// redraws the identity card above it in the same composition.
var v41DecorState by mutableStateOf<Int?>(null)
fun trophyDecorOf(sp: SharedPreferences): Int {
    if (v41DecorState == null)
        v41DecorState = sp.getInt("v41_trophy_decor", 1)
    return v41DecorState!!.coerceIn(0, TROPHY_DECORS.size - 1)
}
fun setTrophyDecor(sp: SharedPreferences, id: Int) {
    val v = id.coerceIn(0, TROPHY_DECORS.size - 1)
    v41DecorState = v
    sp.edit().putInt("v41_trophy_decor", v).apply()
}

/** Decor visible around whatever it wraps (the showcase row): a
 *  tinted ring plus the decor's ornaments at the corners/sides. */
@Composable fun TrophyDecorWrap(decor: Int, content: @Composable () -> Unit) {
    val d = TROPHY_DECORS.getOrElse(decor) { TROPHY_DECORS[1] }
    if (decor == 0) { content(); return }
    Box(Modifier.border(1.5.dp, d.color.copy(alpha = .85f),
            RoundedCornerShape(999.dp))
        .padding(horizontal = 9.dp, vertical = 6.dp)) {
        content()
        ChunkyIcon(d.icon, d.color, 18.dp,
            Modifier.align(Alignment.TopStart).offset(x = (-13).dp, y = (-11).dp))
        ChunkyIcon(d.icon, d.color, 18.dp,
            Modifier.align(Alignment.TopEnd).offset(x = 13.dp, y = (-11).dp))
        ChunkyIcon(d.icon, d.color.copy(alpha = .8f), 15.dp,
            Modifier.align(Alignment.BottomStart).offset(x = (-12).dp, y = 9.dp))
        ChunkyIcon(d.icon, d.color.copy(alpha = .8f), 15.dp,
            Modifier.align(Alignment.BottomEnd).offset(x = 12.dp, y = 9.dp))
    }
}

/** Showcase icons inside the equipped decor. Tapping an icon opens
 *  a small popup with that trophy's name and details; [onEdit]
 *  (own profile / Style) adds the editor entry inside the popup,
 *  so the popup never replaces the way into editing. */
@Composable fun ShowcaseWithDecor(
    sp: SharedPreferences, size: Dp = 28.dp,
    onEdit: (() -> Unit)? = null,
) = ShowcaseDecorRow(showcaseOf(sp), trophyDecorOf(sp), size, onEdit)

/** Friend showcase: same decor ring + tap popup, no editing. */
@Composable fun ShowcaseWithDecorOf(value: String, size: Dp = 28.dp) =
    ShowcaseDecorRow(value, 1, size, null)

@Composable private fun ShowcaseDecorRow(
    value: String, decor: Int, size: Dp, onEdit: (() -> Unit)?,
) {
    var picked by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var pickedEmpty by remember { mutableStateOf(false) }
    TrophyDecorWrap(decor) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            parseShowcase(value).forEach { slot ->
                val def = slot?.let { Ach.BY_ID[it.first] }
                Box(Modifier.size(size).gameSurface(
                    if (def != null && slot != null) Ach.colorOf(def, slot.second)
                    else Color.White.copy(alpha = .12f),
                    radius = size / 2)
                    .clickable(onClickLabel = def?.name ?: "Empty slot") {
                        if (slot != null && def != null) picked = slot
                        else pickedEmpty = true
                    }, Alignment.Center) {
                    ChunkyIcon(def?.icon ?: "trophy",
                        if (def != null) Color(0xFF3A0A17)
                        else Mat.Cream.copy(alpha = .45f), size * .58f)
                }
            }
        }
    }
    val slot = picked
    val def = slot?.let { Ach.BY_ID[it.first] }
    if ((slot != null && def != null) || pickedEmpty) {
        Dialog(onDismissRequest = { picked = null; pickedEmpty = false }) {
            Column(Modifier.width(280.dp)
                .gameSurface(Mat.Panel, radius = 24.dp)
                .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (def != null && slot != null) {
                    Box(Modifier.size(56.dp).gameSurface(
                        Ach.colorOf(def, slot.second), radius = 28.dp),
                        Alignment.Center) {
                        ChunkyIcon(def.icon, Color(0xFF3A0A17), 34.dp)
                    }
                    Text(def.name, color = Mat.Cream, fontFamily = Display,
                        fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                        textAlign = TextAlign.Center, maxLines = 2,
                        modifier = Modifier.padding(top = 10.dp))
                    Text(Ach.labelOf(def, slot.second),
                        color = Ach.colorOf(def, slot.second),
                        fontFamily = Display, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 3.dp))
                    Text(def.desc, color = Mat.Cream.copy(alpha = .8f),
                        fontSize = 13.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp))
                } else {
                    ChunkyIcon("trophy", Mat.Cream.copy(alpha = .5f), 40.dp)
                    Text("Empty slot", color = Mat.Cream, fontFamily = Display,
                        fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                        modifier = Modifier.padding(top = 10.dp))
                }
                if (onEdit != null) {
                    Spacer(Modifier.height(14.dp))
                    GameButton("Edit showcase", Modifier.fillMaxWidth(),
                        iconKind = "trophy") {
                        picked = null; pickedEmpty = false; onEdit()
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Close", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream) {
                    picked = null; pickedEmpty = false
                }
            }
        }
    }
}

fun trophyDecorUnlocked(index: Int, stars: Int): Boolean =
    TempUnlock.allows(stars >= (TROPHY_DECORS.getOrNull(index)?.need ?: Int.MAX_VALUE))

/** Trophy decor picker (Style): preview is the real showcase in
 *  the decor, title centred, Equip only. None and Laurel are the
 *  free defaults; the rest sit behind real canonical-star gates.
 *  A decor equipped under the old temporary unlock falls back to
 *  Laurel instead of staying equipped for free. */
@Composable fun TrophyDecorSection(sp: SharedPreferences, stars: Int) {
    var rev by remember { mutableIntStateOf(0) }
    val equipped = trophyDecorOf(sp).let {
        if (trophyDecorUnlocked(it, stars)) it else { setTrophyDecor(sp, 1); 1 }
    }
    Section("Trophy decor", "laureltrophy")
    CardCarousel(TROPHY_DECORS.indices.toList(),
        height = 196.dp, sidePadding = 64.dp,
        initialPage = equipped) { i, _ ->
        val d = TROPHY_DECORS[i]
        GameCard(Modifier.fillMaxWidth(), glow = i == equipped) {
            Column(Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.height(76.dp), Alignment.Center) {
                    TrophyDecorWrap(i) { ShowcaseIcons(sp, 26.dp) }
                }
                Text(d.name, color = Mat.Cream, fontFamily = Display,
                    fontSize = 16.sp, maxLines = 1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(10.dp))
                when {
                    i == equipped ->
                        GameChip("EQUIPPED", selected = true, iconKind = "check") {}
                    trophyDecorUnlocked(i, stars) ->
                        GameChip("Equip", selected = false) {
                            Sfx.play("equip", .55f); setTrophyDecor(sp, i); rev++
                        }
                    else -> GameChip("${d.need}", selected = false,
                        iconKind = "star") {}
                }
            }
        }
    }
}

// ------------------------------------------------------------- themed sets

/** Bumped on every themed-set equip so the collection carousel and
 *  coin cosmetics above/below redraw their equipped state. */
var v41EquipRev by mutableIntStateOf(0)

/** One linked bundle: tile + record-or-cassette + tap + trail +
 *  share frame, plus combo fx and profile frame where a matching
 *  catalog item exists. Indices are the real collection indices
 *  (removed collectibles are never used). */
class ThemedSet(
    val name: String, val icon: String, val color: Color,
    val skin: Int, val vinyl: Int?, val cassette: Int?,
    val tap: Int, val trail: Int, val frame: Int,
    val comboId: String?, val profileFrameId: String?,
)

val THEMED_SETS = listOf(
    ThemedSet("Classic", "disc", Mat.Rose,
        skin = 0, vinyl = 0, cassette = null, tap = 0, trail = 0, frame = 0,
        comboId = "combo_classic", profileFrameId = "frame_plain"),
    ThemedSet("Burgundy Wine", "cassette", Color(0xFFC94F74),
        skin = 0, vinyl = null, cassette = 1, tap = 0, trail = 1, frame = 1,
        comboId = "combo_classic", profileFrameId = "frame_burgundy"),
    ThemedSet("Neon Nights", "bolt", Color(0xFF2CE4FF),
        skin = 1, vinyl = null, cassette = 6, tap = 1, trail = 4, frame = 3,
        comboId = "combo_swirl", profileFrameId = "frame_electric"),
    ThemedSet("Glass Ripple", "wave", Color(0xFF7FE7FF),
        skin = 2, vinyl = 8, cassette = null, tap = 3, trail = 2, frame = 4,
        comboId = "combo_firstrains", profileFrameId = "frame_ripple"),
    ThemedSet("Candy Rose", "heart", Color(0xFFFF5C9A),
        skin = 3, vinyl = 9, cassette = null, tap = 2, trail = 1, frame = 0,
        comboId = "combo_sparks", profileFrameId = "frame_rose"),
    ThemedSet("Wood Forest", "flame", Color(0xFFC4843E),
        skin = 4, vinyl = 1, cassette = null, tap = 2, trail = 0, frame = 1,
        comboId = "combo_flame", profileFrameId = "frame_ember"),
    ThemedSet("Aurora Electric", "starswirl", Color(0xFF39FFB5),
        skin = 6, vinyl = 10, cassette = null, tap = 3, trail = 4, frame = 5,
        comboId = "combo_swirl", profileFrameId = "frame_electric"),
    ThemedSet("Gold Foil", "crown", Color(0xFFFFC53D),
        skin = 7, vinyl = null, cassette = 7, tap = 1, trail = 5, frame = 1,
        comboId = "combo_sparks", profileFrameId = "frame_laurel"),
    ThemedSet("Marble Picture", "cards", Color(0xFFB9C6D6),
        skin = 8, vinyl = 4, cassette = null, tap = 0, trail = 2, frame = 4,
        comboId = "combo_classic", profileFrameId = "frame_wings"),
)

private fun themedPartNames(s: ThemedSet): List<String> = listOfNotNull(
    SKINS.getOrNull(s.skin)?.name,
    s.vinyl?.let { VINYLS.getOrNull(it)?.first },
    s.cassette?.let { CASSETTES.getOrNull(it) },
    TAP_FX.getOrNull(s.tap),
    TRAILS.getOrNull(s.trail),
    FRAMES.getOrNull(s.frame),
    s.comboId?.let { v13Item(it)?.name },
    s.profileFrameId?.let { v13Item(it)?.name },
)

fun themedSetEquipped(sp: SharedPreferences, s: ThemedSet): Boolean =
    sp.getInt("skin", 0) == s.skin &&
        (if (s.cassette != null)
            heroIsCassette(sp) && sp.getInt("cassette", 0) == s.cassette
        else !heroIsCassette(sp) && sp.getInt("vinyl", 0) == s.vinyl) &&
        sp.getInt("tap", 0) == s.tap &&
        sp.getInt("trail", 0) == s.trail &&
        sp.getInt("frame", 0) == s.frame &&
        (s.comboId == null || v13ComboFxId(sp) == s.comboId) &&
        (s.profileFrameId == null || v13FrameId(sp) == s.profileFrameId)

/** One tap equips the whole bundle. A part that is really locked
 *  (temp unlock off) is skipped — the rest still equip, and no
 *  ownership is ever written for a skipped part. */
fun equipThemedSet(sp: SharedPreferences, s: ThemedSet, stars: Int) {
    val e = sp.edit()
    if (collUnlocked(sp, "skins", s.skin, stars)) e.putInt("skin", s.skin)
    if (s.cassette != null) {
        if (collUnlocked(sp, "cassette", s.cassette, stars)) {
            e.putInt("cassette", s.cassette); e.putString("hero", "cassette")
        }
    } else if (s.vinyl != null &&
        collUnlocked(sp, "vinyl", s.vinyl, stars)) {
        e.putInt("vinyl", s.vinyl); e.putString("hero", "disc")
    }
    if (collUnlocked(sp, "tap", s.tap, stars)) e.putInt("tap", s.tap)
    if (collUnlocked(sp, "trail", s.trail, stars)) e.putInt("trail", s.trail)
    if (collUnlocked(sp, "frame", s.frame, stars)) e.putInt("frame", s.frame)
    e.commit()
    // Combo fx / profile frame ride their existing equip pref;
    // v13Equip itself refuses anything not owned (temp unlock
    // included), so a locked part simply stays as it was.
    s.comboId?.let { id -> v13Item(id)?.let { v13Equip(sp, it) } }
    s.profileFrameId?.let { id -> v13Item(id)?.let { v13Equip(sp, it) } }
    v41EquipRev++
}

/** Themed sets in Style, directly under the collection: centred
 *  title, the bundle as icons (tap the card for the part names),
 *  Equip only. */
@Composable fun ThemedSetsSection(sp: SharedPreferences, stars: Int) {
    var rev by remember { mutableIntStateOf(0) }
    val equipRev = v41EquipRev // redraw equipped state after an equip
    var detail by remember { mutableStateOf<ThemedSet?>(null) }
    val firstEquipped = THEMED_SETS.indexOfFirst { themedSetEquipped(sp, it) }
    Section("Themed sets", "layers")
    CardCarousel(THEMED_SETS, height = 196.dp, sidePadding = 64.dp,
        initialPage = firstEquipped.coerceAtLeast(0)) { s, _ ->
        val equipped = themedSetEquipped(sp, s)
        GameCard(Modifier.fillMaxWidth().clickable { detail = s },
            glow = equipped) {
            Column(Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(58.dp).gameSurface(Mat.PanelHi, radius = 18.dp),
                    Alignment.Center) {
                    ChunkyIcon(s.icon, s.color, 36.dp)
                }
                Text(s.name, color = Mat.Cream, fontFamily = Display,
                    fontSize = 16.sp, maxLines = 1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ChunkyIcon("layers", s.color, 17.dp)
                    ChunkyIcon(if (s.cassette != null) "cassette" else "disc",
                        s.color, 17.dp)
                    ChunkyIcon("sparks", s.color, 17.dp)
                    ChunkyIcon("wave", s.color, 17.dp)
                    ChunkyIcon("cards", s.color, 17.dp)
                    if (s.comboId != null)
                        ChunkyIcon(v13Item(s.comboId)?.icon ?: "sparks",
                            s.color, 17.dp)
                    if (s.profileFrameId != null)
                        ChunkyIcon("ring", s.color, 17.dp)
                }
                Spacer(Modifier.height(10.dp))
                if (equipped)
                    GameChip("EQUIPPED", selected = true, iconKind = "check") {}
                else GameChip("Equip", selected = false) {
                    Sfx.play("equip", .55f)
                    equipThemedSet(sp, s, stars); rev++
                }
            }
        }
    }
    detail?.let { s ->
        Dialog(onDismissRequest = { detail = null }) {
            Column(Modifier.width(300.dp)
                .gameSurface(Mat.Panel, radius = 24.dp)
                .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ChunkyIcon(s.icon, s.color, 44.dp)
                Text(s.name, color = Mat.Cream, fontFamily = Display,
                    fontWeight = FontWeight.SemiBold, fontSize = 19.sp,
                    textAlign = TextAlign.Center, maxLines = 2,
                    modifier = Modifier.padding(top = 8.dp))
                Text(themedPartNames(s).joinToString("  ·  "),
                    color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(14.dp))
                if (themedSetEquipped(sp, s))
                    GameButton("Equipped", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream,
                        enabled = false, iconKind = "check") {}
                else GameButton("Equip", Modifier.fillMaxWidth()) {
                    Sfx.play("equip", .55f)
                    equipThemedSet(sp, s, stars); rev++; detail = null
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Close", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream) { detail = null }
            }
        }
    }
}
