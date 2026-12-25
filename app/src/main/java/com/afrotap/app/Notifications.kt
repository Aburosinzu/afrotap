package com.afrotap.app

import androidx.compose.ui.graphics.lerp
import android.content.SharedPreferences
import android.util.Base64 as AndroidBase64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocketFactory

/**
 * V30 in-app notifications: bell + badge + inbox, realtime.
 * Events (NOTIFICATIONS.sql triggers/RPCs): race invite,
 * online challenge + challenge beaten, friend added, score
 * beaten, tournament ending. The bell refreshes three ways —
 * Realtime postgres_changes on the notifications table (RLS:
 * own rows only), a 30s poll while a bell is on screen, and on
 * app resume — so a dropped socket never hides an invite.
 * Until NOTIFICATIONS.sql is run the inbox says plain
 * "Notifications not set up yet" and the badge stays hidden;
 * network failure is plain "Offline". FCM push is a later
 * round; nothing here pretends to notify a closed app.
 *
 * V31: the bell is the game-icons ringing-bell silhouette
 * (lorc, via GameIcons/ChunkyIcon like every other icon),
 * slim in the home top row. A genuinely new arrival (unread
 * count rises past the first-fetch baseline, newest row not
 * already bannered, inbox not open) raises an in-app popup
 * banner with a sound effect; tap opens the inbox, the
 * badge/inbox behaviour is unchanged.
 *
 * V35 clear all: the existing Backend client has no
 * delete/clear RPC (list / unread count / mark read only),
 * so clearing is local + mark-all-read: cleared row ids
 * (notif_cleared_ids) and a created-at cutoff
 * (notif_cleared_before_ms = newest cleared row) hide the
 * cleared rows — including older rows beyond the fetched
 * page — on every later load, while genuinely new arrivals
 * still show. notif_clear_pending stays set until the
 * server mark-read lands, so an offline clear cannot
 * resurrect the badge from the server unread count.
 */

object NotifState {
    var unread by mutableIntStateOf(0)
    var notSetup by mutableStateOf(false)
    @Volatile var lastFetchMs = 0L
    @Volatile var fetching = false
    // V31 popup banner: newest arrival row + when it landed.
    // baselineKnown separates "unread that was already there
    // at first fetch" (badge only, no popup/sound) from a
    // live arrival while the app is open.
    var banner by mutableStateOf<NotifRow?>(null)
    var bannerSeq by mutableIntStateOf(0)
    @Volatile var bannerAtMs = 0L
    @Volatile var baselineKnown = false
    @Volatile var lastBannerId = ""
    @Volatile var inboxOpen = false
}

/** Refresh the badge count. Safe to call from anywhere; deduped
 *  so home + hub bells never double-fetch. Blocking IO inside. */
fun refreshNotificationBadge(sp: SharedPreferences, force: Boolean = false) {
    val now = System.currentTimeMillis()
    synchronized(NotifState) {
        if (NotifState.fetching) return
        if (!force && now - NotifState.lastFetchMs < 8_000) return
        NotifState.fetching = true
    }
    Thread {
        try {
            Backend.autoConnect(sp)
            // V35: while a clear-all mark-read is still pending
            // (offline clear), the server unread count still
            // includes the cleared rows — count only visible
            // unread from the list instead, and retry the
            // mark-read once nothing new is waiting (retrying
            // mark-all over a fresh arrival would read it
            // unseen). Opening the inbox also lands it.
            val n = if (sp.getBoolean("notif_clear_pending", false)) {
                val visible = visibleNotifs(sp, parseNotifs(
                    Backend.notifications(sp)
                        .optJSONArray("notifications") ?: JSONArray()))
                val visibleUnread = visible.count { !it.read }
                if (visibleUnread == 0) runCatching {
                    Backend.markNotificationsRead(sp)
                    sp.edit().remove("notif_clear_pending").apply()
                }
                visibleUnread
            } else Backend.unreadNotifications(sp)
            val prev = NotifState.unread
            val liveArrival = NotifState.baselineKnown && n > prev &&
                !NotifState.inboxOpen
            NotifState.unread = n
            NotifState.notSetup = false
            NotifState.baselineKnown = true
            NotifState.lastFetchMs = System.currentTimeMillis()
            if (liveArrival) {
                // Content for the popup: newest unread row.
                // Any failure here still leaves the badge true.
                val rows = runCatching {
                    visibleNotifs(sp, parseNotifs(
                        Backend.notifications(sp, 10)
                            .optJSONArray("notifications") ?: JSONArray()))
                }.getOrDefault(emptyList())
                val newest = rows.firstOrNull { !it.read } ?: rows.firstOrNull()
                if (newest != null && newest.id != NotifState.lastBannerId) {
                    NotifState.lastBannerId = newest.id
                    NotifState.bannerAtMs = System.currentTimeMillis()
                    NotifState.banner = newest
                    NotifState.bannerSeq++
                }
            }
        } catch (e: Throwable) {
            if (Backend.isNotSetup(e)) {
                NotifState.notSetup = true
                NotifState.unread = 0
                NotifState.lastFetchMs = System.currentTimeMillis()
            }
            // Offline: keep the last known badge, retry on poll
        } finally {
            synchronized(NotifState) { NotifState.fetching = false }
        }
    }.start()
}

