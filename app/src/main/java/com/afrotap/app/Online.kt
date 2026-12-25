package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * V22 online pages. Coordinator entry points (all state self-contained,
 * guest auto-connects on open, errors read plain "Offline"):
 *
 *   OnlineAutoConnect(sp, onUsernameChanged)          // first launch
 *   FriendsPage(sp, onChallenge = { key, title, artist -> ... })
 *   PopularSongsPage(sp, onPick = { title, artist -> ... })
 *   TournamentPage(sp, onPlay = { key, title, artist -> ... })
 *   OnlineHubPage(sp, onChallenge, onPickPopular, onPlayTournament)
 *
 * V34: History tab = server-backed race match history
 * (MATCH_HISTORY.sql, MatchHistoryPage in Race.kt); the Race
 * tab carries its entry card. Rooms are destroyed after both
 * players leave and a room over 4 hours old is not joinable.
 * V30: online challenge is server-backed (NOTIFICATIONS.sql) —
 * Challenge on a friend sends them your best score to beat;
 * they are notified in-app, and you are notified when beaten.
 * The offline share-code challenges elsewhere are untouched.
 * Challenge / tournament play: coordinator routes to the song (play if
 * in library, else Find Songs download), then on results queues the
 * score as usual and, for tournaments, also
 * Backend.queueTournamentScore(sp, Backend.scoreBody(...)).
 * Account linking UI is OnlineCard in Backend.kt (Settings).
 * V24: OnlineAutoConnect also flushes the offline score queue
 * the moment connectivity returns (network callback + retry).
 * game-icons only; titles wrap; no story text.
 */

/**
 * First-launch auto-connect + offline-queue flush on reconnect:
 * a default-network callback fires the moment connectivity
 * returns (scores earned offline submit then, no app restart),
 * and a slow retry covers rate-limit/backoff leftovers while
 * the app stays open. Errors stay plain "Offline" — nothing
 * here ever surfaces to the player.
 */
@Composable
fun OnlineAutoConnect(
    sp: SharedPreferences,
    onUsernameChanged: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        if (onUsernameChanged != null) Backend.onUsernameChanged = onUsernameChanged
        withContext(Dispatchers.IO) { Backend.autoConnect(sp) }
    }
    DisposableEffect(Unit) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // connect() also flushes the queue; autoConnect
                // swallows failure and the retry loop covers it
                Thread { Backend.autoConnect(sp) }.start()
            }
        }
        try { cm?.registerDefaultNetworkCallback(callback) }
        catch (e: Exception) { /* retry loop below still covers */ }
        onDispose {
            try { cm?.unregisterNetworkCallback(callback) }
            catch (e: Exception) { }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            // V26: keep retrying guest connect until a friend code
            // exists (fresh install / first-open failure), and flush
            // queued scores on the same beat.
            if (Backend.friendCode(sp).isNullOrBlank() ||
                Backend.restorePending(sp))
                withContext(Dispatchers.IO) { Backend.autoConnect(sp) }
            else if (Backend.pendingScores(sp) > 0)
                withContext(Dispatchers.IO) { Backend.flushQueue(sp) }
        }
    }
}

@Composable
fun OnlineHubPage(
    sp: SharedPreferences,
    onChallenge: (songKey: String, title: String, artist: String) -> Unit,
    onPickPopular: (title: String, artist: String) -> Unit,
    onPlaySong: (java.io.File) -> Unit = {},
    onPlayTournament: (songKey: String, title: String, artist: String) -> Unit,
    // V28 live race: friend-profile Race button + Race tab.
    onRace: ((friendId: String, username: String) -> Unit)? = null,
    onOpenRace: ((RaceRequest) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var tab by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
            .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GameChip("Friends", tab == 0, iconKind = "user") { tab = 0 }
            GameChip("Race", tab == 1, iconKind = "bolt") { tab = 1 }
            GameChip("Ranked", tab == 6, iconKind = "crown") { tab = 6 }
            GameChip("History", tab == 2, iconKind = "clock") { tab = 2 }
            GameChip("Challenges", tab == 3, iconKind = "target") { tab = 3 }
            GameChip("Popular", tab == 4, iconKind = "chart") { tab = 4 }
            GameChip("Tournament", tab == 5, iconKind = "trophy") { tab = 5 }
        }
        when (tab) {
            0 -> FriendsPage(sp, onChallenge, onRace)
            1 -> RaceHomePage(sp, onOpenRace,
                onOpenHistory = { tab = 2 })
            2 -> MatchHistoryPage(sp)
            3 -> ChallengesPage(sp, onPlaySong = { title, artist ->
                onChallenge("", title, artist)
            })
            4 -> PopularSongsPage(sp, onPickPopular, onPlaySong)
            6 -> RankedPage(sp, onOpenRace)
            else -> TournamentPage(sp, onPlayTournament)
        }
    }
}

