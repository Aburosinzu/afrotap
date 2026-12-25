package com.afrotap.app

import android.content.SharedPreferences
import android.media.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.togetherWith
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

private val Gold: Color get() = Mat.Rose
private val Cream: Color get() = Mat.Cream
private val Forest = Color(0xFF3A0A17)

// ---------- transitions ----------
fun swoosh() = Thread {
    try {
        val sr = 22050; val n = sr / 2; var lp = 0f; val rnd = java.util.Random(1)
        val d = ShortArray(n) { i -> val p = i.toFloat() / n; lp += (.03f + .3f * p) * (rnd.nextFloat() * 2 - 1 - lp); (lp * sin(p * PI.toFloat()) * 9000).toInt().toShort() }
        val t = AudioTrack(AudioManager.STREAM_MUSIC, sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, n * 2, AudioTrack.MODE_STATIC)
        t.write(d, 0, n); t.play(); Thread.sleep(700); t.release()
    } catch (e: Exception) { }
}.start()
@Composable fun FadeIn(sound: Boolean = false, content: @Composable () -> Unit) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { if (sound) swoosh(); a.animateTo(1f, tween(800)) }
    Box(Modifier.fillMaxSize().background(Color.Black)) { Box(Modifier.fillMaxSize().alpha(a.value)) { content() } }
}
object Boot { var ready by mutableStateOf(false) }
@Composable fun Splash() {
    val a = remember { Animatable(1f) }; val pop = remember { Animatable(.6f) }; val word = remember { Animatable(0f) }; val tag = remember { Animatable(0f) }; var gone by remember { mutableStateOf(false) }
    val ms = frameMs()
    LaunchedEffect(Unit) {
        launch { pop.animateTo(1f, spring(.45f, 120f)) }
        launch { kotlinx.coroutines.delay(900); word.animateTo(1f, tween(900)) }
        launch { kotlinx.coroutines.delay(1900); tag.animateTo(1f, tween(900)) }
        kotlinx.coroutines.delay(4200); Boot.ready = true; a.animateTo(0f, tween(800)); gone = true
    }
    if (!gone) Box(Modifier.fillMaxSize().alpha(a.value).background(Brush.radialGradient(listOf(Color(0xFF4A1630), Color(0xFF2A0D1E), Color(0xFF14060B)), radius = 1500f)).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }) {
        Canvas(Modifier.fillMaxSize()) { val c = Offset(size.width / 2, size.height * .40f); val bt = ms / 1000f / .6f
            for (k in 0..2) { val p = ((bt + k) % 3f) / 3f; val e = 1f - (1f - p) * (1f - p); drawCircle(Color.White.copy(alpha = .5f * (1f - p) * (1f - p)), size.width * (.1f + .6f * e), c, style = Stroke(5f * (1f - p) + 1.5f)) } }
        Column(Modifier.align(Alignment.Center).offset(y = (-60).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.symbol), null, Modifier.size(150.dp).scale(pop.value * (1f + .07f * (1f - (ms / 600f) % 1f) * (1f - (ms / 600f) % 1f))).alpha(min(1f, pop.value)))
            Spacer(Modifier.height(34.dp))
            Image(painterResource(R.drawable.wordmark_g), "Afrotap", Modifier.fillMaxWidth(.62f).alpha(word.value).offset(y = (12 * (1 - word.value)).dp))
        }
        Text("FEEL THE RIPPLE", color = Color.White.copy(alpha = .8f * tag.value), fontSize = 13.sp, letterSpacing = 7.sp, fontWeight = FontWeight.Medium, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
}

// ---------- level, stars, trophies ----------
/**
 * R4-5: XP single source of truth. Before, every screen read sp.getInt("xp")
 * directly during composition — plain SharedPreferences reads are invisible to
 * Compose, so claiming weekly XP wrote the value but the already-composed
 * profile header/banner never recomposed and looked unchanged. Now all reads
 * go through [xpOf] (backed by snapshot state) and all grants through
 * [grantXp], which persists synchronously and updates the state, so profile,
 * banner and level reflect every grant immediately.
 */
var xpState by mutableIntStateOf(-1)
fun xpOf(sp: SharedPreferences): Int {
    if (xpState < 0) xpState = sp.getInt("xp", 0)
    return xpState
}
fun grantXp(sp: SharedPreferences, amount: Int) {
    if (amount == 0) return
    val v = xpOf(sp) + amount
    xpState = v
    sp.edit().putInt("xp", v).commit()
}
fun level(sp: SharedPreferences) = 1 + sqrt(xpOf(sp) / 100.0).toInt()
// V35: longer title ladder, ending at Don Jazzy. Existing early titles
// keep their names; Stage Captain/Odogwu move onto the new rungs.
val TITLES = listOf(
    1 to "New Listener", 3 to "Beat Finder", 6 to "Groove Keeper",
    10 to "Log Drum Chief", 15 to "Stage Captain", 20 to "Rhythm Royalty",
    30 to "Odogwu", 40 to "Legend", 50 to "Don Jazzy")
fun titleForLevel(lv: Int): String =
    TITLES.lastOrNull { lv >= it.first }?.second ?: TITLES.first().second
// R3-11: colours match their names (Forest was plum/wine before)
// V17: needs come from the single VINYL_NEED table in Extras.kt — no duplicate ladder here.
val VINYLS = listOf("Classic" to Color(0xFF0B0B0E), "Forest" to Color(0xFF14532D), "Wine" to Color(0xFF5E1224), "Splatter" to Color(0xFF14141A),
    "Marble" to Color(0xFFD8DEE6), "Gold" to Color(0xFFC99700), "Picture" to Color(0xFF0B0B0E), "Foil" to Color(0xFFB8860B), "Clear" to Color(0xFFBFE3EE),
    // V36 record colours (appended; gates in VINYL_NEED)
    "Rose" to Color(0xFFF2A9BA), "Emerald" to Color(0xFF0B5C3F), "Sunset" to Color(0xFFFF8A4C))
    .mapIndexed { i, (n, c) -> Triple(n, VINYL_NEED[i], c) }
/** A record in the chosen finish; the cover is drawn across the whole disc for Picture. */
fun DrawScope.vinylDraw(id: Int, r: Float, c: Offset, art: ImageBitmap?) {
    val (name, _, col) = VINYLS.getOrElse(id) { VINYLS[0] }.let { if (it.first in listOf("Splatter","Sunset")) VINYLS[0] else it }; drawCircle(col, r, c)
    val rnd = java.util.Random(7)
    when (name) {
        "Splatter" -> for (i in 0 until 22) { val an = rnd.nextFloat() * 6.283f; val d = rnd.nextFloat() * r * .95f; drawCircle(listOf(Color(0xFFF2A9BA), Color(0xFFFF4F9A), Color(0xFF2CE4FF), Color(0xFFFFEFF3))[i % 4].copy(alpha = .85f), r * (.02f + .05f * rnd.nextFloat()), Offset(c.x + cos(an) * d, c.y + sin(an) * d)) }
        "Marble" -> { // R7-1 ambientCG Marble016 base colour, clipped to disc
            clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }) {
                textureRect(Elements.texMarble, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r)) }
            for (i in 0 until 9) drawArc(listOf(Color(0xFF5B7A99), Color(0xFF8A93A3), Color(0xFF3E5C76))[i % 3].copy(alpha = .30f), i * 40f, 110f, false, Offset(c.x - r * (.95f - i * .08f), c.y - r * (.95f - i * .08f)), androidx.compose.ui.geometry.Size(2 * r * (.95f - i * .08f), 2 * r * (.95f - i * .08f)), style = Stroke(r * .12f)) }
        "Picture" -> art?.let { clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }) { drawImage(it, dstOffset = androidx.compose.ui.unit.IntOffset((c.x - r).toInt(), (c.y - r).toInt()), dstSize = androidx.compose.ui.unit.IntSize((2 * r).toInt(), (2 * r).toInt()), alpha = .9f) } }
        "Foil" -> { drawCircle(Brush.sweepGradient(listOf(Color(0xFFFFF3B0), Color(0xFFB8860B), Color(0xFFFFE08A), Color(0xFF8A5A00), Color(0xFFFFF3B0)), c), r, c)
            // R7-1 ambientCG Foil002 crinkle over the gold sweep
            clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }) {
                textureRect(Elements.texFoil, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), .55f) } }
        "Clear" -> { drawCircle(Color.White.copy(alpha = .10f), r, c); drawCircle(Color(0xFF7DE3FF).copy(alpha = .35f), r, c, style = Stroke(r * .05f)) }
        "Rose" -> { drawCircle(Brush.sweepGradient(listOf(Color(0xFFFFEFF3), Color(0xFFF2A9BA), Color(0xFFFF4F9A), Color(0xFFF2A9BA), Color(0xFFFFEFF3)), c), r, c)
            for (k in 1..5) drawCircle(Color(0xFF8A2C4B).copy(alpha = .18f), r * (.55f + k * .08f), c, style = Stroke(2f)) }
        "Emerald" -> { drawCircle(Brush.sweepGradient(listOf(Color(0xFF0B5C3F), Color(0xFF19C37D), Color(0xFF063D29), Color(0xFF2CFFB0), Color(0xFF0B5C3F)), c), r, c)
            for (i in 0 until 8) { val an = i * .785f; drawLine(Color(0xFFBFF3D6).copy(alpha = .35f),
                Offset(c.x + cos(an) * r * .35f, c.y + sin(an) * r * .35f),
                Offset(c.x + cos(an) * r * .92f, c.y + sin(an) * r * .92f), 2f) } }
        "Sunset" -> { drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFC53D), Color(0xFFFF8A4C), Color(0xFFFF4F9A), Color(0xFF5E1224)), c.y - r, c.y + r), r, c)
            drawCircle(Color(0xFFFFF3B0).copy(alpha = .9f), r * .34f, Offset(c.x, c.y - r * .12f))
            clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }) {
                drawRect(Color(0xFF5E1224).copy(alpha = .45f), Offset(c.x - r, c.y + r * .38f), Size(2 * r, r * .62f)) } }
    }
    for (k in 1..7) drawCircle(Color.White.copy(alpha = .06f), r * (.64f + k * .045f), c, style = Stroke(2f))
}
fun vinylId(sp: SharedPreferences) = sp.getInt("vinyl", 0)
class Track(val name: String, val key: String, val steps: List<Int>)
val TRACKS = listOf(Track("Notes hit", "a_hits", listOf(1000, 10000, 50000, 200000)), Track("Clears", "fin", listOf(10, 50, 200, 1000)),
    Track("Perfect Runs", "a_fcs", listOf(1, 10, 50, 200)), Track("Swipes", "a_swipes", listOf(100, 1000, 5000, 20000)),
    Track("Perfect hits", "a_perf", listOf(500, 5000, 25000, 100000)), Track("Best combo", "r_combo", listOf(50, 150, 300, 600)), Track("Fevers", "a_fever", listOf(3, 25, 100, 400)), Track("Daily goals", "a_days", listOf(3, 14, 50, 150)))
