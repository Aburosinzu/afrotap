package com.afrotap.app

import androidx.compose.ui.text.font.FontWeight

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

private val MGold: Color get() = Mat.Rose
private val MCream: Color get() = Mat.Cream
private val MForest = Color(0xFF3A0A17)

private fun meDate(ts: Long) = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(ts))
private fun meTitle(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).first } catch (e: Exception) { song.substringBeforeLast('.') }
private fun meArtist(ctx: Context, song: String): String =
    try { songInfo(ctx, File(songDir(ctx), song)).second } catch (e: Exception) { "" }

/** A gradient banner (R13-1): the former small coloured pill behind the
 *  username is abolished — these gradients now cover the WHOLE profile
 *  header and the home banner, exactly like a set banner. Every gradient
 *  banner is unlocked for everyone; set banners stay the special,
 *  set-completion unlock. One unified equipped selection lives in
 *  AvatarPicker.kt (equippedBanner/setBanner/BannerBackground). */
class GradientBanner(val name: String, val a: Color, val b: Color)

val GRADIENT_BANNERS = listOf(
    GradientBanner("Classic", Color(0xFF3A0A17), Color(0xFF8E1D38)),
    GradientBanner("Gold Standard", Color(0xFF8A5A00), Color(0xFFF2A9BA)),
    GradientBanner("Neon Night", Color(0xFF1B1464), Color(0xFFE35D9A)),
    GradientBanner("Night Owl", Color(0xFF0A1030), Color(0xFF5B6CFF)),
    GradientBanner("Rare Find", Color(0xFF4B1D7A), Color(0xFFB58CFF)),
    GradientBanner("Ice Diamond", Color(0xFF0B3C5D), Color(0xFF7DE3FF)),
)

var showcaseState by mutableStateOf<String?>(null)
fun showcaseOf(sp: SharedPreferences): String {
    if (showcaseState == null) showcaseState = sp.getString("showcase", "") ?: ""
    return showcaseState!!
}
fun setShowcase(sp: SharedPreferences, value: String) {
    showcaseState = value
    sp.edit().putString("showcase", value).apply()
    Backend.syncProfileSnapshotAsync(sp) // friend profile showcase
}

fun parseShowcase(s: String): List<Pair<String, Int>?> {
    val parts = s.split(",")
    return List(3) { i -> parts.getOrNull(i)?.split(":")?.let { p -> if (p.size == 2 && Ach.BY_ID.containsKey(p[0])) p[0] to (p[1].toIntOrNull() ?: 0) else null } }
}

/** The 3 showcase trophy icons as they sit on the identity card header.
 *  Empty slots show a faint trophy. On the YOU header [onTap] opens the
 *  showcase editor directly (V24); elsewhere (Style card, avatar-picker
 *  preview) they stay a plain preview. */
/** Showcase icons from a raw showcase string (friend profile). */
@Composable fun ShowcaseIconsOf(value: String, size: androidx.compose.ui.unit.Dp = 30.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        parseShowcase(value).forEach { slot ->
            val def = slot?.let { Ach.BY_ID[it.first] }
            Box(Modifier.size(size).gameSurface(
                if (def != null && slot != null) Ach.colorOf(def, slot.second) else Color.White.copy(alpha = .12f),
                radius = size / 2), Alignment.Center) {
                ChunkyIcon(def?.icon ?: "trophy",
                    if (def != null) MForest else MCream.copy(alpha = .45f), size * .58f)
            }
        }
    }
}

@Composable fun ShowcaseIcons(sp: SharedPreferences, size: androidx.compose.ui.unit.Dp = 30.dp,
    onTap: (() -> Unit)? = null) {
    Row(if (onTap != null) Modifier.clip(RoundedCornerShape(size / 2))
            .clickable(onClickLabel = "Edit showcase") { onTap() }
        else Modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        parseShowcase(showcaseOf(sp)).forEach { slot ->
            val def = slot?.let { Ach.BY_ID[it.first] }
            Box(Modifier.size(size).gameSurface(
                if (def != null && slot != null) Ach.colorOf(def, slot.second) else Color.White.copy(alpha = .12f),
                radius = size / 2), Alignment.Center) {
                ChunkyIcon(def?.icon ?: "trophy",
                    if (def != null) MForest else MCream.copy(alpha = .45f), size * .58f)
            }
        }
    }
}

