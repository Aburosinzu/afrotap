package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

/**
 * Public 1.0 first-run tutorial.
 *
 * The player picks one of four preset songs, confirms the normal
 * Find Songs download (size shown before data is spent), then
 * learns inside the real game: tap, hold, swipe, fever/shield.
 * The tutorial chart is a sparse, forgiving slice of that song's
 * own chart — same lanes, same pads, same judgement feel — and
 * a miss can never fail it or bank score/stars/coins.
 */
class TutorialSong(val title: String, val artist: String)

// Normal-tier presets, checked against canonicalTier
// (BPM + candidate density, not BPM alone — the last list
// charted Hard on density): sparse sung ballads. Running
// ~88 BPM, KU LO SA ~93, How Are You ~100, Be My Man
// measured NORMAL on the shipped Analyzer.
val TUTORIAL_SONGS = listOf(
    TutorialSong("Running (To You)", "Chike"),
    TutorialSong("KU LO SA", "Oxlade"),
    TutorialSong("How Are You (My Friend)", "Johnny Drille"),
    TutorialSong("Be My Man", "Asa"),
)

fun tutorialDone(sp: SharedPreferences): Boolean =
    sp.getBoolean("tutorial_done", false) || sp.getBoolean("seen_how", false)

fun markTutorialDone(sp: SharedPreferences) {
    sp.edit().putBoolean("tutorial_done", true)
        .putBoolean("seen_how", true).apply()
}

/**
 * Build the guided chart from the song's real chart.
 *
 * Notes are picked at least ~0.85s apart from the first strong
 * section onward, then typed by phase: plain taps first, long
 * holds next, arrow swipes next, then a tap run that fills the
 * fever bar. If the chart is too sparse to supply every phase,
 * beat-grid notes fill the gaps so the lesson always completes.
 */
fun tutorialChart(chart: List<Note>, a: Analysis): List<Note> {
    val start = max(4.0, (chart.firstOrNull()?.t ?: 4.0))
    val picked = ArrayList<Note>()
    var last = start - 1.0
    for (n in chart) {
        if (n.t < start || n.t > start + 60.0) continue
        if (n.t - last < 1.1) continue
        picked.add(Note(n.t, n.lane, 0.0, 0))
        last = n.t
        if (picked.size >= 13) break
    }
    // Sparse chart fallback: lay notes on the song's beat grid.
    if (picked.size < 13) {
        val beat = if (a.bpm in 60.0..190.0) 60.0 / a.bpm else 0.55
        var t = max(start, (picked.lastOrNull()?.t ?: start) + beat * 2)
        var lane = picked.size % 3
        while (picked.size < 13 && t < a.dur - 2.0) {
            picked.add(Note(t, lane % 3, 0.0, 0))
            lane++
            t += beat * 2
        }
    }
    // Lesson shape: 3 taps, 1 hold, 1 swipe — each pauses on
    // the Perfect line and waits for the player — then a free
    // tap run that fills fever. 13 notes, done in under a minute.
    val lanes = intArrayOf(1, 0, 2, 1, 2, 0)
    return picked.mapIndexed { i, n ->
        when (i) {
            3 -> Note(n.t, lanes[i % lanes.size], 1.15, 0)   // hold lesson
            4 -> Note(n.t, lanes[i % lanes.size], 0.0, 3)    // swipe lesson (right)
            else -> Note(n.t, lanes[i % lanes.size], 0.0, 0) // taps + fever run
        }
    }
}

/** Which lesson is live, from notes already resolved. */
fun tutorialStep(g: Game): Int {
    val done = g.notes.count { it.done }
    return when {
        g.shieldArmed -> 4
        done < 3 -> 0
        done < 4 -> 1
        done < 5 -> 2
        else -> 3
    }
}

/** Lesson notes that pause on the Perfect line and wait. */
const val TUTORIAL_LESSONS = 5

private val TUTORIAL_COPY = listOf(
    "TAP" to "Tap the tile",
    "HOLD" to "Press the tile and keep holding",
    "SWIPE" to "Swipe the tile the way it points",
    "FEVER" to "Keep hitting Perfects to fill the fever bar",
    "SHIELD READY" to "The shield absorbs one miss",
)

/** Small prompt over the game. Display only — taps pass through. */
@Composable
fun TutorialPrompt(g: Game, goodJob: Boolean = false) {
    val step = tutorialStep(g)
    val (head, body) = if (goodJob) "GOOD JOB" to ""
        else TUTORIAL_COPY[step]
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 92.dp),
        Alignment.TopCenter) {
        Column(
            Modifier.padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = .58f))
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(head, color = Mat.Gold, fontFamily = Display,
                fontWeight = FontWeight.Medium, fontSize = 17.sp,
                letterSpacing = 3.sp, textAlign = TextAlign.Center)
            if (body.isNotEmpty()) Text(body, color = Mat.Cream, fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 3.dp))
            Row(Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0..4) Box(
                    Modifier.size(if (i == step) 18.dp else 7.dp, 7.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (i <= step) Mat.Gold
                            else Mat.Cream.copy(alpha = .3f)))
            }
        }
    }
}

/** Song-picker dialog for first run and Settings replay. */
@Composable
fun TutorialPickDialog(
    onPick: (TutorialSong) -> Unit,
    onSkip: () -> Unit,
) {
    GameDialog(onDismiss = onSkip) {
        Text("PICK YOUR FIRST SONG", color = Mat.Cream,
            fontFamily = Display, fontWeight = FontWeight.Medium,
            fontSize = 21.sp, letterSpacing = 1.sp)
        Text("We will teach you while it plays.",
            color = Mat.Cream.copy(alpha = .8f), fontSize = 14.sp,
            modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(16.dp))
        for (song in TUTORIAL_SONGS) {
            GameButton("${song.title} · ${song.artist}",
                Modifier.fillMaxWidth(), iconKind = "note") { onPick(song) }
            Spacer(Modifier.height(10.dp))
        }
        GameButton("Skip", Modifier.fillMaxWidth(),
            color = Mat.PanelHi, textColor = Mat.Cream) { onSkip() }
    }
}
