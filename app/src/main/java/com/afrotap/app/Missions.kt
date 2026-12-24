package com.afrotap.app

import androidx.compose.ui.text.font.FontWeight

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class MissionState(val m: Mission, val progress: Long, val claimed: Boolean, val period: String)
private class Board(val title: String, val resets: String, val items: List<MissionState>)

private fun resetText(end: Long, now: Long): String {
    val h = ((end - now) / 3600000L).coerceAtLeast(0)
    return if (h >= 48) "Resets in ${h / 24} days" else if (h >= 1) "Resets in ${h}h" else "Resets soon"
}

/** Builds this week's and this month's missions. Goals are generated once per period from how you played before it, then stay fixed. */
/** Analysed songs per Music DNA tag, from the dna_<song> prefs saveDna writes. */
private fun dnaCounts(sp: SharedPreferences): Map<String, Int> {
    val counts = HashMap<String, Int>()
    for ((key, value) in sp.all) {
        if (!key.startsWith("dna_") || value !is String) continue
        for (tag in value.split(",").map { it.trim() })
            if (tag in MissionMath.DNA_TAGS) counts[tag] = (counts[tag] ?: 0) + 1
    }
    return counts
}

private fun loadBoards(sp: SharedPreferences, db: HistoryDb, now: Long): List<Board> {
    val rows = db.attemptRows()
    val counts = dnaCounts(sp)
    // cache each song's tags once; DNA mission progress consults this per play
    val tagCache = HashMap<String, List<String>>()
    val tagsOf = { song: String -> tagCache.getOrPut(song) { dnaOf(sp, song) } }
    val out = ArrayList<Board>()
    for ((scope, title) in listOf("week" to "Weekly missions", "month" to "Monthly missions")) {
        val key = MissionMath.periodKey(scope, now)
        val (start, end) = MissionMath.range(scope, now)
        val seed = key.hashCode()   // rotates the DNA tag between periods
        var list = MissionMath.decode(sp.getString("ms_$key", "") ?: "")
        if (list.isEmpty()) {
            list = MissionMath.generate(scope, MissionMath.profile(rows, start), counts, seed)
            sp.edit().putString("ms_$key", MissionMath.encode(list)).apply()
        } else if (list.none { it.metric.startsWith("dna") }) {
            // V12: a period generated before DNA challenges existed gains one
            // now (once a song is analysed), instead of waiting for next period
            MissionMath.dnaMission(scope, MissionMath.profile(rows, start), counts, seed)?.let { dna ->
                list = list + dna
                sp.edit().putString("ms_$key", MissionMath.encode(list)).apply()
            }
        }
        val inPeriod = rows.filter { it.ts in start until end }
        val claimed = db.claimedIds(key)
        out.add(Board(title, resetText(end, now), list.map { MissionState(it, MissionMath.progress(it, inPeriod, tagsOf), it.id in claimed, key) }))
    }
    return out
}

/**
 * V16 daily-goal confirmation: tapping the daily goal asks first — Play?
 * or Cancel — instead of launching straight into the song. Opaque game
 * dialog (no list bleed-through), song + goal + streak up front.
 */