// ---------- shared bits ----------
private fun fmt(n: Int): String = NumberFormat.getIntegerInstance(Locale.US).format(n)

@Composable
private fun OnlineField(value: String, hint: String, onChange: (String) -> Unit) {
    Box(Modifier.fillMaxWidth()
        .gameSurface(Color(0xFF160A10), radius = 14.dp)
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty())
            Text(hint, color = Mat.Cream.copy(alpha = .78f), fontSize = 13.sp)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = TextStyle(color = Mat.Cream, fontSize = 13.sp),
            cursorBrush = SolidColor(Mat.Rose))
    }
}

@Composable
private fun IconChip(kind: String, done: Boolean = false) {
    Box(Modifier.size(42.dp).gameSurface(if (done) Mat.Burgundy else Mat.PanelHi, radius = 13.dp),
        Alignment.Center) {
        ChunkyIcon(kind, if (done) Mat.OnAccent else Mat.Rose, 26.dp)
    }
}

@Composable
private fun StarsRow(stars: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(5) { i ->
            ChunkyIcon("star",
                if (i < stars) Mat.Gold
                else if (Mat.light) Mat.Plum.copy(alpha = .28f)
                else Color.White.copy(alpha = .18f), 13.dp)
        }
    }
}

@Composable
private fun OfflineRetry(onRetry: () -> Unit) {
    GameCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip("swap")
            Text("Offline", color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                modifier = Modifier.padding(start = 12.dp).weight(1f))
            GameChip("Retry", selected = false, iconKind = "swap") { onRetry() }
        }
    }
}

