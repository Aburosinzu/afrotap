package com.afrotap.app

import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.unit.IntOffset
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs

/**
 * Library chips (V15, single difficulty): plain sorts first, then collection
 * filters, then the user's playlists. There are no difficulty chips — a song
 * has one difficulty (its tier badge on the row), so sorting/filtering by a
 * chosen difficulty no longer exists. Stored "group" indices from the old
 * layout (which had three difficulty chips after Artist) are migrated once
 * in MainActivity ("group_mig15"); everything downstream derives playlist
 * indices from LIB_SORTS.size + LIB_GROUPS.size, so shifts stay consistent.
 * Music DNA auto-playlists (Chill / High Energy / Vocal) sit after Recent.
 */
val LIB_SORTS = listOf("A-Z", "Artist", "Most played", "Newest")
val LIB_GROUPS = listOf("Favourites", "Recent", "Chill", "High Energy", "Vocal")
const val NEW_LIST_LABEL = "+ Playlist"

/** What the play history says about each song (plays, last played, best accuracy, ...). */
class LibraryIndex(private val rows: Map<String, LibRow>, private val sp: SharedPreferences) {
    private val none = LibRow(0, 0L, false, 0.0, false, false)
    fun of(name: String): LibRow {
        val r = rows[name] ?: none
        val p = runCatching { sp.getInt("plays_$name", 0) }.getOrDefault(0)
        // V30: the stored best (incl. a ghost score reattached
        // after re-download, which has no local attempt row yet)
        // counts for accuracy / cleared / medal stage, so cards
        // and Featured never call a restored song unplayed.
        val pct = maxOf(r.bestPct, bestPctOf(sp, name))
        val plays = maxOf(p, r.plays, if (pct > 0) 1 else 0)
        return LibRow(plays, r.lastTs, r.cleared || pct > 0, pct,
            r.fullCombo || pct >= 1.0, r.extreme)
    }

    companion object {
        fun load(ctx: Context, sp: SharedPreferences): LibraryIndex {
            // V30: a saved song already back in the library gets
            // its server score reattached here too (covers the
            // exact-duplicate import path, which skips the merge).
            runCatching { reattachGhostScores(ctx, sp) }
            return LibraryIndex(runCatching { HistoryDb.get(ctx).libraryRows() }.getOrDefault(emptyMap()), sp)
        }
    }
}

/** Music DNA tags saved for one song (empty until the song has been analysed/played once). */
fun dnaOf(sp: SharedPreferences, name: String): List<String> =
    (runCatching { sp.getString("dna_$name", "") }.getOrNull() ?: "")
        .split(",").map { it.trim() }.filter { it.isNotEmpty() }

/** Persist a song's Music DNA tags from its analysis (see dnaTags in Analyzer.kt). */
fun saveDna(sp: SharedPreferences, name: String, a: Analysis) {
    sp.edit().putString("dna_$name", dnaTags(a).joinToString(",")).apply()
}

/** Favourites and playlists, saved in SharedPreferences. Reading them in a composable recomposes it when they change. */
class LibraryState(private val sp: SharedPreferences) {
    // V24: corrupt saved entries read as empty, never crash the song list
    var favs by mutableStateOf(
        runCatching { sp.getStringSet("fav_songs", emptySet()) }.getOrNull().orEmpty().toSet())
        private set
    var names by mutableStateOf(
        (runCatching { sp.getString("pl_names", "") }.getOrNull() ?: "")
            .split(SEP).filter { it.isNotEmpty() }.distinct())
        private set
    private var lists by mutableStateOf(names.associateWith {
        runCatching { sp.getStringSet("pl_$it", emptySet()) }.getOrNull().orEmpty().toSet()
    })

    /** Re-read prefs after an outside merge (V25 dedupe sweep). */
    fun refresh() {
        favs = runCatching { sp.getStringSet("fav_songs", emptySet()) }
            .getOrNull().orEmpty().toSet()
        names = (runCatching { sp.getString("pl_names", "") }.getOrNull() ?: "")
            .split(SEP).filter { it.isNotEmpty() }.distinct()
        lists = names.associateWith {
            runCatching { sp.getStringSet("pl_$it", emptySet()) }
                .getOrNull().orEmpty().toSet()
        }
    }

    fun isFav(song: String) = song in favs
    fun toggleFav(song: String) {
        favs = if (song in favs) favs - song else favs + song
        sp.edit().putStringSet("fav_songs", favs).apply()
    }

    fun songsOf(list: String): Set<String> = lists[list] ?: emptySet()

    /** Returns the created name, or null if it was empty, taken, or a built-in group name. */
    fun create(raw: String): String? {
        val n = raw.trim().take(24).replace(SEP, "")
        if (n.isEmpty() || n in names || n in LIB_GROUPS || n == NEW_LIST_LABEL) return null
        names = names + n
        lists = lists + (n to emptySet<String>())
        sp.edit().putString("pl_names", names.joinToString(SEP)).apply()
        return n
    }

    fun toggle(list: String, song: String) {
        val cur = lists[list] ?: emptySet()
        val next = if (song in cur) cur - song else cur + song
        lists = lists + (list to next)
        sp.edit().putStringSet("pl_$list", next).apply()
    }

    fun delete(list: String) {
        names = names - list
        lists = lists - list
        sp.edit().putString("pl_names", names.joinToString(SEP)).remove("pl_$list").apply()
    }

    /** Rename in place (same position, songs kept); prefs migrate from pl_<old> to pl_<new>.
     *  Returns the new name, or null if the old list is gone or the name is empty/taken/built-in. */
    fun rename(old: String, raw: String): String? {
        val n = raw.trim().take(24).replace(SEP, "")
        if (old !in names || n.isEmpty() || n in LIB_GROUPS || n == NEW_LIST_LABEL) return null
        if (n == old) return n
        if (n in names) return null
        val songs = lists[old] ?: runCatching { sp.getStringSet("pl_$old", emptySet()) }.getOrNull().orEmpty().toSet()
        names = names.map { if (it == old) n else it }
        lists = lists - old + (n to songs)
        sp.edit().putString("pl_names", names.joinToString(SEP))
            .putStringSet("pl_$n", songs).remove("pl_$old").apply()
        return n
    }

    private companion object { const val SEP = "\u001F" }
}

/**
 * Groups 0..3 are the plain sorts (LIB_SORTS); 4+ are the collections and
 * playlists. Artist sort keeps its artist section headers; every other
 * group is one flat list. Query filtering applies to all groups.
 */
fun arrangeLib(
    files: List<File>, sp: SharedPreferences, query: String, group: Int, idx: LibraryIndex, lib: LibraryState, info: (File) -> Pair<String, String>,
    genreChips: List<String> = emptyList(),
): List<Pair<String, File>> {
    val q = query.trim()
    val base = files.map { it to info(it) }.filter { q.isEmpty() || it.second.first.contains(q, true) || it.second.second.contains(q, true) }
    fun title(p: Pair<File, Pair<String, String>>) = p.second.first.lowercase()
    // V30: aliases of one song are one row in Recent / Most
    // played — best-scoring copy stays; All Songs (A-Z) still
    // shows every file so a duplicate can be deleted.
    fun dedupeAliases(
        rows: List<Pair<File, Pair<String, String>>>,
    ): List<Pair<File, Pair<String, String>>> =
        rows.groupBy { SongIdentity.key(it.second.first, it.second.second) }
            .values.map { aliases ->
                aliases.maxWithOrNull(
                    compareBy<Pair<File, Pair<String, String>>> {
                        bestPctOf(sp, it.first.name)
                    }.thenBy { idx.of(it.first.name).lastTs }
                        .thenBy { idx.of(it.first.name).plays })!!
            }
    if (group < LIB_SORTS.size) {
        val sorted = when (group) {
            1 -> base.sortedWith(compareBy({ it.second.second.lowercase() }, { title(it) }))
            2 -> dedupeAliases(base).sortedWith(compareByDescending<Pair<File, Pair<String, String>>> { idx.of(it.first.name).plays }.thenBy { title(it) })
            3 -> base.sortedWith(compareByDescending<Pair<File, Pair<String, String>>> { it.first.lastModified() }.thenBy { title(it) })
            else -> base.sortedBy { title(it) }
        }
        return sorted.map { (if (group == 1) it.second.second else "") to it.first }
    }
    val g = group - LIB_SORTS.size
    val picked = when {
        g == 0 -> base.filter { lib.isFav(it.first.name) }.sortedBy { title(it) }
        // V30 Recent: aliases of one song are one row — the copy
        // with the best score stays (then most recent, then most
        // plays); All Songs still shows every file for delete.
        g == 1 -> dedupeAliases(
            base.filter { idx.of(it.first.name).lastTs > 0L })
            .sortedByDescending { idx.of(it.first.name).lastTs }
        // Music DNA auto-playlists: group label is the exact DNA tag to match
        g in 2 until LIB_GROUPS.size ->
            base.filter { LIB_GROUPS[g] in dnaOf(sp, it.first.name) }.sortedBy { title(it) }
        // V17 genre playlists: canonical genre chips after the DNA groups
        g in LIB_GROUPS.size until LIB_GROUPS.size + genreChips.size ->
            base.filter { genreOf(sp, it.first.name, it.second.second)?.canonical ==
                genreChips[g - LIB_GROUPS.size] }.sortedBy { title(it) }
        else -> {
            val list = lib.names.getOrNull(g - LIB_GROUPS.size - genreChips.size)
            if (list == null) emptyList<Pair<File, Pair<String, String>>>() else base.filter { it.first.name in lib.songsOf(list) }.sortedBy { title(it) }
        }
    }
    return picked.map { "" to it.first }
}

