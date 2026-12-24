package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

private val SGold: Color get() = Mat.Rose
private val SCream: Color get() = Mat.Cream
/** Uses the project's own TIER_NAMES (Analyzer.kt) so the names can never drift apart. */
private fun tierName(t: Int): String = TIER_NAMES.getOrNull(t)?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "-"
private fun pctText(p: Double) = "%.1f%%".format(p * 100)
private fun dateText(ts: Long) = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(ts))
private fun titleOf(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).first } catch (e: Exception) { song.substringBeforeLast('.') }
private fun artistOf(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).second } catch (e: Exception) { "" }

private fun prettyPeriod(p: Period, month: Boolean): String {
    if (!month) return p.label
    return try {
        val d = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).parse(p.label)!!
        java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault()).format(d)
    } catch (e: Exception) { p.label }
}

private class StatsData(
    val tot: Totals, val bestScore: Attempt?, val bestAcc: Attempt?, val combo: Int, val bigFc: Attempt?, val tierMax: Int,
    val songPlays: List<Pair<String, Int>>, val artist: Pair<String, Int>?, val medals: IntArray,
    val years: List<Period>, val fame: List<Attempt>, val chips: List<SongTier>,
)

private fun loadStats(ctx: Context, db: HistoryDb, sp: SharedPreferences): StatsData {
    db.backfillOnce(sp)
    val plays = db.songPlays()
    val byArtist = HashMap<String, Int>()
    for ((song, n) in plays) { val a = artistOf(ctx, song).trim(); if (a.isNotEmpty()) byArtist[a] = (byArtist[a] ?: 0) + n }
    // V31: restored medal floor merges by max (ghost songs not
    // re-downloaded yet still count their medals here)
    val medals = StatMath.medalCounts(db.medalBests().map { it.third })
    sp.getString("sb_restored_medals", null)?.split(",")
        ?.forEachIndexed { i, v ->
            val n = v.toIntOrNull() ?: 0
            if (i + 1 in medals.indices && n > medals[i + 1])
                medals[i + 1] = n
        }
    return StatsData(
        db.totals(), db.best("score DESC"), db.best("pct DESC, tier DESC"), db.longestCombo(), db.best("notes DESC", "legacy=0 AND failed=0 AND miss=0"),
        db.highestTierCleared(), plays, byArtist.maxByOrNull { it.value }?.toPair(), medals,
        db.periods("yyyy", 3), db.top(5, "pct DESC, tier DESC"), db.songTiers(8),
    )
}

@Composable private fun StatTile(label: String, value: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(if (Mat.light) Mat.Inset else Color.White.copy(alpha = .08f)).padding(12.dp)) {
        Text(value, color = SGold, fontFamily = Display, fontSize = 20.sp)
        Text(label.uppercase(), color = if (Mat.light) Mat.Muted else SCream.copy(alpha = .65f), fontSize = 10.sp, maxLines = 2, minLines = 2)
    }
}