@Composable
private fun LoadingCard() {
    GameCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip("disc")
            Text("Loading…", color = Mat.Cream.copy(alpha = .8f), fontSize = 14.sp,
                modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun EmptyCard(icon: String, text: String) {
    GameCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(icon)
            Text(text, color = Mat.Cream.copy(alpha = .85f), fontFamily = Display,
                fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** Rank + title/artist (wrapping) + right column; whole row tappable. */
@Composable
private fun SongRow(
    rank: Int?, title: String, artist: String,
    rightTop: String, rightBottom: String? = null,
    stars: Int? = null, highlight: Boolean = false, medal: Int = 0,
    onClick: (() -> Unit)? = null,
) {
    GameCard(if (onClick != null) Modifier.clickable { onClick() } else Modifier,
        glow = highlight) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (rank != null) {
                Box(Modifier.size(42.dp)
                    .gameSurface(if (rank <= 3) Mat.Burgundy else Mat.PanelHi, radius = 13.dp),
                    Alignment.Center) {
                    Text("$rank", color = if (rank <= 3) Mat.OnAccent else Mat.Cream,
                        fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                    maxLines = 3)
                if (artist.isNotBlank())
                    Text(artist, color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                        maxLines = 2)
                if (stars != null) {
                    Spacer(Modifier.height(4.dp)); StarsRow(stars)
                }
            }
            Column(horizontalAlignment = Alignment.End,
                modifier = Modifier.padding(start = 10.dp)) {
                Text(rightTop, color = Mat.Rose, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                    maxLines = 2)
                if (medal > 0) MedalIcon(medal, 26.dp,
                    Modifier.padding(top = 4.dp))
                else if (rightBottom != null)
                    Text(rightBottom, color = Mat.Cream.copy(alpha = .82f),
                        fontSize = 11.sp, maxLines = 2)
            }
        }
    }
}

// ---------- friends ----------
private data class Friend(
    val id: String, val username: String, val avatarId: String?,
    val songs: Int, val stars: Int,
    val bannerId: Int? = null, val level: Int? = null,
)

private fun parseFriends(a: JSONArray): List<Friend> =
    (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        Friend(o.optString("id"), o.optString("username"),
            o.optString("avatar_id").takeIf { it.isNotBlank() && it != "null" },
            o.optInt("songs_played"), o.optInt("total_stars"),
            if (o.has("banner_id") && !o.isNull("banner_id"))
                o.optInt("banner_id") else null,
            if (o.has("level") && !o.isNull("level"))
                o.optInt("level") else null)
    }.filter { it.id.isNotBlank() }

@Composable
fun FriendsPage(
    sp: SharedPreferences,
    onChallenge: (songKey: String, title: String, artist: String) -> Unit,
    // RACE HOOK: see OnlineHubPage.
    onRace: ((friendId: String, username: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var friends by remember { mutableStateOf<List<Friend>?>(null) }
    var offline by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var codeIn by remember { mutableStateOf("") }
    var myCode by remember { mutableStateOf(Backend.friendCode(sp) ?: "") }
    var open by remember { mutableStateOf<Friend?>(null) }

    fun load() {
        offline = false
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                // V28 star sync: push our fresh totals before reading
                // the list, so friends see current stars both ways.
                Backend.syncProfileSnapshot(sp, force = true)
                val list = parseFriends(Backend.friends(sp))
                withContext(Dispatchers.Main) {
                    friends = list; myCode = Backend.friendCode(sp) ?: myCode
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { offline = true }
            }
        }
    }
    // Fresh on every open/return, not a stale first-load list.
    LaunchedEffect(appResumes) { load() }

    val detail = open
    if (detail != null) {
        FriendDetail(sp, detail, onChallenge, onRace,
            onBack = { open = null },
            onRemoved = { open = null; load() },
            modifier = modifier)
        return
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Friends", "user")
        if (myCode.isNotEmpty()) {
            GameCard(Modifier.clickable {
                clipboard.setText(AnnotatedString(myCode)); status = "Code copied"
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconChip("share")
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("Your code", color = Mat.Cream.copy(alpha = .82f), fontSize = 11.sp)
                        Text(myCode.chunked(4).joinToString("-"), color = Mat.Cream,
                            fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 20.sp, letterSpacing = 2.sp)
                    }
                    ChunkyIcon("share", Mat.Rose, 22.dp)
                }
            }
        }
        GameCard {
            OnlineField(codeIn, "Friend code XXXX-XXXX") {
                codeIn = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(9)
            }
            Spacer(Modifier.height(8.dp))
            GameButton(if (busy) "…" else "Add friend", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = !busy && codeIn.replace("-", "").length == 8,
                iconKind = "plus") {
                busy = true; status = ""
                scope.launch(Dispatchers.IO) {
                    val msg = try {
                        "Added " + Backend.addFriend(sp, codeIn.replace("-", ""))
                    } catch (e: Exception) { Backend.friendlyError(e) }
                    withContext(Dispatchers.Main) {
                        busy = false; status = msg
                        if (msg.startsWith("Added")) { codeIn = ""; load() }
                    }
                }
            }
            if (status.isNotEmpty()) Text(status, color = Mat.Rose, fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp))
        }
        when {
            offline -> OfflineRetry { load() }
            friends == null -> LoadingCard()
            friends!!.isEmpty() -> EmptyCard("user", "No friends yet")
            else -> friends!!.forEach { f ->
                GameCard(Modifier.clickable { open = f }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val av = f.avatarId?.toIntOrNull()
                        if (av != null && av in 0..29) AvatarImage(av, 42.dp)
                        else IconChip("user")
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(f.username, color = Mat.Cream, fontFamily = Display,
                                fontSize = 15.sp, maxLines = 2)
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(listOfNotNull(
                                    f.level?.let { "Lv.$it" },
                                    "${f.songs} songs",
                                ).joinToString(" · "),
                                    color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp)
                                ChunkyIcon("star", Mat.Gold, 14.dp)
                                Text("${f.stars}", color = Mat.Cream.copy(alpha = .82f),
                                    fontSize = 12.sp)
                            }
                        }
                        ChunkyIcon("chevR", Mat.Rose, 22.dp)
                    }
                }
            }
        }
        Spacer(Modifier.height(110.dp)) // tab-bar clearance
    }
}