/**
 * Search field + chip row for the Songs screen: LIB_SORTS, then [extra]
 * (collections, playlists, "+ Playlist"). Replaces the old SearchBar, whose
 * chip list carried the three difficulty sorts (V15 single difficulty).
 */
@Composable fun LibrarySearchBar(query: String, group: Int, onQuery: (String) -> Unit, onGroup: (Int) -> Unit, extra: List<String> = emptyList()) {
    Column(Modifier.padding(bottom = 10.dp)) {
        Box(Modifier.fillMaxWidth().gameSurface(Color(0xFF160A10), radius = 16.dp).padding(14.dp)) {
            if (query.isEmpty()) Text("Search song or artist", color = Mat.Cream.copy(alpha = .75f), fontSize = 15.sp)
            androidx.compose.foundation.text.BasicTextField(query, onQuery, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Mat.Cream, fontSize = 15.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White))
        }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
            (LIB_SORTS + extra).forEachIndexed { i, n -> Box(Modifier.padding(end = 8.dp)) { GameChip(n, selected = i == group) { onGroup(i) } } }
        }
    }
}

/**
 * Game-style dialog shell (items 11/12 — no web dialogs).
 * R4-3: with [blurArt] the song's own cover, heavily blurred, covers the WHOLE
 * screen edge to edge and the panel is frosted glass over that blur — no
 * burgundy opaque slab. The dialog window is forced to MATCH_PARENT (before,
 * it wrapped content height, so the blur showed as a band with plum above and
 * below). Without art: black scrim + solid deep-plum panel (R2-6), so nothing
 * behind bleeds through. Tap outside the panel to dismiss.
 */