data class NotifRow(
    val id: String, val kind: String, val actor: String,
    val title: String, val artist: String, val score: Int,
    val refCode: String, val read: Boolean, val createdMs: Long,
)

private fun parseNotifTime(s: String): Long {
    val m = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})""")
        .find(s) ?: return 0L
    val (y, mo, d, h, mi, sec) = m.destructured
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    cal.clear()
    cal.set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), sec.toInt())
    val tail = s.substring(m.range.last + 1)
    val off = Regex("""([+-])(\d{2}):?(\d{2})""").find(tail)
    if (off != null) {
        val sign = if (off.groupValues[1] == "+") 1 else -1
        cal.add(Calendar.MINUTE,
            -sign * (off.groupValues[2].toInt() * 60 + off.groupValues[3].toInt()))
    }
    return cal.timeInMillis
}

private fun agoText(ms: Long): String {
    if (ms <= 0) return ""
    val mins = ((System.currentTimeMillis() - ms) / 60_000).coerceAtLeast(0)
    return when {
        mins < 1 -> "now"
        mins < 60 -> "${mins}m"
        mins < 60 * 24 -> "${mins / 60}h"
        else -> "${mins / (60 * 24)}d"
    }
}

private fun parseNotifs(a: JSONArray): List<NotifRow> =
    (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        NotifRow(
            id = o.optString("id"),
            kind = o.optString("kind"),
            actor = o.optString("actor_username").ifBlank { "Player" },
            title = o.optString("title"),
            artist = o.optString("artist"),
            score = o.optInt("score"),
            refCode = o.optString("ref_code"),
            read = o.optBoolean("read"),
            createdMs = parseNotifTime(o.optString("created_at")),
        )
    }.filter { it.id.isNotBlank() }

// ------------------------------------------------------------------
// V35 clear all (local + mark read; no server delete RPC in
// the existing Backend client). Cleared ids hide the exact
// rows; the created-at cutoff (newest cleared row) also
// hides older rows beyond the fetched page when they shift
// into view. Rows at/after the cutoff that were not cleared
// — genuinely new arrivals — still show.
// ------------------------------------------------------------------
private fun clearedNotifIds(sp: SharedPreferences): Set<String> =
    runCatching {
        sp.getStringSet("notif_cleared_ids", emptySet())
    }.getOrNull().orEmpty()

private fun isClearedNotif(sp: SharedPreferences, row: NotifRow): Boolean {
    if (row.id in clearedNotifIds(sp)) return true
    val cutoff = runCatching {
        sp.getLong("notif_cleared_before_ms", 0L)
    }.getOrDefault(0L)
    return cutoff > 0 && row.createdMs > 0 && row.createdMs < cutoff
}

private fun visibleNotifs(
    sp: SharedPreferences, rows: List<NotifRow>,
): List<NotifRow> = rows.filterNot { isClearedNotif(sp, it) }

/** Persist a clear of [rows] and flag the server mark-read
 *  as pending until it lands (see refreshNotificationBadge). */
private fun persistClearedNotifs(
    sp: SharedPreferences, rows: List<NotifRow>,
) {
    val ids = LinkedHashSet(clearedNotifIds(sp))
    rows.forEach { ids.add(it.id) }
    while (ids.size > 1000) ids.remove(ids.first())
    val cutoff = maxOf(
        runCatching { sp.getLong("notif_cleared_before_ms", 0L) }
            .getOrDefault(0L),
        rows.maxOfOrNull { it.createdMs } ?: 0L)
    sp.edit()
        .putStringSet("notif_cleared_ids", ids)
        .putLong("notif_cleared_before_ms", cutoff)
        .putBoolean("notif_clear_pending", true)
        .commit()
}

// ------------------------------------------------------------------
// Bell + badge: slim game-icons ringing-bell silhouette
// (lorc/ringing-bell in GameIcons.kt, drawn via ChunkyIcon
// like every other icon). The touch box is a touch larger
// than the visible circle so the badge can sit proud of it
// without being clipped, and the home top row keeps its
// coin pill / gear balance.
// ------------------------------------------------------------------
@Composable
fun NotificationBell(sp: SharedPreferences, size: Dp = 38.dp, onOpen: () -> Unit) {
    LaunchedEffect(Unit) {
        NotifLive.ensure(sp)
        refreshNotificationBadge(sp)
        while (true) {
            delay(30_000)
            refreshNotificationBadge(sp)
        }
    }
    LaunchedEffect(appResumes) { refreshNotificationBadge(sp) }
    Box(Modifier.size(size + 6.dp), Alignment.Center) {
        Box(Modifier.size(size).clip(CircleShape)
            .gameSurface(Mat.PanelHi, radius = size / 2)
            .clickable { Sfx.play("tap", .4f); onOpen() },
            Alignment.Center) {
            ChunkyIcon("bell", Mat.Cream, size * .58f)
        }
        val unread = NotifState.unread
        if (unread > 0) Box(
            Modifier.align(Alignment.TopEnd)
                .clip(CircleShape).background(Mat.Rose)
                .border(1.5.dp, if (Mat.light) Color.White else Color(0xFF14060B),
                    CircleShape)
                .padding(horizontal = 4.dp, vertical = 0.dp),
            Alignment.Center) {
            Text(if (unread > 9) "9+" else "$unread",
                color = Mat.OnAccent, fontFamily = Display, fontSize = 9.sp,
                fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

// ------------------------------------------------------------------
// V31 arrival popup: banner + sound on a genuinely new
// notification (see refreshNotificationBadge for what counts
// as live). Mounted once at the app root so it can land on
// any screen; tap opens the inbox (mid-game/race it only
// dismisses — see the mount in MainActivity), X dismisses
// (badge stays), auto-dismisses after ~6s. A banner that
// landed while the app was backgrounded is dropped silently
// on return instead of dinging late. Sound respects the SFX
// toggle via Sfx.
//
// V32: the popup is a SOLID opaque card (white in light,
// Mat.PanelHi in dark) — V31 used gameSurface(PanelHi),
// which renders as ~19%-alpha frosted glass in dark, so the
// profile banner text bled straight through it. It also
// sits BELOW the top row (status bar + 76dp clears the
// 8dp + 56dp banner/coin/bell/gear row with a 12dp gap)
// instead of colliding with the username/LV row.
// ------------------------------------------------------------------
@Composable
fun NotificationBanner(sp: SharedPreferences, onOpen: () -> Unit) {
    // Keep arrival detection alive off the home screen too:
    // realtime nudge + the same polite 30s poll as the bell
    // (refreshNotificationBadge dedupes concurrent callers).
    LaunchedEffect(Unit) {
        while (true) {
            NotifLive.ensure(sp)
            refreshNotificationBadge(sp)
            delay(30_000)
        }
    }
    LaunchedEffect(appResumes) { refreshNotificationBadge(sp) }
    val row = NotifState.banner
    val seq = NotifState.bannerSeq
    LaunchedEffect(seq) {
        if (row == null || seq == 0) return@LaunchedEffect
        if (System.currentTimeMillis() - NotifState.bannerAtMs > 15_000) {
            NotifState.banner = null // stale: no late popup/sound
            return@LaunchedEffect
        }
        Sfx.play("unlock", .5f)
        delay(6_000)
        if (NotifState.bannerSeq == seq) NotifState.banner = null
    }
    Box(Modifier.fillMaxSize().statusBarsPadding()
        .padding(start = 16.dp, end = 16.dp, top = 76.dp),
        Alignment.TopCenter) {
        AnimatedVisibility(
            visible = row != null,
            enter = slideInVertically { -it / 2 } + fadeIn(),
            exit = slideOutVertically { -it / 2 } + fadeOut(),
        ) {
            if (row != null) {
                val (icon, headline, sub) = notifText(row)
                Row(
                    Modifier.widthIn(max = 520.dp).fillMaxWidth()
                        // Solid opaque face, never frosted glass:
                        // nothing behind may bleed through.
                        .shadow(14.dp, RoundedCornerShape(20.dp))
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (Mat.light) lerp(Mat.Bright, Color.Black, .42f)
                            else Mat.PanelHi)
                        .border(1.dp,
                            if (Mat.light) Color.White.copy(alpha = .28f)
                            else Mat.Cream.copy(alpha = .28f),
                            RoundedCornerShape(20.dp))
                        .clickable {
                            NotifState.banner = null
                            Sfx.play("tap", .4f); onOpen()
                        }
                        .padding(start = 12.dp, end = 8.dp,
                            top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(38.dp)
                        .gameSurface(Mat.Burgundy, radius = 19.dp),
                        Alignment.Center) {
                        ChunkyIcon(icon, Mat.OnAccent, 23.dp)
                    }
                    Column(Modifier.padding(start = 11.dp).weight(1f)) {
                        Text(headline, color = Mat.Cream,
                            fontFamily = Display, fontSize = 14.sp,
                            maxLines = 2)
                        if (sub.isNotBlank()) Text(sub,
                            color = Mat.Cream.copy(alpha = .92f),
                            fontSize = 12.sp, maxLines = 1,
                            modifier = Modifier.padding(top = 1.dp))
                    }
                    Box(Modifier.size(34.dp).clip(CircleShape)
                        .clickable { NotifState.banner = null },
                        Alignment.Center) {
                        ChunkyIcon("x", Mat.Cream.copy(alpha = .92f), 16.dp)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------
// Inbox page. Tap acts (join race after confirm, play the song,
// open Online) and marks read; opening the inbox marks all read
// so the badge clears. No autoplay: play/join are the player's
// press, joining a room still asks first.
// ------------------------------------------------------------------
@Composable
fun NotificationsPage(
    sp: SharedPreferences,
    onRaceInvite: (code: String) -> Unit,
    onPlaySong: (title: String, artist: String) -> Unit,
    onOpenOnline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<NotifRow>?>(null) }
    var state by remember { mutableStateOf("loading") } // loading|ok|offline|setup
    var confirmJoin by remember { mutableStateOf<NotifRow?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    // V35 clear all: hide locally at once (ids + cutoff, so
    // it survives reload/offline), mark read on the server;
    // if that fails the pending flag keeps the badge honest
    // until refresh/inbox-open lands it. No server delete
    // RPC exists in the Backend client.
    fun clearAll() {
        val current = rows.orEmpty()
        if (current.isEmpty()) return
        persistClearedNotifs(sp, current)
        rows = emptyList()
        NotifState.unread = 0
        NotifState.banner = null
        current.firstOrNull()?.let { NotifState.lastBannerId = it.id }
        scope.launch(Dispatchers.IO) {
            runCatching {
                Backend.autoConnect(sp)
                Backend.markNotificationsRead(sp)
                sp.edit().remove("notif_clear_pending").apply()
            }
        }
    }

    fun load() {
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val j = Backend.notifications(sp)
                val all = parseNotifs(j.optJSONArray("notifications") ?: JSONArray())
                // V35: cleared rows stay cleared on every load
                val list = visibleNotifs(sp, all)
                withContext(Dispatchers.Main) {
                    // Re-filter here: a Clear all tapped while
                    // this load was in flight must not be undone
                    // by the stale list landing after it.
                    val visible = visibleNotifs(sp, list)
                    rows = visible; state = "ok"
                    NotifState.unread = visible.count { !it.read }
                    NotifState.notSetup = false
                    NotifState.baselineKnown = true
                    list.firstOrNull()?.let { NotifState.lastBannerId = it.id }
                }
                // Seen = read: clear the badge once the inbox
                // landed (also lands a pending clear-all)
                if (all.any { !it.read } ||
                    sp.getBoolean("notif_clear_pending", false)) {
                    val marked = runCatching {
                        Backend.markNotificationsRead(sp)
                    }.isSuccess
                    if (marked)
                        sp.edit().remove("notif_clear_pending").apply()
                    withContext(Dispatchers.Main) { NotifState.unread = 0 }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withContext(Dispatchers.Main) {
                    state = if (Backend.isNotSetup(e)) "setup" else "offline"
                    if (state == "setup") NotifState.notSetup = true
                }
            }
        }
    }
    DisposableEffect(Unit) {
        NotifState.inboxOpen = true
        NotifState.banner = null
        onDispose { NotifState.inboxOpen = false }
    }
    LaunchedEffect(Unit) { NotifLive.ensure(sp); load() }
    LaunchedEffect(appResumes) { load() }
    // Realtime nudge while the inbox is open
    LaunchedEffect(NotifState.unread) {
        if (state == "ok" && NotifState.unread > 0) load()
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Notifications", "note")
        if (state == "ok" && !rows.isNullOrEmpty()) {
            GameButton("Clear all", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, textColor = Mat.Cream,
                iconKind = "x") { confirmClear = true }
            Spacer(Modifier.height(6.dp))
        }
        when (state) {
            "setup" -> NotifPlainCard("note", "Notifications not set up yet")
            "offline" -> {
                NotifPlainCard("swap", "Offline")
                GameButton("Retry", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream,
                    iconKind = "swap") { state = "loading"; load() }
            }
            else -> when {
                rows == null -> NotifPlainCard("disc", "Loading…")
                rows!!.isEmpty() -> NotifPlainCard("note", "No notifications yet")
                else -> rows!!.forEach { n ->
                    val (icon, headline, sub) = notifText(n)
                    GameCard(Modifier.clickable {
                        when (n.kind) {
                            "race_invite" ->
                                if (n.refCode.isNotBlank()) confirmJoin = n
                                else onOpenOnline()
                            "challenge", "challenge_beaten", "score_beaten" ->
                                if (n.title.isNotBlank())
                                    onPlaySong(n.title, n.artist)
                                else onOpenOnline()
                            else -> onOpenOnline()
                        }
                    }, glow = !n.read) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp)
                                // Bright: Rose is white, so an unread
                                // tile in Rose hid its cream icon;
                                // deep accent carries it instead.
                                .gameSurface(if (n.read) Mat.PanelHi
                                    else if (Mat.light) Mat.Burgundy
                                    else Mat.Rose,
                                    radius = 13.dp), Alignment.Center) {
                                ChunkyIcon(icon,
                                    if (n.read) Mat.Rose else Mat.OnAccent, 26.dp)
                            }
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(headline, color = Mat.Cream,
                                    fontFamily = Display, fontSize = 15.sp,
                                    maxLines = 2)
                                if (sub.isNotBlank()) Text(sub,
                                    color = Mat.Cream.copy(alpha = .85f),
                                    fontSize = 12.sp, maxLines = 2,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
                            if (!n.read) Box(Modifier.size(10.dp)
                                .clip(CircleShape).background(Mat.Gold))
                            Text(agoText(n.createdMs),
                                color = Mat.Cream.copy(alpha = .7f),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(110.dp)) // tab-bar clearance
    }
    if (confirmClear) {
        GameDialog(onDismiss = { confirmClear = false }) {
            Text("CLEAR ALL?", color = Mat.Cream,
                fontFamily = Display, fontSize = 18.sp, maxLines = 1)
            Spacer(Modifier.height(16.dp))
            GameButton("Clear all", Modifier.fillMaxWidth(),
                iconKind = "x") {
                confirmClear = false
                clearAll()
            }
            Spacer(Modifier.height(8.dp))
            GameButton("Cancel", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, textColor = Mat.Cream) {
                confirmClear = false
            }
        }
    }
    confirmJoin?.let { n ->
        GameDialog(onDismiss = { confirmJoin = null }) {
            Text("Race ${n.actor}?", color = Mat.Cream,
                fontFamily = Display, fontSize = 18.sp, maxLines = 2)
            if (n.title.isNotBlank()) Text(
                listOf(n.title, n.artist).filter { it.isNotBlank() }
                    .joinToString(" · "),
                color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                maxLines = 2, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(16.dp))
            GameButton("Join room", Modifier.fillMaxWidth(),
                iconKind = "bolt") {
                val code = n.refCode
                confirmJoin = null
                onRaceInvite(code)
            }
            Spacer(Modifier.height(8.dp))
            GameButton("Cancel", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, textColor = Mat.Cream) {
                confirmJoin = null
            }
        }
    }
}

private fun notifText(n: NotifRow): Triple<String, String, String> {
    val song = listOf(n.title, n.artist).filter { it.isNotBlank() }
        .joinToString(" · ")
    val score = if (n.score > 0) "%,d".format(n.score) else ""
    return when (n.kind) {
        "race_invite" -> Triple("bolt",
            "${n.actor} invited you to race",
            song.ifBlank { "Live room race" })
        "challenge" -> Triple("target",
            "${n.actor} challenged you",
            listOf(song, if (score.isNotBlank()) "Beat $score" else "")
                .filter { it.isNotBlank() }.joinToString(" · "))
        "challenge_beaten" -> Triple("crown",
            "${n.actor} beat your challenge",
            listOf(song, score).filter { it.isNotBlank() }
                .joinToString(" · "))
        "friend" -> Triple("user",
            "${n.actor} added you", "You are friends now")
        "score_beaten" -> Triple("chart",
            "${n.actor} beat your score",
            listOf(song, score).filter { it.isNotBlank() }
                .joinToString(" · "))
        "tournament_ending" -> Triple("trophy",
            "Tournament ending soon", song)
        else -> Triple("note", "Notification", song)
    }
}

@Composable
private fun NotifPlainCard(icon: String, text: String) {
    GameCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).gameSurface(Mat.PanelHi, radius = 13.dp),
                Alignment.Center) { ChunkyIcon(icon, Mat.Rose, 26.dp) }
            Text(text, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                modifier = Modifier.padding(start = 12.dp))
        }
    }
}

// ------------------------------------------------------------------
// Server challenges page (Online hub tab): incoming to beat,
// outgoing sent/beaten. Playing is the player's press; declining
// is plain and final. Until NOTIFICATIONS.sql is run this says
// "Challenges not set up yet" and the offline share-code
// challenges elsewhere in the app are untouched.
// ------------------------------------------------------------------
private data class ChallengeRow(
    val id: String, val other: String, val title: String,
    val artist: String, val target: Int, val state: String,
    val beatenScore: Int,
)

private fun parseChallenges(a: JSONArray?): List<ChallengeRow> {
    if (a == null) return emptyList()
    return (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        ChallengeRow(
            id = o.optString("id"),
            other = o.optString("other_username").ifBlank { "Player" },
            title = o.optString("title"), artist = o.optString("artist"),
            target = o.optInt("target_score"),
            state = o.optString("state", "pending"),
            beatenScore = o.optInt("beaten_score"),
        )
    }.filter { it.id.isNotBlank() }
}

@Composable
fun ChallengesPage(
    sp: SharedPreferences,
    onPlaySong: (title: String, artist: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var incoming by remember { mutableStateOf<List<ChallengeRow>?>(null) }
    var outgoing by remember { mutableStateOf<List<ChallengeRow>>(emptyList()) }
    var state by remember { mutableStateOf("loading") }
    var status by remember { mutableStateOf("") }

    fun load() {
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val j = Backend.challenges(sp)
                withContext(Dispatchers.Main) {
                    incoming = parseChallenges(j.optJSONArray("incoming"))
                    outgoing = parseChallenges(j.optJSONArray("outgoing"))
                    state = "ok"
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withContext(Dispatchers.Main) {
                    state = if (Backend.isNotSetup(e)) "setup" else "offline"
                }
            }
        }
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(appResumes) { load() }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Challenges", "target")
        when (state) {
            "setup" -> NotifPlainCard("target", "Challenges not set up yet")
            "offline" -> {
                NotifPlainCard("swap", "Offline")
                GameButton("Retry", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream,
                    iconKind = "swap") { state = "loading"; load() }
            }
            else -> {
                if (status.isNotEmpty()) Text(status, color = Mat.Rose,
                    fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                Section("Beat these", "target")
                when {
                    incoming == null -> NotifPlainCard("disc", "Loading…")
                    incoming!!.isEmpty() ->
                        NotifPlainCard("target", "No challenges yet")
                    else -> incoming!!.forEach { c ->
                        GameCard(glow = true) {
                            Text("${c.other} challenged you",
                                color = Mat.Cream, fontFamily = Display,
                                fontSize = 15.sp, maxLines = 2)
                            Text(listOf(c.title, c.artist)
                                .filter { it.isNotBlank() }.joinToString(" · "),
                                color = Mat.Cream.copy(alpha = .85f),
                                fontSize = 13.sp, maxLines = 2,
                                modifier = Modifier.padding(top = 3.dp))
                            Text("Beat %,d".format(c.target),
                                color = Mat.Rose, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                                fontSize = 18.sp,
                                modifier = Modifier.padding(top = 6.dp))
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(),
                                Arrangement.spacedBy(8.dp)) {
                                GameButton("Play", Modifier.weight(1f),
                                    iconKind = "play") {
                                    onPlaySong(c.title, c.artist)
                                }
                                GameButton("Decline", Modifier.weight(1f),
                                    color = Mat.PanelHi,
                                    textColor = Mat.Cream) {
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            Backend.declineChallenge(sp, c.id)
                                            withContext(Dispatchers.Main) {
                                                status = "Declined"; load()
                                            }
                                        } catch (e: Exception) {
                                            withContext(Dispatchers.Main) {
                                                status = Backend.friendlyError(e)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (outgoing.isNotEmpty()) {
                    Section("Sent", "share")
                    outgoing.forEach { c ->
                        GameCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(c.other, color = Mat.Cream,
                                        fontFamily = Display, fontSize = 15.sp,
                                        maxLines = 1)
                                    Text(listOf(c.title, c.artist)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                        color = Mat.Cream.copy(alpha = .85f),
                                        fontSize = 12.sp, maxLines = 2)
                                }
                                GameChip(when (c.state) {
                                    "beaten" -> "Beaten %,d".format(c.beatenScore)
                                    "declined" -> "Declined"
                                    "expired" -> "Expired"
                                    else -> "Beat %,d".format(c.target)
                                }, selected = c.state == "beaten",
                                    iconKind = if (c.state == "beaten")
                                        "crown" else "clock") {}
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(110.dp))
    }
}

// ------------------------------------------------------------------
// Realtime nudge: one app-lifetime Phoenix websocket subscribed
// to postgres_changes INSERTs on own notifications rows. Any
// event just refreshes the badge via RPC (the row content is
// never trusted from the socket). Every failure is silent —
// the 30s bell poll is the fallback, plain "Offline" in the UI.
// ------------------------------------------------------------------
object NotifLive {
    @Volatile private var startedForUid: String? = null

    fun ensure(sp: SharedPreferences) {
        val uid = Backend.userId(sp) ?: return
        synchronized(this) {
            if (startedForUid == uid) return
            startedForUid = uid
        }
        Thread {
            var backoffMs = 2_000L
            while (true) {
                try {
                    if (Backend.userId(sp) != uid) {
                        synchronized(this) {
                            if (startedForUid == uid) startedForUid = null
                        }
                        return@Thread
                    }
                    connectOnce(sp, uid)
                    backoffMs = 2_000L
                } catch (t: Throwable) {
                    // silent: poll fallback covers it
                }
                try { Thread.sleep(backoffMs) } catch (t: Throwable) { }
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun connectOnce(sp: SharedPreferences, uid: String) {
        val host = Backend.DEFAULT_URL
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/')
        val token = Backend.accessToken(sp) ?: Backend.refreshSession(sp)
            ?: throw IllegalStateException("no session")
        val sock = SSLSocketFactory.getDefault()
            .createSocket(host, 443) as Socket
        try {
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            // android.util.Base64: java.util.Base64 needs API 26+
            val wsKey = AndroidBase64.encodeToString(
                keyBytes, AndroidBase64.NO_WRAP)
            val path = "/realtime/v1/websocket?apikey=" +
                URLEncoder.encode(Backend.DEFAULT_KEY, "UTF-8") + "&vsn=1.0.0"
            val handshake = "GET $path HTTP/1.1\r\n" +
                "Host: $host\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Key: $wsKey\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            output.write(handshake.toByteArray(Charsets.UTF_8)); output.flush()
            val header = StringBuilder(); var matched = 0
            while (matched < 4) {
                val b = input.read()
                if (b < 0) throw IllegalStateException("handshake eof")
                header.append(b.toChar())
                matched = when {
                    matched == 0 && b == '\r'.code -> 1
                    matched == 1 && b == '\n'.code -> 2
                    matched == 2 && b == '\r'.code -> 3
                    matched == 3 && b == '\n'.code -> 4
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (header.length > 16_384)
                    throw IllegalStateException("handshake big")
            }
            if (!header.contains(" 101"))
                throw IllegalStateException("handshake refused")
            sock.soTimeout = 45_000
            val sendLock = Any()
            val refs = AtomicInteger(0)
            fun sendFrame(opcode: Int, data: ByteArray) {
                synchronized(sendLock) {
                    val mask = ByteArray(4)
                        .also { SecureRandom().nextBytes(it) }
                    val head = mutableListOf<Byte>()
                    head.add((0x80 or opcode).toByte())
                    when {
                        data.size < 126 -> head.add((0x80 or data.size).toByte())
                        data.size < 65_536 -> {
                            head.add((0x80 or 126).toByte())
                            head.add((data.size shr 8).toByte())
                            head.add(data.size.toByte())
                        }
                        else -> {
                            head.add((0x80 or 127).toByte())
                            for (i in 7 downTo 0)
                                head.add((data.size.toLong() shr (8 * i)).toByte())
                        }
                    }
                    val masked = ByteArray(data.size) { i ->
                        (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                    output.write(head.toByteArray()); output.write(mask)
                    output.write(masked); output.flush()
                }
            }
            fun sendMessage(topic: String, event: String, payload: JSONObject,
                            ref: String?, joinRef: String?) {
                val msg = JSONObject().put("topic", topic)
                    .put("event", event).put("payload", payload)
                    .put("ref", ref ?: JSONObject.NULL)
                    .put("join_ref", joinRef ?: JSONObject.NULL)
                sendFrame(0x1, msg.toString().toByteArray(Charsets.UTF_8))
            }
            val topic = "realtime:notifications:$uid"
            val joinRef = refs.incrementAndGet().toString()
            val joinPayload = JSONObject()
                .put("config", JSONObject()
                    .put("broadcast", JSONObject()
                        .put("ack", false).put("self", false))
                    .put("presence", JSONObject()
                        .put("key", "").put("enabled", false))
                    .put("postgres_changes", JSONArray().put(JSONObject()
                        .put("event", "INSERT").put("schema", "public")
                        .put("table", "notifications")
                        .put("filter", "user_id=eq.$uid")))
                    .put("private", false))
                .put("access_token", token)
            sendMessage(topic, "phx_join", joinPayload, joinRef, joinRef)
            var lastBeat = System.currentTimeMillis()
            var fragment: StringBuilder? = null
            while (true) {
                if (System.currentTimeMillis() - lastBeat > 20_000) {
                    sendMessage("phoenix", "heartbeat", JSONObject(),
                        refs.incrementAndGet().toString(), null)
                    lastBeat = System.currentTimeMillis()
                }
                val b0 = input.read(); if (b0 < 0) return
                val b1 = input.read(); if (b1 < 0) return
                val fin = b0 and 0x80 != 0
                val opcode = b0 and 0x0F
                val masked = b1 and 0x80 != 0
                var len = (b1 and 0x7F).toLong()
                fun readByte(): Int {
                    val b = input.read()
                    if (b < 0) throw IllegalStateException("eof")
                    return b
                }
                if (len == 126L)
                    len = ((readByte() shl 8) or readByte()).toLong()
                else if (len == 127L) {
                    len = 0
                    repeat(8) { len = (len shl 8) or readByte().toLong() }
                }
                if (len < 0 || len > 1_000_000L) return
                val mask = if (masked)
                    ByteArray(4) { readByte().toByte() } else null
                val data = ByteArray(len.toInt())
                var got = 0
                while (got < data.size) {
                    val n = input.read(data, got, data.size - got)
                    if (n < 0) return
                    got += n
                }
                if (mask != null) for (i in data.indices)
                    data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (opcode) {
                    0x8 -> return
                    0x9 -> sendFrame(0xA, data)
                    0x1, 0x0 -> {
                        val text = data.toString(Charsets.UTF_8)
                        if (!fin) {
                            if (fragment == null) fragment = StringBuilder()
                            fragment!!.append(text)
                        } else {
                            val full = if (fragment != null)
                                fragment.toString() + text else text
                            fragment = null
                            val msg = runCatching { JSONObject(full) }
                                .getOrNull()
                            val event = msg?.optString("event") ?: ""
                            if (event == "postgres_changes" ||
                                event == "broadcast") {
                                refreshNotificationBadge(sp, force = true)
                            } else if (event == "phx_reply" &&
                                msg?.optString("ref") == joinRef &&
                                msg.optJSONObject("payload")
                                    ?.optString("status") != "ok") {
                                // table/publication not set up yet:
                                // drop, poll fallback, slow retry
                                return
                            }
                        }
                    }
                    else -> Unit
                }
            }
        } finally {
            runCatching { sock.close() }
        }
    }
}