@Composable
private fun FriendDetail(
    sp: SharedPreferences,
    friend: Friend,
    onChallenge: (songKey: String, title: String, artist: String) -> Unit,
    // RACE HOOK (V28): wired by the race build; null shows plain
    // "Race not ready yet" instead of a dead button.
    onRace: ((friendId: String, username: String) -> Unit)?,
    onBack: () -> Unit,
    onRemoved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf<JSONObject?>(null) }
    var state by remember { mutableStateOf("loading") } // loading|ok|offline|setup
    var raceNote by remember { mutableStateOf("") }
    // V30 server challenge: my best scores are the targets I
    // can send this friend to beat.
    var myScores by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var pickingChallenge by remember { mutableStateOf(false) }
    var challengeBusy by remember { mutableStateOf(false) }

    fun load() {
        state = "loading"
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                Backend.syncProfileSnapshot(sp, force = true)
                // Fresh read every open/return: stars/level/banner
                // are whatever the friend last submitted, never the
                // stale list row this page was opened from.
                val p = Backend.friendProfile(sp, friend.id)
                val mine = runCatching { Backend.myScores(sp, 50) }
                    .getOrDefault(JSONArray())
                withContext(Dispatchers.Main) {
                    profile = p; state = "ok"
                    myScores = (0 until mine.length())
                        .mapNotNull { mine.optJSONObject(it) }
                        .sortedByDescending { it.optInt("score") }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    state = if (Backend.isNotSetup(e)) "setup" else "offline"
                }
            }
        }
    }
    LaunchedEffect(friend.id, appResumes) { load() }

    fun JSONObject?.intOrNull(key: String): Int? =
        if (this != null && has(key) && !isNull(key)) optInt(key) else null
    fun JSONObject?.strOrNull(key: String): String? =
        this?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }

    val username = profile.strOrNull("username") ?: friend.username
    val avatarId = profile.strOrNull("avatar_id")?.toIntOrNull()
        ?: friend.avatarId?.toIntOrNull()
    val bannerId = profile.intOrNull("banner_id") ?: friend.bannerId
    val level = profile.intOrNull("level") ?: friend.level
    val levelTitle = profile.strOrNull("level_title")
        ?: level?.let { lv -> TITLES.lastOrNull { lv >= it.first }?.second }
    val stars = profile.intOrNull("total_stars") ?: friend.stars
    val songsPlayed = profile.intOrNull("songs_played") ?: friend.songs
    val showcase = profile.strOrNull("showcase")
    val scores = profile?.optJSONArray("scores") ?: JSONArray()
    // Medals: snapshot counts when present, else counted from the
    // server score rows' medal field. Nothing invented.
    val medalCounts = run {
        val arr = profile?.optJSONArray("medal_counts")
        if (arr != null && arr.length() >= 4)
            IntArray(4) { arr.optInt(it) }
        else {
            val names = listOf("gold", "platinum", "diamond", "diamond_perfect")
            IntArray(4) { m ->
                (0 until scores.length()).count {
                    scores.optJSONObject(it)?.optString("medal") == names[m]
                }
            }
        }
    }
    val dna = run {
        val arr = profile?.optJSONArray("dna")
        if (arr == null) emptyList()
        else (0 until arr.length()).mapNotNull {
            arr.optString(it).takeIf { t -> t.isNotBlank() }
        }
    }
    val recent = run {
        val arr = profile?.optJSONArray("recent")
        if (arr != null && arr.length() > 0)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        else (0 until scores.length()).mapNotNull { scores.optJSONObject(it) }
            .sortedByDescending { it.optString("updated_at") }.take(5)
    }
    fun sendChallenge(row: JSONObject) {
        if (challengeBusy) return
        challengeBusy = true; raceNote = ""
        scope.launch(Dispatchers.IO) {
            val msg = try {
                Backend.createChallenge(sp, friend.id,
                    row.optString("song_key"), row.optString("title"),
                    row.optString("artist"), row.optInt("score"))
                "Challenge sent to $username"
            } catch (e: Exception) {
                if (Backend.isNotSetup(e))
                    "Challenges not set up yet"
                else Backend.friendlyError(e)
            }
            withContext(Dispatchers.Main) {
                challengeBusy = false; raceNote = msg
                pickingChallenge = false
            }
        }
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            GameIconButton("chevL", size = 44.dp) { onBack() }
            Spacer(Modifier.weight(1f))
            GameIconButton("x", color = Color(0xFF4A1420),
                iconColor = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A), size = 40.dp) {
                scope.launch(Dispatchers.IO) {
                    try { Backend.removeFriend(sp, friend.id) } catch (e: Exception) { }
                    withContext(Dispatchers.Main) { onRemoved() }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // Identity card: their banner, avatar, level/title, showcase.
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .border(1.dp, Color.White.copy(alpha = .22f), RoundedCornerShape(24.dp))) {
            if (bannerId != null)
                BannerBackground(bannerId, Modifier.matchParentSize())
            else Box(Modifier.matchParentSize()
                .gameSurface(Mat.PanelHi, radius = 24.dp))
            Column(Modifier.padding(16.dp)) {
                // V41 header, same as own profile: username / title /
                // medal icon left, star count + trophy-decor
                // showcase right, compact so neither squeezes.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        if (avatarId != null && avatarId in 0..29)
                            AvatarImage(avatarId, 60.dp)
                        else IconChip("user")
                        if (level != null) Box(
                            Modifier.align(Alignment.BottomEnd).size(28.dp)
                                .gameSurface(Mat.Gold, radius = 14.dp),
                            Alignment.Center) {
                            Text("$level", color = Mat.Plum,
                                fontFamily = Display, fontSize = 12.sp)
                        }
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        // V29: banner art is dark in both themes —
                        // name/title are cream (OnAccent), never
                        // Mat.Cream, which flips to plum in light
                        // and vanished on the burgundy banner.
                        Text(username, color = Mat.OnAccent, fontFamily = Display,
                            fontSize = 21.sp, maxLines = 2)
                        Row(Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (levelTitle != null) Text(levelTitle,
                                color = Mat.OnAccent.copy(alpha = .92f), fontSize = 14.sp,
                                fontWeight = FontWeight.Medium, maxLines = 2,
                                modifier = Modifier.weight(1f, fill = false))
                            val bestMedal = (4 downTo 1)
                                .firstOrNull { medalCounts[it - 1] > 0 } ?: 0
                            if (bestMedal > 0) MedalIcon(bestMedal, 24.dp,
                                Modifier.padding(start = 7.dp))
                        }
                    }
                    Column(Modifier.padding(start = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // bright gold on the banner in both themes
                            // (light Mat.Gold is deepened for white)
                            ChunkyIcon("star", Color(0xFFFFC53D), 24.dp)
                            Text(" $stars", color = Color(0xFFFFC53D),
                                fontFamily = Display, fontSize = 21.sp)
                        }
                        Spacer(Modifier.height(9.dp))
                        // Decor around the showcase; icon tap opens
                        // its name/details popup.
                        ShowcaseWithDecorOf(showcase ?: "", 22.dp)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            // Diamond Perfect lives in the medal breakdown below
            // only — it was duplicated in this row (V29).
            listOf(
                Triple("star", fmt(stars), ""),
                Triple("disc", fmt(songsPlayed), "Songs"),
                Triple("ribbonmedal", fmt(medalCounts.sum()), ""),
            ).forEach { (icon, value, label) ->
                Column(Modifier.weight(1f).gameSurface(Mat.Panel, radius = 18.dp)
                    .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    ChunkyIcon(icon, Mat.Rose, 24.dp)
                    Text(value, color = Mat.Cream, fontFamily = Display,
                        fontSize = 18.sp, maxLines = 1,
                        modifier = Modifier.padding(top = 6.dp))
                    if (label.isNotEmpty()) Text(label,
                        color = Mat.Cream.copy(alpha = .9f),
                        fontWeight = FontWeight.Medium, fontSize = 10.sp,
                        maxLines = 2)
                    else Spacer(Modifier.height(13.dp))
                }
            }
        }
        if (medalCounts.any { it > 0 }) {
            Spacer(Modifier.height(8.dp))
            // V41: Diamond Perfect down to Gold, icons not words
            MedalCountTiles { medal -> medalCounts[medal - 1] }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            GameButton("Challenge", Modifier.weight(1f),
                color = Mat.Burgundy, iconKind = "target",
                enabled = !challengeBusy) {
                if (myScores.isEmpty())
                    raceNote = "Play a song online first"
                else pickingChallenge = true
            }
            GameButton("Race", Modifier.weight(1f),
                color = Mat.PanelHi, textColor = Mat.Cream,
                iconKind = "bolt") {
                // RACE HOOK entry point.
                if (onRace != null) onRace(friend.id, username)
                else raceNote = "Race not ready yet"
            }
        }
        if (raceNote.isNotEmpty()) Text(raceNote, color = Mat.Rose,
            fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        if (dna.isNotEmpty()) {
            Section("Music DNA", "wave")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dna.take(4).forEach { tag ->
                    GameChip(tag, selected = true) {}
                }
            }
        }
        when (state) {
            "loading" -> { Section("Top songs", "trophy"); LoadingCard() }
            "offline" -> { Section("Top songs", "trophy"); OfflineRetry { load() } }
            "setup" -> { Section("Top songs", "trophy")
                EmptyCard("trophy", "Not set up yet") }
            else -> {
                if (recent.isNotEmpty()) {
                    Section("Recent", "clock")
                    recent.take(5).forEach { r ->
                        SongRow(
                            rank = null,
                            title = r.optString("title"),
                            artist = r.optString("artist"),
                            rightTop = fmt(r.optInt("score")),
                            stars = if (r.has("stars")) r.optInt("stars")
                                else null,
                            medal = v41MedalFromName(r.optString("medal")),
                        )
                    }
                }
                Section("Top songs", "trophy")
                if (scores.length() == 0) EmptyCard("note", "No scores yet")
                else (0 until minOf(scores.length(), 10)).forEach { i ->
                    val s = scores.optJSONObject(i) ?: return@forEach
                    Column {
                        SongRow(
                            rank = i + 1,
                            title = s.optString("title"),
                            artist = s.optString("artist"),
                            rightTop = fmt(s.optInt("score")),
                            stars = s.optInt("stars"),
                            medal = v41MedalFromName(s.optString("medal")),
                        )
                        val mine = myScores.firstOrNull {
                            it.optString("song_key") ==
                                s.optString("song_key")
                        }
                        if (mine != null) GameButton(
                            "Challenge · %,d".format(mine.optInt("score")),
                            Modifier.fillMaxWidth(),
                            color = Mat.PanelHi, iconKind = "target",
                            enabled = !challengeBusy) { sendChallenge(mine) }
                        else GameButton("Play", Modifier.fillMaxWidth(),
                            color = Mat.PanelHi, iconKind = "play") {
                            onChallenge(s.optString("song_key"),
                                s.optString("title"), s.optString("artist"))
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(110.dp)) // tab-bar clearance
    }
    if (pickingChallenge) GameDialog(
        onDismiss = { pickingChallenge = false }) {
        Text("Challenge $username", color = Mat.Cream,
            fontFamily = Display, fontSize = 18.sp, maxLines = 2)
        Text("Beat your best", color = Mat.Cream.copy(alpha = .85f),
            fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(12.dp))
        Column(Modifier.heightIn(max = 380.dp)
            .verticalScroll(rememberScrollState())) {
            myScores.take(20).forEach { row ->
                GameCard(Modifier.clickable(enabled = !challengeBusy) {
                    sendChallenge(row)
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.optString("title"), color = Mat.Cream,
                                fontFamily = Display, fontSize = 15.sp,
                                maxLines = 2)
                            if (row.optString("artist").isNotBlank()) Text(
                                row.optString("artist"),
                                color = Mat.Cream.copy(alpha = .82f),
                                fontSize = 12.sp, maxLines = 1)
                        }
                        Text(fmt(row.optInt("score")), color = Mat.Rose,
                            fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        GameButton("Cancel", Modifier.fillMaxWidth(),
            color = Mat.PanelHi, textColor = Mat.Cream) {
            pickingChallenge = false
        }
    }
}

// ---------- popular songs ----------
@Composable
fun PopularSongsPage(
    sp: SharedPreferences,
    onPick: (title: String, artist: String) -> Unit,
    onPlaySong: (java.io.File) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var songs by remember { mutableStateOf<JSONArray?>(null) }
    var offline by remember { mutableStateOf(false) }
    // V26: tap opens a song popup (cover / your best / leaderboard);
    // Play is the player's own press — never auto-play. Not owned:
    // the popup's Download goes to Find Songs download confirm.
    var picked by remember { mutableStateOf<JSONObject?>(null) }

    fun load() {
        offline = false
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val a = Backend.popularSongs(sp)
                withContext(Dispatchers.Main) { songs = a }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { offline = true }
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Popular", "chart")
        when {
            offline -> OfflineRetry { load() }
            songs == null -> LoadingCard()
            songs!!.length() == 0 -> EmptyCard("disc", "No songs yet")
            else -> (0 until songs!!.length()).forEach { i ->
                val s = songs!!.optJSONObject(i) ?: return@forEach
                val players = s.optInt("players")
                val top = s.optString("top_username")
                SongRow(
                    rank = i + 1,
                    title = s.optString("title"),
                    artist = s.optString("artist"),
                    rightTop = fmt(s.optInt("top_score")),
                    rightBottom = "$players ${if (players == 1) "player" else "players"}" +
                        if (top.isNotBlank() && top != "null") " · $top" else "",
                ) { picked = s }
            }
        }
        Spacer(Modifier.height(110.dp)) // tab-bar clearance
    }
    picked?.let { s ->
        val title = s.optString("title"); val artist = s.optString("artist")
        val owned = remember(title, artist) {
            runCatching { findLibrarySong(ctx, title, artist) }.getOrNull()
        }
        val thumb = remember(owned?.name) { owned?.let { loadThumb(ctx, it.name) } }
        val best = owned?.let { songBest(sp, it.name) }
        var board by remember(s.optString("song_key")) {
            mutableStateOf<List<Triple<Int, String, Int>>?>(null)
        }
        var boardOffline by remember(s.optString("song_key")) { mutableStateOf(false) }
        LaunchedEffect(s.optString("song_key")) {
            try {
                val j = withContext(Dispatchers.IO) {
                    Backend.autoConnect(sp)
                    Backend.leaderboard(sp, s.optString("song_key"), "global")
                }
                val top = j.optJSONArray("top") ?: JSONArray()
                board = (0 until minOf(top.length(), 5)).mapNotNull { i ->
                    top.optJSONObject(i)?.let { r ->
                        Triple(r.optInt("rank", i + 1),
                            r.optString("username") +
                                if (r.optBoolean("is_me")) " (you)" else "",
                            r.optInt("score"))
                    }
                }
            } catch (e: Exception) { boardOffline = true }
        }
        GameDialog(onDismiss = { picked = null }, blurArt = thumb) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(76.dp).gameSurface(Color(0xFF160A10), radius = 38.dp),
                    Alignment.Center) {
                    if (thumb != null) androidx.compose.foundation.Image(
                        thumb, null,
                        Modifier.size(70.dp).clip(
                            androidx.compose.foundation.shape.CircleShape),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    else ChunkyIcon("disc", Mat.Rose, 46.dp)
                }
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(title, color = Mat.Cream, fontFamily = Display,
                        fontSize = 19.sp, maxLines = 2)
                    if (artist.isNotBlank()) Text(artist,
                        color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                        maxLines = 2)
                    Text(
                        when {
                            best != null -> "Your best ${fmt(best.second)}"
                            owned != null -> "Not played yet"
                            else -> "Top ${fmt(s.optInt("top_score"))}" +
                                s.optString("top_username")
                                    .takeIf { it.isNotBlank() && it != "null" }
                                    ?.let { " · $it" }.orEmpty()
                        },
                        color = Mat.Rose, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("LEADERBOARD", color = Mat.Rose, fontFamily = Display,
                fontSize = 12.sp, letterSpacing = 3.sp)
            Spacer(Modifier.height(8.dp))
            when {
                boardOffline -> Text("Offline", color = Mat.Cream, fontSize = 14.sp)
                board == null -> Text("Loading…", color = Mat.Cream, fontSize = 14.sp)
                board!!.isEmpty() -> Text("No scores yet", color = Mat.Cream, fontSize = 14.sp)
                else -> board!!.forEach { (rank, user, score) ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        Arrangement.SpaceBetween) {
                        Text("$rank. $user", color = Mat.Cream, fontSize = 14.sp,
                            maxLines = 1, modifier = Modifier.weight(1f))
                        Text(fmt(score), color = Mat.Rose, fontFamily = Display, fontWeight = FontWeight.Medium,
                            fontSize = 15.sp)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            if (owned != null) GameButton("Play", Modifier.fillMaxWidth(),
                iconKind = "play") { picked = null; onPlaySong(owned) }
            else GameButton("Download", Modifier.fillMaxWidth(),
                iconKind = "cassette") { picked = null; onPick(title, artist) }
            Spacer(Modifier.height(8.dp))
            GameButton("Close", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                textColor = Mat.Cream) { picked = null }
        }
    }
}

// ---------- tournament ----------
/** Parse a Supabase timestamptz ("2026-12-28T00:00:00+00:00" / Z). */
private fun parseEndsAt(s: String): Long? {
    val m = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})""")
        .find(s) ?: return null
    val (y, mo, d, h, mi, sec) = m.destructured
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    cal.clear()
    cal.set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), sec.toInt())
    // Offset tail like +00:00 / -05:00 shifts back to UTC; Z/none = UTC here.
    val tail = s.substring(m.range.last + 1)
    val off = Regex("""([+-])(\d{2}):?(\d{2})""").find(tail)
    if (off != null) {
        val sign = if (off.groupValues[1] == "+") 1 else -1
        val mins = sign * (off.groupValues[2].toInt() * 60 + off.groupValues[3].toInt())
        cal.add(Calendar.MINUTE, -mins)
    }
    return cal.timeInMillis
}

private fun countdownText(endsAtMs: Long, nowMs: Long): String {
    var left = (endsAtMs - nowMs) / 1000
    if (left <= 0) return "Ending now"
    val d = left / 86400; left %= 86400
    val h = left / 3600; left %= 3600
    val m = left / 60
    return when {
        d > 0 -> "Ends in ${d}d ${h}h"
        h > 0 -> "Ends in ${h}h ${m}m"
        else -> "Ends in ${m}m"
    }
}

@Composable
fun TournamentPage(
    sp: SharedPreferences,
    onPlay: (songKey: String, title: String, artist: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var board by remember { mutableStateOf<JSONObject?>(null) }
    var state by remember { mutableStateOf("loading") } // loading|ok|offline|setup
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    fun load() {
        state = "loading"
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val b = Backend.tournamentBoard(sp)
                withContext(Dispatchers.Main) { board = b; state = "ok" }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    state = if (Backend.isNotSetup(e)) "setup" else "offline"
                }
            }
        }
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); nowMs = System.currentTimeMillis() }
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Tournament", "trophy")
        when (state) {
            "loading" -> LoadingCard()
            "offline" -> OfflineRetry { load() }
            "setup" -> EmptyCard("trophy", "Tournaments not set up yet")
            else -> {
                val song = board?.optJSONObject("song")
                if (song == null) {
                    EmptyCard("disc", "No tournament song yet")
                } else {
                    val endsAt = parseEndsAt(board?.optString("ends_at") ?: "")
                    GameCard(glow = true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconChip("trophy", done = true)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(song.optString("title"), color = Mat.Cream,
                                    fontFamily = Display, fontSize = 17.sp, maxLines = 3)
                                if (song.optString("artist").isNotBlank())
                                    Text(song.optString("artist"),
                                        color = Mat.Cream.copy(alpha = .82f),
                                        fontSize = 12.sp, maxLines = 2)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChunkyIcon("clock", Mat.Rose, 16.dp)
                            Text(if (endsAt != null) countdownText(endsAt, nowMs)
                                else "This week",
                                color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp)
                            Spacer(Modifier.width(10.dp))
                            ChunkyIcon("user", Mat.Rose, 16.dp)
                            Text("${board?.optInt("total_players") ?: 0} players",
                                color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp)
                            val me = board?.optJSONObject("me")
                            if (me != null) {
                                Spacer(Modifier.width(10.dp))
                                ChunkyIcon("podium", Mat.Rose, 16.dp)
                                Text("You #${me.optInt("rank")} · ${fmt(me.optInt("score"))}",
                                    color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        GameButton("Play", Modifier.fillMaxWidth(), iconKind = "play") {
                            onPlay(song.optString("song_key"),
                                song.optString("title"), song.optString("artist"))
                        }
                    }
                    val top = board?.optJSONArray("top") ?: JSONArray()
                    if (top.length() == 0) EmptyCard("podium", "No scores yet")
                    else (0 until top.length()).forEach { i ->
                        val r = top.optJSONObject(i) ?: return@forEach
                        SongRow(
                            rank = r.optInt("rank", i + 1),
                            title = r.optString("username") +
                                if (r.optBoolean("is_me")) " (you)" else "",
                            artist = "",
                            rightTop = fmt(r.optInt("score")),
                            stars = r.optInt("stars"),
                            highlight = r.optBoolean("is_me"),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(110.dp)) // tab-bar clearance
    }
}


@Composable
fun RankedPage(sp: SharedPreferences, onOpenRace: ((RaceRequest) -> Unit)?) {
    var rating by remember { mutableIntStateOf(1000) }
    var record by remember { mutableStateOf("") }
    var board by remember { mutableStateOf<List<String>>(emptyList()) }
    var state by remember { mutableStateOf("loading") } // loading ready searching setup offline
    val scope = rememberCoroutineScope()
    fun division(r: Int) = when {
        r >= 1800 -> "Legend"; r >= 1600 -> "Diamond"; r >= 1400 -> "Platinum"
        r >= 1200 -> "Gold"; r >= 1050 -> "Silver"; else -> "Bronze"
    }
    LaunchedEffect(Unit) {
        try {
            val j = withContext(Dispatchers.IO) { Backend.rankedStatus(sp) }
            rating = j.optInt("rating", 1000)
            record = "${j.optInt("wins")}W · ${j.optInt("losses")}L · ${j.optInt("draws")}D"
            val arr = j.optJSONArray("board") ?: JSONArray()
            board = (0 until arr.length()).map { i ->
                val x = arr.optJSONObject(i) ?: JSONObject()
                "${i + 1}. ${x.optString("username")}  ${x.optInt("rating")}"
            }
            state = "ready"
        } catch (e: Exception) {
            state = if (Backend.isNotSetup(e)) "setup" else "offline"
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Ranked", "crown")
        when (state) {
            "loading" -> EmptyCard("crown", "Loading…")
            "setup" -> EmptyCard("crown", "Ranked not set up yet")
            "offline" -> EmptyCard("crown", "Offline")
            else -> {
                Column(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 20.dp)
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(division(rating).uppercase(), color = Mat.Gold,
                        fontFamily = Display, fontSize = 13.sp, letterSpacing = 3.sp)
                    Text("$rating", color = Mat.Cream, fontFamily = Agu, fontSize = 54.sp)
                    if (record.isNotBlank()) Text(record,
                        color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                        fontWeight = FontWeight.Medium)
                }
                if (state == "searching") {
                    EmptyCard("bolt", "Finding opponent…")
                    GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                        textColor = Mat.Cream, iconKind = "x") {
                        state = "ready"
                        scope.launch(Dispatchers.IO) {
                            runCatching { Backend.rankedQueueLeave(sp) }
                        }
                    }
                } else GameButton("Find ranked match", Modifier.fillMaxWidth(),
                    iconKind = "bolt") {
                    state = "searching"
                    scope.launch {
                        var tries = 0
                        while (state == "searching" && tries < 60) {
                            tries++
                            val j = withContext(Dispatchers.IO) {
                                runCatching { Backend.rankedQueueJoin(sp) }.getOrNull()
                            }
                            val code = j?.optString("code").orEmpty()
                            if (j?.optBoolean("matched") == true && code.isNotBlank()) {
                                state = "ready"
                                onOpenRace?.invoke(RaceRequest.Join(code))
                                break
                            }
                            delay(2000)
                        }
                        if (state == "searching") {
                            state = "ready"
                            withContext(Dispatchers.IO) {
                                runCatching { Backend.rankedQueueLeave(sp) }
                            }
                        }
                    }
                }
                if (board.isNotEmpty()) {
                    Section("Top ranked", "chart")
                    board.forEach { line ->
                        Text(line, color = Mat.Cream, fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                                .gameSurface(Mat.Panel, radius = 14.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
        }
    }
}