internal class MeData(
    val tot: Totals, val identity: Identity, val favSong: Pair<String, Int>?, val favArtist: Pair<String, Int>?,
    val unlocks: List<Unlock>, val best: Map<String, Int>, val timeline: List<Pair<Long, String>>,
    val favGenre: Triple<String, Int, Int>? = null, // canonical, plays, songs
)

internal fun loadMe(ctx: Context, db: HistoryDb, sp: SharedPreferences): MeData {
    db.backfillOnce(sp)
    AchEngine.evaluate(db, System.currentTimeMillis(), sp)
    // V30: plays are identity-merged (aliases summed, best alias
    // represents); resolve a gone representative to the copy
    // still in the library for title/artist/genre reads.
    val library = runCatching { listSongs(ctx) }.getOrDefault(emptyList())
    fun resolve(song: String): String {
        if (library.any { it.name == song }) return song
        return library.firstOrNull { f ->
            val (t, a) = runCatching { songInfo(ctx, f) }.getOrDefault("" to "")
            SongIdentity.key(t, a) == SongIdentity.keyOfFile(song, a)
        }?.name ?: song
    }
    // V35: keep the canonical star total (totalStars over the library,
    // stored as v35_stars) fresh for Wrapped/share surfaces.
    v35CanonicalStars(ctx, sp, library)
    val plays = db.songPlays().map { resolve(it.first) to it.second }
    val favs = sp.getStringSet("fav_songs", emptySet()).orEmpty()
    val pinned = plays.filter { it.first in favs }.maxByOrNull { it.second }
    val favSong = (pinned ?: plays.firstOrNull())?.let { meTitle(ctx, it.first) to it.second }
    val byArtist = HashMap<String, Int>()
    for ((song, n) in plays) { val a = meArtist(ctx, song).trim(); if (a.isNotEmpty()) byArtist[a] = (byArtist[a] ?: 0) + n }
    val unlocks = db.unlocks()
    val best = HashMap<String, Int>()
    for (u in unlocks) if (u.tier > (best[u.id] ?: -1)) best[u.id] = u.tier
    val events = ArrayList<Pair<Long, String>>(db.milestones())
    for (u in unlocks) { val d = Ach.BY_ID[u.id] ?: continue; if (d.single || u.tier >= 2) events.add(u.ts to "Earned ${d.name} (${Ach.labelOf(d, u.tier)})") }
    // V40 favourite genre: plays-weighted over stored genres.
    // Any measured genre can be named; the old >=3 plays / >=2
    // songs gate left the card empty while DNA already knew it.
    val genrePlays = HashMap<String, Int>(); val genreSongs = HashMap<String, Int>()
    for ((song, n) in plays) {
        val g = genreOf(sp, song, meArtist(ctx, song)) ?: continue
        // V41: "Other"/"Unknown" can never be the favourite genre
        if (genreNorm(g.canonical) == "other" || genreNorm(g.canonical) == "unknown") continue
        genrePlays[g.canonical] = (genrePlays[g.canonical] ?: 0) + n
        genreSongs[g.canonical] = (genreSongs[g.canonical] ?: 0) + 1
    }
    // Same fallback identityInput uses: attempt-row genre counts
    // when per-song stored genres are missing (e.g. after restore).
    // Labels re-canonicalise ("african music" -> Afrobeats) and
    // bucket words drop out, so the fallback can't crown Other.
    if (genrePlays.isEmpty()) for ((g, n) in db.genrePlayCounts()) {
        val c = pickGenre(listOf(g), "history")?.canonical ?: continue
        genrePlays[c] = (genrePlays[c] ?: 0) + n
    }
    val favGenre = genrePlays.entries
        .maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }
            .thenBy { genreSongs[it.key] ?: 0 }.thenBy { it.key })
        ?.let { Triple(it.key, it.value, genreSongs[it.key] ?: 0) }
    return MeData(db.totals(), IdentityMath.classify(db.identityInput()), favSong, byArtist.maxByOrNull { it.value }?.toPair(), unlocks, best,
        events.sortedByDescending { it.first }.take(12), favGenre)
}

