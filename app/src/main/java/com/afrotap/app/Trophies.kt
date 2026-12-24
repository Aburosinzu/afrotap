package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

private val TGold: Color get() = Mat.Rose
private val TCream: Color get() = Mat.Cream
private val TForest = Color(0xFF3A0A17)
// Song medals come from StatMath.medalOf only (Gold 97 / Platinum 98 /
// Diamond 99 / Diamond Perfect = max). No Bronze/Silver song ladder.
private fun trTitle(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).first } catch (e: Exception) { song.substringBeforeLast('.') }
private fun trDate(ts: Long): String = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(ts))
private fun trDiff(t: Int): String = TIER_NAMES.getOrNull(t)?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "-"

private class CabinetData(
    val metrics: Metrics, val unlocks: List<Unlock>, val medals: List<Triple<String, Int, Double>>,
    val medalCounts: IntArray, val fullCombos: Int,
)

private fun loadCabinet(db: HistoryDb, sp: SharedPreferences): CabinetData {
    AchEngine.evaluate(db, System.currentTimeMillis(), sp)     // catches anything earned since the last play
    val medals = db.medalBests()
    val counts = StatMath.medalCounts(medals.map { it.third })
    // V35: same restored-medal floor Records/Full records apply, so
    // every medal count agrees before ghost songs are re-downloaded
    sp.getString("sb_restored_medals", null)?.split(",")
        ?.forEachIndexed { i, v ->
            val n = v.toIntOrNull() ?: 0
            if (i + 1 in counts.indices && n > counts[i + 1])
                counts[i + 1] = n
        }
    return CabinetData(AchEngine.metrics(db, sp), db.unlocks(), medals, counts,
        db.fullComboCount())
}

@Composable private fun CountTile(label: String, count: Int, color: Color, modifier: Modifier) {
    Column(modifier.gameSurface(Mat.Panel, radius = 14.dp).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(14.dp).gameSurface(color, radius = 7.dp))
        Text("$count", color = TCream, fontFamily = Display, fontSize = 20.sp, modifier = Modifier.padding(top = 4.dp))
        Text(label.uppercase(), color = TCream.copy(alpha = .6f), fontSize = 9.sp, maxLines = 2, minLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 2.dp))
    }
}

@Composable private fun AchRow(d: Ach.Def, v: Long, unlocks: List<Unlock>) {
    val lv = d.levelOf(v)
    val hidden = d.secret && lv == 0
    val complete = lv >= d.goals.size
    val tint = if (lv > 0) Ach.colorOf(d, lv - 1) else Color.Black.copy(alpha = .35f)
    GameCard(glow = complete) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).gameSurface(if (lv > 0) tint else Mat.PanelHi, radius = 14.dp), Alignment.Center) {
                ChunkyIcon(if (hidden) "lock" else d.icon, if (lv > 0) TForest else TGold.copy(alpha = .8f), 26.dp)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(if (hidden) "???" else d.name, color = TCream.copy(alpha = if (hidden) .5f else 1f), fontFamily = Display, fontSize = 14.sp, maxLines = 2)
                Text(if (hidden) "Keep playing to find it" else d.desc, color = TCream.copy(alpha = .6f), fontSize = 11.sp)
                if (!hidden && !complete) {
                    val prev = if (lv == 0) 0L else d.goals[lv - 1]
                    val next = d.goals[lv]
                    val frac = ((v - prev).toFloat() / (next - prev).toFloat()).coerceIn(0.03f, 1f)
                    GameBar(frac, Modifier.fillMaxWidth().padding(top = 6.dp), height = 10.dp)
                    Text("${d.show(v)} / ${d.show(next)}  ·  next: ${Ach.labelOf(d, lv)}", color = TCream.copy(alpha = .7f), fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
                } else if (complete) {
                    val last = unlocks.firstOrNull { it.id == d.id && it.tier == d.goals.size - 1 }
                    Text("Complete" + (last?.let { "  ·  ${trDate(it.ts)}" } ?: ""), color = TGold, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            // R14-2: no per-card Share chip — it squeezed/clipped the card text.
            // Achievement sharing lives on the unlock-moment card
            // (V13AchievementShareCard) as an image, not on every trophy.
            if (!d.single) Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(start = 8.dp)) {
                for (i in d.goals.indices) Box(Modifier.size(11.dp).gameSurface(if (i < lv) Ach.colorOf(d, i) else Color(0xFF4A3040), radius = 6.dp))
            }
        }
    }
}

/** Trophy cabinet: achievement tiers (Bronze..Diamond tier) with progress, song medals (StatMath ladder), Perfect Run trophies and the unlock history. */
@Composable fun TrophyCabinet(sp: SharedPreferences) {
    val ctx = LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    val d = remember { loadCabinet(db, sp) }
    val earned = IntArray(5)
    for (u in d.unlocks) { val def = Ach.BY_ID[u.id] ?: continue; if (!def.single && u.tier in 0..4) earned[u.tier]++ }
    val rare = d.unlocks.count { Ach.BY_ID[it.id]?.single == true }

    Section("Trophy cabinet", "chest")
    Text("Achievement tiers earned", color = TCream.copy(alpha = .6f), fontSize = 11.sp, modifier = Modifier.padding(bottom = 6.dp))
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(6.dp)) {
        for (i in 0 until 5) CountTile(Ach.TIER_LABELS[i] + " tier", earned[i], Ach.TIER_COLORS[i], Modifier.weight(1f))
    }
    Text("Rare and secret trophies found: $rare", color = TCream.copy(alpha = .7f), fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))

    val m = d.metrics
    // Secret group lives in the one merged Secret section in Profile (item 4) — not repeated here
    Ach.ALL.filter { it.group != "Secret" }.groupBy { it.group }.forEach { (group, defs) ->
        Section(group, defs.first().icon)
        CardCarousel(defs, height = 128.dp, sidePadding = 40.dp) { def, centre ->
            Box(Modifier.fillMaxWidth()) { AchRow(def, def.value(m), d.unlocks) }
        }
    }

    // ----- per-song medals (best per song & difficulty, StatMath ladder) -----
    Section("Song medals", "ribbonmedal")
    val counts = d.medalCounts
    // V41: Diamond Perfect down to Gold, medal icons not words
    MedalCountTiles { medal -> counts[medal] }
    d.medals.sortedByDescending { it.third }.filter { StatMath.medalOf(it.third) > 0 }.take(5).forEach { (song, tier, pct) ->
        val medal = StatMath.medalOf(pct)
        MedalEntry(medal, trTitle(ctx, song),
            "${"%.1f".format(pct * 100)}%  ·  ${trDiff(tier)}")
    }
    Entry("shield", "Perfect Run trophies", "${d.fullCombos} song/difficulty combos · no miss", done = d.fullCombos > 0)
    MedalEntry(4, "Diamond Perfect",
        "${counts[4]} song/difficulty combos · max score")
    Entry("flame", "Extreme clears", "${m.clearsExtreme} cleared on Extreme", done = m.clearsExtreme > 0)

    // ----- history of what was earned and when -----
    if (d.unlocks.isNotEmpty()) {
        Section("Recently earned", "party")
        d.unlocks.take(8).forEach { u ->
            val def = Ach.BY_ID[u.id] ?: return@forEach
            Entry(def.icon, "${def.name}  ·  ${Ach.labelOf(def, u.tier)}", trDate(u.ts), done = true)
        }
    }
    androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
}