// Trophy-track levels are NOT medals or achievement tiers (V12): plain
// Level I..IV in burgundy/rose/gold/cream so the three ladders stay distinct.
private val TIERS: List<Pair<String, Color>> get() = listOf("Locked" to Color(0x33FFFFFF), "Level I" to Color(0xFFC94F74),
    "Level II" to Color(0xFFF2A9BA), "Level III" to Color(0xFFFFC53D),
    "Level IV" to Color(0xFFFFEFF3))
fun tiers(sp: SharedPreferences) = TRACKS.map { t -> t.steps.count { sp.getInt(t.key, 0) >= it } }

// ---------------------------------------------------------------------------
// V15 home hubs (IA.md): the six profile tabs are deleted. Banner tap is the
// identity card only; everything else has one home — Style (equip), Store
// (buy), Missions (progression), Journey (data). Sections below reuse the
// exact composables the tabs used, so nothing is lost in the move.
// ---------------------------------------------------------------------------

/** Identity header: equipped banner covering the whole card (R13-1), framed
 *  avatar, editable name, title + showcase, stars, XP bar.
 *  Name edit is a confirmed save, not per-keystroke: Done / focus
 *  loss / leaving commits through Backend.saveProfileName, which
 *  checks uniqueness server-side — taken/blocked reverts to the
 *  previous name with a plain message + suggestions, offline keeps
 *  the name locally marked unsynced and retries (here on entry,
 *  and in Backend.connect on reconnect). */
@Composable private fun IdentityCard(sp: SharedPreferences, files: List<java.io.File>, onAvatarTap: (() -> Unit)? = null,
    onShowcaseTap: (() -> Unit)? = null) {
    var name by remember { mutableStateOf(runCatching { sp.getString("pname", "Player") }.getOrNull() ?: "Player") }
    // last name the field was settled on; edits commit against it
    var settled by remember { mutableStateOf(name) }
    var nameMsg by remember { mutableStateOf("") }
    var nameSugg by remember { mutableStateOf<List<String>>(emptyList()) }
    var nameBusy by remember { mutableStateOf(false) }
    val nameScope = rememberCoroutineScope()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    fun commitName(wantRaw: String, force: Boolean = false) {
        val want = wantRaw.trim()
        if (nameBusy || (!force && want == settled)) return
        nameBusy = true; nameMsg = "…"; nameSugg = emptyList()
        nameScope.launch(Dispatchers.IO) {
            val r = Backend.saveProfileName(sp, want)
            withContext(Dispatchers.Main) {
                settled = r.name; nameMsg = r.message
                nameSugg = r.suggestions; nameBusy = false
                // don't clobber a newer edit typed while checking
                if (name.trim() == want) name = r.name
            }
        }
    }
    LaunchedEffect(Unit) {
        val notice = Backend.consumeProfileNameNotice(sp)
        if (notice != null) {
            // an offline edit settled as refused while away: the
            // name already reverted in prefs, just say so plainly
            name = sp.getString("pname", "Player") ?: "Player"
            settled = name; nameMsg = notice
        } else Backend.pendingProfileName(sp)
            ?.takeIf { it == name }?.let { commitName(it, force = true) }
    }
    DisposableEffect(Unit) {
        onDispose {
            // leaving mid-edit still commits; a refusal leaves its
            // plain notice for the next visit instead of vanishing
            val want = name.trim()
            if (!nameBusy && want != settled) Thread {
                Backend.saveProfileName(sp, want, notifyOnReject = true)
            }.start()
        }
    }
    val lv = level(sp); val stars = totalStars(sp, files); val xp = xpOf(sp)
    // V41: best medal as an icon beside the title; themed-set
    // equips (profile frame) redraw this card too.
    val themedRev = v41EquipRev
    val bestMedal = remember(stars, themedRev) { v41BestMedal(sp) }
    val from = 100 * (lv - 1) * (lv - 1); val to = 100 * lv * lv
    val shownAvatar = equippedAvatar(sp, stars); val shownBanner = equippedBanner(sp, stars)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .border(1.dp, Color.White.copy(alpha = .22f), RoundedCornerShape(24.dp))) {
        BannerBackground(shownBanner, Modifier.matchParentSize())
        Column(Modifier.padding(16.dp)) {
            // V41 header: username / title / medal icon on the left,
            // star count + trophy-decor showcase on the right. The
            // right block is fixed and compact (22dp icons) and the
            // left block takes the rest, so neither squeezes.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(if (onAvatarTap != null) Modifier.clickable { onAvatarTap() } else Modifier) { V13FramedAvatar(sp, shownAvatar, 60.dp)
                    Box(Modifier.align(Alignment.BottomEnd).size(28.dp).gameSurface(Mat.Gold, radius = 14.dp), Alignment.Center) { Text("$lv", color = Forest, fontFamily = Display, fontSize = 12.sp) } }
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    // R13-1: name sits directly on the full-header banner.
                    // Typing only edits the field; pname is written by
                    // the checked save on Done / focus loss (above).
                    androidx.compose.foundation.text.BasicTextField(name, { name = it.take(16) }, singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = Mat.OnAccent, fontSize = 21.sp, fontFamily = Display, fontWeight = FontWeight.SemiBold), cursorBrush = SolidColor(Blush),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = { commitName(name); focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth()
                            .onFocusChanged {
                                if (!it.isFocused) commitName(name)
                            })
                    Row(Modifier.fillMaxWidth().padding(top = 7.dp, start = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        // V16: title (e.g. Beat Finder) was faint rose on the
                        // banner — bright cream, black weight, dark shadow
                        // so it reads on every banner, light or dark.
                        // V28: full title always — shrink to fit the
                        // space the showcase leaves, wrap only at the
                        // floor size, never clip ("Groove Keeper"
                        // showed as "Groove" on a narrow phone).
                        var titleSp by remember(lv) { mutableFloatStateOf(14f) }
                        Text(titleForLevel(lv), color = Mat.OnAccent,
                            fontSize = titleSp.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, softWrap = true,
                            onTextLayout = { layout ->
                                if (layout.hasVisualOverflow && titleSp > 10f)
                                    titleSp = maxOf(10f, titleSp - 1f)
                            },
                            style = androidx.compose.ui.text.TextStyle(
                                shadow = androidx.compose.ui.graphics.Shadow(
                                    Color.Black.copy(alpha = .65f),
                                    Offset(0f, 2f), 6f)),
                            modifier = Modifier.weight(1f, fill = false))
                        if (bestMedal > 0) MedalIcon(bestMedal, 24.dp,
                            Modifier.padding(start = 7.dp))
                    }
                }
                Column(Modifier.padding(start = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChunkyIcon("star", Mat.Gold, 24.dp)
                        Text(" $stars", color = Mat.Gold, fontFamily = Display,
                            fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                    }
                    Spacer(Modifier.height(9.dp))
                    // Trophy decor around the showcase; tapping an
                    // icon opens its name/details popup, with the
                    // editor entry inside it.
                    ShowcaseWithDecor(sp, 22.dp, onEdit = onShowcaseTap)
                }
            }
            if (nameMsg.isNotEmpty()) Text(nameMsg, color = Blush,
                fontSize = 12.sp, fontWeight = FontWeight.Medium,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(
                        Color.Black.copy(alpha = .65f), Offset(0f, 2f), 6f)),
                modifier = Modifier.padding(top = 8.dp))
            nameSugg.forEach { sugg ->
                Spacer(Modifier.height(8.dp))
                GameChip(sugg, selected = false, iconKind = "user") {
                    name = sugg; commitName(sugg, force = true)
                }
            }
            GameBar(((xp - from).toFloat() / (to - from)).coerceIn(0f, 1f), Modifier.padding(top = 12.dp).fillMaxWidth(), height = 13.dp)
            Text("${to - xp} XP to level ${lv + 1}", color = Mat.OnAccent.copy(alpha = .92f), fontWeight = FontWeight.Medium, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** V38 quiet section header: Archivo Bold tracked caps, no icon
 *  tile, no Agu — the content under it carries the weight. */
@Composable fun QuietSection(title: String) {
    Text(title.uppercase(), color = Cream.copy(alpha = .72f),
        fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 13.sp,
        letterSpacing = 2.sp, maxLines = 1,
        modifier = Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 6.dp))
}