@Composable private fun ProgressChart(vals: List<Double>) {
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        val n = vals.size
        val pad = 10f
        for (g in 0..4) { val y = pad + (size.height - 2 * pad) * g / 4f; drawLine(SCream.copy(alpha = .12f), Offset(0f, y), Offset(size.width, y), 1f) }
        if (n >= 1) {
            fun px(i: Int): Float = if (n == 1) size.width / 2 else pad + (size.width - 2 * pad) * i / (n - 1)
            fun py(v: Double): Float = (pad + (size.height - 2 * pad) * (1 - v.coerceIn(0.0, 1.0))).toFloat()
            if (n >= 2) {
                val area = Path()
                area.moveTo(px(0), size.height - pad)
                vals.forEachIndexed { i, v -> area.lineTo(px(i), py(v)) }
                area.lineTo(px(n - 1), size.height - pad)
                area.close()
                drawPath(area, Brush.verticalGradient(listOf(SGold.copy(alpha = .35f), Color.Transparent)))
                val path = Path()
                vals.forEachIndexed { i, v -> if (i == 0) path.moveTo(px(i), py(v)) else path.lineTo(px(i), py(v)) }
                drawPath(path, SGold, style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            vals.forEachIndexed { i, v -> drawCircle(SGold, if (i == n - 1) 10f else 5f, Offset(px(i), py(v))) }
        }
    }
}


/** One top-list (icon, title, note) as a swipeable card carousel instead of a stacked Entry list. */
private class RecordRow(val icon: String, val title: String,
    val note: String, val medal: Int = 0)

@Composable private fun RecordsCarousel(rows: List<RecordRow>, glow: Boolean = false) {
    if (rows.isEmpty()) return
    CardCarousel(rows, height = 118.dp, sidePadding = 44.dp) { row, _ ->
        val (ic, n, note) = Triple(row.icon, row.title, row.note)
        GameCard(Modifier.fillMaxWidth(), glow = glow) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.medal > 0) MedalIcon(row.medal, 46.dp)
                else Box(Modifier.size(46.dp).gameSurface(Mat.Burgundy, radius = 15.dp), Alignment.Center) {
                    ChunkyIcon(ic, Color(0xFF3A0A17), 28.dp)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(n, color = SCream, fontFamily = Display, fontSize = 15.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Text(note, color = if (Mat.light) Mat.Muted else SCream.copy(alpha = .65f), fontSize = 12.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Records and statistics, all computed from the play history. */
@Composable fun StatsScreen(sp: SharedPreferences, files: List<File>) {
    val ctx = LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    val d = remember { loadStats(ctx, db, sp) }
    var sel by remember { mutableIntStateOf(0) }
    if (d.tot.attempts == 0) {
        Section("Your history", "clock")
        Entry("clock", "Nothing recorded yet")
    } else {
        val t = d.tot
        // V35: same History totals and labels as Your Numbers and the
        // Records carousel — Plays is every recorded attempt, Clears
        // is finished attempts, Perfect Runs is no-miss clears.
        Section("Lifetime totals", "chart")
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            StatTile("Plays", "%,d".format(t.attempts), Modifier.weight(1f))
            StatTile("Clears", "%,d".format(t.completed), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            StatTile("Playing", StatMath.duration(t.secs), Modifier.weight(1f))
            StatTile("Perfect rate", if (t.hits > 0) "%.0f%%".format(100.0 * t.perfect / t.hits) else "-", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            StatTile("Perfect Runs", "%,d".format(t.fullCombos), Modifier.weight(1f))
            StatTile("Songs played", "%,d".format(t.songs), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            StatTile("Notes hit", "%,d".format(t.hits), Modifier.weight(1f))
            StatTile("Best combo", "%,d".format(d.combo), Modifier.weight(1f))
        }

        Section("Song medals", "ribbonmedal")
        // V41: descending Diamond Perfect -> Gold, medal icons
        // instead of medal words.
        MedalCountTiles { medal -> d.medals[medal] }

        Section("Personal bests", "podium")
        d.bestScore?.let { Entry("crown", "Highest score", "${"%,d".format(it.score)}  ·  ${titleOf(ctx, it.song)}  ·  ${tierName(it.tier)}") }
        d.bestAcc?.let { val medal = StatMath.medalOf(it.pct)
            val note = "${pctText(it.pct)}  ·  ${titleOf(ctx, it.song)}  ·  ${tierName(it.tier)}"
            if (medal > 0) MedalEntry(medal, "Best accuracy", note)
            else Entry("eyetarget", "Best accuracy", note) }
        d.bigFc?.let { Entry("shield", "Biggest Perfect Run", "${it.notes} notes  ·  ${titleOf(ctx, it.song)}  ·  ${tierName(it.tier)}") }
        if (d.tierMax >= 0) Entry("flame", "Highest difficulty cleared", tierName(d.tierMax))

        Section("Most played", "headphones")
        RecordsCarousel(
            d.songPlays.take(3).map { (song, n) -> RecordRow("note", titleOf(ctx, song), "$n plays") } +
                listOfNotNull(d.artist?.let { RecordRow("mic", "Top artist", "${it.first}  ·  ${it.second} plays") }),
            glow = true)

        Section("Progress", "route")
        val multi = d.chips.filter { it.plays >= 2 }
        val labels = listOf("All clears") + multi.map { "${titleOf(ctx, it.song)} · ${tierName(it.tier)}" }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            labels.forEachIndexed { i, label ->
                Text(label, color = if (sel == i) Color(0xFF3A0A17) else SCream, fontSize = 12.sp, maxLines = 1,
                    modifier = Modifier.clip(CircleShape).background(if (sel == i) SGold else Mat.Cream.copy(alpha = .12f)).clickable { sel = i }.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        val pickIdx = sel.coerceIn(0, multi.size)
        val series = remember(pickIdx) { if (pickIdx == 0) db.recentPcts(30) else multi[pickIdx - 1].let { c -> db.forSong(c.song, c.tier).map { it.pct } } }
        ProgressChart(series)
        if (series.size >= 2) Text("${pctText(series.first())} → ${pctText(series.last())}  ·  best ${pctText(series.maxOrNull() ?: 0.0)}  ·  ${series.size} clears", color = SCream, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        else if (series.size == 1) Text("1 clear · ${pctText(series[0])}", color = SCream.copy(alpha = .75f), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        else Text("No clears yet", color = SCream.copy(alpha = .75f), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))

        Section("Year by year", "sun")
        RecordsCarousel(d.years.map { p ->
            RecordRow("sun", prettyPeriod(p, false),
                "${p.plays} plays  ·  ${StatMath.duration(p.secs)}  ·  ${if (p.avgPct > 0) pctText(p.avgPct) + " avg" else "no clears"}")
        })

        if (d.fame.isNotEmpty()) {
            Section("Hall of fame", "laureltrophy")
            RecordsCarousel(d.fame.mapIndexed { i, a ->
                RecordRow("trophy", "${i + 1}. ${titleOf(ctx, a.song)}",
                    "${pctText(a.pct)}  ·  ${tierName(a.tier)}  ·  ${dateText(a.ts)}",
                    medal = StatMath.medalOf(a.pct))
            }, glow = true)
        }
    }
    Spacer(Modifier.height(24.dp))
}