/**
 * Showcase editor: pick which three earned trophies sit on the identity
 * card / home banner. Home is the Style tail (V22); V24 also opens this
 * same editor inline on YOU when the header trophies are tapped.
 */
@Composable fun ShowcaseEditor(sp: SharedPreferences) {
    val ctx = LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    val d = remember { loadMe(ctx, db, sp) }
    val showcase = showcaseOf(sp)
    var slot by remember { mutableIntStateOf(-1) }

    Section("Showcase", "diamondtrophy")
    val slots = parseShowcase(showcase)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        for (i in 0 until 3) {
            val s = slots[i]
            val def = s?.let { Ach.BY_ID[it.first] }
            val col = if (def != null && s != null) Ach.colorOf(def, s.second) else Color.White.copy(alpha = .12f)
            Column(Modifier.weight(1f).gameSurface(if (slot == i) Mat.PanelHi else Mat.Panel, radius = 16.dp)
                .clickable { slot = if (slot == i) -1 else i }.padding(vertical = 12.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(40.dp).gameSurface(if (def != null) col else Mat.PanelHi, radius = 20.dp), Alignment.Center) { ChunkyIcon(def?.icon ?: "lock", if (def != null) MForest else MCream.copy(alpha = .5f), 22.dp) }
                Text(def?.name ?: "Empty slot", color = MCream, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
                if (def != null && s != null) Text(Ach.labelOf(def, s.second), color = col, fontSize = 10.sp)
            }
        }
    }
    if (slot >= 0) {
        Text("Pick a trophy for slot ${slot + 1}", color = MCream.copy(alpha = .9f), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        if (d.best.isEmpty()) Text("No trophies yet", color = MCream.copy(alpha = .88f), fontSize = 12.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            d.best.entries.sortedByDescending { it.value }.forEach { (id, tier) ->
                val def = Ach.BY_ID[id] ?: return@forEach
                Text("${def.name} · ${Ach.labelOf(def, tier)}", color = MForest, fontSize = 11.sp, maxLines = 1,
                    modifier = Modifier.gameSurface(Ach.colorOf(def, tier), radius = 999.dp).clickable {
                        val arr = parseShowcase(showcase).toMutableList(); arr[slot] = id to tier
                        setShowcase(sp, arr.joinToString(",") { it?.let { p -> "${p.first}:${p.second}" } ?: "" }); slot = -1
                    }.padding(horizontal = 12.dp, vertical = 7.dp))
            }
            Text("Clear slot", color = MCream, fontSize = 11.sp, modifier = Modifier.gameSurface(Mat.PanelHi, radius = 999.dp).clickable {
                val arr = parseShowcase(showcase).toMutableList(); arr[slot] = null
                setShowcase(sp, arr.joinToString(",") { it?.let { p -> "${p.first}:${p.second}" } ?: "" }); slot = -1
            }.padding(horizontal = 12.dp, vertical = 7.dp))
        }
    }
}

/**
 * Journey sections (V22 story order, R20): JourneyHub composes these as
 * Song Cards, Favourites, Music DNA, Your Journey timeline, Records,
 * Trophy Tracks, Wrapped, then the expandable Sets/Titles/Library tail.
 * Split out of the old JourneyMe so the hub can interleave its own
 * sections; visuals and data are unchanged, and [rememberMeData] loads
 * the shared data once for all three.
 */
@Composable internal fun rememberMeData(sp: SharedPreferences): MeData {
    val ctx = LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    return remember { loadMe(ctx, db, sp) }
}

/** Favourites: song / artist / genre cards + pinned favourite chips. */
@Composable internal fun JourneyFavourites(d: MeData, sp: SharedPreferences, files: List<File>) {
    val ctx = LocalContext.current
    // ----- favourites: song / artist / genre, side by side -----
    // R19: cards are labelled Song / Artist / Genre (the section already
    // says Favourites — no repeated "Favourite" on every card), and the
    // row sizes to its tallest card instead of a fixed 150dp that clipped
    // the value text at the bottom. Values wrap fully, ellipsising only
    // past 4 lines, never cut mid-glyph.
    Section("Favourites", "heart")
    val fs = d.favSong; val fa = d.favArtist
    val fg = d.favGenre
    // V35: no IntrinsicSize.Max — NoClipTitle subcomposes to measure,
    // which intrinsic queries cannot do; cards keep their 150dp floor.
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        listOf(
            Triple("heart", "Song", if (fs != null) "${fs.first}  ·  ${fs.second} plays" else "—"),
            Triple("mic", "Artist", if (fa != null) "${fa.first}  ·  ${fa.second} plays" else "—"),
            Triple("cassette", "Genre", if (fg != null)
                "${fg.first}  ·  ${fg.second} plays" +
                    if (fg.third > 0) " · ${fg.third} songs" else ""
                else "—")
        ).forEach { (ic, n, note) ->
            Column(Modifier.weight(1f).heightIn(min = 150.dp)
                .gameSurface(Mat.Panel, radius = 20.dp).padding(14.dp)) {
                Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                    ChunkyIcon(ic, MForest, 26.dp)
                }
                NoClipTitle(n, color = MCream, fontFamily = Display, fontSize = 14.sp,
                    lineHeight = 17.sp, maxLines = 2,
                    modifier = Modifier.padding(top = 8.dp))
                NoClipTitle(note, color = MCream.copy(alpha = .88f), fontSize = 12.sp,
                    lineHeight = 16.sp, maxLines = 5,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
    val favTitles = remember(files.size) {
        val favs = sp.getStringSet("fav_songs", emptySet()).orEmpty()
        files.filter { it.name in favs }.map { meTitle(ctx, it.name) }
    }
    if (favTitles.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 10.dp)
        .horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        favTitles.forEach { title -> GameChip(title, selected = false, iconKind = "heart") {} }
    }

}

/** Music DNA: rhythm personality card + library DNA tags, one section. */
@Composable internal fun JourneyMusicDna(d: MeData, sp: SharedPreferences, files: List<File>) {
    val ctx = LocalContext.current
    Section("Music DNA", "wave")
    // ----- Rhythm personality (V36): deterministic from timing,
    // Music DNA, genre/artist loyalty and play style — the same
    // name Wrapped and share cards show. Shareable from here.
    val t = d.tot
    // V40 subtraction: one hero (the personality), one stat
    // (average accuracy). No story paragraph, no evidence
    // bullets, no plays/time/clears/trophies pile-up.
    GameCard(glow = t.attempts >= 10) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).gameSurface(Mat.Burgundy, radius = 15.dp), Alignment.Center) {
                ChunkyIcon("wave", MCream, 28.dp)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text("RHYTHM PERSONALITY", color = MCream.copy(alpha = .75f),
                    fontFamily = Display, fontSize = 10.sp, letterSpacing = 2.sp)
                NoClipTitle(d.identity.name, color = MGold, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 24.sp, maxLines = 2)
                if (t.attempts >= 10 && d.identity.accuracy > 0.0)
                    Text("${(d.identity.accuracy * 100).toInt()}% average accuracy",
                        color = MCream.copy(alpha = .88f), fontSize = 12.sp, maxLines = 1)
            }
            if (t.attempts >= 10) GameChip("Share", selected = false, iconKind = "share") {
                vSplitShareImage(
                    ctx, "Share rhythm personality",
                    V35ShareSpec(
                        kicker = "Rhythm personality",
                        headline = d.identity.name,
                        heroValue = if (d.identity.accuracy > 0.0)
                            "${(d.identity.accuracy * 100).toInt()}%" else "",
                        heroLabel = "average accuracy",
                        avatarHero = true,
                        personality = d.identity.name,
                    ),
                    extraText = "My AfroTap rhythm personality: ${d.identity.name}.",
                )
            }
        }
    }

    // ----- Music DNA tags across the library -----
    Spacer(Modifier.height(10.dp))
    val tagCounts = remember(files.size) {
        files.flatMap { dnaOf(sp, it.name) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.take(8)
    }
    if (tagCounts.isEmpty()) Entry("wave", "No DNA yet")
    else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        tagCounts.forEach { (tag, n) -> GameChip("$tag · $n", selected = true) {} }
    }

}