/** V38 quiet row: one line, small glass icon circle, hairline
 *  divider — never a full-width burgundy slab. */
@Composable private fun QuietRow(
    icon: String, title: String, note: String = "",
    onClick: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
        .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).gameSurface(Mat.PanelHi, radius = 20.dp),
            Alignment.Center) {
            ChunkyIcon(icon, Cream.copy(alpha = .88f), 22.dp)
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(title, color = Cream, fontFamily = Display,
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, color = Cream.copy(alpha = .68f),
                fontFamily = Display, fontWeight = FontWeight.Medium,
                fontSize = 12.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
        if (onClick != null) ChunkyIcon("chevR", Cream.copy(alpha = .45f), 20.dp)
    }
    Box(Modifier.fillMaxWidth().height(1.dp)
        .background(Cream.copy(alpha = .10f)))
}

/**
 * YOU page (V38 order): Identity, Featured song, Top Songs, then
 * quiet Account / Personality / Lifetime rows — no burgundy slabs.
 * Your numbers, Recent achievements and Edit look follow. Wrapped
 * lives in Journey only. Showcase editing's home is Style, but
 * tapping the header trophies opens that same editor inline right
 * under the header (tap again to close). Edit Look goes straight
 * to customization, distinct from tapping the profile (which
 * lands here). Account/restore, Lifetime Totals and medals are
 * the same surfaces as before, only quieter and reordered.
 */