@Composable fun DailyGoalConfirm(
    title: String, goal: String, streakDays: Int, done: Boolean,
    onPlay: () -> Unit, onCancel: () -> Unit,
) {
    GameDialog(onDismiss = onCancel) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).gameSurface(Mat.Burgundy, radius = 16.dp), Alignment.Center) {
                AnimatedFlame(28.dp)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(if (done) "Daily goal done" else "Daily goal", color = Mat.Cream,
                    fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 18.sp, maxLines = 1)
                Text("$streakDays day streak", color = Mat.Cream.copy(alpha = .9f),
                    fontWeight = FontWeight.Normal, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
        Text(title, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp,
            lineHeight = 31.sp, maxLines = 3, modifier = Modifier.padding(top = 18.dp))
        Text(goal.replaceFirstChar { it.uppercase() }, color = Mat.Rose,
            fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp,
            modifier = Modifier.padding(top = 8.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.height(22.dp))
        Pill("Play", Modifier.fillMaxWidth(), true) { onPlay() }
        androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
        Pill("Cancel", Modifier.fillMaxWidth(), false) { onCancel() }
    }
}

/**
 * Adaptive weekly/monthly missions (V22 story order): claimable first,
 * then active by progress, claimed last in each board; weekly (sooner
 * reset) before monthly; claim history expandable in the tail.
 * V37: weekly-goals share removed.
 */
@Composable fun MissionsBoard(sp: SharedPreferences) {
    val ctx = LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    var rev by remember { mutableIntStateOf(0) }
    val now = remember(rev) { System.currentTimeMillis() }
    val boards = remember(rev) { loadBoards(sp, db, now) }
    val history = remember(rev) { db.missionHistory(6) }
    var showHistory by remember { mutableStateOf(false) }
    boards.forEach { b ->
        val claimable = b.items.count { !it.claimed && it.progress >= it.m.goal }
        val ordered = b.items.sortedWith(
            compareBy<MissionState>({ when {
                    !it.claimed && it.progress >= it.m.goal -> 0
                    !it.claimed -> 1
                    else -> 2 } },
                { -(it.progress.toFloat() / it.m.goal.toFloat().coerceAtLeast(1f)) }))
        Section(b.title, if (b.title.startsWith("Weekly")) "calendar" else "sun")
        Text(if (claimable > 0) "${b.resets}  ·  $claimable ready to claim" else b.resets,
            color = if (claimable > 0) Mat.Rose else Mat.Cream.copy(alpha = .88f),
            fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        CardCarousel(ordered, height = 144.dp, sidePadding = 44.dp) { st, centre ->
            val done = st.progress >= st.m.goal
            GameCard(Modifier.fillMaxWidth(), glow = done) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.padding(end = 14.dp).size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                        ChunkyIcon(when {
                            st.m.metric.startsWith("dna") -> "wave"
                            st.m.metric == "fc" -> "shield"
                            st.m.metric == "hard" -> "flame"
                            st.m.metric == "clearsAcc" -> "target"
                            st.m.metric == "days" -> "calendar"
                            st.m.metric == "songs" -> "library"
                            else -> "play"
                        }, Mat.Cream, 26.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(st.m.title, color = Mat.Cream, fontFamily = Display,
                            fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2)
                        val frac = (st.progress.toFloat() / st.m.goal.toFloat()).coerceIn(0f, 1f)
                        GameBar(frac, Modifier.fillMaxWidth().padding(top = 11.dp), height = 11.dp)
                        Text("${minOf(st.progress, st.m.goal)} / ${st.m.goal}", color = Mat.Cream.copy(alpha = .9f), fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 7.dp))
                    }
                    when {
                        st.claimed -> Text("CLAIMED", color = Mat.Cream.copy(alpha = .85f), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 1.sp, modifier = Modifier.padding(start = 14.dp))
                        done -> Box(Modifier.padding(start = 14.dp)) {
                            GameChip("CLAIM +${st.m.xp} XP", selected = true) {
                                if (db.claimMission(st.period, st.m.id, System.currentTimeMillis(), st.m.xp, st.m.title)) {
                                    grantXp(sp, st.m.xp); grantCoinsForMission(sp, st.period, st.m.id, st.m.xp)
                                    rev++
                                }
                            }
                        }
                        else -> Text("+${st.m.xp} XP", color = Mat.Rose, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 11.sp, modifier = Modifier.padding(start = 14.dp))
                    }
                }
            }
        }
    }
    Entry("checklist", if (showHistory) "Hide mission history" else "Mission history",
        if (history.isEmpty()) "Nothing claimed yet" else "Latest claims") { showHistory = !showHistory }
    if (showHistory && history.isNotEmpty())
        CardCarousel(history, height = 114.dp, sidePadding = 44.dp) { h, centre ->
        GameCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                    ChunkyIcon("check", Mat.OnAccent, 26.dp)
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Text(h.title, color = Mat.Cream, fontFamily = Display,
                        fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2)
                    Text(java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(h.ts)) + "  ·  +" + h.xp + " XP",
                        color = Mat.Cream.copy(alpha = .88f), fontWeight = FontWeight.Normal,
                        fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
    androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
}