/** Your Journey timeline: milestones, shown in place (not buried). */
@Composable internal fun JourneyTimeline(d: MeData) {
    if (d.timeline.isEmpty()) return
    Section("Your journey", "route")
    CardCarousel(d.timeline, height = 104.dp, sidePadding = 44.dp) { (ts, text), centre ->
        GameCard(Modifier.fillMaxWidth(), glow = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) {
                    ChunkyIcon("pin", MForest, 26.dp)
                }
                Column(Modifier.padding(start = 12.dp)) {
                    NoClipTitle(text, color = MCream, fontFamily = Display, fontSize = 14.sp, maxLines = 3)
                    Text(meDate(ts), color = MCream.copy(alpha = .88f), fontSize = 12.sp)
                }
            }
        }
    }
}

/** The three JourneyMe sections in story order, for any caller that
 *  wants them together; JourneyHub interleaves them itself. */
@Composable fun JourneyMe(sp: SharedPreferences, files: List<File>) {
    val d = rememberMeData(sp)
    JourneyFavourites(d, sp, files)
    JourneyMusicDna(d, sp, files)
    JourneyTimeline(d)
}

/** Song-card stage, shared by Profile's cards and the popup below.
 *  0 Undiscovered, 1 Heard, 2 Cleared, then the medal ladder:
 *  3 Gold, 4 Platinum, 5 Diamond, 6 Diamond Perfect (StatMath.medalOf). */