@Composable fun IdentityScreen(sp: SharedPreferences, files: List<java.io.File>, onEditLook: () -> Unit, onAccount: () -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val db = remember { HistoryDb.get(ctx) }
    val tot = remember { runCatching { db.totals() }.getOrNull() }
    // V35: Your Numbers and Journey Records read the same History
    // source with the same labels — Plays = every recorded attempt,
    // Clears = attempts that finished, Perfect Runs = no-miss clears.
    val bestCombo = remember { runCatching { db.longestCombo() }.getOrDefault(0) }
    val highestScore = remember {
        runCatching { db.best("score DESC")?.score }.getOrNull() ?: 0 }
    // Take six so dropping the Featured song still leaves a full
    // Top 3 (V38: Featured never repeats in Top Songs).
    val topSongs = remember { runCatching { db.songPlays().take(6) }.getOrDefault(emptyList()) }
    // V36 rhythm personality: same deterministic name Journey's
    // Music DNA, Wrapped and share cards show.
    val personality = remember {
        runCatching { IdentityMath.classify(db.identityInput()) }.getOrNull() }
    val recent = remember { runCatching { db.unlocks().take(3) }.getOrDefault(emptyList()) }
    // Featured song, resolved once here so Top Songs can exclude
    // it (same pick FeaturedSongCard always made: highest card
    // stage, then best accuracy, then plays).
    val libIdx = remember { LibraryIndex.load(ctx, sp) }
    val featured = remember(files.size) {
        files.filter { libIdx.of(it.name).plays > 0 }.maxWithOrNull(
            compareBy<java.io.File>({ cardStage(libIdx.of(it.name)) },
                { libIdx.of(it.name).bestPct }, { libIdx.of(it.name).plays }))
    }
    val topRows = remember(topSongs, files, featured?.name) {
        topSongs.map { (song, plays) ->
            // V30: Top Songs is identity-merged; if the representing
            // alias file is gone, show the surviving copy's tags.
            val file = files.firstOrNull { it.name == song }
                ?: files.firstOrNull { f ->
                    val (t, a) = runCatching { songInfo(ctx, f) }
                        .getOrDefault("" to "")
                    SongIdentity.key(t, a) ==
                        SongIdentity.keyOfFile(song, a)
                }
            Triple(song, file, plays)
        }.filter { (song, file, _) ->
            featured == null || (song != featured.name && file?.name != featured.name)
        }.take(3)
    }
    // Titles + cover thumbnails resolved once, not per recompose.
    val topMeta = remember(topRows) {
        topRows.map { (song, file, _) ->
            (file?.let { songInfo(ctx, it) }
                ?: (song.substringBeforeLast('.') to "")) to
                loadThumb(ctx, file?.name ?: song)
        }
    }
    var showShowcase by remember { mutableStateOf(false) }
    IdentityCard(sp, files, onShowcaseTap = { showShowcase = true })
    if (showShowcase) {
        ShowcaseEditor(sp)
        GameChip("Hide showcase", selected = false) { showShowcase = false }
    }
    FeaturedSongCard(sp, files, featured, libIdx)
    QuietSection("Top songs")
    if (topRows.isEmpty()) QuietRow("note", "No plays yet")
    else topRows.forEachIndexed { i, (song, file, plays) ->
        val (title, artist) = topMeta[i].first
        val thumb = topMeta[i].second
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}", color = Cream.copy(alpha = .55f),
                fontFamily = Display, fontWeight = FontWeight.Medium,
                fontSize = 14.sp, modifier = Modifier.width(24.dp))
            // Cover thumbnail, not a repeated disc glyph.
            Box(Modifier.size(48.dp).gameSurface(Mat.PanelHi, radius = 12.dp),
                Alignment.Center) {
                if (thumb != null) Image(thumb, null,
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                else ChunkyIcon("disc", Cream.copy(alpha = .7f), 26.dp)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, color = Cream, fontFamily = Display,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(listOf(artist, "$plays ${if (plays == 1) "play" else "plays"}")
                    .filter { it.isNotBlank() }.joinToString("  ·  "),
                    color = Cream.copy(alpha = .68f), fontFamily = Display,
                    fontWeight = FontWeight.Medium, fontSize = 12.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp))
            }
            // V41: the song's medal as an icon, never a word
            val medal = StatMath.medalOf(libIdx.of(file?.name ?: song).bestPct)
            if (medal > 0) MedalIcon(medal, 30.dp, Modifier.padding(start = 8.dp))
        }
        Box(Modifier.fillMaxWidth().height(1.dp)
            .background(Cream.copy(alpha = .10f)))
    }
    // Quiet rows: Account, Personality, Lifetime. Account is this
    // row inside YOU — username, Google/email identities and
    // unlink, friend code, backup (banner never jumps straight
    // to Account). Same onAccount route as before.
    Spacer(Modifier.height(14.dp))
    QuietRow("shield", "Account",
        if (Backend.googleLinked(sp) || Backend.linkedEmail(sp) != null)
            Backend.username(sp)?.takeIf { it.isNotBlank() } ?: ""
        else "Save account — Google or email") { onAccount() }
    if (personality != null) QuietRow(
        "wave", personality.name,
        if ((tot?.attempts ?: 0) >= 10)
            "Rhythm personality · tap to share"
        else "Rhythm personality · ${personality.traits.firstOrNull() ?: ""}",
    ) {
        // V38 poster: one headline, avatar hero, username footer.
        // No blurb, no trait tiles, no repeated personality label.
        if ((tot?.attempts ?: 0) >= 10) vSplitSharePoster(
            ctx, "Share rhythm personality",
            V38PosterSpec(
                category = "Personality",
                headline = personality.name,
                heroValue = personality.traits
                    .firstOrNull { it.startsWith("Average accuracy") }
                    ?.substringAfter("Average accuracy")?.trim() ?: "",
                heroLabel = "average accuracy",
                tiles = listOf(
                    "%,d".format(tot?.attempts ?: 0) to "plays",
                    "%,d".format(totalStars(sp, files)) to "stars earned",
                    "%,d".format(bestCombo) to "best combo",
                ),
            ),
            extraText = "My AfroTap rhythm personality: ${personality.name}.",
        )
    }
    LifetimeTotalsEntry(sp, files)
    QuietSection("Your numbers")
    val tiles = listOf(
        Triple("star", "%,d".format(totalStars(sp, files)), "Stars"),
        Triple("play", "%,d".format(tot?.attempts ?: 0), "Plays"),
        Triple("check", "%,d".format(tot?.completed ?: 0), "Clears"),
        Triple("bolt", "%,d".format(bestCombo), "Best combo"),
    )
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        tiles.forEach { (ic, v, n) ->
            Column(Modifier.weight(1f).gameSurface(Mat.Panel, radius = 18.dp).padding(vertical = 12.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ChunkyIcon(ic, Mat.Rose, 24.dp)
                Text(v, color = Cream, fontFamily = Display,
                    fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1,
                    modifier = Modifier.padding(top = 6.dp))
                // V41: the star icon above already says it
                if (n == "Stars") Spacer(Modifier.height(15.dp))
                else Text(n, color = Cream.copy(alpha = .9f), fontWeight = FontWeight.Medium,
                    fontSize = 11.sp, maxLines = 1)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        listOf(
            Triple("crown", "%,d".format(highestScore), "Highest score"),
            Triple("shield", "%,d".format(tot?.fullCombos ?: 0), "Perfect Runs"),
            Triple("library", "%,d".format(tot?.songs ?: 0), "Songs played"),
            Triple("clock", StatMath.duration(tot?.secs ?: 0.0), "Playing"),
        ).forEach { (ic, v, n) ->
            Column(Modifier.weight(1f).gameSurface(Mat.Panel, radius = 18.dp).padding(vertical = 12.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ChunkyIcon(ic, Mat.Rose, 24.dp)
                Text(v, color = Cream, fontFamily = Display,
                    fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1,
                    modifier = Modifier.padding(top = 6.dp))
                Text(n, color = Cream.copy(alpha = .9f), fontWeight = FontWeight.Medium,
                    fontSize = 11.sp, maxLines = 1)
            }
        }
    }
    QuietSection("Recent achievements")
    if (recent.isEmpty()) QuietRow("trophy", "Nothing earned yet")
    else recent.forEach { u ->
        val def = Ach.BY_ID[u.id]
        if (def != null) QuietRow(def.icon, def.name,
            Ach.labelOf(def, u.tier) + "  ·  " +
                java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault())
                    .format(java.util.Date(u.ts)))
    }
    Spacer(Modifier.height(14.dp))
    QuietRow("ticket", "Edit look") { onEditLook() }
}

/**
 * Style hub: all customization together, equip-only (Fortnite Locker rule).
 * Avatar/banner, collection (tile/record/tap/trail/share frame),
 * and the coin cosmetics (profile frame/note skin/combo/trophy decor) —
 * owned items equip here; unowned coin items show their price and jump to
 * the Store, they are never sold here.
 */
@Composable fun StyleHub(sp: SharedPreferences, files: List<java.io.File>, onStore: () -> Unit) {
    var pickAv by remember { mutableStateOf(false) }
    var showShowcase by remember { mutableStateOf(false) }
    val lv = level(sp); val stars = totalStars(sp, files)
    val name = sp.getString("pname", "Player") ?: "Player"
    if (pickAv) {
        AvatarPickerScreen(sp, stars, name, "${titleForLevel(lv)} · Lv.$lv",
            onClose = { pickAv = false },
            onChanged = { _, _ -> })
        Spacer(Modifier.height(88.dp)) // clear the bottom tab bar + nav inset
        return
    }
    // V22 story order: identity first, then the equip surfaces seen most
    // (collection, note/combo), frames/decor and showcase in the tail.
    // One route to the picker: the Change entry (card avatar is preview).
    Section("Avatar & banner", "ticket")
    // V28: tapping the showcase trophies in Style opens the editor
    // inline under the card, exactly like the YOU header tap.
    IdentityCard(sp, files, onShowcaseTap = { showShowcase = true })
    if (showShowcase) {
        ShowcaseEditor(sp)
        GameChip("Hide showcase", selected = false) { showShowcase = false }
    }
    Entry("ticket", "Change avatar & banner") { pickAv = true }
    Section("Collection", "layers")
    CollectionCarousel(sp, gateStars(sp, files))
    // V41: themed sets + trophy decor, visible in Style/Collection
    ThemedSetsSection(sp, gateStars(sp, files))
    TrophyDecorSection(sp, stars)
    // V36 collection-completion rewards (claim once, restore-safe)
    V36CompletionCard(sp, stars)
    StyleCoinCosmetics(sp, stars, onStore)
}

/** Coin cosmetics in Style: equip what you own; price + Store jump for the rest. */
@Composable private fun StyleCoinCosmetics(sp: SharedPreferences, stars: Int, onStore: () -> Unit) {
    var rev by remember { mutableIntStateOf(0) }
    val themedRev = v41EquipRev // themed-set equip redraws equipped chips
    // Seen in every run first (note skins, combo fx, judgement, lanes,
    // backgrounds), profile-only last; themed sets equip the bundle.
    for (kind in listOf(V13Kind.NOTE, V13Kind.COMBO, V13Kind.JUDGE, V13Kind.FRAME)) {
        val equippedId = remember(kind, rev, themedRev) { v13EquippedId(sp, kind) }
        val items = remember(kind, rev, themedRev) { v13Items(kind).sortedWith(
            compareBy<V13Item>({ if (it.id == equippedId) 0 else if (v13IsOwned(sp, it)) 1 else 2 },
                { v13PriceNow(it) }, { it.needStars })) }
        Section(if (kind == V13Kind.FRAME) "Profile frames" else kind.label, kind.icon)
        CardCarousel(items, height = 204.dp, sidePadding = 64.dp) { item, _ ->
            val owned = v13IsOwned(sp, item)
            val equipped = equippedId == item.id
            GameCard(Modifier.fillMaxWidth(), glow = equipped) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.height(84.dp), Alignment.Center) {
                        if (kind == V13Kind.FRAME) V13FrameRing(item, 58.dp) { Avatar(equippedAvatar(sp, stars), 58.dp) }
                        else if (kind == V13Kind.JUDGE) V36KindPreview(item)
                        else ChunkyIcon(item.icon, item.colors.firstOrNull() ?: Cream, 48.dp)
                    }
                    Text(item.name, color = Cream, fontFamily = Display, fontSize = 15.sp, maxLines = 1,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(10.dp))
                    when {
                        equipped -> GameChip("EQUIPPED", selected = true, iconKind = "check") {}
                        owned -> GameChip("Equip", selected = false) { if (v13Equip(sp, item)) { Sfx.play("equip", .55f); rev++ } }
                        // V36 price-0 gated items show their gate (one source:
                        // v13GateLabel / v13PriceLabel), paid items their price
                        item.price == 0 -> GameChip(v13GateLabel(sp, item) ?: v13PriceLabel(item),
                            selected = false, locked = true) {}
                        else -> GameChip(v13PriceLabel(item), selected = false, iconKind = "gem") { onStore() }
                    }
                }
            }
        }
    }
}

/** Store hub: buy only — balance and cosmetics first (V13ShopScreen),
 *  earn route in the tail. Equipping owned items also works there (V13
 *  shop), but Style is the equip home. */
@Composable fun StoreHub(sp: SharedPreferences, onMissions: () -> Unit) {
    V13ShopScreen(sp)
    Entry("checklist", "Earn in Missions") { onMissions() }
}

/**
 * Missions hub (V22 story order): today's goal and any claimable season
 * bonus first, then weekly/monthly boards, daily shuffle & checklist,
 * Tour road (full route on tap, v11 geometry untouched), challenge cards
 * in the tail.
 */