@Composable fun GameDialog(onDismiss: () -> Unit, blurArt: androidx.compose.ui.graphics.ImageBitmap? = null,
    blurBackdrop: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val frosted = blurArt != null || blurBackdrop != null
    // R5-3: pre-blurred (24px downscale) once, not a live 72dp blur
    val preBlurred = remember(blurArt) { blurredOf(blurArt) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.apply {
                setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT)
                setDimAmount(0f)
                setBackgroundDrawableResource(android.R.color.transparent)
                decorView.setPadding(0, 0, 0, 0)
                decorView.fitsSystemWindows = false
                addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                // R5-1: status/nav bars transparent so the blur runs edge to
                // edge behind them — no burgundy strip at the top
                addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                statusBarColor = android.graphics.Color.TRANSPARENT
                navigationBarColor = android.graphics.Color.TRANSPARENT
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
                // R6-1: dialog is its own window — hide system bars like MainActivity
                // immersive, else the burgundy status-bar strip survives over the blur.
                androidx.core.view.WindowInsetsControllerCompat(this, decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                    hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            if (blurBackdrop != null) {
                blurBackdrop()
                // V28 light: cream veil over the blur so plum text reads.
                Box(Modifier.fillMaxSize().background(
                    if (Mat.light) Color.Black.copy(alpha = .45f)
                    else Color.Black.copy(alpha = .34f)))
            } else if (preBlurred != null) {
                // pre-blurred art scaled past the edges, no light rim, no live blur
                androidx.compose.foundation.Image(preBlurred, null,
                    Modifier.fillMaxSize().graphicsLayer { scaleX = 1.25f; scaleY = 1.25f },
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(
                    if (Mat.light) Color.Black.copy(alpha = .45f)
                    else Color.Black.copy(alpha = .34f)))
            } else {
                Box(Modifier.fillMaxSize().background(
                    if (Mat.light) Color(0xFF3A0A17).copy(alpha = .38f)
                    else Color.Black.copy(alpha = .72f)))
            }
            Box(
                Modifier.fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                Column(
                    Modifier.widthIn(max = 520.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        // R4-3: frosted glass over the blur, not a burgundy slab;
                        // a light white tint + hairline, contrast from the veil
                        .background(when {
                            Mat.light && frosted -> lerp(Mat.Bright, Color.Black, .42f).copy(alpha = .92f)
                            Mat.light -> lerp(Mat.Bright, Color.Black, .42f)
                            frosted -> Color.White.copy(alpha = .10f)
                            else -> Color(0xFF241019)
                        })
                        .border(1.dp, Mat.Cream.copy(alpha = if (frosted) .30f else .20f), RoundedCornerShape(26.dp))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .padding(20.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * V41 song title/artist line: one line, never clipped. Short
 * text sits still (centred when [center]); text wider than its
 * slot scrolls horizontally (basicMarquee only animates on
 * overflow), pauses, then loops. Used by the song list rows,
 * saved-song rows and Discover cards.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable fun SongMarqueeText(
    text: String, color: Color, fontSize: androidx.compose.ui.unit.TextUnit,
    fontWeight: FontWeight? = null, fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
    lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    center: Boolean = false, modifier: Modifier = Modifier,
) {
    Text(text, color = color, fontSize = fontSize, fontWeight = fontWeight,
        fontFamily = fontFamily, lineHeight = lineHeight, maxLines = 1,
        softWrap = false,
        textAlign = if (center) androidx.compose.ui.text.style.TextAlign.Center else null,
        modifier = modifier.fillMaxWidth().basicMarquee(
            iterations = Int.MAX_VALUE, velocity = 28.dp,
            initialDelayMillis = 900, repeatDelayMillis = 1500))
}

/** Chunky drawn heart (favourite) and "+" (add to playlist) pieces for one song row (item 9). */
@Composable fun LibraryRowActions(lib: LibraryState, name: String, size: androidx.compose.ui.unit.Dp = 40.dp, onNewList: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    val fav = lib.isFav(name)
    GameIconButton("heart", color = if (fav) Color(0xFFFF6B8A) else Mat.PanelHi,
        iconColor = if (fav) Color(0xFF7A1030) else Mat.Cream.copy(alpha = .82f), size = size) { if (!fav) Sfx.play("star", .5f); lib.toggleFav(name) }
    Box(Modifier.padding(start = 6.dp)) {
        GameIconButton("plus", size = size) { open = true }
    }
    if (open) GameDialog(onDismiss = { open = false }) {
        Text("ADD TO PLAYLIST", color = Mat.Cream, fontFamily = Display, fontSize = 17.sp, letterSpacing = 1.sp)
        Spacer(Modifier.padding(top = 6.dp))
        if (lib.names.isEmpty()) Text("No playlists yet", color = Mat.Cream.copy(alpha = .9f), fontSize = 13.sp)
        lib.names.forEach { n ->
            val inside = name in lib.songsOf(n)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .gameSurface(if (inside) Mat.Rose else Mat.PanelHi, radius = 14.dp)
                .clickable { Sfx.play("toggle", .45f); lib.toggle(n, name) }.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                ChunkyIcon(if (inside) "check" else "note", if (inside) Mat.Plum else Mat.Rose, 20.dp)
                Text(n, color = if (inside) Mat.Plum else Mat.Cream, fontFamily = Display, fontSize = 14.sp,
                    modifier = Modifier.padding(start = 10.dp).weight(1f), maxLines = 2)
                // rename / delete this playlist (no pencil in the icon pack — gear = manage)
                Box(Modifier.size(34.dp)
                    .gameSurface(if (inside) Mat.Plum.copy(alpha = .18f) else Mat.Panel, radius = 11.dp)
                    .clickable { editing = n }, androidx.compose.ui.Alignment.Center) {
                    ChunkyIcon("gear", if (inside) Mat.Plum else Mat.Cream.copy(alpha = .75f), 18.dp)
                }
            }
        }
        Spacer(Modifier.padding(top = 8.dp))
        GameButton("New playlist", Modifier.fillMaxWidth(), iconKind = "plus") { open = false; onNewList() }
        Spacer(Modifier.padding(top = 8.dp))
        GameButton("Done", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { open = false }
    }
    editing?.let { cur ->
        var t by remember(cur) { mutableStateOf(cur) }
        var confirm by remember(cur) { mutableStateOf(false) }
        GameDialog(onDismiss = { editing = null }) {
            if (!confirm) {
                Text("EDIT PLAYLIST", color = Mat.Cream, fontFamily = Display, fontSize = 17.sp, letterSpacing = 1.sp)
                Spacer(Modifier.padding(top = 12.dp))
                androidx.compose.foundation.text.BasicTextField(
                    t, { t = it.take(24) }, singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = Mat.Cream, fontSize = 16.sp, fontFamily = Display),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Mat.Rose),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().gameSurface(Color(0xFF160A10), radius = 14.dp)
                            .padding(horizontal = 14.dp, vertical = 13.dp)) {
                            if (t.isEmpty()) Text("Playlist name", color = if (Mat.light) Mat.Muted else Mat.Cream.copy(alpha = .4f), fontSize = 16.sp)
                            inner()
                        }
                    },
                )
                val taken = t.trim() != cur && (t.trim() in lib.names || t.trim() in LIB_GROUPS)
                if (taken) Text("That name is taken.", color = Mat.Rose, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.padding(top = 14.dp))
                GameButton("Rename", Modifier.fillMaxWidth(), enabled = t.isNotBlank() && !taken) {
                    lib.rename(cur, t); editing = null
                }
                Spacer(Modifier.padding(top = 8.dp))
                GameButton("Delete playlist", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    textColor = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A), iconKind = "x") { confirm = true }
                Spacer(Modifier.padding(top = 8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { editing = null }
            } else {
                Text("DELETE PLAYLIST?", color = Mat.Cream, fontFamily = Display, fontSize = 17.sp, letterSpacing = 1.sp)
                Spacer(Modifier.padding(top = 6.dp))
                Text("\u201C$cur\u201D — songs stay in your library.", color = Mat.Cream.copy(alpha = .8f), fontSize = 14.sp)
                Spacer(Modifier.padding(top = 16.dp))
                GameButton("Delete", Modifier.fillMaxWidth(), iconKind = "x") { lib.delete(cur); editing = null }
                Spacer(Modifier.padding(top = 8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { confirm = false }
            }
        }
    }
}

@Composable fun NewListDialog(onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf("") }
    GameDialog(onDismiss = onDismiss) {
        Text("NEW PLAYLIST", color = Mat.Cream, fontFamily = Display, fontSize = 19.sp, letterSpacing = 1.sp)
        Spacer(Modifier.padding(top = 12.dp))
        androidx.compose.foundation.text.BasicTextField(
            t, { t = it.take(24) }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Mat.Cream, fontSize = 16.sp, fontFamily = Display),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Mat.Rose),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().gameSurface(Color(0xFF160A10), radius = 14.dp)
                    .padding(horizontal = 14.dp, vertical = 13.dp)) {
                    if (t.isEmpty()) Text("Playlist name", color = if (Mat.light) Mat.Muted else Mat.Cream.copy(alpha = .4f), fontSize = 16.sp)
                    inner()
                }
            },
        )
        Spacer(Modifier.padding(top = 14.dp))
        GameButton("Create", Modifier.fillMaxWidth(), enabled = t.isNotBlank(), iconKind = "plus") { onCreate(t.trim()) }
        Spacer(Modifier.padding(top = 8.dp))
        GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { onDismiss() }
    }
}

/**
 * One Discover deck card (V27): either an owned library file
 * (lands -> Play) or an online recommendation the player does
 * not own yet (lands -> Download, which opens the Find Songs
 * exact-size confirm — nothing downloads from Discover itself).
 */
private class DiscoverEntry(
    val file: File?,
    val online: DiscoverOnlinePick?,
)

/**
 * Discover (item 11 + V27 both sides): album-cover carousel.
 * The deck mixes unplayed library songs ([pool], built by the
 * caller — no played-song fallback) with online DNA
 * recommendations (discoverOnlinePicks: your artists / sound /
 * favourites + Popular, text + small covers only). Owned lands
 * -> button reads just "Play"; online lands -> just "Download"
 * and [onDownload] opens Find Songs at the size confirm. No
 * autoplay either way. Offline (or the online side times out):
 * library-only deck with a plain "Offline" note; zero unplayed
 * + offline is a plain state, never a dead spin. Few/no unplayed
 * still spins the online picks.
 *
 * The online side loads async while the owned deck shows under a
 * plain "Loading…" note (controls locked, Close still works);
 * when it arrives the deck is rebuilt mixed and only then rolls
 * — one casino roll, never an owned roll yanked away mid-spin.
 * Deck cap 12, both sides kept when both exist (6+6, online
 * filling up to 8 when unplayed are few).
 *
 * R4-4: the spin is a CUSTOM offset animation, not pager animateScroll (which
 * crawled linearly — covers must streak past). [posF] is a continuous position
 * in cover units; a spin animates it forward by 2+ laps (>=16 covers) over
 * ~3s with ease-out-quartic. Speed math: easeOutQuart f(t)=1-(1-t)^4 has
 * f'(0)=4, so initial velocity = 4 * steps / duration. Worst case (2-song
 * deck, steps=16): 4*16/3.0 = ~21 covers/sec at the start, decaying smoothly
 * to 0 at the pick — casino roll, slowing little by little. The blurred
 * backdrop follows the nearest passing cover, so its colours streak too.
 * Dragging still works when not spinning; controls lock while it rolls.
 * R3-1: pressing Discover itself rolls. R4-3b: full-screen blurred cover +
 * frosted panel via GameDialog.
 */
@Composable fun DiscoveryDialog(
    pool: List<File>, sp: SharedPreferences,
    info: (File) -> Pair<String, String>,
    onPlay: (File) -> Unit,
    onDownload: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // V28: owned side obeys the shared diversity rules — one per
    // artist, recently shown rotated out — instead of a plain
    // shuffle that kept landing on the same two artists.
    val owned = remember(pool) {
        val tagged = pool.map { f -> Triple(f, info(f).first, info(f).second) }
        diversePicks(sp, tagged, limit = 12,
            key = { RecRotation.songKey(it.second, it.third) },
            artist = { it.third }, weight = { 1.0 }).map { it.first }
    }
    var markedShown by remember(pool) { mutableStateOf(false) }
    // Deck starts as the owned side; rebuilt mixed when the
    // online side lands (see LaunchedEffect below).
    var entries by remember(pool) {
        mutableStateOf(owned.take(12).map { DiscoverEntry(it, null) })
    }
    val n = entries.size
    // Online side: settled = answered (picks, empty, or offline);
    // offline = every online call failed / timed out.
    var onlineSettled by remember(pool) { mutableStateOf(false) }
    var offline by remember(pool) { mutableStateOf(false) }
    var rolled by remember(pool) { mutableStateOf(false) }
    // R5-3: posF is plain float state read ONLY inside graphicsLayer lambdas
    // (and derivedStateOf for the page), so a spin frame recomposes nothing —
    // cards and backdrop move by layer transform/alpha alone. Before, pos.value
    // was read in the body: whole dialog recomposed per frame, info() re-read
    // per card per frame, and GameDialog re-ran a full-screen 72dp blur every
    // time the nearest cover changed. That was the stutter.
    var posF by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    var spinning by remember { mutableStateOf(false) }
    var spinJob by remember { mutableStateOf<Job?>(null) }
    val page by remember(n) { derivedStateOf { if (n == 0) 0 else ((posF.roundToInt() % n) + n) % n } }
    // Controls lock while the online side is still loading (the
    // deck is about to be rebuilt) and while it rolls. Close
    // stays live during loading so the player can bail out.
    val locked = spinning || !onlineSettled
    // covers + titles pre-decoded/read off the main thread before the roll;
    // online picks arrive with title/artist/cover already in hand
    var thumbs by remember(entries) {
        mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap?>>(
            entries.map { it.online?.cover })
    }
    var blurs by remember(entries) {
        mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap?>>(List(n) { null })
    }
    var infos by remember(entries) {
        mutableStateOf(entries.map {
            it.online?.let { pick -> pick.title to pick.artist } ?: ("" to "")
        })
    }
    var ready by remember(entries) { mutableStateOf(false) }
    LaunchedEffect(entries) {
        val snap = entries
        val (t, inf) = withContext(Dispatchers.IO) {
            snap.map { e ->
                e.online?.cover ?: e.online?.let { fallbackCoverBitmap(ctx, it.title, it.artist, 256).asImageBitmap() }
                    ?: e.file?.let { loadThumb(ctx, it.name) }
            } to snap.map { e ->
                e.online?.let { it.title to it.artist }
                    ?: e.file?.let { info(it) } ?: ("" to "")
            }
        }
        // Deck may have been rebuilt while decoding; a stale
        // result must never overwrite the new deck's lists.
        if (entries === snap) {
            thumbs = t; blurs = t.map { blurredOf(it) }; infos = inf
            ready = true
        }
    }
    // V27: load the online side once, rebuild the deck mixed,
    // then the roll effect below fires. A slow network must not
    // hold the deck hostage: past the cap it counts as offline
    // and the owned deck rolls as-is.
    LaunchedEffect(pool) {
        // Loader runs as a sibling async: cancelling the await
        // caps the wait at 12s even though the blocking HTTP
        // calls inside cannot be interrupted mid-flight (their
        // result is simply discarded).
        val deferred = scope.async { discoverOnlinePicks(ctx, sp) }
        val picks = withTimeoutOrNull(12_000) { deferred.await() }
        if (picks == null) deferred.cancel()
        when {
            picks == null -> offline = true
            picks.isNotEmpty() -> {
                // One per artist across BOTH sides of the deck.
                val ownedArtists = owned.map {
                    RecRotation.artistKey(info(it).second)
                }.toSet()
                val freshPicks = picks.filter {
                    RecRotation.artistKey(it.artist) !in ownedArtists
                }
                var onlineTake = minOf(freshPicks.size, 6)
                val ownedTake = minOf(owned.size, 12 - onlineTake)
                onlineTake = minOf(freshPicks.size, 12 - ownedTake)
                entries = (owned.take(ownedTake).map { DiscoverEntry(it, null) } +
                    freshPicks.take(onlineTake)
                        .map { DiscoverEntry(null, it) }).shuffled()
                posF = 0f
            }
        }
        onlineSettled = true
    }
    // Persist what this deck showed so the next Discover / Find
    // Songs rotates away from it (shared RecRotation store).
    LaunchedEffect(onlineSettled, entries) {
        if (onlineSettled && !markedShown && entries.isNotEmpty()) {
            markedShown = true
            val keys = withContext(Dispatchers.IO) {
                entries.map { e ->
                    e.online?.let { RecRotation.songKey(it.title, it.artist) }
                        ?: e.file?.let {
                            val (t, a) = info(it)
                            RecRotation.songKey(t, a)
                        }.orEmpty()
                }
            }
            RecRotation.markShown(sp, keys)
        }
    }
    fun roll() {
        if (spinning || n < 2) return
        spinning = true
        spinJob = scope.launch {
            try {
                val cur = posF.roundToInt()
                val curPage = ((cur % n) + n) % n
                val target = entries.indices.filter { it != curPage }.random()
                val forward = (target - curPage + n) % n
                var steps = n * 2 + forward
                while (steps < 16) steps += n
                var lastTick = floor(posF).toInt()
                animate(posF, cur + steps.toFloat(), animationSpec = tween(durationMillis = 3000,
                    easing = Easing { t -> 1f - (1f - t) * (1f - t) * (1f - t) * (1f - t) })) { v, _ ->
                    posF = v
                    // R7-1 casino tick per cover passed, throttled in Sfx
                    val fl = floor(v).toInt(); if (fl != lastTick) { lastTick = fl; Sfx.play("tick", .22f, 45) }
                }
                posF = ((posF % n) + n) % n
                Sfx.play("land", .55f)
            } finally { spinning = false }
        }
    }
    fun glideTo(target: Float) {
        spinJob?.cancel()
        spinJob = scope.launch { animate(posF, target, animationSpec = tween(320)) { v, _ -> posF = v } }
    }
    // R3-1: pressing Discover itself rolls, once the mixed deck
    // is built and its covers are decoded (n < 2: plain state /
    // single card, no dead spin)
    LaunchedEffect(ready, onlineSettled, entries) {
        if (ready && onlineSettled && !rolled) {
            rolled = true
            if (n > 1) roll()
        }
    }
    GameDialog(onDismiss = { if (!spinning) onDismiss() },
        blurBackdrop = if (n == 0) null else ({
            // crossfade between the two nearest PRE-BLURRED covers; alpha read
            // in the layer lambda only, no recomposition, no live blur
            val lo by remember(n) { derivedStateOf { ((floor(posF).toInt() % n) + n) % n } }
            blurs.getOrNull(lo)?.let { b ->
                androidx.compose.foundation.Image(b, null,
                    Modifier.fillMaxSize().graphicsLayer { scaleX = 1.25f; scaleY = 1.25f },
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
            blurs.getOrNull((lo + 1) % n)?.let { b ->
                androidx.compose.foundation.Image(b, null,
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = 1.25f; scaleY = 1.25f
                        alpha = (posF - floor(posF)).coerceIn(0f, 1f)
                    },
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
        })) {
        Text("DISCOVER", color = Mat.Cream, fontFamily = Display, fontSize = 20.sp, letterSpacing = 2.sp)
        if (n > 0 && (!onlineSettled || offline)) {
            Spacer(Modifier.padding(top = 4.dp))
            Text(if (offline) "Offline" else "Loading…",
                color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp)
        }
        Spacer(Modifier.padding(top = 10.dp))
        if (n == 0) {
            Text(when {
                !onlineSettled -> "Loading…"
                offline -> "Offline"
                else -> "Nothing new yet."
            }, color = Mat.Cream.copy(alpha = .92f), fontSize = 14.sp)
            Spacer(Modifier.padding(top = 12.dp))
            GameButton("Close", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { onDismiss() }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().height(296.dp)
                .pointerInput(n, locked) {
                    if (locked) return@pointerInput
                    val pagePx = size.width * .62f
                    detectHorizontalDragGestures(
                        onDragStart = { spinJob?.cancel() },
                        onDragEnd = { glideTo(posF.roundToInt().toFloat()) },
                        onDragCancel = { glideTo(posF.roundToInt().toFloat()) },
                    ) { _, drag -> posF -= drag / pagePx }
                }) {
                val pageW = maxWidth * .62f
                // one composed card per deck entry; position/scale/alpha are
                // computed in the layer lambda from posF, wrapping around
                entries.indices.forEach { idx ->
                    val (title, artist) = infos.getOrNull(idx) ?: ("" to "")
                    val thumb = thumbs.getOrNull(idx)
                    Box(Modifier.width(pageW).fillMaxHeight()
                        .graphicsLayer {
                            var off = idx - posF
                            off -= n * floor(off / n + .5f)
                            val a = abs(off).coerceAtMost(1.6f)
                            translationX = (maxWidth - pageW).toPx() / 2 + off * pageW.toPx() * .92f
                            scaleX = 1f - a * .12f; scaleY = 1f - a * .12f
                            rotationZ = off * -3.5f
                            alpha = if (abs(off) > 2.2f) 0f else 1f - a * .30f
                        }
                        .clickable(enabled = !locked) {
                            var delta = (idx - page + n) % n
                            if (delta > n / 2) delta -= n
                            if (delta != 0) glideTo(posF.roundToInt() + delta.toFloat())
                        }) {
                        Column(Modifier.fillMaxWidth().gameSurface(Mat.PanelHi, radius = 24.dp).padding(12.dp),
                            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                            Box(Modifier.size(148.dp).gameSurface(Color(0xFF160A10), radius = 18.dp),
                                androidx.compose.ui.Alignment.Center) {
                                if (thumb != null) androidx.compose.foundation.Image(thumb, null,
                                    Modifier.size(140.dp).clip(RoundedCornerShape(15.dp)),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                else ChunkyIcon("disc", Mat.Rose, 84.dp)
                            }
                            SongMarqueeText(title, Mat.Cream, 16.sp, fontFamily = Display,
                                center = true, modifier = Modifier.padding(top = 10.dp))
                            SongMarqueeText(artist, Mat.Cream.copy(alpha = .92f), 12.sp,
                                fontWeight = FontWeight.SemiBold, center = true)
                        }
                    }
                }
            }
            if (n > 1) Row(Modifier.fillMaxWidth().padding(top = 8.dp),
                androidx.compose.foundation.layout.Arrangement.Center) {
                entries.indices.forEach { i ->
                    Box(
                        Modifier.padding(horizontal = 3.dp)
                            .size(width = if (i == page) 20.dp else 7.dp, height = 7.dp)
                            .gameSurface(if (i == page) Mat.Burgundy else Color.White.copy(alpha = .25f), radius = 4.dp)
                            .clickable(enabled = !locked) {
                                var delta = (i - page + n) % n
                                if (delta > n / 2) delta -= n
                                glideTo(posF.roundToInt() + delta.toFloat())
                            }
                    )
                }
            }
            Spacer(Modifier.padding(top = 12.dp))
            val landed = entries.getOrNull(page)
            val onlinePick = landed?.online
            if (onlinePick != null) {
                GameButton("Download", Modifier.fillMaxWidth(), enabled = !locked, iconKind = "plus") {
                    onDownload(onlinePick.title, onlinePick.artist)
                }
            } else {
                GameButton("Play", Modifier.fillMaxWidth(), enabled = !locked, iconKind = "play") {
                    landed?.file?.let(onPlay)
                }
            }
            Spacer(Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                GameButton("Shuffle", Modifier.weight(1f), color = Mat.PanelHi, textColor = Mat.Cream,
                    enabled = !locked && n > 1, iconKind = "swap") { roll() }
                GameButton("Close", Modifier.weight(1f), color = Mat.PanelHi, textColor = Mat.Cream,
                    enabled = !spinning) { onDismiss() }
            }
        }
    }
}

// ---------- V25 cross-source duplicate merge ----------
//
// The same song arriving twice — Find Songs download vs a phone
// import (Eja Meja: artist tags differ, encodes differ) — used to
// sit in the library as two entries, because dedupe was exact
// content hash (Robust.findDuplicate) or exact title+artist
// (YtMusic.ytExistingByTitleArtist). Now a cheap gate (same
// normalised title, duration within 4s) picks candidate pairs and
// the V24 audio fingerprint (Backend.fingerprint, 12 segments,
// 9+ matching = same song, mirroring the server board merge)
// decides. A match merges into ONE entry: best score/stars (medal
// derives from score), plays summed, favourites/playlists/badges
// and history rows carried over, the other file deleted. Plain
// state only — callers show "Already in library" / "Duplicates
// merged", nothing about fingerprints reaches the player.

/** Title cleaning mirroring Backend.aliasKey: feat/bracket junk off. */
fun normSongTitle(raw: String): String {
    var t = raw.trim()
        .replace(Regex("""(?i)\.(mp3|m4a|aac|ogg|opus|flac|wav)$"""), "")
        .replace(Regex("""^\s*\d{1,3}\s*[-._)]\s*"""), "")
    t = t.replace(Regex(
        """(?i)[\(\[][^)\]]*\b(official|lyrics?|visualizer|audio|video|remaster(ed)?|explicit|clean|hd|4k|mv)\b[^)\]]*[\)\]]"""),
        " ")
    t = t.replace(Regex(
        """(?i)\s*[-–—]\s*(official\s*)?(music\s*)?(video|audio|lyrics?|visualizer)\s*$"""), "")
    return t.lowercase()
        .replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()
}

/** Gate keys for a title: whole, plus each side of "A - B" (tags
 *  and filenames disagree on which side is the title). */
private fun songTitleKeys(title: String): Set<String> {
    val keys = mutableSetOf(normSongTitle(title))
    title.split(" - ").forEach { keys.add(normSongTitle(it)) }
    return keys.filter { it.isNotEmpty() }.toSet()
}

private fun stampOf(f: File) = "${f.length()}|${f.lastModified()}"

/** Duration seconds, cached in prefs by file stamp. 0 = unknown. */
private fun durationSecCached(sp: SharedPreferences, f: File): Double {
    val k = "dur_${f.name}"
    runCatching { sp.getString(k, null) }.getOrNull()?.split("|")?.let { p ->
        if (p.size == 3 && "${p[0]}|${p[1]}" == stampOf(f))
            p[2].toDoubleOrNull()?.let { return it }
    }
    val sec = (runCatching { probeAudioMs(f) }.getOrNull() ?: 0L) / 1000.0
    if (sec > 0) sp.edit().putString(k, "${stampOf(f)}|$sec").apply()
    return sec
}

// ---------- V29 fingerprint v2: tolerant same-song identity ----------
//
// The V24 fingerprint hashed 12 segments of 8 two-bit bins, so ONE
// bin crossing a quantisation edge killed its whole segment, and
// 9/12 exact segments were required (client + server). Two encodes
// of the same downloaded song routinely flipped 4+ segments and
// read as "Your copy doesn't match" in race. V2 carries the bins
// themselves: 96 bins of the same lo+mid envelope, each 4 bits on a
// log scale against the median bin (level = 8 + 4*log2(ratio)), as
// "v2." + 96 hex chars. Matching is tolerant: mean level distance,
// near-bin share and correlation, calibrated offline on
// Falz/NF/Asa (cross-song: distance >= 1.73, near <= .62,
// corr <= .35; same song under heavy per-bin encode noise:
// distance <= .94, near >= .75, corr >= .76).
//
// Wire format is composite "v2.<hex>~<old 12-segment>" so every
// combination still compares: v2-vs-v2 tolerant, anything-vs-old
// app falls back to the old segment rule, and a pre-V29 server
// (RACE.sql not rerun) can be fed the legacy part alone. Pure
// "v2.<hex>" only when the old fingerprint was too thin to build.

/** V2 bin levels for one analysis, or null when too thin. Same
 *  envelope/binning as Backend.fingerprint. */
private fun fingerprintV2(a: Analysis): String? {
    val n = minOf(a.lo.size, a.mid.size)
    if (n < 200 || a.dur < 20.0) return null
    val bins = 96
    val v = DoubleArray(bins)
    for (b in 0 until bins) {
        val from = b * n / bins
        val to = maxOf(from + 1, (b + 1) * n / bins)
        var sum = 0.0
        for (i in from until to) sum += a.lo[i] + a.mid[i]
        v[b] = sum / (to - from)
    }
    val median = v.sorted()[bins / 2]
    if (median <= 0.0) return null
    val hex = "0123456789abcdef"
    val sb = StringBuilder("v2.")
    for (b in 0 until bins) {
        val r = maxOf(v[b] / median, 1e-6)
        val level = (8.0 + 4.0 * (kotlin.math.ln(r) / kotlin.math.ln(2.0)))
            .roundToInt().coerceIn(0, 15)
        sb.append(hex[level])
    }
    return sb.toString()
}

/** Composite identity: v2 bins + legacy segments (either may be
 *  missing; null only when both are). */
private fun compositeFingerprint(a: Analysis): String? {
    val v2 = fingerprintV2(a)
    val old = Backend.fingerprint(a)
    return when {
        v2 != null && old != null -> "$v2~$old"
        else -> v2 ?: old
    }
}

private fun fingerprintV2Part(fp: String?): String? =
    fp?.split("~")?.firstOrNull { it.startsWith("v2.") }
        ?.takeIf { it.length == 99 }

private fun fingerprintOldPart(fp: String?): String? =
    fp?.split("~")?.firstOrNull { !it.startsWith("v2.") }
        ?.takeIf { it.split("-").size == 12 }

/** The legacy 12-segment part, for a server that has not had the
 *  V29 RACE.sql rerun yet. Null when there is none. */
fun raceFingerprintLegacy(fp: String?): String? = fingerprintOldPart(fp)

/** Tolerant v2 match: near bins, small mean distance, correlated
 *  shape. A different song fails all three by a wide margin. */
private fun fingerprintV2Match(a: String, b: String): Boolean {
    fun levels(s: String) = IntArray(96) {
        Character.digit(s[3 + it], 16)
    }
    val x = levels(a); val y = levels(b)
    if (x.any { it < 0 } || y.any { it < 0 }) return false
    var dist = 0; var near = 0
    var mx = 0.0; var my = 0.0
    for (i in 0 until 96) {
        val d = abs(x[i] - y[i]); dist += d
        if (d <= 1) near++
        mx += x[i]; my += y[i]
    }
    mx /= 96; my /= 96
    var cov = 0.0; var vx = 0.0; var vy = 0.0
    for (i in 0 until 96) {
        cov += (x[i] - mx) * (y[i] - my)
        vx += (x[i] - mx) * (x[i] - mx)
        vy += (y[i] - my) * (y[i] - my)
    }
    val corr = if (vx > 0 && vy > 0)
        cov / kotlin.math.sqrt(vx * vy) else 0.0
    return dist / 96.0 <= 1.05 && near / 96.0 >= .70 && corr >= .65
}

/** (fingerprint, durationSec) for a library file, cached in prefs
 *  by file stamp ("none" is cached too, so a thin analysis is not
 *  re-decoded on every check). A pre-V29 cached value (legacy
 *  segments only) is recomputed once into the composite form.
 *  Blocking — call off main thread. */
private fun fingerprintCached(
    sp: SharedPreferences, f: File,
): Pair<String?, Double> {
    val k = "fp_${f.name}"
    runCatching { sp.getString(k, null) }.getOrNull()?.split("|")?.let { p ->
        if (p.size == 4 && "${p[0]}|${p[1]}" == stampOf(f) &&
            (p[3] == "none" || p[3].startsWith("v2.")))
            return (p[3].takeIf { it != "none" }) to (p[2].toDoubleOrNull() ?: 0.0)
    }
    val newEngine = false // V29 auto engine
    val a = runCatching {
        cachedAnalysis(f.name, newEngine) { analyze(decode(f), newEngine) }
    }.getOrNull() ?: return null to durationSecCached(sp, f)
    val fp = compositeFingerprint(a)
    sp.edit().putString(k, "${stampOf(f)}|${a.dur}|${fp ?: "none"}").apply()
    return fp to a.dur
}

private fun hasCachedFingerprint(sp: SharedPreferences, f: File): Boolean =
    runCatching { sp.getString("fp_${f.name}", null) }.getOrNull()
        ?.let { it.startsWith(stampOf(f) + "|") && it.contains("|v2.") } == true

/**
 * V28 fast local fingerprint: 96 time bins of the lo+mid loudness
 * envelope (the same cached envelope the home backdrop uses),
 * median-normalised. Decode + envelope only — no FFT analysis, no
 * BPM grid, no deep separation — so a duplicate check costs a
 * decode, not the ~43s full analysis the old path paid per side.
 * Null when the envelope cannot be built.
 */
private fun envelopeBins(ctx: Context, f: File): DoubleArray? {
    val env = runCatching { envelopeFor(ctx, f) }.getOrNull() ?: return null
    if (env.size < 2 || env[0].size < 100) return null
    val bins = 96
    val v = DoubleArray(bins)
    val n = minOf(env[0].size, env[1].size)
    for (b in 0 until bins) {
        val from = b * n / bins
        val to = maxOf(from + 1, (b + 1) * n / bins)
        var sum = 0.0
        for (i in from until to) sum += env[0][i] + env[1][i]
        v[b] = sum / (to - from)
    }
    val median = v.sorted()[bins / 2]
    if (median <= 0.0) return null
    return DoubleArray(bins) { (v[it] / median).coerceAtMost(4.0) }
}

/** Same song by envelope shape: correlation + quantised segments. */
private fun envelopeBinsMatch(a: DoubleArray?, b: DoubleArray?): Boolean {
    if (a == null || b == null || a.size != b.size) return false
    val ma = a.average(); val mb = b.average()
    var cov = 0.0; var va = 0.0; var vb = 0.0
    for (i in a.indices) {
        cov += (a[i] - ma) * (b[i] - mb)
        va += (a[i] - ma) * (a[i] - ma)
        vb += (b[i] - mb) * (b[i] - mb)
    }
    if (va <= 0.0 || vb <= 0.0) return false
    val corr = cov / kotlin.math.sqrt(va * vb)
    if (corr < 0.90) return false
    // V29 tolerant bins (was: 9/12 segments exact, one flipped bin
    // killed a segment): near-bin share + mean bin distance.
    fun q(v: Double) = when { v < 0.35 -> 0; v < 0.8 -> 1; v < 1.6 -> 2; else -> 3 }
    var near = 0; var dist = 0
    for (i in a.indices) {
        val d = abs(q(a[i]) - q(b[i])); dist += d
        if (d <= 1) near++
    }
    return near.toDouble() / a.size >= .85 &&
        dist.toDouble() / a.size <= .5
}

/**
 * Same-song fingerprint rule, V29: v2 bins compare tolerantly when
 * both sides have them; otherwise the legacy 9/12 segment rule
 * when both sides have that; formats that cannot be compared at
 * all (pure v2 vs pure legacy — only when one analysis was too
 * thin for the other form) cannot disprove identity, so they
 * match and title + duration + tier decide, exactly like a
 * missing fingerprint. Mirrored server-side in RACE.sql
 * (afro_race_fp_match).
 */
private fun fingerprintsMatch(a: String?, b: String?): Boolean {
    if (a.isNullOrBlank() || b.isNullOrBlank()) return false
    val va = fingerprintV2Part(a); val vb = fingerprintV2Part(b)
    if (va != null && vb != null) return fingerprintV2Match(va, vb)
    val oa = fingerprintOldPart(a); val ob = fingerprintOldPart(b)
    if (oa != null && ob != null) {
        val x = oa.split("-"); val y = ob.split("-")
        return x.indices.count { x[it] == y[it] } >= 9
    }
    // incomparable forms (pure v2 vs pure legacy) cannot disprove;
    // a side with neither form is garbage and never matches
    return (va != null || oa != null) && (vb != null || ob != null)
}

/**
 * Same song, different source/tags/encode? Cheap gate first —
 * duration within 4s and a shared normalised title (or both
 * fingerprints already cached) — so the whole library is never
 * decoded; only gated pairs pay for an analysis, once, cached.
 * Blocking — call off main thread.
 */
fun sameSong(
    ctx: Context, sp: SharedPreferences, a: File, b: File,
    allowFullAnalysis: Boolean = false,
): Boolean {
    if (a.name == b.name) return true
    val da = durationSecCached(sp, a); val db = durationSecCached(sp, b)
    if (da > 0 && db > 0 && abs(da - db) > 4.0) return false
    val ta = runCatching { songInfo(ctx, a).first }.getOrDefault(a.name)
    val tb = runCatching { songInfo(ctx, b).first }.getOrDefault(b.name)
    val titleGate = songTitleKeys(ta).intersect(songTitleKeys(tb)).isNotEmpty()
    if (!titleGate &&
        !(hasCachedFingerprint(sp, a) && hasCachedFingerprint(sp, b)))
        return false
    // V28 fingerprint first, fast: envelope shape decides gated
    // pairs without a full analysis of either side. The old
    // analysis fingerprint still runs when both sides already have
    // it cached (free), and the launch dedupe sweep may opt into
    // full analysis in the background — import/download never do.
    if (titleGate && envelopeBinsMatch(
            envelopeBins(ctx, a), envelopeBins(ctx, b))) return true
    if (!allowFullAnalysis &&
        !(hasCachedFingerprint(sp, a) && hasCachedFingerprint(sp, b)))
        return false
    val (fa, durA) = fingerprintCached(sp, a)
    val (fb, durB) = fingerprintCached(sp, b)
    if (durA > 0 && durB > 0 && abs(durA - durB) > 4.0) return false
    return fingerprintsMatch(fa, fb)
}

private fun bestPctOf(sp: SharedPreferences, name: String): Double =
    (0..2).mapNotNull { v ->
        readBest(sp, name, v, tierMax(v))?.split("|")?.getOrNull(1)
            ?.toDoubleOrNull()?.div(tierMax(v))
    }.maxOrNull() ?: -1.0

// ---------- V30 ghost score reattach ----------
//
// A restored account lists saved songs with their server score /
// stars / medal (Backend.cachedGhosts). Re-downloading or
// importing that song used to land as a fresh, unplayed entry —
// the ghost row hid (owned again) and the score was gone locally.
// Now the landing song reattaches the server best into the same
// prefs slot a local result writes (s5_<file>#<tier>), so home,
// library, cards and stars all show it again. Best wins: a
// better local result is never overwritten, and no attempt row
// is fabricated (plays only ratchet to at least the one clear
// the server score proves).

/** Tier slot a ghost score was earned under, from score +
 *  percent + stars + medal. Percent (0-100 server-side) pins
 *  the cap; without it, the smallest cap whose stars/medal
 *  agree with the ghost wins. */
private fun ghostTier(g: Backend.GhostSong, pct: Double): Int {
    val caps = (0..2).filter { g.score <= tierMax(it) }
    if (caps.isEmpty()) return 2
    if (pct > 0) return caps.minByOrNull {
        kotlin.math.abs(g.score.toDouble() / tierMax(it) - pct)
    } ?: caps.first()
    val medal = when (g.medal) {
        "gold" -> 1; "platinum" -> 2; "diamond" -> 3
        "diamond_perfect" -> 4; else -> 0
    }
    return caps.firstOrNull { tier ->
        val p = g.score.toDouble() / tierMax(tier)
        (g.stars <= 0 || starsOf(p, tier) == g.stars) &&
            StatMath.medalOf(p) == medal
    } ?: caps.first()
}

/** Ghost accuracy as a 0..1 fraction, medal floor applied when
 *  the server percent is missing or rounded under its medal. */
private fun ghostPct(g: Backend.GhostSong): Double {
    var pct = when {
        g.percent > 1.5 -> g.percent / 100.0
        g.percent > 0 -> g.percent
        else -> 0.0
    }
    val floor = when (g.medal) {
        "gold" -> 0.97; "platinum" -> 0.98; "diamond" -> 0.99
        "diamond_perfect" -> 1.0; else -> 0.0
    }
    if (pct < floor) pct = floor
    if (pct <= 0 && g.score > 0) {
        // no percent, no medal: smallest cap that holds the score
        val tier = (0..2).firstOrNull { g.score <= tierMax(it) } ?: 2
        pct = g.score.toDouble() / tierMax(tier)
    }
    return pct.coerceIn(0.0, 1.0)
}

/**
 * Reattach the best matching ghost score to [file]. Returns
 * true when the local best changed. Blocking (tags) — off main.
 */
fun reattachGhostScore(
    ctx: Context, sp: SharedPreferences, file: File,
    ghosts: List<Backend.GhostSong> = Backend.cachedGhosts(sp),
): Boolean {
    if (ghosts.isEmpty() || !file.isFile) return false
    val (title, artist) = runCatching { songInfo(ctx, file) }
        .getOrDefault(file.nameWithoutExtension to "")
    val g = ghosts.filter { it.score > 0 }
        .filter { SongIdentity.matches(it.title, it.artist, title, artist) }
        .maxByOrNull { it.score } ?: return false
    val pct = ghostPct(g)
    if (pct <= 0) return false
    val localPct = bestPctOf(sp, file.name)
    val e = sp.edit()
    var changed = false
    if (pct > localPct + 1e-9) {
        val tier = ghostTier(g, pct)
        val stars = g.stars.takeIf { it in 1..5 } ?: starsOf(pct, tier)
        // Score stored under its own tier cap; songBest scales
        // by accuracy if the canonical tier ever differs, and
        // medal derives from the same accuracy.
        e.putString("s5_${file.name}#$tier", "$stars|${g.score}")
        changed = true
    }
    if (runCatching { sp.getInt("plays_${file.name}", 0) }
            .getOrDefault(0) < 1) {
        e.putInt("plays_${file.name}", 1)
        changed = true
    }
    if (changed) e.apply()
    return changed
}

/**
 * Reattach every saved song that is back in the library (the
 * already-re-downloaded case, where the score was cleared
 * before V30). Stamped by ghost cache + library names so the
 * library-load hook stays cheap; a refreshed ghost cache or a
 * changed library re-runs it. Returns how many songs changed.
 * Blocking — off main where possible.
 */
fun reattachGhostScores(ctx: Context, sp: SharedPreferences): Int {
    val ghosts = Backend.cachedGhosts(sp)
    if (ghosts.isEmpty()) return 0
    val files = runCatching { listSongs(ctx) }.getOrDefault(emptyList())
    if (files.isEmpty()) return 0
    val stamp = (ghosts.joinToString(";") {
        "${it.title}|${it.artist}|${it.score}|${it.percent}|${it.stars}|${it.medal}"
    } + "#" + files.joinToString(";") { it.name }).hashCode().toString()
    if (sp.getString("ghost_reattach_stamp", null) == stamp) return 0
    var changed = 0
    for (f in files)
        if (runCatching { reattachGhostScore(ctx, sp, f, ghosts) }
                .getOrDefault(false)) changed++
    sp.edit().putString("ghost_reattach_stamp", stamp).apply()
    return changed
}

/** Which copy stays: best score, then plays, then lossless, then
 *  the Find Songs copy (cover + known tags), then the older file. */
private fun survivorOf(
    ctx: Context, sp: SharedPreferences, a: File, b: File,
): File {
    fun rank(f: File): List<Comparable<*>> = listOf(
        bestPctOf(sp, f.name),
        runCatching { sp.getInt("plays_${f.name}", 0) }.getOrDefault(0),
        if (f.extension.lowercase() in setOf("flac", "wav")) 1 else 0,
        if (sp.getString("yt_${f.name}", null) != null) 1 else 0,
        if (thumbFile(ctx, f.name).exists()) 1 else 0,
        -f.lastModified(),
    )
    val ra = rank(a); val rb = rank(b)
    for (i in ra.indices) {
        @Suppress("UNCHECKED_CAST")
        val c = (ra[i] as Comparable<Any>).compareTo(rb[i])
        if (c != 0) return if (c > 0) a else b
    }
    return a
}

/**
 * Merge [loser] into [survivor] and delete the loser file. Best
 * score/stars per version kept (medal derives from the score),
 * plays summed, daily shuffle entries keep the better run,
 * favourites/playlists/badges/history rows move over, download
 * mappings repoint so re-adding either source finds the survivor.
 * Prefs commit before the file goes. Blocking — off main thread.
 */
fun mergeSongInto(
    ctx: Context, sp: SharedPreferences, survivor: File, loser: File,
) {
    if (survivor.name == loser.name) return
    val s = survivor.name; val l = loser.name
    PreAnalyse.cancel(l); ChartCache.forget(l)
    cache.remove(analysisKey(l, true)); cache.remove(analysisKey(l, false))
    cache.remove(l)
    val all = runCatching { sp.all }.getOrDefault(emptyMap())
    val e = sp.edit()

    // best score/stars: max of each, per version + legacy best_
    fun mergeScore(keyS: String, keyL: String) {
        fun parse(k: String): Pair<Int, Int>? =
            (all[k] as? String)?.split("|")?.let { p ->
                val stars = p.getOrNull(0)?.toIntOrNull()
                val score = p.getOrNull(1)?.toIntOrNull()
                if (stars != null && score != null) stars to score else null
            }
        val ps = parse(keyS); val pl = parse(keyL)
        if (ps != null || pl != null) e.putString(keyS,
            "${maxOf(ps?.first ?: 0, pl?.first ?: 0)}|" +
                "${maxOf(ps?.second ?: 0, pl?.second ?: 0)}")
    }
    for (v in 0..2) mergeScore("s5_$s#$v", "s5_$l#$v")
    mergeScore("best_$s", "best_$l")

    val playsL = (all["plays_$l"] as? Int) ?: 0
    if (playsL > 0) e.putInt("plays_$s",
        ((all["plays_$s"] as? Int) ?: 0) + playsL)

    // daily shuffle runs sh_<day>_<name>: better score per day
    val shRe = Regex("""^sh_(\d+)_(.*)$""")
    for ((k, v) in all) {
        if (v !is String) continue
        val m = shRe.matchEntire(k) ?: continue
        if (m.groupValues[2] != l) continue
        val keyS = "sh_${m.groupValues[1]}_$s"
        val scoreL = v.split("|").getOrNull(0)?.toIntOrNull() ?: -1
        val scoreS = (all[keyS] as? String)?.split("|")
            ?.getOrNull(0)?.toIntOrNull() ?: -1
        if (scoreL > scoreS) e.putString(keyS, v)
        e.remove(k)
    }

    // favourites + playlists + badges: loser membership moves over
    for ((k, v) in all) {
        if (v !is Set<*> || l !in v) continue
        if (k == "fav_songs" || k.startsWith("pl_") || k == "bdg_$l") {
            val next = v.filterIsInstance<String>().toMutableSet()
            next.remove(l); if (k != "bdg_$l") next.add(s)
            if (k == "bdg_$l") {
                val cur = (all["bdg_$s"] as? Set<*>)
                    ?.filterIsInstance<String>()?.toSet().orEmpty()
                e.putStringSet("bdg_$s", cur + next)
            } else e.putStringSet(k, next)
        }
    }

    // fill-if-missing per-song meta (same song, so it all applies);
    // info_ also upgrades to the download's tags when the survivor
    // is the phone copy with the differing artist tag
    val loserIsDownload = all["yt_$l"] is String
    val survivorIsDownload = all["yt_$s"] is String
    for (prefix in listOf("genre_", "dna_", "theme6_", "meta_engine_",
        "tier28_", "tier_", "tier_new_", "tier_classic_", "pv_", "bpm_", "deep_")) {
        if (all.containsKey(prefix + s)) continue
        when (val v = all[prefix + l]) {
            is String -> e.putString(prefix + s, v)
            is Int -> e.putInt(prefix + s, v)
            is Float -> e.putFloat(prefix + s, v)
            is Boolean -> e.putBoolean(prefix + s, v)
            is Long -> e.putLong(prefix + s, v)
        }
    }
    if (!all.containsKey("info_$s") || (loserIsDownload && !survivorIsDownload))
        (all["info_$l"] as? String)?.let { e.putString("info_$s", it) }

    // download mappings repoint at the survivor, both video ids
    (all["yt_$l"] as? String)?.let { vid ->
        e.putString("yt_video_$vid", s)
        if (!survivorIsDownload) e.putString("yt_$s", vid)
    }
    // fingerprint carries over under the survivor's own stamp
    if (!hasCachedFingerprint(sp, survivor))
        (all["fp_$l"] as? String)?.split("|")?.getOrNull(3)
            ?.takeIf { it != "none" }?.let { fp ->
                val dur = (all["fp_$l"] as? String)?.split("|")
                    ?.getOrNull(2) ?: "0"
                e.putString("fp_$s", "${stampOf(survivor)}|$dur|$fp")
            }

    for (prefix in listOf("info_", "genre_", "dna_", "theme6_", "theme5_",
        "theme4_", "meta_engine_", "tier28_", "tier_", "tier_new_", "tier_classic_",
        "pv_", "bpm_", "deep_", "yt_", "hash_", "bad_", "fp_", "dur_",
        "plays_", "best_", "bdg_"))
        e.remove(prefix + l)
    for (v in 0..2) e.remove("s5_$l#$v")
    e.commit()

    // play history rows follow the survivor (best/plays/stars in
    // LibraryIndex, Wrapped, stats all read attempts by song name)
    runCatching {
        HistoryDb.get(ctx).writableDatabase.execSQL(
            "UPDATE attempts SET song=? WHERE song=?", arrayOf(s, l))
    }
    // cover: keep whichever copy has one
    runCatching {
        val thumbS = thumbFile(ctx, s); val thumbL = thumbFile(ctx, l)
        if (!thumbS.exists() && thumbL.exists())
            thumbL.copyTo(thumbS, overwrite = true)
        thumbL.delete()
    }
    runCatching { File(ctx.filesDir, "env_$l").delete() }
    runCatching { Separation.deleteDeepCache(ctx, l) }
    loser.delete()
}

/**
 * A song that just landed (import or download): if the library
 * already holds the same song from the other source, merge into
 * one entry and return the survivor; else return [file] itself.
 * Blocking — call off main thread.
 */
fun mergeDuplicateOf(
    ctx: Context, sp: SharedPreferences, file: File,
): File {
    var current = file
    repeat(4) {
        val other = listSongs(ctx).firstOrNull { f ->
            f.name != current.name && runCatching {
                sameSong(ctx, sp, current, f)
            }.getOrDefault(false)
        }
        if (other == null) {
            // V30: a re-downloaded / re-imported saved song gets
            // its server score/stars/medal back on landing.
            runCatching { reattachGhostScore(ctx, sp, current) }
            return current
        }
        val survivor = survivorOf(ctx, sp, current, other)
        mergeSongInto(ctx, sp, survivor,
            if (survivor.name == current.name) other else current)
        current = survivor
    }
    runCatching { reattachGhostScore(ctx, sp, current) }
    return current
}

/**
 * One sweep for duplicates already in the library (both copies
 * added before V25): title-grouped pairs only, fingerprint
 * decides. Returns how many entries were merged away.
 * Blocking — call off main thread, once per launch is plenty.
 */
fun dedupeLibrary(ctx: Context, sp: SharedPreferences): Int {
    // V30: saved songs already back in the library (score
    // cleared by a pre-V30 re-download) reattach on this sweep,
    // before survivor ranking reads best scores.
    runCatching { reattachGhostScores(ctx, sp) }
    val files = listSongs(ctx)
    if (files.size < 2) return 0
    val byKey = HashMap<String, MutableList<File>>()
    for (f in files) {
        val title = runCatching { songInfo(ctx, f).first }
            .getOrDefault(f.name)
        for (k in songTitleKeys(title))
            byKey.getOrPut(k) { mutableListOf() }.add(f)
    }
    val pairs = LinkedHashSet<Pair<String, String>>()
    for (group in byKey.values) {
        if (group.size < 2) continue
        for (i in group.indices) for (j in i + 1 until group.size)
            pairs.add(group[i].name to group[j].name)
    }
    var merged = 0
    for ((an, bn) in pairs) {
        val a = File(songDir(ctx), an); val b = File(songDir(ctx), bn)
        if (!a.isFile || !b.isFile) continue
        if (!runCatching {
                sameSong(ctx, sp, a, b, allowFullAnalysis = true)
            }.getOrDefault(false))
            continue
        val survivor = survivorOf(ctx, sp, a, b)
        mergeSongInto(ctx, sp, survivor,
            if (survivor.name == a.name) b else a)
        merged++
    }
    return merged
}

/** Library copy of a title (artist tags may differ across sources):
 *  exact title+artist first, else a normalised-title match. */
fun findLibrarySong(
    ctx: Context, title: String, artist: String,
): File? {
    val files = listSongs(ctx)
    files.firstOrNull { f ->
        val (t, a) = runCatching { songInfo(ctx, f) }
            .getOrDefault("" to "")
        t.equals(title, true) && a.equals(artist, true)
    }?.let { return it }
    val keys = songTitleKeys(title)
    if (keys.isEmpty()) return null
    return files.firstOrNull { f ->
        val t = runCatching { songInfo(ctx, f).first }.getOrDefault("")
        songTitleKeys(t).intersect(keys).isNotEmpty()
    }
}

/** Race song identity for one library file: composite v2+legacy
 *  audio fingerprint (null when too thin) + duration seconds,
 *  cached by file stamp exactly like the duplicate merge.
 *  Blocking — off main thread. */
fun raceSongIdentity(
    sp: SharedPreferences, f: File,
): Pair<String?, Double> = fingerprintCached(sp, f)

/** Same-song fingerprint rule shared with the server (V29 tolerant
 *  v2 bins, legacy 9/12 fallback). Either side missing = cannot
 *  disprove, caller falls back to title + duration. */
fun raceFingerprintsMatch(a: String?, b: String?): Boolean =
    a.isNullOrBlank() || b.isNullOrBlank() || fingerprintsMatch(a, b)