fun cardStage(r: LibRow): Int = when {
    r.plays == 0 -> 0
    !r.cleared -> 1
    else -> 2 + StatMath.medalOf(r.bestPct)
}
val STAGE_LABEL = listOf("Undiscovered", "Heard", "Cleared", "Gold", "Platinum", "Diamond", "Diamond Perfect")
val STAGE_COLOR: List<Color> get() =
    listOf(Color(0xFF6B7280), Mat.Cream, Mat.Rose) + MEDAL_COLORS.drop(1)

/** Song-card popup (item 5): your stats on this song + facts from its own metadata. Tap never plays. */
@Composable fun SongCardPopup(sp: SharedPreferences, f: File, r: LibRow, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val stage = cardStage(r); val col = STAGE_COLOR[stage]
    val thumb = remember(f.name) { loadThumb(ctx, f.name) }
    val (title, artist) = remember(f.name) { songInfo(ctx, f) }
    val badges = sp.getStringSet("bdg_${f.name}", emptySet()).orEmpty()
    val dna = dnaOf(sp, f.name)
    val bpm = sp.getFloat("bpm_${f.name}", 0f)
    val secs = remember(f.name) {
        runCatching { val r = android.media.MediaMetadataRetriever(); r.setDataSource(f.absolutePath)
            val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            r.release(); d / 1000f }.getOrDefault(0f)
    }
    // R2-6: GameDialog is opaque now (black .72 scrim + solid deep-plum panel),
    // so the profile behind this popup no longer bleeds through it.
    GameDialog(onDismiss = onDismiss, blurArt = thumb) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp), Alignment.Center) {
                // V35 clean ripple frame around the cover (no zigzag)
                RippleRings(Modifier.size(84.dp), col)
                Box(Modifier.size(72.dp).gameSurface(Color(0xFF160A10), radius = 36.dp), Alignment.Center) {
                    if (thumb != null) Image(thumb, null, Modifier.size(66.dp).clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    else ChunkyIcon("disc", col, 44.dp)
                }
            }
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                NoClipTitle(title, color = MCream, fontFamily = Display, fontSize = 19.sp, maxLines = 3)
                NoClipTitle(artist, color = MCream.copy(alpha = .92f), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, fontSize = 13.sp, maxLines = 2)
                Spacer(Modifier.padding(top = 5.dp))
                GameSticker(STAGE_LABEL[stage] + if (stage >= 3) " medal" else " card", color = col, textColor = MForest, tilt = -3f)
            }
        }
        Spacer(Modifier.padding(top = 14.dp))
        val facts = ArrayList<Triple<String, String, String>>()
        facts += Triple("play", "Plays", "${r.plays}")
        facts += Triple("target", "Best accuracy", if (r.bestPct > 0) "%.1f%%".format(r.bestPct * 100) else "—")
        facts += Triple("check", "Cleared", if (r.cleared) "Yes" else "Not yet")
        if (StatMath.medalOf(r.bestPct) > 0) facts += Triple("ribbonmedal", "Best medal", StatMath.medalName(StatMath.medalOf(r.bestPct)))
        if (r.fullCombo) facts += Triple("star", "Perfect Run", "Earned")
        if (r.extreme) facts += Triple("flame", "Top-tier clear", "Earned")
        if (bpm > 0) facts += Triple("gauge", "Tempo", "${bpm.toInt()} BPM")
        if (secs > 0) facts += Triple("clock", "Length", "%d:%02d".format(secs.toInt() / 60, secs.toInt() % 60))
        if (r.lastTs > 0) facts += Triple("calendar", "Last played",
            java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(r.lastTs)))
        facts.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
                pair.forEach { (ic, n, v) ->
                    Row(Modifier.weight(1f).gameSurface(Mat.PanelHi, radius = 14.dp)
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ChunkyIcon(ic, Mat.Rose, 20.dp)
                        Column(Modifier.padding(start = 8.dp)) {
                            NoClipTitle(v, color = MCream, fontFamily = Display, fontSize = 13.sp, maxLines = 2)
                            NoClipTitle(n, color = MCream.copy(alpha = .85f), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, fontSize = 10.sp, maxLines = 2)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        // V15 single difficulty: the song's tier badge with its one
        // stars/score — no per-difficulty list, in either engine.
        val tier = storedNaturalTier(sp, f.name)
        val best = songBest(sp, f.name)
        Row(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 14.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically) {
            GameChip(if (tier in 0..2) TIER_NAMES[tier] else "···", selected = true) {}
            Stars(best?.first ?: 0, 14.sp)
            Text(best?.second?.let { "%,d".format(it) } ?: "Not played yet",
                color = MCream, fontFamily = Display, fontSize = 13.sp, maxLines = 1)
        }
        if (badges.isNotEmpty()) {
            Spacer(Modifier.padding(top = 12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                badges.forEach { b -> GameChip(b, selected = true) {} }
            }
        }
        // V17 genre above Music DNA (embedded tag / MusicBrainz / Wikipedia)
        GenreRow(sp, f, title, artist)
        // Music DNA: tempo / energy / vocal tags from the song's own analysis
        Spacer(Modifier.padding(top = 14.dp))
        Text("MUSIC DNA", color = MCream.copy(alpha = .92f), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, fontSize = 11.sp, letterSpacing = 1.sp)
        Spacer(Modifier.padding(top = 6.dp))
        if (dna.isEmpty()) Text("No DNA yet", color = MCream.copy(alpha = .88f), fontSize = 12.sp)
        else Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            dna.forEach { tag -> GameChip(tag, selected = true) {} }
        }
        Spacer(Modifier.padding(top = 14.dp))
        // V35: artist bio carousel (lead + featured, strict-hide
        // uncertain) replaces the old song-fact card; same hook.
        V13SongFactCard(sp, f.name, title, artist, secs.toDouble())
        Spacer(Modifier.padding(top = 14.dp))
        GameButton("Close", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = MCream) { onDismiss() }
    }
}

// R10-5: dead SongCards/LibraryStats (and private SongCard/StatBar) removed;
// superseded by the carousel versions in Profile.kt. No callers.