@Composable fun MissionsHub(sp: SharedPreferences, files: List<java.io.File>, onPlay: (java.io.File) -> Unit) {
    var showDaily by remember { mutableStateOf(false) }
    var showTour by remember { mutableStateOf(false) }
    val stars = totalStars(sp, files)
    val daily = dailyName(sp, files)
    val dailyFile = files.firstOrNull { it.name == daily }
    val done = dailyDone(sp)
    var confirmDaily by remember { mutableStateOf(false) }
    // V16: daily goal asks Play?/Cancel first, never launches on tap
    Entry("flame", if (done) "Daily goal done" else "Daily goal",
        "${daily?.substringBeforeLast('.') ?: "Add a song"} · ${GOALS[(today() % 3).toInt()]} · ${streak(sp)} day streak",
        done = done) { if (dailyFile != null) confirmDaily = true }
    if (confirmDaily && dailyFile != null) DailyGoalConfirm(
        title = dailyFile.name.substringBeforeLast('.'),
        goal = GOALS[(today() % 3).toInt()],
        streakDays = streak(sp), done = done,
        onPlay = { confirmDaily = false; onPlay(dailyFile) },
        onCancel = { confirmDaily = false })
    // V36 daily rewards: 7-day streak chest, once per day
    V36DailyChestCard(sp)
    V13SeasonCard(sp)
    MissionsBoard(sp)
    Entry("calendar", if (showDaily) "Hide daily shuffle & checklist" else "Daily shuffle & checklist") { showDaily = !showDaily }
    if (showDaily) ExtrasScreen(sp, files, onPlay)
    val gStars = gateStars(sp, files)
    val here = VENUES.indices.lastOrNull { tourUnlocked(sp, it, stars) } ?: 0
    val next = VENUES.getOrNull(here + 1)
    Entry("pin", if (showTour) "Hide tour" else "Tour",
        if (next != null) "${VENUES[here].second} · ${(next.first - gStars).coerceAtLeast(0)} stars to ${next.second}" else "Top venue") { showTour = !showTour }
    if (showTour) Tour(maxOf(gStars, VENUES[here].first))
    val refs = remember(files.size) { files.map { f ->
        val info = sp.getString("info_${f.name}", null)?.split("|", limit = 2)
        V13SongRef(f.name, info?.getOrNull(0)?.ifEmpty { null } ?: f.name.substringBeforeLast('.'), info?.getOrNull(1) ?: "")
    } }
    V13ChallengesScreen(sp, refs) { song, _ -> files.firstOrNull { it.name == song }?.let(onPlay) }
}

/**
 * Journey hub: Song Cards first, then Sets/Titles/Library near the top
 * (V35 — no longer buried in an expandable tail), Favourites, Music DNA,
 * Your Journey timeline, Lifetime totals, Trophy Tracks, Wrapped.
 * Wrapped keeps its place after Trophy Tracks. One home per section.
 */
@Composable fun JourneyHub(sp: SharedPreferences, files: List<java.io.File>, onPlay: (java.io.File) -> Unit) {
    var collPart by remember { mutableIntStateOf(0) }
    val lv = level(sp); val stars = totalStars(sp, files)
    val me = rememberMeData(sp)
    SongCardsCarousel(sp, files, onPlay)
    val parts = listOf("chest" to "Sets", "crown" to "Titles", "library" to "Library")
    Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { i, (ic, n) ->
            Row(Modifier.weight(1f)
                .gameSurface(if (collPart == i) Mat.Rose else Mat.Panel, radius = 999.dp)
                .clickable { collPart = i }.padding(vertical = 9.dp),
                Arrangement.Center, Alignment.CenterVertically) {
                ChunkyIcon(ic, Cream.copy(alpha = if (collPart == i) 1f else .7f), 17.dp)
                Text(" $n", color = Cream.copy(alpha = if (collPart == i) 1f else .8f),
                    fontFamily = Display, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
    when (collPart) {
        0 -> Sets(sp, files)
        1 -> TitlesCarousel(sp, stars, lv)
        else -> LibraryStatsCarousel(sp, files)
    }
    JourneyFavourites(me, sp, files)
    JourneyMusicDna(me, sp, files)
    JourneyTimeline(me)
    LifetimeTotalsEntry(sp, files)
    TrophyTracks(sp, files)
    V38WrappedScreen(sp)
}

/** Trophy tracks + badges/cabinet. */
@Composable private fun TrophyTracks(sp: SharedPreferences, files: List<java.io.File>) {
    var showBadges by remember { mutableStateOf(false) }
    val pctx = androidx.compose.ui.platform.LocalContext.current
    val db = remember { HistoryDb.get(pctx) }
    val tot = remember { runCatching { db.totals() }.getOrNull() }
    val bestCombo = remember { runCatching { db.longestCombo() }.getOrDefault(0) }
    // V35: tracks that Records/Your Numbers also show read History
    // totals, so Clears/Notes hit/Perfect Runs/Best combo can never
    // disagree between surfaces. The rest keep their own counters.
    fun trackValue(t: Track): Int = when (t.key) {
        "a_hits" -> tot?.hits ?: sp.getInt(t.key, 0)
        "fin" -> tot?.completed ?: sp.getInt(t.key, 0)
        "a_fcs" -> tot?.fullCombos ?: sp.getInt(t.key, 0)
        "r_combo" -> bestCombo
        else -> sp.getInt(t.key, 0)
    }
    val trackIcons = listOf("target", "finishflag", "shield", "swap", "star", "bolt", "flame", "calendar") // R6-3 no repeats
    Section("Trophy tracks", "trophy")
    CardCarousel(TRACKS.indices.toList(), height = 196.dp, sidePadding = 76.dp) { i, centre ->
        val t = TRACKS[i]; val v = trackValue(t)
        val k = t.steps.count { v >= it }
        val next = t.steps.getOrElse(k) { t.steps.last() }
        Column(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 24.dp).padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(92.dp), Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.width * .40f
                    drawCircle(Brush.verticalGradient(listOf(Color.White.copy(alpha = .20f), Color.White.copy(alpha = .06f)), center.y - r, center.y + r), r, center)
                    drawCircle(TIERS[k].second.copy(alpha = .35f), r, center)
                    drawArc(Color.White.copy(alpha = .18f), 0f, 360f, false, style = Stroke(9f))
                    drawArc(Mat.Gold, -90f, 360f * (v.toFloat() / next).coerceAtMost(1f), false, style = Stroke(9f, cap = StrokeCap.Round))
                    drawArc(Color.White.copy(alpha = .45f), -160f, 70f, false,
                        Offset(center.x - r * .78f, center.y - r * .78f), Size(r * 1.56f, r * 1.56f), style = Stroke(5f, cap = StrokeCap.Round))
                }
                ChunkyIcon(trackIcons[i], Cream, 38.dp)
            }
            Text(t.name, color = Cream, fontFamily = Display, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
            Text("${TIERS[k].first} · ${"%,d".format(v)} / ${"%,d".format(next)}", color = Cream.copy(alpha = .9f), fontWeight = FontWeight.Medium, fontSize = 12.sp)
        }
    }
    Entry("trophy", if (showBadges) "Hide badges & cabinet" else "Badges & cabinet") { showBadges = !showBadges }
    if (showBadges) {
        val sec = SecretsV35.earned(sp)
        val metrics = remember { AchEngine.metrics(db, sp) }
        // V35 merged Secret display: secret badges (SECRETS) and secret
        // achievements are one list, deduped by name — a name found in
        // either source counts once, and stale saved names never push
        // the count past the merged total (20 once the lists reach it).
        val secretDefs = Ach.ALL.filter { it.secret }
        val secretNames = (SECRETS.map { it.first } + secretDefs.map { it.name })
            .distinctBy { it.lowercase() }
        fun secretFound(name: String): Boolean =
            sec.any { it.equals(name, true) } ||
                secretDefs.any { it.name.equals(name, true) &&
                    it.levelOf(it.value(metrics)) > 0 }
        val secretRows = secretNames.map { name ->
            val saved = SECRETS.firstOrNull { it.first.equals(name, true) }
            val def = secretDefs.firstOrNull { it.name.equals(name, true) }
            val found = secretFound(name)
            CollRow(saved?.third ?: def?.icon ?: "moon",
                if (found) name else "???",
                if (found) saved?.second ?: def?.desc ?: "" else "Keep playing to find it",
                done = found, locked = !found)
        }
        Section("Secret", "moon")
        CardCarousel(secretRows, height = 176.dp, sidePadding = 64.dp) { r, _ -> ProfileEntryCard(r) }
        // Song badges, likewise one deduped list with its count in the
        // header (12 once the list reaches it); a badge earned on two
        // copies of one song still counts as that one song.
        val badgeCounts = remember(files) { allSongBadgeCounts(sp) }
        val badgeDefs = BADGES.distinctBy { it.first.lowercase() }
        val badgeRows = badgeDefs.map { (n, rule, ic) ->
            val times = badgeCounts[n] ?: 0
            CollRow(ic, n, if (times > 0) "$rule  ·  ×$times" else rule,
                done = times > 0, locked = times == 0)
        }
        Section("Song badges", "ribbonmedal")
        CardCarousel(badgeRows, height = 176.dp, sidePadding = 64.dp) { r, _ -> ProfileEntryCard(r) }
        TrophyCabinet(sp)
    }
}

/** V37: the duplicate Records carousel is gone. Lifetime totals
 *  (StatsScreen, arrangement kept) is the one home for these numbers. */
@Composable private fun LifetimeTotalsEntry(sp: SharedPreferences, files: List<java.io.File>) {
    var show by remember { mutableStateOf(false) }
    QuietRow("chart", if (show) "Hide lifetime totals" else "Lifetime totals") { show = !show }
    if (show) StatsScreen(sp, files)
}

// V17: thresholds come from the single TOUR_GATES table in Extras.kt.
private val VENUES = listOf("Garage, Ile-Ife", "Osun Grove, Osogbo", "Bukateria, Ibadan", "Cultural Centre, Abeokuta", "Island Club, Lagos", "National Stadium, Lagos", "Arena, Abuja", "Beach Party, Accra", "Arena, Johannesburg", "The O2, London")
    .mapIndexed { i, n -> TOUR_GATES[i] to n }
private val FLIGHT_FROM = 6
/**
 * Tour route (R8-7): v11.13 rendering restored — one full-height road in the
 * page scroll (37 stops, 4 per venue, 58dp per stop), sine curve, venue
 * medallions, minor dots, player marker, labels spread space-between.
 * No inner drag viewport/pan (that is what compressed it). Current
 * burgundy/glass/game-icons styling; venues and gates unchanged.
 */
@Composable fun Tour(stars: Int) {
    val here = VENUES.indexOfLast { stars >= it.first }; val ms = frameMs()
    val per = 4; val stops = (VENUES.size - 1) * per + 1
    val prog = if (here >= VENUES.size - 1) (stops - 1).toFloat() else here * per + per * (stars - VENUES[here].first).toFloat() / (VENUES[here + 1].first - VENUES[here].first)
    val next = VENUES.getOrNull(here + 1)
    Section("Your tour", "pin")
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (next != null) {
            ChunkyIcon("star", Mat.Gold, 16.dp)
            Text("${next.first - stars} to ${next.second}", color = Cream, fontSize = 13.sp)
        } else Text("Top venue", color = Cream, fontSize = 13.sp)
    }
    val h = (stops * 58).dp
    Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(22.dp))
        .background(Brush.verticalGradient(listOf(Color(0xFF2B0A14), Color(0xFF3A0A17), Color(0xFF16060D))))) {
        Canvas(Modifier.fillMaxSize()) {
            val step = size.height / stops
            fun at(i: Int) = Offset(size.width * (.5f + .26f * sin(i * .9f)), size.height - step * (i + .5f))
            // R9-1: one sampled centreline for BOTH roads. Before, the pink
            // travelled stretch ended its fractional segment with a straight
            // lineTo chord while the burgundy road followed the cubic, so pink
            // cut every bend and burgundy peeked out. Now both paths are built
            // from the same de Casteljau samples of the same cubics, and the
            // pink end point is the exact cubic point at prog.
            fun cubicAt(i: Int, t: Float): Offset {
                val a = at(i); val b = at(i + 1); val my = (a.y + b.y) / 2
                val u = 1f - t
                return Offset(
                    u * u * u * a.x + 3 * u * u * t * a.x + 3 * u * t * t * b.x + t * t * t * b.x,
                    u * u * u * a.y + 3 * u * u * t * my + 3 * u * t * t * my + t * t * t * b.y)
            }
            fun roadTo(upto: Float): Path {
                val end = upto.coerceIn(0f, (stops - 1).toFloat())
                val path = Path(); if (end <= 0f) return path; path.moveTo(at(0).x, at(0).y)
                val full = end.toInt().coerceAtMost(stops - 2)
                for (i in 0 until full) for (k in 1..16) { val p = cubicAt(i, k / 16f); path.lineTo(p.x, p.y) }
                val f = end - full
                if (full < stops - 1 && f > 0f) {
                    val steps = (f * 16).toInt()
                    for (k in 1..steps) { val p = cubicAt(full, k / 16f); path.lineTo(p.x, p.y) }
                    val p = cubicAt(full, f); path.lineTo(p.x, p.y)
                }
                return path
            }
            val road = roadTo((stops - 1).toFloat())
            drawPath(road, Color.Black.copy(alpha = .45f), style = Stroke(56f, cap = StrokeCap.Round))
            drawPath(road, Mat.Burgundy, style = Stroke(44f, cap = StrokeCap.Round))
            drawPath(roadTo(prog), Mat.Rose, style = Stroke(44f, cap = StrokeCap.Round))
            drawPath(road, Cream.copy(alpha = .8f), style = Stroke(4f, cap = StrokeCap.Round,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(22f, 20f), (ms / 40f) % 42f)))
            for (i in 0 until stops) { val c = at(i); val major = i % per == 0; val got = i <= prog
                if (major) {
                    drawCircle(Color.Black.copy(alpha = .5f), 38f, c.copy(y = c.y + 4f))
                    drawCircle(if (got) Cream else Color(0xFF2B1420), 34f, c)
                    drawCircle(if (got) Mat.Burgundy else Cream.copy(alpha = .45f), 34f, c, style = Stroke(4f))
                    icon(if (i / per == VENUES.size - 1) "trophy" else "pin", c, 22f,
                        if (got) Mat.Burgundy else Cream.copy(alpha = .55f))
                } else {
                    drawCircle(if (got) Cream else Mat.Burgundy, 11f, c)
                    drawCircle(Color.Black.copy(alpha = .4f), 11f, c, style = Stroke(3f))
                } }
            val lo = prog.toInt().coerceIn(0, stops - 2); val me = cubicAt(lo, (prog - lo).coerceIn(0f, 1f))
            drawCircle(Mat.Rose.copy(alpha = .25f + .1f * sin(ms / 200f)), 52f, me)
            drawCircle(Color(0xFF0B0B0E), 30f, me); drawCircle(Cream, 30f, me, style = Stroke(3f))
            drawCircle(Mat.Rose, 11f, me)
            rotate(ms / 6f % 360f, me) { drawArc(Color.White.copy(alpha = .5f), 0f, 70f, false,
                Offset(me.x - 22f, me.y - 22f), Size(44f, 44f), style = Stroke(4f)) }
            drawRect(Brush.verticalGradient(listOf(Color(0xE016060D), Color.Transparent), 0f, me.y - 60f),
                Offset(0f, 0f), Size(size.width, (me.y - 40f).coerceAtLeast(0f)))
        }
        Column(Modifier.fillMaxSize(), Arrangement.SpaceBetween) {
            for (v in VENUES.indices.reversed()) {
                val left = sin(v * per * .9f) > 0
                Row(Modifier.align(if (left) Alignment.Start else Alignment.End)
                    .padding(horizontal = 14.dp)
                    .gameSurface(if (v <= here) Mat.Burgundy else Color(0xFF1E0E16), radius = 10.dp)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(VENUES[v].second, color = Cream.copy(alpha = if (v <= here) 1f else .75f),
                        fontFamily = Display, fontSize = 12.sp, maxLines = 1)
                    if (v > here) {
                        ChunkyIcon("star", Mat.Gold, 14.dp)
                        Text("${VENUES[v].first}", color = Cream.copy(alpha = .85f),
                            fontFamily = Display, fontSize = 12.sp)
                    }
                    if (v >= FLIGHT_FROM) ChunkyIcon("plane", Mat.Gold.copy(alpha = if (v <= here) 1f else .6f), 15.dp)
                }
            }
        }
    }
}
private val KGoldT: Color get() = Mat.Rose

/** One collection row as a carousel card: icon, title, note, progress,
 *  and an optional claim/action chip (artist-set rewards). */
private class CollRow(val icon: String, val title: String, val note: String,
    val done: Boolean = false, val locked: Boolean = false, val frac: Float = -1f,
    val action: String? = null, val onAction: (() -> Unit)? = null)

@Composable private fun ProfileEntryCard(r: CollRow) {
    Column(Modifier.fillMaxWidth().fillMaxHeight().gameSurface(Mat.Panel, radius = 24.dp).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(52.dp).gameSurface(if (r.done) Mat.Burgundy else Mat.PanelHi, radius = 16.dp), Alignment.Center) {
            ChunkyIcon(if (r.locked) "lock" else r.icon,
                if (r.done) Cream else Gold.copy(alpha = if (r.locked) .5f else 1f), 30.dp)
        }
        Text(r.title, color = Cream.copy(alpha = if (r.locked) .55f else 1f), fontFamily = Display, fontSize = 15.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        if (r.note.isNotEmpty()) Text(r.note, color = Cream.copy(alpha = .9f), fontSize = 12.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 3.dp))
        if (r.frac >= 0f) GameBar(r.frac, Modifier.fillMaxWidth().padding(top = 10.dp), height = 11.dp)
        if (r.action != null && r.onAction != null) {
            Spacer(Modifier.height(10.dp))
            GameChip(r.action, selected = true, iconKind = "gem") { r.onAction.invoke() }
        } else if (r.done) ChunkyIcon("check", Mat.Gold, 22.dp, Modifier.padding(top = 8.dp))
    }
}

private class ArtistSet(val key: String, val artist: String, val songs: Int,
    val fiveStars: Int, val medals: Int, val completeSongs: Int) {
    val complete: Boolean get() = songs > 0 && completeSongs == songs
    val rewardXp: Int get() = maxOf(75, songs * 25)
}

/**
 * Artist sets (V35): an artist with 3+ distinct songs in the library
 * is a set. It completes when every song in it is both 5 stars and
 * medalled (Gold or better); completing one pays a one-time XP reward,
 * claimed from the card and remembered per artist, so adding more of
 * their songs later never pays twice. Claimable sets sort first, then
 * the closest to complete. Duplicate copies of a song count once.
 */
@Composable fun Sets(sp: SharedPreferences, files: List<java.io.File>) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val idx = remember { LibraryIndex.load(c, sp) }
    var claimRev by remember { mutableIntStateOf(0) }
    // dedicated claim set, mirrored into v13_grants (the set account
    // backup already carries) so a restore cannot pay a set twice
    val claimed = remember(claimRev) {
        sp.getStringSet("artist_set_claims_v35", emptySet()).orEmpty() +
            sp.getStringSet("v13_grants", emptySet()).orEmpty()
                .filter { it.startsWith("artist_set_v35:") }
                .map { it.removePrefix("artist_set_v35:") } }
    val info = remember(files) { files.associateWith { songInfo(c, it) } }
    val sets = files
        .groupBy { SongIdentity.artistKey(firstArtist(info[it]?.second ?: "")) }
        .filterKeys { it.isNotEmpty() }
        .mapNotNull { (key, artistFiles) ->
            // one representative per distinct song: the copy with the
            // best stars, then best accuracy
            val reps = artistFiles
                .groupBy { f -> val (t, a) = info[f] ?: (f.name to "")
                    SongIdentity.key(t, a) }
                .values.map { copies -> copies.maxWithOrNull(
                    compareBy<java.io.File>({ songStars(sp, it.name) },
                        { idx.of(it.name).bestPct }))!! }
            if (reps.size < 3) null else {
                val artist = reps.map { firstArtist(info[it]?.second ?: "") }
                    .filter { it.isNotBlank() }
                    .groupingBy { it }.eachCount()
                    .maxByOrNull { it.value }?.key ?: key
                ArtistSet(key, artist, reps.size,
                    fiveStars = reps.count { songStars(sp, it.name) >= 5 },
                    medals = reps.count {
                        StatMath.medalOf(idx.of(it.name).bestPct) > 0 },
                    completeSongs = reps.count {
                        songStars(sp, it.name) >= 5 &&
                            StatMath.medalOf(idx.of(it.name).bestPct) > 0 })
            }
        }
        .sortedWith(compareBy<ArtistSet>(
            { if (it.complete && it.key !in claimed) 0
              else if (!it.complete) 1 else 2 },
            { -(it.completeSongs.toFloat() / it.songs) },
            { -it.songs }, { it.artist.lowercase() }))
    fun claim(set: ArtistSet) {
        val done = sp.getStringSet("artist_set_claims_v35", emptySet())
            .orEmpty().toMutableSet()
        val grants = sp.getStringSet("v13_grants", emptySet())
            .orEmpty().toMutableSet()
        if (!set.complete || set.key in done ||
            "artist_set_v35:${set.key}" in grants) return
        done.add(set.key)
        grants.add("artist_set_v35:${set.key}")
        // persist the claim first: the reward can only ever pay once
        if (sp.edit().putStringSet("artist_set_claims_v35", done)
                .putStringSet("v13_grants", grants).commit()) {
            grantXp(sp, set.rewardXp)
            // V36: first completed artist set unlocks Mic Drop judgement
            v36GrantItem(sp, "judge_mic")
            Sfx.play("unlock", .55f)
            claimRev++
        }
    }
    val rows = if (sets.isEmpty()) listOf(CollRow("chest", "No artist set yet",
        "3 songs by one artist", frac = 0f))
    else sets.map { set ->
        val isClaimed = set.key in claimed
        // V41: no counts on the card — the bar carries progress
        CollRow("mic", set.artist,
            when {
                set.complete && isClaimed -> "Set complete · reward claimed"
                set.complete -> "Set complete"
                else -> ""
            },
            done = set.complete,
            frac = set.completeSongs.toFloat() / set.songs,
            action = if (set.complete && !isClaimed)
                "Claim ${set.rewardXp} XP" else null,
            onAction = if (set.complete && !isClaimed) ({ claim(set) }) else null)
    }
    Section("Artist sets", "chest")
    CardCarousel(rows, height = 216.dp, sidePadding = 64.dp) { r, _ -> ProfileEntryCard(r) }
}

/** Title ladder (V35): current title and the next one up front with
 *  XP progress between the rungs, then the whole ladder and toured
 *  venues, carousel-grouped. */
@Composable private fun TitlesCarousel(sp: SharedPreferences, stars: Int, lv: Int) {
    val xp = xpOf(sp)
    val current = TITLES.lastOrNull { lv >= it.first } ?: TITLES.first()
    val next = TITLES.firstOrNull { lv < it.first }
    fun xpForLevel(need: Int) = 100 * (need - 1) * (need - 1)
    val frac = if (next == null) 1f else
        ((xp - xpForLevel(current.first)).toFloat() /
            (xpForLevel(next.first) - xpForLevel(current.first)))
            .coerceIn(0f, 1f)
    // V42: the title card is just the title — no story,
    // no current/next lines, no progress bar.
    val summary = CollRow("crown", current.second, "",
        done = next == null, frac = -1f)
    // V37 temp unlock: every title/venue shows unlocked for visual
    // testing; the current title itself still follows real level.
    val rows = listOf(summary) + TITLES.map { (need, n) -> CollRow(
        if (need == current.first) "crown" else "trophy", n, when {
            need == current.first -> "Current · Lv.$need"
            TempUnlock.allows(lv >= need) -> "Unlocked · Lv.$need"
            next != null && need == next.first -> "Next · reach Lv.$need"
            else -> "Reach Lv.$need"
        },
        done = TempUnlock.allows(lv >= need),
        locked = !TempUnlock.allows(lv >= need),
        frac = if (next != null && need == next.first) frac else -1f) } +
        VENUES.filter { TempUnlock.allows(stars >= it.first) }
            .map { CollRow("pin", "Toured: ${it.second}", "", done = true) }
    Section("Titles", "crown")
    CardCarousel(rows, height = 196.dp, sidePadding = 64.dp) { r, _ -> ProfileEntryCard(r) }
}

/**
 * Your library (V35): top genre, top artist, unplayed, medal spread,
 * playlists and storage as cards. Song counts are distinct songs
 * (duplicate copies count once); storage is every song file's bytes.
 * Favourites live in their own Journey section, not repeated here.
 */
@Composable private fun LibraryStatsCarousel(sp: SharedPreferences, files: List<java.io.File>) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val idx = remember { LibraryIndex.load(ctx, sp) }
    val info = remember(files) { files.associateWith { songInfo(ctx, it) } }
    // one representative per distinct song, best copy wins
    val reps = files.groupBy { f -> val (t, a) = info[f] ?: (f.name to "")
            SongIdentity.key(t, a) }
        .values.map { copies -> copies.maxWithOrNull(
            compareBy<java.io.File>({ idx.of(it.name).bestPct },
                { idx.of(it.name).plays }))!! }
    val total = reps.size
    fun share(n: Int) = if (total == 0) 0f else n.toFloat() / total

    val topGenre = reps.mapNotNull { f ->
            genreOf(sp, f.name, info[f]?.second ?: "")?.canonical }
        .groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
            .thenBy { it.key }).firstOrNull()
    val topArtist = reps
        .groupBy { SongIdentity.artistKey(firstArtist(info[it]?.second ?: "")) }
        .filterKeys { it.isNotEmpty() }
        .map { (_, songs) ->
            val name = songs.map { firstArtist(info[it]?.second ?: "") }
                .filter { it.isNotBlank() }.groupingBy { it }.eachCount()
                .maxByOrNull { it.value }?.key ?: ""
            Triple(name, songs.size, songs.sumOf { idx.of(it.name).plays })
        }
        .sortedWith(compareByDescending<Triple<String, Int, Int>> { it.second }
            .thenByDescending { it.third }.thenBy { it.first.lowercase() })
        .firstOrNull()
    val unplayed = reps.count { idx.of(it.name).plays == 0 }
    val medalCounts = StatMath.medalCounts(reps.map { idx.of(it.name).bestPct })
    val medalled = medalCounts.drop(1).sum()
    val playlistNames = (sp.getString("pl_names", "") ?: "")
        .split("\u001F").filter { it.isNotEmpty() }.distinct()
    val fileNames = files.map { it.name }.toSet()
    val listed = playlistNames.flatMap {
            sp.getStringSet("pl_$it", emptySet()).orEmpty() }
        .filter { it in fileNames }.toSet().size
    val favourites = sp.getStringSet("fav_songs", emptySet()).orEmpty()
        .count { it in fileNames }
    val bytes = files.sumOf { runCatching { it.length() }.getOrDefault(0L) }
    fun sizeText(b: Long): String = when {
        b >= 1_000_000_000L -> "%.1f GB".format(b / 1e9)
        b >= 10_000_000L -> "%.0f MB".format(b / 1e6)
        b >= 1_000_000L -> "%.1f MB".format(b / 1e6)
        b >= 1_000L -> "%.0f KB".format(b / 1e3)
        else -> "$b B"
    }
    val rows = listOf(
        CollRow("cassette", topGenre?.key ?: "No genre yet",
            if (topGenre == null) "Top genre"
            else "Top genre · ${topGenre.value} of $total songs",
            frac = share(topGenre?.value ?: 0)),
        CollRow("mic", topArtist?.first?.ifBlank { "No artist yet" } ?: "No artist yet",
            if (topArtist == null) "Top artist"
            else "Top artist · ${topArtist.second} songs · ${topArtist.third} plays",
            frac = share(topArtist?.second ?: 0)),
        CollRow("play", "Unplayed",
            "$unplayed of $total songs not played yet",
            done = total > 0 && unplayed == 0, frac = share(unplayed)),
        CollRow("ribbonmedal", "Medals", "",
            done = total > 0 && medalled == total, frac = share(medalled)),
        CollRow("list", "Playlists",
            "${playlistNames.size} playlists · $listed songs listed\n" +
                "$favourites favourites"),
        CollRow("library", sizeText(bytes),
            "Storage · ${files.size} song files" +
                if (files.isNotEmpty())
                    " · avg ${sizeText(bytes / files.size)}" else ""))
    Section("Your library", "library")
    CardCarousel(rows, height = 196.dp, sidePadding = 64.dp) { r, _ -> ProfileEntryCard(r) }
}

// Song-card stages: cardStage/STAGE_LABEL/STAGE_COLOR in ProfileMe.kt,
// on the one StatMath medal ladder (Gold/Platinum/Diamond/Diamond Perfect).

/** One song card tile (Journey carousel + YOU featured share the stage
 *  colours/labels and the SongCardPopup on tap; tap never plays). */
@Composable private fun SongCardTile(f: java.io.File, r: LibRow, selected: Boolean,
    modifier: Modifier = Modifier, onTap: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val stage = cardStage(r)
    val thumb = remember(f.name) { loadThumb(ctx, f.name) }
    val (t1, _) = remember(f.name) { songInfo(ctx, f) }
    Column(modifier.height(123.dp)
        .gameSurface(if (selected) Mat.PanelHi else Mat.Panel, radius = 18.dp)
        .then(if (selected) Modifier.border(1.5.dp, Mat.Rose, RoundedCornerShape(18.dp)) else Modifier)
        .clickable { onTap() }.padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp).gameSurface(Color(0xFF160A10), radius = 23.dp), Alignment.Center) {
            if (thumb != null) Image(thumb, null, Modifier.size(42.dp).clip(CircleShape),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else ChunkyIcon("disc", STAGE_COLOR[stage], 28.dp)
        }
        Text(t1, color = Cream, fontSize = 11.sp, maxLines = 2, lineHeight = 13.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.weight(1f))
        if (stage >= 3) MedalIcon(stage - 2, 20.dp)
        else Text(STAGE_LABEL[stage].uppercase(), color = STAGE_COLOR[stage], fontFamily = Display,
            fontSize = 9.sp, letterSpacing = 1.sp, maxLines = 1)
    }
}

/**
 * Featured song card (YOU page, R20): your best/medal song — highest card
 * stage, then best accuracy, then plays — as one wide card under the
 * header. Tap opens the same SongCardPopup as the Journey carousel;
 * the full Song Cards carousel stays Journey #1.
 */
@Composable private fun FeaturedSongCard(
    sp: SharedPreferences, files: List<java.io.File>,
    best: java.io.File?, idx: LibraryIndex,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var picked by remember { mutableStateOf<java.io.File?>(null) }
    QuietSection("Featured song")
    if (best == null) {
        QuietRow("cards", "No featured song yet")
        return
    }
    val r = idx.of(best.name); val stage = cardStage(r)
    val thumb = remember(best.name) { loadThumb(ctx, best.name) }
    val (title, artist) = remember(best.name) { songInfo(ctx, best) }
    val bestRun = songBest(sp, best.name)
    Row(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 20.dp)
        .border(1.5.dp, STAGE_COLOR[stage].copy(alpha = .65f), RoundedCornerShape(20.dp))
        .clickable { picked = best }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(72.dp).gameSurface(Color(0xFF160A10), radius = 36.dp), Alignment.Center) {
            if (thumb != null) Image(thumb, null, Modifier.size(66.dp).clip(CircleShape),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else ChunkyIcon("disc", STAGE_COLOR[stage], 42.dp)
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(title, color = Cream, fontFamily = Display,
                fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                lineHeight = 20.sp, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (artist.isNotBlank()) Text(artist, color = Cream.copy(alpha = .9f),
                fontWeight = FontWeight.Medium, fontSize = 12.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stage >= 3) MedalIcon(stage - 2, 22.dp)
                else Text(STAGE_LABEL[stage].uppercase(), color = STAGE_COLOR[stage],
                    fontFamily = Display, fontSize = 10.sp, letterSpacing = 1.sp, maxLines = 1)
                Stars(bestRun?.first ?: 0, 13.sp)
                if (bestRun != null) Text("%,d".format(bestRun.second), color = Cream,
                    fontFamily = Display, fontSize = 13.sp, maxLines = 1)
            }
        }
        ChunkyIcon("cards", STAGE_COLOR[stage], 24.dp)
    }
    picked?.let { f -> SongCardPopup(sp, f, idx.of(f.name)) { picked = null } }
}

/**
 * Song cards, carousel-grouped four to a page (R2-3) instead of the long grid.
 * Best/medal cards first. Tap a card for its popup — tap never plays directly.
 */
@Composable private fun SongCardsCarousel(sp: SharedPreferences, files: List<java.io.File>, onPlay: (java.io.File) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val idx = remember { LibraryIndex.load(ctx, sp) }
    var picked by remember { mutableStateOf<java.io.File?>(null) }
    Section("Song cards", "cards")
    if (files.isEmpty()) { Entry("note", "No songs yet"); return }
    val sorted = remember(files.size) { files.sortedWith(
        compareByDescending<java.io.File> { cardStage(idx.of(it.name)) }
            .thenByDescending { idx.of(it.name).bestPct }
            .thenByDescending { idx.of(it.name).plays }) }
    CardCarousel(sorted.take(40).chunked(4), height = 254.dp, sidePadding = 44.dp) { page, _ ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            page.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    pair.forEach { f ->
                        SongCardTile(f, idx.of(f.name), picked == f, Modifier.weight(1f)) { picked = f }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (page.size <= 2) Spacer(Modifier.height(123.dp))
        }
    }
    // R3-4: stats in a popup again (blurred-cover backdrop), no Play button
    picked?.let { f -> SongCardPopup(sp, f, idx.of(f.name)) { picked = null } }
}
