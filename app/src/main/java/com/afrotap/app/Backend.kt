package com.afrotap.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * V22 online client: Supabase by plain REST, zero new dependencies.
 * Guest anonymous account auto-connects on first launch (coordinator
 * calls [Backend.autoConnect] off-main, or drops in OnlineAutoConnect
 * from Online.kt; every page also connects on open). Baked defaults
 * below — no paste boxes. V27: stale sb_url/sb_key overrides from
 * the old paste-box setup are ignored/cleared: one masked a wrong
 * baked key on the main phone while fresh installs stayed Offline.
 * The publishable key is public by design (RLS guards the data); the
 * secret key never ships. Tokens live in prefs. Online never blocks
 * gameplay: score submits queue in prefs and retry on next connect.
 *
 * Username <-> profile name: the online username is written to the
 * "pname" pref on connect/save and [Backend.onUsernameChanged] fires
 * so the coordinator can refresh any in-memory profile name. A
 * profile-name edit goes through [Backend.saveProfileName]: the
 * server checks uniqueness first, a taken/blocked name reverts to
 * the previous name with a plain message, and an offline edit is
 * kept locally marked unsynced ("sb_pname_pending") and retried by
 * [Backend.connect] on reconnect and on profile entry.
 *
 * UI strings owned here never show raw errors: network failures read
 * plain "Offline" (see [Backend.friendlyError]).
 *
 * V24 (Round 21) robustness: the offline score queue is durable
 * (commit(), best-per-song dedupe, permanent rejections dropped
 * plainly instead of retrying forever, transient failures kept and
 * flushed on reconnect — see OnlineAutoConnect's network callback);
 * usernames are filtered client-side and checked for duplicates
 * with suggestions; songs carry an improved-normalisation alias
 * key plus an audio fingerprint so the same song merges into one
 * board across phones (SANITY.sql; everything degrades plainly
 * to the legacy key until Aburosinzu runs it).
 */
object Backend {
    const val DEFAULT_URL = "https://fssfxikznunxufaukdwk.supabase.co"
    const val DEFAULT_KEY = "sb_publishable_q-EN1i9DVK9xiEWtbNBDxw_zTAoTytT"
    /** Deep-link the coordinator registers in the manifest (GOOGLE_SETUP.md). */
    const val AUTH_REDIRECT = "afrotap://auth-callback"
    /** V25: GOOGLE_SETUP.md done (consent, web client, Supabase
     *  provider, afrotap://auth-callback redirect, manual linking,
     *  email templates locked) — Link Google is live. */
    const val GOOGLE_READY = true
    /**
     * V43 native Google sign-in (Credential Manager): the WEB
     * OAuth client ID from Google Cloud (the same client whose
     * secret sits in Supabase). It is a public identifier, safe
     * to ship — the SECRET never ships. Set 2026-12-24 with
     * the Android client for com.afrotap.app (GOOGLE_SETUP.md
     * §7), so native sign-in is live; browser flow remains
     * the automatic fallback. A pref
     * override (sb_google_web_client_id) wins, for testing
     * without a rebuild.
     */
    const val GOOGLE_WEB_CLIENT_ID =
        "608695051232-6f1vukhimorhqosgbj7dhsdpgpn8n07d.apps.googleusercontent.com"

    fun googleWebClientId(sp: SharedPreferences): String =
        sp.getString("sb_google_web_client_id", null)
            ?.takeIf { it.isNotBlank() } ?: GOOGLE_WEB_CLIENT_ID

    /** Native account-picker sign-in available (web client ID set). */
    fun googleNativeReady(sp: SharedPreferences): Boolean =
        googleWebClientId(sp).isNotBlank()

    /** Coordinator hook: fired (on the caller's thread) when the online
     *  username lands in prefs ("sb_username" + "pname"). */
    @Volatile var onUsernameChanged: ((String) -> Unit)? = null

    /** Coordinator hook: builds the public profile snapshot body
     *  (avatar/banner/level/title/stars/medals/showcase/DNA/recent)
     *  from local state. Set by MainActivity; submitted on connect,
     *  results, friends/profile open and equip changes. Null (or a
     *  null body) = nothing to submit; avatar still syncs alone. */
    @Volatile var profileSnapshotProvider: (() -> JSONObject?)? = null

    class BackendException(message: String, val httpCode: Int = 0) : Exception(message)

    // V26: one session-establishing request at a time. First launch
    // fires connect from several places at once; without this each
    // POSTed its own anonymous signup and burned the hourly quota.
    private val sessionLock = Any()

    fun configured(sp: SharedPreferences): Boolean = true // baked defaults
    fun username(sp: SharedPreferences) = sp.getString("sb_username", null)
    fun friendCode(sp: SharedPreferences) = sp.getString("sb_code", null)
    fun linkedEmail(sp: SharedPreferences) = sp.getString("sb_email", null)
        ?: sp.getString("sb_email_pw", null)
    /** Email waiting on its confirmation code (guest link). */
    fun pendingEmail(sp: SharedPreferences) =
        sp.getString("sb_pending_email", null)
            ?.takeIf { it.isNotBlank() }
    fun isGuest(sp: SharedPreferences) = sp.getBoolean("sb_is_anon", true)
    fun googleReady(sp: SharedPreferences) =
        GOOGLE_READY || sp.getBoolean("sb_google_ready", false)
    /** Google identity attached to this account (set by saveSession
     *  from the auth user's identities; email may still be blank). */
    fun googleLinked(sp: SharedPreferences) =
        sp.getBoolean("sb_google_linked", false)
    fun googleEmail(sp: SharedPreferences) =
        sp.getString("sb_google_email", null)

    /** Identity providers on the account ("google", "email", …),
     *  refreshed from the auth user on every connect/fetchMe. */
    fun identityProviders(sp: SharedPreferences): List<String> =
        sp.getString("sb_providers", null)?.split(",")
            ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** True when Google is the only saved sign-in: Supabase refuses
     *  to delete the last identity, so unlink needs an email linked
     *  first. Progress itself is never at risk either way. */
    fun googleIsOnlyIdentity(sp: SharedPreferences): Boolean {
        val providers = identityProviders(sp)
        return googleLinked(sp) &&
            (providers.isEmpty() || providers.all { it == "google" || it == "anonymous" }) &&
            linkedEmail(sp) == null
    }

    /**
     * V29: real progress on THIS phone. A fresh guest auto-created
     * by autoConnect (generated username + friend code, nothing
     * played) is NOT progress — Continue with Google on a fresh
     * phone must SIGN IN to the existing Google-linked account
     * (plain OAuth), not manual-link Google onto the throwaway
     * guest, which fails identity_already_exists when that Google
     * already belongs to the real account. Only an established
     * guest (played / earned / custom name kept) uses the link
     * flow, so its progress and friend code carry over.
     */
    fun hasLocalProgress(sp: SharedPreferences): Boolean {
        if (sp.getInt("xp", 0) > 0 || sp.getInt("plays", 0) > 0 ||
            sp.getInt("fin", 0) > 0 || sp.getInt("r_score", 0) > 0 ||
            sp.getInt("stars_total_floor", 0) > 0 ||
            sp.getInt("v16_gate_stars", 0) > 0 ||
            sp.getInt("legacy_stars_bonus", 0) > 0 ||
            sp.getInt("a_hits", 0) > 0 ||
            sp.getInt("v13_coins_earned", 0) > 0 ||
            sp.getInt("v13_coins", 0) > 0 ||
            sp.getInt("sb_restored_stars", 0) > 0) return true
        // a name the player chose (not the generated guest name,
        // which applyUsername mirrors into pname) is worth keeping
        val pname = sp.getString("pname", null)?.takeIf { it.isNotBlank() }
        if (pendingProfileName(sp) != null) return true
        if (pname != null && pname != "Player" && pname != username(sp))
            return true
        // restored scores waiting to re-download are progress too
        if (!sp.getString("sb_ghosts", null).isNullOrBlank() &&
            sp.getString("sb_ghosts", null) != "[]") return true
        return sp.all.keys.any {
            it.startsWith("best_") || it.startsWith("s5_") }
    }

    /** True = Continue with Google signs in to the existing
     *  account; false = Link Google onto this guest. */
    fun googleSignInMode(sp: SharedPreferences): Boolean =
        !googleLinked(sp) && linkedEmail(sp) == null &&
            !hasLocalProgress(sp)

    /** A sign-in switched accounts and the server profile has not
     *  been pulled into local prefs yet: snapshot pushes are held
     *  so a fresh local snapshot can never clobber the restored
     *  stars/avatar/banner/showcase/DNA/recent on the server. */
    fun restorePending(sp: SharedPreferences): Boolean =
        sp.getBoolean("sb_restore_pending", false)

    // V27: baked config only — stored overrides never mask it.
    private fun base(sp: SharedPreferences) = DEFAULT_URL
    private fun key(sp: SharedPreferences) = DEFAULT_KEY

    /** Permanent config failure (wrong/revoked publishable key):
     *  retrying can never heal it, and it is not "Offline". */
    fun isConfigError(e: Throwable): Boolean =
        e.message?.contains("Invalid API key", true) == true ||
            (e is BackendException && e.httpCode == 401 &&
                e.message?.contains("api key", true) == true)

    /** True when the server has no such RPC/table yet (SQL not run). */
    fun isNotSetup(e: Throwable): Boolean {
        val m = e.message ?: return false
        return (e is BackendException && e.httpCode == 404) ||
            m.contains("PGRST202") || m.contains("PGRST205") ||
            m.contains("Could not find the function") ||
            m.contains("Could not find the table")
    }

    /** Plain UI text for any failure. Network = "Offline", never raw. */
    fun friendlyError(e: Throwable): String =
        if (isConfigError(e)) "Online not set up" else when (e.message) {
        "username_taken" -> "Username taken"
        "username_invalid" -> "Name: 3-16 letters, numbers, _"
        "username_reserved" -> "That name is reserved"
        "username_blocked" -> "Pick another name"
        "username_cooldown" -> "Name can change once a week"
        "friend_code_not_found" -> "Code not found"
        "friend_code_is_yours" -> "That's your code"
        "friend_limit" -> "Friend list full"
        "too_many_attempts", "too_many_submissions" -> "Try again later"
        "tournament_not_open" -> "No tournament song yet"
        "tournament_song_mismatch" -> "Tournament song changed"
        "not_friends", "friend_not_found" -> "Not friends"
        // V28 live race: plain states, never raw server text
        "race_room_not_found" -> "Room not found"
        "race_room_full" -> "Room full"
        "race_not_invited" -> "Room not found"
        "race_host_only" -> "Host picks the song"
        "race_no_song" -> "Pick a song first"
        "race_waiting" -> "Waiting for opponent"
        "race_song_mismatch" -> "Song doesn't match"
        "race_already_started" -> "Race already started"
        "race_invalid" -> "Race not ready"
        // V30 notifications / server challenges: plain states
        "already_claimed" -> "Already claimed"
        "insufficient" -> "Not enough coins"
        "delete_not_setup" -> "Delete not set up yet"
        "email_mismatch" -> "Google and email must be the same address"
        "reauth_required" -> "Confirm it's you first"
        "reauth_mismatch" -> "That account doesn't match this one"
        "session_expired" -> "Sign in again first"
        "challenge_not_found" -> "Challenge gone"
        "challenge_invalid" -> "Challenge not ready"
        "challenge_expired" -> "Challenge expired"
        // TAP-XXXXXX short challenge codes (CHALLENGE_CODES.sql)
        "challenge_code_not_found" -> "Code not found"
        "challenge_code_invalid" -> "That is not a challenge code"
        "challenge_code_expired" -> "Challenge expired"
        "score_rejected" -> "Score not accepted"
        "banned" -> "Account blocked"
        // V25 account linking: plain, never the raw provider error
        "identity_already_exists", "email_exists", "user_already_exists" ->
            "Already linked — sign in instead"
        "single_identity_not_deletable", "google_only_identity",
        "email_only_identity" ->
            "Link another sign-in first — that is your only saved sign-in"
        "identity_not_found", "google_not_linked" -> "Google not linked"
        "email_not_linked" -> "Email not linked"
        "user_not_found" -> "No account with that email"
        "email_not_confirmed" -> "Check your email"
        "invalid_credentials" -> "Wrong email or password"
        "weak_password" -> "Password too weak — 8+ characters"
        "password_short" -> "Password: 8+ characters"
        "password_mismatch" -> "Passwords do not match"
        "otp_expired", "token_expired" -> "Code expired — email a new one"
        "manual_linking_disabled", "provider_disabled",
        "google_link_unavailable" -> "Google link not available"
        "auth_redirect_empty", "access_denied" -> "Sign-in didn't finish"
        "session_expired" -> "Try again"
        "over_email_send_rate_limit", "over_request_rate_limit" ->
            "Try again later"
        "anonymous_provider_disabled", "signup_disabled",
        "captcha_failed" -> "Online not set up"
        else -> if (e.message?.endsWith("_invalid") == true)
            "Score not accepted" else "Offline"
    }

    /** Server said no for good (sanity/validation): retrying the
     *  same submit can never succeed, so the queue drops it. */
    private fun isPermanentRejection(e: Throwable): Boolean {
        val m = e.message ?: return false
        if (m == "score_rejected" || m == "banned" ||
            m.endsWith("_invalid")) return true
        // other 4xx (not auth, not rate limit) will not heal either
        return e is BackendException && e.httpCode in 400..499 &&
            e.httpCode != 401 && e.httpCode != 408 && e.httpCode != 429 &&
            !isNotSetup(e)
    }

    // Offensive-name filter, mirrored in SANITY.sql
    // (afro_username_blocked) — keep the two lists in step.
    // Leetspeak folds, separators drop, repeats collapse; hard
    // stems match anywhere, soft words only whole/_-token, so
    // Shittu, Hancock, Dickson, Assassin stay allowed.
    private val HARD_WORDS = listOf(
        "fuck", "bitch", "cunt", "nigger", "nigga", "faggot", "whore",
        "slut", "pussy", "motherfucker", "dickhead", "bullshit",
        "asshole", "arsehole", "wanker", "bastard", "retard",
        "ashawo", "olosho", "kike", "wetback", "tranny", "rapist",
        "pedophile", "paedophile", "childporn", "hitler")
    private val SOFT_WORDS = listOf(
        "shit", "ass", "sex", "porn", "cock", "dick", "cum", "fag",
        "rape", "nazi", "penis", "vagina", "boobs", "tits", "anal",
        "oral", "jizz", "hentai", "milf", "dildo", "blowjob",
        "handjob", "orgasm", "erection")

    fun usernameBlocked(name: String): Boolean {
        val folded = name.lowercase().map { c ->
            when (c) {
                '0' -> 'o'; '1' -> 'i'; '3' -> 'e'; '4' -> 'a'
                '5' -> 's'; '7' -> 't'; '@' -> 'a'; '$' -> 's'
                else -> c
            }
        }.joinToString("")
        fun squash(w: String) =
            w.replace(Regex("[^a-z]"), "").replace(Regex("(.)\\1+"), "$1")
        val squashed = squash(folded)
        if (squashed.contains("afrotap")) return true
        if (HARD_WORDS.any { squashed.contains(squash(it)) }) return true
        val tokens = folded.replace(Regex("[^a-z_]"), "_").split('_')
        return SOFT_WORDS.any { squashed == squash(it) || it in tokens }
    }

    // ---------- HTTP ----------
    private fun request(
        sp: SharedPreferences, method: String, path: String,
        body: JSONObject?, auth: Boolean,
    ): String {
        val conn = URL(base(sp) + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method; conn.connectTimeout = 8000; conn.readTimeout = 12000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("apikey", key(sp))
            // Publishable key is not a JWT: apikey header only,
            // Authorization carries the session token when signed in.
            if (auth) sp.getString("sb_access", null)
                ?.takeIf { it.isNotBlank() }?.let {
                    conn.setRequestProperty("Authorization", "Bearer $it")
                }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                val j = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
                val msg = listOf("error_code", "message", "msg", "error_description", "error", "code")
                    .firstNotNullOfOrNull { j.optString(it).takeIf { s -> s.isNotBlank() } }
                    ?: "HTTP $code"
                throw BackendException(msg, code)
            }
            return text
        } finally { conn.disconnect() }
    }

    private fun post(sp: SharedPreferences, path: String, body: JSONObject, auth: Boolean) =
        JSONObject(request(sp, "POST", path, body, auth).ifEmpty { "{}" })

    private fun saveSession(sp: SharedPreferences, j: JSONObject) {
        val e = sp.edit()
        j.optString("access_token").takeIf { it.isNotBlank() }
            ?.let { e.putString("sb_access", it) }
        j.optString("refresh_token").takeIf { it.isNotBlank() }
            ?.let { e.putString("sb_refresh", it) }
        j.optJSONObject("user")?.let { u ->
            val newUid = u.optString("id").takeIf { it.isNotBlank() }
            val oldUid = sp.getString("sb_uid", null)
            if (newUid != null) e.putString("sb_uid", newUid)
            // V29 account switch (fresh guest -> existing Google /
            // email account on sign-in): the old guest's username,
            // friend code, snapshot throttle and ghost cache belong
            // to the old account. Drop them and mark restore
            // pending so connect() pulls the real profile before
            // anything pushes a fresh snapshot over it. Linking
            // keeps the same uid, so none of this fires there.
            if (newUid != null && oldUid != null && newUid != oldUid) {
                val oldName = sp.getString("sb_username", null)
                e.remove("sb_username").remove("sb_code")
                    .remove("sb_snapshot_hash").remove("sb_snapshot_at")
                    .remove("sb_snapshot_try").remove("sb_ghosts")
                    .remove("sb_ghosts_uid").remove("sb_restore_at")
                    .remove("sb_pname_pending").remove("sb_pname_notice")
                    // V31: coin queue/wallet + state tracking
                    // belong to the old account; the restored
                    // wallet/blob land via refreshRestore
                    .remove("sb_coin_queue").remove("sb_coin_server_bal")
                    .remove("sb_coin_uid").remove("sb_coin_claims")
                    .remove("sb_coin_at").remove("sb_state_version")
                    .remove("sb_state_hashes").remove("sb_state_stamps")
                    .remove("sb_state_try").remove("sb_pending_history")
                    .remove("sb_coin_seed_hold_at")
                    .remove("sb_restored_totals").remove("sb_restored_top")
                    .putBoolean("sb_restore_pending", true)
                if (sp.getString("pname", null) == oldName)
                    e.remove("pname")
            }
            val email = u.optString("email")
            // V29 robust identities: provider may sit on the
            // identity, inside identity_data, or only in
            // app_metadata.providers — read all three so Google /
            // email state never reads stale-false after a redirect
            // whose token response trims the identities array.
            val providers = LinkedHashSet<String>()
            var googleEmail: String? = null
            val ids = u.optJSONArray("identities")
            if (ids != null) for (i in 0 until ids.length()) {
                val id = ids.optJSONObject(i) ?: continue
                val data = id.optJSONObject("identity_data")
                val provider = id.optString("provider")
                    .ifBlank { data?.optString("provider") ?: "" }
                    .trim().lowercase()
                if (provider.isBlank() || provider == "anonymous")
                    continue
                providers.add(provider)
                if (provider == "google")
                    googleEmail = data?.optString("email")
                        ?.takeIf { it.isNotBlank() } ?: googleEmail
            }
            val meta = u.optJSONObject("app_metadata")
            meta?.optJSONArray("providers")?.let { arr ->
                for (i in 0 until arr.length())
                    arr.optString(i).trim().lowercase()
                        .takeIf { it.isNotBlank() && it != "anonymous" }
                        ?.let { providers.add(it) }
            }
            meta?.optString("provider")?.trim()?.lowercase()
                ?.takeIf { it.isNotBlank() && it != "anonymous" }
                ?.let { providers.add(it) }
            val identitiesKnown = ids != null || providers.isNotEmpty()
            e.putBoolean("sb_is_anon",
                if (u.has("is_anonymous")) u.optBoolean("is_anonymous")
                else providers.isEmpty() && email.isBlank())
            if (identitiesKnown) {
                // sb_email means a real email identity (magic
                // link), not just the address Google carried in —
                // otherwise unlinking Google would leave a phantom
                // "Linked · email" behind.
                e.putString("sb_providers", providers.joinToString(","))
                e.putBoolean("sb_google_linked", "google" in providers)
                if ("email" in providers && email.isNotBlank())
                    e.putString("sb_email", email)
                else e.remove("sb_email")
                if ("google" in providers)
                    (googleEmail ?: email.takeIf { it.isNotBlank() })
                        ?.let { e.putString("sb_google_email", it) }
                else e.remove("sb_google_email")
                if (providers.isNotEmpty())
                    e.putBoolean("save_prompt_seen", true)
            } else if (email.isNotBlank() && !u.optBoolean("is_anonymous", true)) {
                // token response with no identity detail at all:
                // keep the last known providers/google flag rather
                // than flipping them false on a trimmed payload
                e.putString("sb_email", email)
            }
        }
        e.apply()
    }

    /**
     * Guest sign-in (or refresh). Blocking — call off main thread.
     * [allowFreshGuest] false is the account-linking guard (V25):
     * if this phone already has an account (sb_uid) whose session
     * cannot be refreshed, throw instead of silently signing up a
     * fresh guest — linking Google/email to that new guest would
     * orphan the real account's progress and friend code.
     */
    private fun ensureSession(sp: SharedPreferences, allowFreshGuest: Boolean = true) =
        synchronized(sessionLock) { ensureSessionLocked(sp, allowFreshGuest) }

    private fun ensureSessionLocked(sp: SharedPreferences, allowFreshGuest: Boolean) {
        if (!sp.getString("sb_access", null).isNullOrBlank()) return
        val refresh = sp.getString("sb_refresh", null)
        if (!refresh.isNullOrBlank()) {
            try {
                saveSession(sp, post(sp, "/auth/v1/token?grant_type=refresh_token",
                    JSONObject().put("refresh_token", refresh), auth = false))
                return
            } catch (e: Exception) { /* fall through */ }
        }
        // A uid with no profile/code is a poisoned partial session,
        // not a real account — it must not lock linking out forever.
        if (!allowFreshGuest && !sp.getString("sb_code", null).isNullOrBlank())
            throw BackendException("session_expired")
        val j = post(sp, "/auth/v1/signup", JSONObject(), auth = false)
        if (j.optString("access_token").isBlank())
            throw BackendException(
                j.optString("error_code").ifBlank { "signup_failed" })
        saveSession(sp, j)
    }

    /** Authed request for account linking: one refresh-and-retry on
     *  an expired token, never a fresh guest (see ensureSession). */
    private fun linkRequest(
        sp: SharedPreferences, method: String, path: String, body: JSONObject?,
    ): String {
        ensureSession(sp, allowFreshGuest = false)
        return try {
            request(sp, method, path, body, auth = true)
        } catch (e: BackendException) {
            if (e.httpCode == 401 || e.message?.contains("JWT") == true) {
                sp.edit().remove("sb_access").apply()
                ensureSession(sp, allowFreshGuest = false)
                request(sp, method, path, body, auth = true)
            } else throw e
        }
    }

    private fun rpcRaw(sp: SharedPreferences, fn: String, body: JSONObject = JSONObject()): String {
        ensureSession(sp)
        return try {
            request(sp, "POST", "/rest/v1/rpc/$fn", body, auth = true)
        } catch (e: BackendException) {
            if (e.httpCode == 401 || e.message?.contains("JWT") == true) {
                sp.edit().remove("sb_access").apply(); ensureSession(sp)
                request(sp, "POST", "/rest/v1/rpc/$fn", body, auth = true)
            } else throw e
        }
    }

    private fun rpc(sp: SharedPreferences, fn: String, body: JSONObject = JSONObject()) =
        JSONObject(rpcRaw(sp, fn, body).ifEmpty { "{}" })

    private fun rpcArray(sp: SharedPreferences, fn: String, body: JSONObject = JSONObject()) =
        try { JSONArray(rpcRaw(sp, fn, body)) } catch (e: BackendException) { throw e }
        catch (e: Exception) { JSONArray() }

    // ---------- profile / username sync ----------
    private fun applyUsername(sp: SharedPreferences, u: String) {
        if (u.isBlank()) return
        sp.edit().putString("sb_username", u).putString("pname", u).apply()
        try { onUsernameChanged?.invoke(u) } catch (e: Exception) { /* hook only */ }
    }

    private fun validUsername(s: String) = s.matches(Regex("^[A-Za-z0-9_]{3,16}$"))
    private fun sanitized(s: String) =
        s.trim().replace(Regex("\\s+"), "_").replace(Regex("[^A-Za-z0-9_]"), "").take(16)

    /**
     * Connect: guest account + profile, username synced to pname.
     * A custom profile name is pushed up once (server cooldown/taken
     * rules apply; on refusal the server name wins and lands in pname).
     * Returns username to friend code. Blocking — off main thread.
     */
    fun connect(sp: SharedPreferences): Pair<String, String> {
        val p = rpc(sp, "ensure_profile")
        var u = p.optString("username"); val c = p.optString("friend_code")
        val pname = sp.getString("pname", "Player") ?: "Player"
        val want = sanitized(pname)
        var refused: String? = null
        // V29 restore: after an account switch the server username
        // wins outright — a fresh guest's generated name mirrored
        // into pname must never be pushed over the restored name.
        // Same guard when pname is just the previous guest name.
        val restoring = restorePending(sp)
        val pushName = !restoring && pname != "Player" &&
            pname != username(sp)
        if (pushName && validUsername(want) && want != u &&
            !usernameBlocked(want)) {
            try { u = rpc(sp, "set_username", JSONObject().put("p_username", want))
                .optString("username").ifBlank { u } }
            catch (e: Exception) { refused = e.message /* server wins */ }
        }
        // An offline-kept profile-name edit (saveProfileName) rides
        // this same push: success or a username refusal settles it
        // (refusal reverts pname below and leaves a plain notice for
        // the profile card); anything else keeps it marked unsynced.
        // No pending marker = the pre-existing sync, untouched.
        val pending = pendingProfileName(sp)
        val pnameNow = sp.getString("pname", null)
        sp.edit().putString("sb_code", c).apply()
        applyUsername(sp, u)
        if (pending != null) when {
            pending == u ->
                sp.edit().remove("sb_pname_pending").apply()
            pending == want && refused?.startsWith("username_") == true ->
                sp.edit().remove("sb_pname_pending")
                    .putString("sb_pname_notice",
                        friendlyError(BackendException(refused!!))).apply()
            pending == pnameNow ->
                // still unsynced (transient failure, or the edit
                // landed while connecting): undo the pname clobber
                sp.edit().putString("pname", pending).apply()
            else -> // superseded by a newer save elsewhere
                sp.edit().remove("sb_pname_pending").apply()
        }
        // V28: always refresh identities (Google/email/unlink state)
        // and push the profile snapshot, so a friend opening this
        // profile sees current stars/level/banner, not last week's.
        // V29: pull the server profile/scores FIRST (restore after
        // sign-in, ghost-song cache otherwise) — pushing before the
        // pull is what would clobber a restored account with a
        // fresh local snapshot. syncProfileSnapshot itself also
        // refuses while restore is still pending.
        try { fetchMe(sp) } catch (e: Exception) { /* guest/offline */ }
        runCatching { refreshRestore(sp) }
        flushQueue(sp)
        runCatching { syncProfileSnapshot(sp) }
        return u to c
    }

    /**
     * First-launch auto-connect; swallows failure (retried next open).
     * V26: failure sets a cooldown so page opens / network flaps do
     * not burn the anonymous-signup rate limit; [force] (manual
     * Retry) bypasses a transient cooldown. Last error code is kept
     * (code only) so the card can show an accurate plain state.
     */
    fun autoConnect(sp: SharedPreferences, force: Boolean = false): Boolean {
        // V27: clear stale paste-box overrides; a config error
        // recorded against a previous baked key must not block
        // the fixed key shipped in an update.
        if (sp.contains("sb_url") || sp.contains("sb_key"))
            sp.edit().remove("sb_url").remove("sb_key").apply()
        val keyTag = DEFAULT_KEY.hashCode()
        if (sp.getInt("sb_error_key", 0) != keyTag &&
            sp.getString("sb_last_error", null)
                ?.contains("Invalid API key", true) == true)
            sp.edit().remove("sb_last_error").remove("sb_next_try")
                .remove("sb_error_key").apply()
        if (!force && System.currentTimeMillis() <
            sp.getLong("sb_next_try", 0L)) return false
        return try {
            connect(sp)
            sp.edit().remove("sb_next_try").remove("sb_last_error")
                .remove("sb_error_key").apply()
            true
        } catch (e: Exception) {
            val rateLimited = e.message == "over_request_rate_limit" ||
                (e is BackendException && e.httpCode == 429)
            // config error: stop automatic retrying (manual Retry
            // with force still tries); transient/rate-limit back off
            val waitMs = when {
                isConfigError(e) -> Long.MAX_VALUE / 2
                rateLimited -> 15 * 60_000L
                else -> 45_000L
            }
            sp.edit().putString("sb_last_error", e.message ?: "offline")
                .putInt("sb_error_key", keyTag)
                .putLong("sb_next_try",
                    if (waitMs > Long.MAX_VALUE / 4) Long.MAX_VALUE
                    else System.currentTimeMillis() + waitMs)
                .apply()
            false
        }
    }

    /** Accurate plain connect state for the Online card. */
    fun connectState(sp: SharedPreferences): String =
        if (!friendCode(sp).isNullOrBlank()) ""
        else friendlyError(BackendException(
            sp.getString("sb_last_error", null) ?: "offline"))

    fun setUsername(sp: SharedPreferences, name: String): String {
        val clean = name.trim()
        if (usernameBlocked(clean)) throw BackendException("username_blocked")
        val p = rpc(sp, "set_username", JSONObject().put("p_username", clean))
        val u = p.optString("username")
        applyUsername(sp, u)
        // a confirmed save settles any offline-kept profile edit
        sp.edit().remove("sb_pname_pending").remove("sb_pname_notice").apply()
        return u
    }

    /** Availability + free suggestions (check_username, SANITY.sql).
     *  Throws BackendException with [isNotSetup] until it is run. */
    fun checkUsername(sp: SharedPreferences, name: String): JSONObject {
        val j = try {
            rpc(sp, "check_username",
                JSONObject().put("p_username", name.trim()))
        } catch (e: Exception) {
            if (isNotSetup(e)) markSanityNotSetup(sp)
            throw e
        }
        sp.edit().putBoolean("sb_sanity_ready", true).apply()
        return j
    }

    /** True once a SANITY.sql RPC has answered; false once one
     *  has answered "not set up"; null = never asked. */
    fun sanityReady(sp: SharedPreferences): Boolean? =
        if (sp.contains("sb_sanity_ready"))
            sp.getBoolean("sb_sanity_ready", false) else null

    private fun markSanityNotSetup(sp: SharedPreferences) {
        sp.edit().putBoolean("sb_sanity_ready", false).apply()
    }

    /** Unverified local suggestions (server check not set up). */
    fun localSuggestions(name: String): List<String> {
        val base = sanitized(name).ifBlank { "Player" }
        return listOf("2", "3", "7", "_ng").mapNotNull { suffix ->
            val cand = base.take(16 - suffix.length) + suffix
            cand.takeIf { validUsername(it) && !usernameBlocked(it) }
        }.distinct()
    }

    /** Suggestions for a taken/blocked name: server-verified when
     *  SANITY.sql is live, plain local guesses until then. */
    fun usernameSuggestions(sp: SharedPreferences, name: String): List<String> =
        try {
            val a = checkUsername(sp, name).optJSONArray("suggestions")
            val list = (0 until (a?.length() ?: 0))
                .mapNotNull { a?.optString(it)?.takeIf { s -> s.isNotBlank() } }
            list.ifEmpty { localSuggestions(name) }
        } catch (e: Exception) {
            if (isNotSetup(e)) markSanityNotSetup(sp)
            localSuggestions(name)
        }

    // ---------- profile-name edit (uniqueness-checked) ----------
    enum class ProfileNameState { SAVED, REJECTED, OFFLINE }

    /** [name] is what the profile field should show afterwards:
     *  the saved name, the previous name on rejection, or the
     *  kept-locally name while offline. [message] is plain UI text. */
    data class ProfileNameResult(
        val state: ProfileNameState, val name: String,
        val message: String, val suggestions: List<String> = emptyList(),
    )

    /** Offline-kept profile name still waiting to sync, if any. */
    fun pendingProfileName(sp: SharedPreferences): String? =
        sp.getString("sb_pname_pending", null)?.takeIf { it.isNotBlank() }

    /** Plain notice left by a settled offline edit (e.g. the name
     *  turned out taken on reconnect); read once, for the card. */
    fun consumeProfileNameNotice(sp: SharedPreferences): String? {
        val n = sp.getString("sb_pname_notice", null)
        if (n != null) sp.edit().remove("sb_pname_notice").apply()
        return n
    }

    private val RESERVED_USERNAMES = setOf(
        "admin", "afrotap", "moderator", "support", "system",
        "official", "staff", "guest", "player")

    private fun suggestionsOf(check: JSONObject): List<String> {
        val a = check.optJSONArray("suggestions")
        return (0 until (a?.length() ?: 0))
            .mapNotNull { a?.optString(it)?.takeIf { s -> s.isNotBlank() } }
    }

    /**
     * Save a profile-name edit as the online username, checked
     * server-side (check_username, then set_username — the set is
     * the real uniqueness gate, so a name grabbed between check
     * and set still reverts). Taken / blocked / reserved / invalid
     * / cooldown: pname reverts to the previous (server) name and
     * the plain reason comes back, with free suggestions where a
     * different name would help. Offline or transient failure:
     * the new name is kept locally, marked unsynced, and retried
     * by [connect] on reconnect and on profile entry — only a
     * server refusal reverts it. Until SANITY.sql is run the
     * check is skipped and set_username alone enforces uniqueness.
     * [notifyOnReject] leaves the plain reason for the profile
     * card when the edit is committed while leaving the screen.
     * Blocking — off main thread.
     */
    fun saveProfileName(
        sp: SharedPreferences, raw: String,
        notifyOnReject: Boolean = false,
    ): ProfileNameResult {
        val want = raw.trim()
        var previous = username(sp)
            ?: sp.getString("pname", "Player") ?: "Player"
        fun rejected(message: String, suggestions: List<String>) =
            ProfileNameResult(ProfileNameState.REJECTED, previous,
                message, suggestions).also {
                val e = sp.edit().putString("pname", previous)
                    .remove("sb_pname_pending")
                if (notifyOnReject) e.putString("sb_pname_notice", message)
                e.apply()
            }
        if (want == previous) {
            sp.edit().putString("pname", want)
                .remove("sb_pname_pending").remove("sb_pname_notice").apply()
            return ProfileNameResult(
                ProfileNameState.SAVED, want, "Username saved")
        }
        if (!validUsername(want)) return rejected(
            friendlyError(BackendException("username_invalid")),
            // e.g. "Abu ro" -> Abu_ro, still checked on tap
            listOf(sanitized(want)).filter {
                validUsername(it) && it != previous &&
                    it.lowercase() !in RESERVED_USERNAMES &&
                    !usernameBlocked(it) })
        if (want.lowercase() in RESERVED_USERNAMES) return rejected(
            friendlyError(BackendException("username_reserved")),
            usernameSuggestions(sp, want))
        if (usernameBlocked(want)) return rejected(
            friendlyError(BackendException("username_blocked")),
            usernameSuggestions(sp, want))
        try {
            if (username(sp) == null) {
                // never connected: create the profile first so the
                // check/set have an account; its generated name is
                // the revert target if this edit is refused
                val u = rpc(sp, "ensure_profile").optString("username")
                if (u.isNotBlank()) { previous = u; applyUsername(sp, u) }
            }
            val check = try { checkUsername(sp, want) }
                catch (e: Exception) {
                    if (isNotSetup(e)) null else throw e
                }
            if (check != null && !check.optBoolean("available")) {
                val reason = check.optString("reason", "username_taken")
                return rejected(
                    friendlyError(BackendException(reason)),
                    if (reason == "username_cooldown" ||
                        reason == "username_invalid") emptyList()
                    else suggestionsOf(check))
            }
            val saved = setUsername(sp, want).ifBlank { want }
            return ProfileNameResult(
                ProfileNameState.SAVED, saved, "Username saved")
        } catch (e: Exception) {
            val m = e.message ?: ""
            if (m.startsWith("username_") || m == "banned") return rejected(
                friendlyError(e),
                if (m in setOf("username_taken", "username_blocked",
                        "username_reserved"))
                    usernameSuggestions(sp, want) else emptyList())
            // offline / transient: keep the name, mark unsynced
            sp.edit().putString("pname", want)
                .putString("sb_pname_pending", want).apply()
            return ProfileNameResult(ProfileNameState.OFFLINE, want,
                if (m == "too_many_attempts") friendlyError(e) else "Offline")
        }
    }

    /** Legacy push of an already-written pname; profile edits use
     *  [saveProfileName] (checked, reverting) instead. Returns the
     *  online username, or null if nothing/invalid/offline. */
    fun syncProfileNameToOnline(sp: SharedPreferences): String? {
        val want = sanitized(sp.getString("pname", "") ?: "")
        if (!validUsername(want) || want == username(sp)) return username(sp)
        return try { setUsername(sp, want) } catch (e: Exception) { null }
    }

    /** Refresh stored email/guest flag from the auth user. */
    /**
     * Heal the email identity row. Setting a password on a
     * Google account (PUT /auth/v1/user) gives working
     * email+password sign-in but Supabase creates NO email
     * identity row for it, so the account still has exactly
     * one identity: unlink Google is refused as the only
     * sign-in and unlink email says "Email not linked", even
     * though email+password works. The ensure_email_identity
     * RPC (EMAIL_IDENTITY.sql) inserts that row server-side
     * when the caller has a confirmed email + password.
     * Best-effort: until the SQL is run this is a no-op and
     * nothing else breaks. Blocking — off main thread.
     */
    fun ensureEmailIdentity(sp: SharedPreferences) {
        runCatching {
            linkRequest(sp, "POST",
                "/rest/v1/rpc/ensure_email_identity", JSONObject())
        }
    }

    fun fetchMe(sp: SharedPreferences): JSONObject {
        // linkRequest, not ensureSession: an established account
        // whose refresh died must fail plainly, never be replaced
        // by a fresh guest (which would orphan friends/code).
        // Heal a password-only email link first so the identity
        // list below already shows email as linked.
        ensureEmailIdentity(sp)
        val u = JSONObject(linkRequest(sp, "GET", "/auth/v1/user", null))
        saveSession(sp, JSONObject().put("user", u))
        return u
    }

    // ---------- friends / boards ----------
    fun addFriend(sp: SharedPreferences, code: String): String =
        rpc(sp, "add_friend", JSONObject().put("p_code", code.trim().uppercase()))
            .optString("username")

    fun removeFriend(sp: SharedPreferences, friendId: String) {
        rpc(sp, "remove_friend", JSONObject().put("p_friend_id", friendId))
    }

    fun friends(sp: SharedPreferences): JSONArray = rpcArray(sp, "list_friends")

    /** Friend profile + top songs (get_friend_scores, TOURNAMENTS.sql extra). */
    fun friendScores(sp: SharedPreferences, friendId: String, limit: Int = 50): JSONObject =
        rpc(sp, "get_friend_scores",
            JSONObject().put("p_friend_id", friendId).put("p_limit", limit))

    /**
     * V28 rich friend profile (PROFILE.sql get_friend_profile):
     * banner/level/title/stars/medals/showcase/DNA/recent + top
     * songs. Until that SQL is run the RPC is missing and this
     * falls back plainly to get_friend_scores — the page renders
     * whatever fields exist and hides the rest, never fake data.
     */
    fun friendProfile(sp: SharedPreferences, friendId: String, limit: Int = 50): JSONObject =
        try {
            rpc(sp, "get_friend_profile",
                JSONObject().put("p_friend_id", friendId).put("p_limit", limit))
        } catch (e: Exception) {
            if (isNotSetup(e)) friendScores(sp, friendId, limit) else throw e
        }

    /**
     * Submit the public profile snapshot (PROFILE.sql
     * set_profile_snapshot). Throttled + change-checked so connect/
     * results/friends-open can all call it freely; [force] bypasses
     * the throttle after a result or equip change. Before PROFILE.sql
     * is run, falls back to the existing set_avatar RPC so the face
     * at least syncs. Never throws. Blocking — off main thread.
     */
    fun syncProfileSnapshot(sp: SharedPreferences, force: Boolean = false): Boolean {
        // V29: never push over a restored account before its
        // server profile has been pulled into local prefs.
        if (restorePending(sp)) return false
        // V31: coin ledger + state blob sync on the same
        // triggers (connect, results, equip); each half
        // throttles itself and degrades plainly pre-RESTORE.sql
        syncCoinsAndState(sp, force)
        val body = try { profileSnapshotProvider?.invoke() }
            catch (e: Exception) { null } ?: return false
        val stamp = body.toString().hashCode()
        val now = System.currentTimeMillis()
        if (!force && stamp == sp.getInt("sb_snapshot_hash", 0) &&
            now - sp.getLong("sb_snapshot_at", 0L) < 6 * 3600_000L) return true
        if (!force && now - sp.getLong("sb_snapshot_try", 0L) < 60_000L)
            return false
        sp.edit().putLong("sb_snapshot_try", now).apply()
        return try {
            rpc(sp, "set_profile_snapshot", body)
            sp.edit().putInt("sb_snapshot_hash", stamp)
                .putLong("sb_snapshot_at", now)
                .putBoolean("sb_profile_ready", true).apply()
            true
        } catch (e: Exception) {
            if (isNotSetup(e)) {
                sp.edit().putBoolean("sb_profile_ready", false).apply()
                // pre-PROFILE.sql fallback: avatar_id already exists
                runCatching {
                    rpc(sp, "set_avatar", JSONObject().put(
                        "p_avatar_id", body.optString("p_avatar_id")))
                }
            }
            false
        }
    }

    /** Fire-and-forget snapshot submit (equip/showcase/results). */
    fun syncProfileSnapshotAsync(sp: SharedPreferences) {
        Thread { runCatching { syncProfileSnapshot(sp, force = true) } }.start()
    }

    fun myScores(sp: SharedPreferences, limit: Int = 200): JSONArray =
        rpcArray(sp, "get_my_scores", JSONObject().put("p_limit", limit))

    // ---------- V29 account restore / ghost songs ----------
    /** One server score whose song file may not be on this phone
     *  yet: shown in All Songs as a Download row (ghost) until the
     *  library owns it again. Cached in prefs, so it survives
     *  offline after the restore that fetched it. */
    data class GhostSong(
        val title: String, val artist: String, val score: Int,
        val percent: Double, val stars: Int, val medal: String,
        val maxCombo: Int, val songKey: String,
    ) {
        val medalLabel: String get() = when (medal) {
            "gold" -> "Gold"; "platinum" -> "Platinum"
            "diamond" -> "Diamond"
            "diamond_perfect" -> "Diamond Perfect"
            else -> ""
        }
    }

    /** Normalised title/artist key for ghost-vs-library matching. */
    fun ghostNorm(s: String): String = s.lowercase()
        .replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "")
        .replace(Regex("""\[[^]]*]|\([^)]*\)"""), " ")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun cachedGhosts(sp: SharedPreferences): List<GhostSong> {
        // never show another account's ghosts after a switch
        val owner = sp.getString("sb_ghosts_uid", null)
        if (owner != null && owner != userId(sp)) return emptyList()
        val raw = sp.getString("sb_ghosts", null) ?: return emptyList()
        val arr = try { JSONArray(raw) } catch (e: Exception) {
            return emptyList() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim()
            if (title.isBlank()) null else GhostSong(
                title, o.optString("artist").trim(), o.optInt("score"),
                o.optDouble("percent"), o.optInt("stars"),
                o.optString("medal"), o.optInt("max_combo"),
                o.optString("song_key"))
        }
    }

    private fun intOrNull(o: JSONObject?, key: String): Int? =
        if (o == null || !o.has(key) || o.isNull(key)) null
        else o.optInt(key)

    /**
     * Pull the server account into local prefs (V29). Username /
     * friend code already land via ensure_profile in [connect];
     * friends are server-side (list_friends). This merges the
     * profile snapshot (get_friend_profile on self — PROFILE.sql;
     * falls back to get_friend_scores avatar/stars) and every
     * submitted score (get_my_scores, phase-1 RPC, so no new SQL):
     *  - xp / star floors / gate stars / best score+combo only
     *    ever ratchet up (max), so a second phone's progress and
     *    this phone's progress both survive;
     *  - avatar / banner / showcase take the server values only
     *    while restore is pending (account switch), never over a
     *    deliberate local equip on later connects;
     *  - medal counts / DNA / recent / songs / plays are cached
     *    as restored floors the snapshot provider merges by max,
     *    so the next push cannot zero them from an empty library;
     *  - scores are cached as ghost songs for All Songs.
     * Throttled to 15 min unless [force] (account open) or restore
     * is pending. Returns true when the pull landed. Blocking.
     */
    fun refreshRestore(
        sp: SharedPreferences, force: Boolean = false,
    ): Boolean {
        val pending = restorePending(sp)
        val now = System.currentTimeMillis()
        val last = sp.getLong("sb_restore_at", 0L)
        if (!pending && now - last < (if (force) 20_000L else 900_000L))
            return true
        // dead session on an established account: fail plainly
        // instead of letting an RPC mint a fresh guest under us
        if (userId(sp) != null && accessToken(sp) == null &&
            sp.getString("sb_refresh", null).isNullOrBlank())
            return false
        val uid = userId(sp) ?: try {
            fetchMe(sp); userId(sp)
        } catch (e: Exception) { null } ?: return false
        // profile snapshot (self); null only if neither RPC exists
        val profile = try { friendProfile(sp, uid, 200) }
            catch (e: Exception) { if (isNotSetup(e)) null else throw e }
        val scores = myScores(sp, 500)
        // dedupe ghost rows by normalised title|artist, best wins
        val byKey = LinkedHashMap<String, JSONObject>()
        var scoreStars = 0
        var bestScore = 0; var bestCombo = 0
        val medalFromScores = IntArray(4)
        val medalNames = listOf(
            "gold", "platinum", "diamond", "diamond_perfect")
        for (i in 0 until scores.length()) {
            val o = scores.optJSONObject(i) ?: continue
            if (o.optString("title").isBlank()) continue
            scoreStars += o.optInt("stars").coerceIn(0, 5)
            bestScore = maxOf(bestScore, o.optInt("score"))
            bestCombo = maxOf(bestCombo, o.optInt("max_combo"))
            medalNames.indexOf(o.optString("medal"))
                .takeIf { it >= 0 }?.let { medalFromScores[it]++ }
            val k = ghostNorm(o.optString("title")) + "|" +
                ghostNorm(o.optString("artist"))
            val prev = byKey[k]
            if (prev == null || o.optInt("score") > prev.optInt("score"))
                byKey[k] = o
        }
        val ghosts = JSONArray()
        byKey.values.sortedByDescending { it.optInt("score") }
            .forEach { o ->
                ghosts.put(JSONObject()
                    .put("title", o.optString("title").trim())
                    .put("artist", o.optString("artist").trim())
                    .put("score", o.optInt("score"))
                    .put("percent", o.optDouble("percent"))
                    .put("stars", o.optInt("stars").coerceIn(0, 5))
                    .put("medal", o.optString("medal"))
                    .put("max_combo", o.optInt("max_combo"))
                    .put("song_key", o.optString("song_key")))
            }
        val e = sp.edit()
        e.putString("sb_ghosts", ghosts.toString())
            .putString("sb_ghosts_uid", uid)
            .putLong("sb_restore_at", now)
        // stars: displayed floor + gate ratchet + restored floors
        val totalStars = maxOf(
            intOrNull(profile, "total_stars") ?: 0, scoreStars)
        val earned = maxOf(
            intOrNull(profile, "earned_stars") ?: 0, scoreStars)
        if (totalStars > 0) {
            e.putInt("stars_total_floor", maxOf(
                sp.getInt("stars_total_floor", 0), totalStars))
            e.putInt("sb_restored_stars", maxOf(
                sp.getInt("sb_restored_stars", 0), totalStars))
        }
        if (earned > 0) {
            e.putInt("v16_gate_stars", maxOf(
                sp.getInt("v16_gate_stars", 0), earned))
            e.putInt("sb_restored_earned", maxOf(
                sp.getInt("sb_restored_earned", 0), earned))
        }
        // xp (level derives from it); level-only fallback if the
        // snapshot has a level but no xp yet
        val serverXp = intOrNull(profile, "xp")
            ?: intOrNull(profile, "level")?.let { lv ->
                if (lv > 1) 100 * (lv - 1) * (lv - 1) else 0 }
        if (serverXp != null && serverXp > sp.getInt("xp", 0)) {
            e.putInt("xp", serverXp)
            if (xpState >= 0) xpState = maxOf(xpState, serverXp)
        }
        if (bestScore > sp.getInt("r_score", 0))
            e.putInt("r_score", bestScore)
        if (bestCombo > sp.getInt("r_combo", 0))
            e.putInt("r_combo", bestCombo)
        intOrNull(profile, "songs_played")?.let {
            e.putInt("sb_restored_songs", maxOf(
                sp.getInt("sb_restored_songs", 0),
                maxOf(it, byKey.size)))
        } ?: e.putInt("sb_restored_songs", maxOf(
            sp.getInt("sb_restored_songs", 0), byKey.size))
        intOrNull(profile, "plays")?.let {
            e.putInt("sb_restored_plays", maxOf(
                sp.getInt("sb_restored_plays", 0), it))
        }
        // medal counts: snapshot when present, else counted from
        // the score rows; cached as a floor for the provider
        val snapMedals = profile?.optJSONArray("medal_counts")
        val medals = IntArray(4) { i ->
            maxOf(snapMedals?.optInt(i) ?: 0, medalFromScores[i],
                sp.getString("sb_restored_medals", null)
                    ?.split(",")?.getOrNull(i)?.toIntOrNull() ?: 0)
        }
        e.putString("sb_restored_medals", medals.joinToString(","))
        profile?.optJSONArray("dna")?.takeIf { it.length() > 0 }
            ?.let { e.putString("sb_restored_dna", it.toString()) }
        profile?.optJSONArray("recent")?.takeIf { it.length() > 0 }
            ?.let { e.putString("sb_restored_recent", it.toString()) }
        if (pending && profile != null) {
            // server look wins on a fresh restore
            profile.optString("avatar_id").toIntOrNull()
                ?.coerceIn(0, 29)?.let {
                    e.putInt("avatar", it)
                    e.putStringSet("v16_gf_avatars",
                        sp.getStringSet("v16_gf_avatars", emptySet())
                            .orEmpty() + it.toString())
                }
            intOrNull(profile, "banner_id")?.coerceIn(0, 10)?.let {
                e.putInt("banner_id", it); bannerState = it
                if (it < 5) e.putStringSet("v16_gf_banners",
                    sp.getStringSet("v16_gf_banners", emptySet())
                        .orEmpty() + it.toString())
            }
            profile.optString("showcase")
                .takeIf { it.isNotBlank() }?.let {
                    e.putString("showcase", it); showcaseState = it
                }
        }
        e.apply()
        canonicalStarPrefs(sp)
        // V31: coin wallet + state blob pull/merge/apply.
        // While pending, server LWW sections win and pushes
        // are held inside syncState; the coin queue from the
        // pre-restore guest was dropped at account switch, so
        // the server balance lands clean (repeated season
        // claim reversed). Pre-RESTORE.sql both halves report
        // not-ready and restore settles exactly as V29/V30.
        var v31Landed = true
        try { syncCoins(sp, force = true) }
        catch (ex: Exception) { v31Landed = false }
        try { syncState(sp, force = true) }
        catch (ex: Exception) { v31Landed = false }
        if (restoreSqlReady(sp) == false) v31Landed = true
        // Restore is only settled once a profile actually landed;
        // scores alone still cache ghosts, but the snapshot push
        // stays held rather than risk the server avatar/look.
        if (profile != null && v31Landed) {
            val wasPending = restorePending(sp)
            sp.edit().remove("sb_restore_pending").apply()
            if (wasPending) runCatching { syncState(sp, force = true) }
        }
        return profile != null
    }

    // ---------- V31 full restore: coin ledger + state blob ----------
    // RESTORE.sql. Coins/claims are server-owned (ledger RPCs,
    // exact-amount validation, one-time claim keys); everything
    // else rides a private versioned JSONB state blob merged
    // field-wise client-side (max/union/newest-section) with a
    // compare-and-swap push, so two phones cannot clobber each
    // other and a fresh phone cannot overwrite a restored
    // account. Until RESTORE.sql is run every call here fails
    // isNotSetup, sb_restore_ready=false, and the app degrades
    // plainly to the V29/V30 restore; coin deltas keep queueing
    // locally and seed into the wallet at migration.
    private val coinLock = Any()
    private val coinSyncing = AtomicBoolean(false)
    private val stateSyncing = AtomicBoolean(false)
    @Volatile private var lastCoinSyncTry = 0L

    /** True once a RESTORE.sql RPC answered, false once one
     *  answered "not set up", null = never asked. */
    fun restoreSqlReady(sp: SharedPreferences): Boolean? =
        if (sp.contains("sb_restore_ready"))
            sp.getBoolean("sb_restore_ready", false) else null

    private fun markRestoreReady(sp: SharedPreferences, ready: Boolean) {
        sp.edit().putBoolean("sb_restore_ready", ready).apply()
    }

    // ----- coin queue (durable, uid-tagged, offline-first) -----
    private fun loadCoinQueue(sp: SharedPreferences): MutableList<JSONObject> {
        val arr = try { JSONArray(sp.getString("sb_coin_queue", "[]")) }
            catch (e: Exception) { JSONArray() }
        return (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }.toMutableList()
    }

    private fun saveCoinQueue(sp: SharedPreferences, q: List<JSONObject>) {
        val arr = JSONArray(); q.forEach { arr.put(it) }
        sp.edit().putString("sb_coin_queue", arr.toString()).commit()
    }

    /** Coin deltas still waiting to reach the server ledger. */
    fun pendingCoinDeltas(sp: SharedPreferences): Int =
        synchronized(coinLock) { loadCoinQueue(sp).size }

    /**
     * Queue one coin movement for the server ledger. Called by
     * V13.kt at every earn/spend/shop/season site after the
     * local balance already moved; revive spends (Revive.kt,
     * no hook) are caught by reconciliation in [syncCoins].
     * Never blocks, never throws; a background sync is kicked
     * (claim entries immediately, run earnings debounced --
     * the results flush covers those).
     */
    fun queueCoinDelta(
        sp: SharedPreferences, delta: Int, reason: String,
        claim: String?,
    ) {
        if (delta == 0 && claim == null) return
        synchronized(coinLock) {
            val q = loadCoinQueue(sp)
            q.add(JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("delta", delta).put("reason", reason)
                .put("claim", claim ?: JSONObject.NULL)
                .put("at", System.currentTimeMillis())
                .put("uid", userId(sp) ?: JSONObject.NULL))
            // Bound the queue if the server stays unreachable
            // for months: merge run earnings (total preserved,
            // chunks stay under the server's per-run cap).
            if (q.size > 400) {
                val runs = q.filter { it.optString("reason") == "run" }
                var total = runs.sumOf { it.optInt("delta") }
                q.removeAll(runs)
                while (total > 0) {
                    val chunk = minOf(total, 250); total -= chunk
                    q.add(JSONObject()
                        .put("id", UUID.randomUUID().toString())
                        .put("delta", chunk).put("reason", "run")
                        .put("claim", JSONObject.NULL)
                        .put("at", System.currentTimeMillis())
                        .put("uid", userId(sp) ?: JSONObject.NULL))
                }
            }
            saveCoinQueue(sp, q)
        }
        syncCoinsAsync(sp, immediate = claim != null)
    }

    fun syncCoinsAsync(sp: SharedPreferences, immediate: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!immediate && now - lastCoinSyncTry < 20_000L) return
        Thread { runCatching { syncCoins(sp) } }.start()
    }

    /** Local claim markers the server ledger confirms: shop
     *  ownership, season claimed, mission grant keys. */
    private fun applyCoinClaims(sp: SharedPreferences, claims: JSONArray?) {
        if (claims == null) return
        val list = (0 until claims.length())
            .mapNotNull { claims.optString(it).takeIf { s -> s.isNotBlank() } }
        sp.edit().putString("sb_coin_claims", claims.toString()).apply()
        val e = sp.edit()
        val owned = sp.getStringSet("v13_owned", emptySet())
            .orEmpty().toMutableSet()
        val grants = sp.getStringSet("v13_grants", emptySet())
            .orEmpty().toMutableSet()
        var ownedChanged = false; var grantsChanged = false
        val seasonKey = runCatching { v13SeasonNow().second }.getOrNull()
        for (c in list) when {
            c.startsWith("shop:") ->
                if (owned.add(c.removePrefix("shop:"))) ownedChanged = true
            c.startsWith("season:") ->
                if (c.removePrefix("season:") == seasonKey)
                    e.putString("v13_season_claimed", seasonKey)
            c.startsWith("mission:") -> {
                // mission:w:2026-12-21:w_plays -> mission_w:2026-12-21_w_plays
                val parts = c.split(":")
                if (parts.size == 4 && grants.add(
                        "mission_${parts[1]}:${parts[2]}_${parts[3]}"))
                    grantsChanged = true
            }
            c.startsWith("run:") ->
                if (grants.add("run_" + c.removePrefix("run:")))
                    grantsChanged = true
        }
        if (ownedChanged) e.putStringSet("v13_owned", owned)
        if (grantsChanged) e.putStringSet("v13_grants", grants)
        e.apply()
    }

    private fun adoptCoinWallet(
        sp: SharedPreferences, wallet: JSONObject,
        remainingQueue: List<JSONObject>,
    ) {
        val serverBal = wallet.optInt("balance")
        val pending = remainingQueue.sumOf { it.optInt("delta") }
        val local = (serverBal + pending).coerceAtLeast(0)
        V13Coins.state = local
        val earned = maxOf(sp.getInt("v13_coins_earned", 0),
            wallet.optInt("earned") + remainingQueue
                .filter { it.optInt("delta") > 0 }
                .sumOf { it.optInt("delta") })
        sp.edit().putInt("v13_coins", local)
            .putInt("v13_coins_earned", earned)
            .putInt("sb_coin_server_bal", serverBal)
            .putString("sb_coin_uid", userId(sp))
            .putLong("sb_coin_at", System.currentTimeMillis())
            .apply()
        applyCoinClaims(sp, wallet.optJSONArray("claims"))
    }

    /**
     * Reconcile + flush the coin queue against the server
     * ledger. First sync migrates: the wallet seeds from this
     * phone's balance/earned/already-taken claims (or, if a
     * wallet already exists, the server balance wins and the
     * queue applies on top -- a repeated season claim is
     * rejected already_claimed and its local +150 is reversed
     * by adopting the server balance). Unhooked balance moves
     * (revive spends) are detected as local != server + queue
     * and queued as revive/adjust entries. Returns true when
     * the wallet is known and the queue flushed; false when
     * RESTORE.sql is not run yet. Blocking -- off main thread.
     */
    fun syncCoins(sp: SharedPreferences, force: Boolean = false): Boolean {
        if (!coinSyncing.compareAndSet(false, true)) return false
        lastCoinSyncTry = System.currentTimeMillis()
        try {
            val uid = userId(sp) ?: return false
            // queue entries from another account (guest play
            // before signing in to the real account) never
            // apply to this wallet; untagged pre-connect
            // entries are dropped while a restore is pending
            // for the same reason, kept otherwise.
            synchronized(coinLock) {
                val q = loadCoinQueue(sp).filter { entry ->
                    val owner = entry.optString("uid")
                        .takeIf { it.isNotBlank() && it != "null" }
                    owner == uid || (owner == null && !restorePending(sp))
                }
                saveCoinQueue(sp, q)
            }
            val knownBal = if (sp.getString("sb_coin_uid", null) == uid &&
                sp.contains("sb_coin_server_bal"))
                sp.getInt("sb_coin_server_bal", 0) else null
            // streak XP claim registration (delta-0 claim key):
            // the ceremony grants XP locally; registering the
            // day server-side + restoring streakClaimDay in the
            // state blob closes the clear-and-reclaim loop.
            val claimDay = sp.getLong("streakClaimDay", -9)
            if (claimDay == today()) {
                val key = "streak:$claimDay"
                val known = sp.getString("sb_coin_claims", "") ?: ""
                val queued = synchronized(coinLock) {
                    loadCoinQueue(sp).any { it.optString("claim") == key }
                }
                if (!known.contains(key) && !queued)
                    queueCoinDelta(sp, 0, "claim", key)
            }
            if (knownBal != null) {
                // reconciliation: catch revive spends / any
                // balance move that bypassed queueCoinDelta
                val q = synchronized(coinLock) { loadCoinQueue(sp) }
                val expected = knownBal + q.sumOf { it.optInt("delta") }
                val diff = coinBalance(sp) - expected
                if (diff != 0) {
                    val ladder = setOf(-50, -100, -200, -400,
                        -800, -1600, -3200, -6400)
                    when {
                        diff in ladder ->
                            queueCoinDelta(sp, diff, "revive", null)
                        diff > 0 -> queueCoinDelta(
                            sp, minOf(diff, 250), "run", null)
                        // unknown spend: server rejects it and
                        // adoption reverses it, rather than
                        // trusting an unexplained deduction
                        else -> queueCoinDelta(sp, diff, "adjust", null)
                    }
                }
            }
            // A fresh phone restoring an account whose main
            // phone has not migrated yet must not seed an
            // empty wallet (that would block the real balance
            // forever): hold seeding, only pull, until a
            // wallet appears or 30 days pass (main phone gone).
            val seedHoldAt = sp.getLong("sb_coin_seed_hold_at", 0L)
            val seedHeld = knownBal == null &&
                (restorePending(sp) || seedHoldAt > 0L) &&
                (seedHoldAt == 0L || System.currentTimeMillis() -
                    seedHoldAt < 30L * 24 * 3600_000L)
            if (seedHeld && seedHoldAt == 0L)
                sp.edit().putLong("sb_coin_seed_hold_at",
                    System.currentTimeMillis()).apply()
            var wallet: JSONObject
            try {
                wallet = if (knownBal == null && seedHeld) {
                    rpc(sp, "coin_wallet")
                } else if (knownBal == null) {
                    // one-time migration seed (ignored server-
                    // side if a wallet already exists)
                    val seeds = JSONArray()
                    sp.getString("v13_season_claimed", null)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { seeds.put("season:$it") }
                    for (g in sp.getStringSet("v13_grants", emptySet())
                        .orEmpty()) {
                        if (g.startsWith("mission_")) {
                            val rest = g.removePrefix("mission_")
                            val cut = rest.lastIndexOf('_')
                            if (cut > 0) seeds.put(
                                "mission:${rest.substring(0, cut)}:" +
                                    rest.substring(cut + 1))
                        }
                    }
                    for (item in sp.getStringSet("v13_owned", emptySet())
                        .orEmpty())
                        if (!item.endsWith("_plain") &&
                            !item.endsWith("_classic"))
                            seeds.put("shop:$item")
                    if (claimDay > 0) seeds.put("streak:$claimDay")
                    val ids = JSONArray()
                    synchronized(coinLock) {
                        loadCoinQueue(sp).forEach { ids.put(it.optString("id")) }
                    }
                    rpc(sp, "coin_migrate", JSONObject()
                        .put("p_balance", coinBalance(sp))
                        .put("p_earned", sp.getInt("v13_coins_earned", 0))
                        .put("p_claims", seeds)
                        .put("p_entry_ids", ids))
                } else if (synchronized(coinLock) {
                        loadCoinQueue(sp).isEmpty() } &&
                    !force && System.currentTimeMillis() -
                        sp.getLong("sb_coin_at", 0L) < 900_000L) {
                    return true // fresh enough, nothing queued
                } else {
                    rpc(sp, "coin_wallet")
                }
            } catch (e: Exception) {
                if (isNotSetup(e)) { markRestoreReady(sp, false); return false }
                throw e
            }
            markRestoreReady(sp, true)
            if (!wallet.optBoolean("migrated")) {
                // seed held: nothing to adopt yet, local
                // balance/queue stay as they are
                return seedHeld
            }
            if (seedHoldAt > 0L)
                sp.edit().remove("sb_coin_seed_hold_at").apply()
            // apply the queue in batches; applied + rejected
            // both leave the queue (rejected = server said no
            // for good: already claimed / insufficient / invalid)
            while (true) {
                val batch = synchronized(coinLock) {
                    loadCoinQueue(sp).take(200) }
                if (batch.isEmpty()) break
                val entries = JSONArray()
                batch.forEach { entry ->
                    entries.put(JSONObject()
                        .put("id", entry.optString("id"))
                        .put("delta", entry.optInt("delta"))
                        .put("reason", entry.optString("reason"))
                        .put("claim", entry.optString("claim")
                            .takeIf { it.isNotBlank() && it != "null" }
                            ?: JSONObject.NULL))
                }
                wallet = try {
                    rpc(sp, "coin_apply",
                        JSONObject().put("p_entries", entries))
                } catch (e: Exception) {
                    if (isNotSetup(e)) {
                        markRestoreReady(sp, false); return false
                    }
                    throw e
                }
                val done = HashSet<String>()
                wallet.optJSONArray("applied")?.let { a ->
                    for (i in 0 until a.length()) done.add(a.optString(i))
                }
                wallet.optJSONArray("rejected")?.let { a ->
                    for (i in 0 until a.length()) {
                        val r = a.optJSONObject(i) ?: continue
                        done.add(r.optString("id"))
                        // a shop buy the server refused (other
                        // phone spent first) un-owns the item
                        val claim = r.optString("claim")
                        if (claim.startsWith("shop:")) {
                            val item = claim.removePrefix("shop:")
                            val owned = sp.getStringSet(
                                "v13_owned", emptySet()).orEmpty()
                                .toMutableSet()
                            if (owned.remove(item)) {
                                val e = sp.edit()
                                    .putStringSet("v13_owned", owned)
                                for (kind in listOf("frame", "note",
                                        "combo", "trophy", "judge", "lane",
                                        "bg", "theme"))
                                    if (sp.getString(
                                            "v13_equip_$kind", null) == item)
                                        e.remove("v13_equip_$kind")
                                e.apply()
                            }
                        }
                    }
                }
                synchronized(coinLock) {
                    saveCoinQueue(sp, loadCoinQueue(sp)
                        .filter { it.optString("id") !in done })
                }
                if (done.isEmpty()) break // server made no progress
            }
            val remaining = synchronized(coinLock) { loadCoinQueue(sp) }
            adoptCoinWallet(sp, wallet, remaining)
            return remaining.isEmpty()
        } finally { coinSyncing.set(false) }
    }

    // ----- state blob: export / merge / apply -----
    /**
     * V35 canonical star prefs, one meaning each, ratcheted by
     * max so no restore path can leave them disagreeing:
     *  - "stars_total_floor": displayed total floor
     *  - "v16_gate_stars": earned/gate stars (no legacy bonus)
     *  - "sb_restored_stars"/"sb_restored_earned": restored
     *    mirrors of the two above for snapshot providers
     * Display floor is never below gate stars; mirrors are
     * written back from the canonical values. Called after
     * every restore/apply and before every state export.
     */
    private fun canonicalStarPrefs(sp: SharedPreferences) {
        val gate = maxOf(sp.getInt("v16_gate_stars", 0),
            sp.getInt("sb_restored_earned", 0))
        val floor = maxOf(sp.getInt("stars_total_floor", 0),
            sp.getInt("sb_restored_stars", 0), gate)
        sp.edit().putInt("stars_total_floor", floor)
            .putInt("sb_restored_stars", floor)
            .putInt("v16_gate_stars", gate)
            .putInt("sb_restored_earned", gate).apply()
    }

    /**
     * Canonical coin prefs: balance is "v13_coins" (mirrored
     * in V13Coins.state, server ledger authoritative on sync
     * via adoptCoinWallet), lifetime earned is
     * "v13_coins_earned" (state-blob counter, max-merged).
     * The balance itself is deliberately NOT a max-merged
     * counter — that would resurrect spent coins on restore.
     */
    private fun canonicalCoinPrefs(sp: SharedPreferences) {
        val bal = coinBalance(sp)
        if (sp.getInt("v13_coins", 0) != bal)
            sp.edit().putInt("v13_coins", bal).apply()
    }

    private val COUNTER_KEYS = listOf(
        "xp", "plays", "fin", "r_score", "r_combo", "a_hits",
        "a_perf", "a_fever", "a_fcs", "a_swipes", "a_days",
        "legacy_stars_bonus", "stars_total_floor", "v16_gate_stars",
        "sb_restored_stars", "sb_restored_earned",
        "v13_coins_earned") + B35_COUNTER_KEYS
    private val EQUIP_INT_KEYS = listOf(
        "avatar", "banner_id", "skin", "tap", "trail", "frame",
        "vinyl", "cassette")
    private val EQUIP_STR_KEYS = listOf(
        "hero", "showcase", "v13_equip_frame", "v13_equip_note",
        "v13_equip_combo", "v13_equip_trophy",
        // V36 judgement/lane/background/theme equips restore too
        "v13_equip_judge", "v13_equip_lane", "v13_equip_bg",
        "v13_equip_theme")
    private val GF_SET_KEYS = listOf(
        "v16_gf_avatars", "v16_gf_banners", "v16_gf_skins",
        "v16_gf_tap", "v16_gf_trail", "v16_gf_frame",
        "v16_gf_vinyl", "v16_gf_tour", "v17_gf_avatars",
        "v17_gf_banners", "v17_gf_skins", "v17_gf_tap",
        "v17_gf_trail", "v17_gf_frame", "v17_gf_vinyl",
        "v17_gf_cassette", "v17_gf_tour",
        // V36: v35 grandfather sets were never in the blob — a restore
        // could re-lock what V35 grandfathered. Union them like the rest.
        "v35_gf_avatars", "v35_gf_banners", "v35_gf_skins",
        "v35_gf_tap", "v35_gf_trail", "v35_gf_frame",
        "v35_gf_vinyl", "v35_gf_cassette", "v35_gf_tour")

    private fun setJson(values: Collection<String>): JSONArray =
        JSONArray().apply { values.sorted().forEach { put(it) } }

    private fun jsonSet(a: JSONArray?): MutableSet<String> {
        val out = mutableSetOf<String>()
        if (a != null) for (i in 0 until a.length())
            a.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        return out
    }

    /** LWW section wrapper {at, data}; stamp moves only when
     *  the section actually changed since the last sync, and a
     *  never-synced section stamps 0 against an existing server
     *  blob so a fresh phone's defaults cannot clobber it. */
    private fun lwwSection(
        sp: SharedPreferences, name: String, data: JSONObject,
        serverExists: Boolean,
    ): JSONObject {
        val hashes = try {
            JSONObject(sp.getString("sb_state_hashes", "{}") ?: "{}")
        } catch (e: Exception) { JSONObject() }
        val stamps = try {
            JSONObject(sp.getString("sb_state_stamps", "{}") ?: "{}")
        } catch (e: Exception) { JSONObject() }
        val hash = data.toString().hashCode()
        var at = stamps.optLong(name, 0L)
        if (hashes.optInt(name, Int.MIN_VALUE) != hash) {
            at = if (!hashes.has(name) && serverExists) 0L
                else System.currentTimeMillis()
            hashes.put(name, hash); stamps.put(name, at)
            sp.edit().putString("sb_state_hashes", hashes.toString())
                .putString("sb_state_stamps", stamps.toString()).apply()
        }
        return JSONObject().put("at", at).put("data", data)
    }

    private fun exportState(
        sp: SharedPreferences, serverExists: Boolean,
    ): JSONObject {
        canonicalStarPrefs(sp); canonicalCoinPrefs(sp)
        val all = sp.all
        val counters = JSONObject()
        for (k in COUNTER_KEYS) counters.put(k, sp.getInt(k, 0))
        counters.put("secs", sp.getFloat("secs", 0f).toDouble())
        val equipped = JSONObject()
        for (k in EQUIP_INT_KEYS)
            if (sp.contains(k)) equipped.put(k, sp.getInt(k, 0))
        for (k in EQUIP_STR_KEYS)
            sp.getString(k, null)?.let { equipped.put(k, it) }
        // present keys only: an untouched default on one phone
        // must not overwrite a chosen setting from another
        val settings = JSONObject()
        settings.put("ui_theme", "dark") // V40 light removed
        for (k in listOf("two", "vib", "sfx", "pv"))
            if (sp.contains(k)) settings.put(k, sp.getBoolean(k, true))
        if (sp.contains("group")) settings.put("group", sp.getInt("group", 0))
        sp.getString("group_name", null)?.let { settings.put("group_name", it) }
        val offsets = JSONObject()
        for ((k, v) in all)
            if ((k == "off" || k.startsWith("off_")) && v is Int)
                offsets.put(k, v)
        settings.put("offsets", offsets)
        val playlists = JSONObject()
        val plNames = (sp.getString("pl_names", "") ?: "")
            .split("\u001F").filter { it.isNotEmpty() }
        for (n in plNames) playlists.put(n, setJson(
            sp.getStringSet("pl_$n", emptySet()).orEmpty()))
        val library = JSONObject()
            .put("favs", setJson(
                sp.getStringSet("fav_songs", emptySet()).orEmpty()))
            .put("playlists", playlists)
        val gf = JSONObject()
        for (k in GF_SET_KEYS) gf.put(k, setJson(
            sp.getStringSet(k, emptySet()).orEmpty()))
        gf.put("v16_gf_done", sp.getBoolean("v16_gf_done", false))
            .put("v17_gf_done", sp.getBoolean("v17_gf_done", false))
            .put("v35_gf_done", sp.getBoolean("v35_gf_done", false))
            .put("v16_gf_stars", sp.getInt("v16_gf_stars", 0))
            .put("v17_gf_stars", sp.getInt("v17_gf_stars", 0))
            .put("v35_gf_stars", sp.getInt("v35_gf_stars", 0))
        val badges = JSONObject()
        for ((k, v) in all)
            if (k.startsWith("bdg_") && v is Set<*>)
                badges.put(k.removePrefix("bdg_"),
                    setJson(v.filterIsInstance<String>()))
        // V35: per-genre clear counters + distinct-genre and
        // clear-day sets ride with badges/secrets so Genre and
        // Perfect Week secrets restore with the rest.
        val genreClears = JSONObject()
        for ((k, v) in all)
            if (k.startsWith("b35_genre_clears_") && v is Int)
                genreClears.put(k, v)
        val secrets = JSONObject()
            .put("sec", setJson(
                sp.getStringSet("sec", emptySet()).orEmpty()))
            .put("badges", badges)
            .put("a_full", sp.getBoolean("a_full", false))
            .put("a_shuffle", sp.getBoolean("a_shuffle", false))
            .put("genreClears", genreClears)
            .put("genresCleared", setJson(
                sp.getStringSet("b35_genre_cleared_set", emptySet())
                    .orEmpty()))
            .put("clearDays", setJson(
                sp.getStringSet("b35_clear_days", emptySet())
                    .orEmpty()))
        val bests = JSONObject(); val playsPer = JSONObject()
        val tiers = JSONObject(); val dayCounters = JSONObject()
        val shuffle = JSONObject(); val boards = JSONObject()
        val todayDay = today()
        for ((k, v) in all) when {
            (k.startsWith("best_") || k.startsWith("s5_")) && v is String ->
                if (bests.length() < 1000) bests.put(k, v)
            k.startsWith("plays_") && v is Int ->
                if (playsPer.length() < 1000)
                    playsPer.put(k.removePrefix("plays_"), v)
            k.startsWith("tier28_") && v is Int ->
                if (tiers.length() < 1000)
                    tiers.put(k.removePrefix("tier28_"), v)
            (k.startsWith("d_plays_") || k.startsWith("w_plays_")) &&
                v is Int -> {
                val day = k.substringAfterLast('_').toLongOrNull()
                if (day != null && day >= todayDay - 21)
                    dayCounters.put(k, v)
            }
            (k.startsWith("d_combo_") || k.startsWith("d_clean_")) &&
                v is Boolean -> {
                val day = k.substringAfterLast('_').toLongOrNull()
                if (day != null && day >= todayDay - 21)
                    dayCounters.put(k, v)
            }
            k.startsWith("sh_") && v is String -> {
                val day = k.removePrefix("sh_")
                    .substringBefore('_').toLongOrNull()
                if (day != null && day >= todayDay - 7)
                    shuffle.put(k, v)
            }
            k.startsWith("ms_") && v is String -> boards.put(k, v)
        }
        // keep the newest mission boards only
        val boardKeys = boards.keys().asSequence().sortedDescending()
            .take(24).toSet()
        boards.keys().asSequence().toList()
            .filter { it !in boardKeys }.forEach { boards.remove(it) }
        val history = HistoryDb.peek()?.let {
            runCatching { it.exportRestore() }.getOrNull()
        } ?: JSONObject()
        return JSONObject()
            .put("v", 1)
            .put("updated_at", System.currentTimeMillis())
            .put("counters", counters)
            .put("streak", JSONObject()
                .put("streak", sp.getInt("streak", 0))
                .put("streakDay", sp.getLong("streakDay", -9))
                .put("streakClaimDay", sp.getLong("streakClaimDay", -9))
                // V36 daily-chest claim day (max-merged like streakClaimDay)
                .put("chestDay", sp.getLong("v36_chest_day", -9))
                .put("daily", sp.getString("daily", "") ?: ""))
            .put("equipped",
                lwwSection(sp, "equipped", equipped, serverExists))
            .put("settings",
                lwwSection(sp, "settings", settings, serverExists))
            .put("library",
                lwwSection(sp, "library", library, serverExists))
            .put("challenges", lwwSection(sp, "challenges",
                JSONObject().put("codes", setJson(
                    sp.getStringSet("v13_challenges", emptySet())
                        .orEmpty())), serverExists))
            .put("gf", gf).put("secrets", secrets)
            .put("bests", bests).put("playsPer", playsPer)
            .put("tiers", tiers).put("dayCounters", dayCounters)
            .put("shuffle", shuffle).put("boards", boards)
            .put("grants", setJson(
                sp.getStringSet("v13_grants", emptySet()).orEmpty()))
            // V36: owned cosmetics union-merge (gate/reward items have no
            // shop claim to restore from; paid items restore either way)
            .put("owned", setJson(
                sp.getStringSet("v13_owned", emptySet()).orEmpty()))
            .put("seasons", setJson(listOfNotNull(
                sp.getString("v13_season_claimed", null)
                    ?.takeIf { it.isNotBlank() })))
            .put("history", history)
    }

    private fun mergeMaxInts(a: JSONObject?, b: JSONObject?): JSONObject {
        val out = JSONObject()
        val keys = ((a?.keys()?.asSequence()?.toSet() ?: emptySet()) +
            (b?.keys()?.asSequence()?.toSet() ?: emptySet()))
        for (k in keys) out.put(k,
            maxOf(a?.optInt(k, 0) ?: 0, b?.optInt(k, 0) ?: 0))
        return out
    }

    private fun mergeLww(
        server: JSONObject?, local: JSONObject?, serverWins: Boolean,
    ): JSONObject? {
        if (server == null) return local
        if (local == null) return server
        if (serverWins) return server
        return if (local.optLong("at") > server.optLong("at")) local
            else server
    }

    /** Field-wise merge: counters/totals max, sets union,
     *  per-song bests by score, attempts union, LWW sections
     *  by section stamp (server wins ties and, while a restore
     *  is pending, outright). Neither side can zero the other. */
    private fun mergeState(
        server: JSONObject?, local: JSONObject, serverWinsLww: Boolean,
    ): JSONObject {
        if (server == null) return local
        val out = JSONObject().put("v", 1)
            .put("updated_at", maxOf(server.optLong("updated_at"),
                local.optLong("updated_at")))
        val counters = mergeMaxInts(
            server.optJSONObject("counters"),
            local.optJSONObject("counters"))
        counters.put("secs", maxOf(
            server.optJSONObject("counters")?.optDouble("secs", 0.0) ?: 0.0,
            local.optJSONObject("counters")?.optDouble("secs", 0.0) ?: 0.0))
        out.put("counters", counters)
        val sStreak = server.optJSONObject("streak")
        val lStreak = local.optJSONObject("streak")
        val streakWinner = when {
            sStreak == null -> lStreak
            lStreak == null -> sStreak
            lStreak.optLong("streakDay") > sStreak.optLong("streakDay") ->
                lStreak
            lStreak.optLong("streakDay") < sStreak.optLong("streakDay") ->
                sStreak
            else -> if (lStreak.optInt("streak") >=
                sStreak.optInt("streak")) lStreak else sStreak
        }
        out.put("streak", JSONObject()
            .put("streak", streakWinner?.optInt("streak") ?: 0)
            .put("streakDay", streakWinner?.optLong("streakDay", -9) ?: -9)
            .put("streakClaimDay", maxOf(
                sStreak?.optLong("streakClaimDay", -9) ?: -9,
                lStreak?.optLong("streakClaimDay", -9) ?: -9))
            .put("chestDay", maxOf(
                sStreak?.optLong("chestDay", -9) ?: -9,
                lStreak?.optLong("chestDay", -9) ?: -9))
            .put("daily", streakWinner?.optString("daily") ?: ""))
        for (section in listOf("equipped", "settings", "library",
                "challenges"))
            mergeLww(server.optJSONObject(section),
                local.optJSONObject(section), serverWinsLww)
                ?.let { out.put(section, it) }
        val gf = JSONObject()
        for (k in GF_SET_KEYS) gf.put(k, setJson(
            jsonSet(server.optJSONObject("gf")?.optJSONArray(k)) +
                jsonSet(local.optJSONObject("gf")?.optJSONArray(k))))
        for (k in listOf("v16_gf_done", "v17_gf_done", "v35_gf_done")) gf.put(k,
            (server.optJSONObject("gf")?.optBoolean(k) ?: false) ||
                (local.optJSONObject("gf")?.optBoolean(k) ?: false))
        for (k in listOf("v16_gf_stars", "v17_gf_stars", "v35_gf_stars")) gf.put(k,
            maxOf(server.optJSONObject("gf")?.optInt(k) ?: 0,
                local.optJSONObject("gf")?.optInt(k) ?: 0))
        out.put("gf", gf)
        val badges = JSONObject()
        val badgeKeys = ((server.optJSONObject("secrets")
            ?.optJSONObject("badges")?.keys()?.asSequence()?.toSet()
            ?: emptySet()) + (local.optJSONObject("secrets")
            ?.optJSONObject("badges")?.keys()?.asSequence()?.toSet()
            ?: emptySet()))
        for (k in badgeKeys) badges.put(k, setJson(
            jsonSet(server.optJSONObject("secrets")
                ?.optJSONObject("badges")?.optJSONArray(k)) +
                jsonSet(local.optJSONObject("secrets")
                    ?.optJSONObject("badges")?.optJSONArray(k))))
        out.put("secrets", JSONObject()
            .put("sec", setJson(
                jsonSet(server.optJSONObject("secrets")
                    ?.optJSONArray("sec")) +
                    jsonSet(local.optJSONObject("secrets")
                        ?.optJSONArray("sec"))))
            .put("badges", badges)
            .put("a_full",
                (server.optJSONObject("secrets")?.optBoolean("a_full")
                    ?: false) ||
                    (local.optJSONObject("secrets")?.optBoolean("a_full")
                        ?: false))
            .put("a_shuffle",
                (server.optJSONObject("secrets")?.optBoolean("a_shuffle")
                    ?: false) ||
                    (local.optJSONObject("secrets")
                        ?.optBoolean("a_shuffle") ?: false))
            .put("genreClears", mergeMaxInts(
                server.optJSONObject("secrets")
                    ?.optJSONObject("genreClears"),
                local.optJSONObject("secrets")
                    ?.optJSONObject("genreClears")))
            .put("genresCleared", setJson(
                jsonSet(server.optJSONObject("secrets")
                    ?.optJSONArray("genresCleared")) +
                    jsonSet(local.optJSONObject("secrets")
                        ?.optJSONArray("genresCleared"))))
            .put("clearDays", setJson(
                jsonSet(server.optJSONObject("secrets")
                    ?.optJSONArray("clearDays")) +
                    jsonSet(local.optJSONObject("secrets")
                        ?.optJSONArray("clearDays")))))
        val bests = JSONObject()
        val bestKeys = ((server.optJSONObject("bests")?.keys()
            ?.asSequence()?.toSet() ?: emptySet()) +
            (local.optJSONObject("bests")?.keys()?.asSequence()?.toSet()
                ?: emptySet()))
        for (k in bestKeys) {
            val sv = server.optJSONObject("bests")?.optString(k)
            val lv = local.optJSONObject("bests")?.optString(k)
            fun score(v: String?) =
                v?.split("|")?.getOrNull(1)?.toIntOrNull() ?: -1
            bests.put(k, if (score(lv) > score(sv)) lv else sv)
        }
        out.put("bests", bests)
        out.put("playsPer", mergeMaxInts(
            server.optJSONObject("playsPer"),
            local.optJSONObject("playsPer")))
        // tiers are derived locally; local derivation wins,
        // server fills songs this phone has not analysed yet
        val tiers = JSONObject()
        server.optJSONObject("tiers")?.let { t ->
            t.keys().forEach { tiers.put(it, t.optInt(it)) } }
        local.optJSONObject("tiers")?.let { t ->
            t.keys().forEach { tiers.put(it, t.optInt(it)) } }
        out.put("tiers", tiers)
        val dayCounters = JSONObject()
        val dayKeys = ((server.optJSONObject("dayCounters")?.keys()
            ?.asSequence()?.toSet() ?: emptySet()) +
            (local.optJSONObject("dayCounters")?.keys()
                ?.asSequence()?.toSet() ?: emptySet()))
        for (k in dayKeys) {
            val sv = server.optJSONObject("dayCounters")?.opt(k)
            val lv = local.optJSONObject("dayCounters")?.opt(k)
            dayCounters.put(k, when {
                sv is Boolean || lv is Boolean ->
                    (sv as? Boolean ?: false) || (lv as? Boolean ?: false)
                else -> maxOf((sv as? Number)?.toInt() ?: 0,
                    (lv as? Number)?.toInt() ?: 0)
            })
        }
        out.put("dayCounters", dayCounters)
        val shuffle = JSONObject()
        val shuffleKeys = ((server.optJSONObject("shuffle")?.keys()
            ?.asSequence()?.toSet() ?: emptySet()) +
            (local.optJSONObject("shuffle")?.keys()?.asSequence()?.toSet()
                ?: emptySet()))
        for (k in shuffleKeys) {
            val sv = server.optJSONObject("shuffle")?.optString(k)
            val lv = local.optJSONObject("shuffle")?.optString(k)
            fun score(v: String?) =
                v?.substringBefore("|")?.toIntOrNull() ?: -1
            shuffle.put(k, if (score(lv) > score(sv)) lv else sv)
        }
        out.put("shuffle", shuffle)
        val boards = JSONObject()
        server.optJSONObject("boards")?.let { b ->
            b.keys().forEach { boards.put(it, b.optString(it)) } }
        // same period generated differently on two phones: the
        // fresher blob's board wins, claims union either way
        val localBoards = local.optJSONObject("boards")
        if (localBoards != null &&
            local.optLong("updated_at") >= server.optLong("updated_at"))
            localBoards.keys().forEach {
                boards.put(it, localBoards.optString(it)) }
        else localBoards?.keys()?.forEach {
            if (!boards.has(it)) boards.put(it, localBoards.optString(it)) }
        out.put("boards", boards)
        val grants = jsonSet(server.optJSONArray("grants")) +
            jsonSet(local.optJSONArray("grants"))
        // V36: claim/ownership marks outrank run marks at the cap, so a
        // completion/chest/event claim can never fall off and re-pay
        out.put("grants", setJson(
            grants.sortedByDescending {
                it.startsWith("mission_") || it.startsWith("v36_") ||
                    it.startsWith("artist_") || it.startsWith("claim_") ||
                    it.startsWith("season_")
            }.take(600)))
        out.put("owned", setJson(
            jsonSet(server.optJSONArray("owned")) +
                jsonSet(local.optJSONArray("owned"))))
        out.put("seasons", setJson(
            jsonSet(server.optJSONArray("seasons")) +
                jsonSet(local.optJSONArray("seasons"))))
        out.put("history", mergeHistory(
            server.optJSONObject("history"),
            local.optJSONObject("history")))
        return out
    }

    private fun mergeHistory(
        server: JSONObject?, local: JSONObject?,
    ): JSONObject {
        if (server == null) return local ?: JSONObject()
        if (local == null || local.length() == 0) return server
        val byKey = LinkedHashMap<String, JSONArray>()
        for (src in listOf(server, local)) {
            val att = src.optJSONArray("attempts") ?: continue
            for (i in 0 until att.length()) {
                val r = att.optJSONArray(i) ?: continue
                byKey["${r.optLong(0)}|${r.optString(2)}|" +
                    "${r.optInt(3)}|${r.optInt(4)}"] = r
            }
        }
        val attempts = JSONArray()
        byKey.values.sortedBy { it.optLong(0) }.takeLast(2000)
            .forEach { attempts.put(it) }
        fun unionRows(key: String, idOf: (JSONArray) -> String): JSONArray {
            val rows = LinkedHashMap<String, JSONArray>()
            for (src in listOf(server, local)) {
                val a = src.optJSONArray(key) ?: continue
                for (i in 0 until a.length()) {
                    val r = a.optJSONArray(i) ?: continue
                    val prev = rows[idOf(r)]
                    if (prev == null || r.optLong(2) < prev.optLong(2))
                        rows[idOf(r)] = r
                }
            }
            return JSONArray().apply { rows.values.forEach { put(it) } }
        }
        val topBySong = LinkedHashMap<String, JSONArray>()
        for (src in listOf(server, local)) {
            val a = src.optJSONArray("top") ?: continue
            for (i in 0 until a.length()) {
                val r = a.optJSONArray(i) ?: continue
                val prev = topBySong[r.optString(0)]
                if (prev == null || r.optInt(2) > prev.optInt(2))
                    topBySong[r.optString(0)] = r
            }
        }
        val totals = mergeMaxInts(server.optJSONObject("totals"),
            local.optJSONObject("totals"))
        totals.put("secs", maxOf(
            server.optJSONObject("totals")?.optDouble("secs", 0.0) ?: 0.0,
            local.optJSONObject("totals")?.optDouble("secs", 0.0) ?: 0.0))
        return JSONObject()
            .put("attempts", attempts)
            .put("unlocks", unionRows("unlocks") {
                "${it.optString(0)}|${it.optInt(1)}" })
            .put("missions", unionRows("missions") {
                "${it.optString(0)}|${it.optString(1)}" })
            .put("top", JSONArray().apply {
                topBySong.values.sortedByDescending { it.optInt(2) }
                    .take(20).forEach { put(it) } })
            .put("totals", totals)
    }

    /** Write a merged state blob into local prefs/DB. Max/union
     *  fields only ever ratchet up locally; LWW sections were
     *  already resolved by the merge. */
    private fun applyState(sp: SharedPreferences, state: JSONObject) {
        val e = sp.edit()
        state.optJSONObject("counters")?.let { c ->
            for (k in COUNTER_KEYS) {
                val v = maxOf(sp.getInt(k, 0), c.optInt(k))
                e.putInt(k, v)
                if (k == "xp" && xpState >= 0) xpState = maxOf(xpState, v)
            }
            e.putFloat("secs", maxOf(sp.getFloat("secs", 0f),
                c.optDouble("secs", 0.0).toFloat()))
        }
        state.optJSONObject("streak")?.let { s ->
            if (s.optLong("streakDay", -9) >= sp.getLong("streakDay", -9)) {
                e.putInt("streak", s.optInt("streak"))
                    .putLong("streakDay", s.optLong("streakDay", -9))
                if (s.optString("daily").isNotBlank())
                    e.putString("daily", s.optString("daily"))
            }
            e.putLong("streakClaimDay", maxOf(
                sp.getLong("streakClaimDay", -9),
                s.optLong("streakClaimDay", -9)))
            e.putLong("v36_chest_day", maxOf(
                sp.getLong("v36_chest_day", -9),
                s.optLong("chestDay", -9)))
        }
        state.optJSONObject("equipped")?.optJSONObject("data")?.let { d ->
            for (k in EQUIP_INT_KEYS) if (d.has(k)) {
                e.putInt(k, d.optInt(k))
                if (k == "banner_id") bannerState = d.optInt(k)
            }
            for (k in EQUIP_STR_KEYS) if (d.has(k)) {
                e.putString(k, d.optString(k))
                if (k == "showcase") showcaseState = d.optString(k)
            }
        }
        state.optJSONObject("settings")?.optJSONObject("data")?.let { d ->
            // V40: a restored light/auto choice migrates to dark.
            e.putString("ui_theme", "dark"); ThemeState.mode = "dark"
            for (k in listOf("two", "vib", "sfx", "pv"))
                if (d.has(k)) {
                    e.putBoolean(k, d.optBoolean(k))
                    if (k == "sfx") Sfx.enabled = d.optBoolean(k)
                }
            if (d.has("group")) e.putInt("group", d.optInt("group"))
            if (d.has("group_name"))
                e.putString("group_name", d.optString("group_name"))
            d.optJSONObject("offsets")?.let { o ->
                o.keys().forEach { e.putInt(it, o.optInt(it)) } }
        }
        state.optJSONObject("library")?.optJSONObject("data")?.let { d ->
            e.putStringSet("fav_songs", jsonSet(d.optJSONArray("favs")))
            val playlists = d.optJSONObject("playlists")
            val names = playlists?.keys()?.asSequence()?.toList()
                ?: emptyList()
            e.putString("pl_names", names.joinToString("\u001F"))
            for (n in names) e.putStringSet("pl_$n",
                jsonSet(playlists?.optJSONArray(n)))
            for (k in sp.all.keys)
                if (k.startsWith("pl_") && k != "pl_names" &&
                    k.removePrefix("pl_") !in names) e.remove(k)
        }
        state.optJSONObject("challenges")?.optJSONObject("data")
            ?.let { d ->
                e.putStringSet("v13_challenges",
                    jsonSet(d.optJSONArray("codes")))
            }
        state.optJSONObject("gf")?.let { gf ->
            for (k in GF_SET_KEYS) e.putStringSet(k,
                sp.getStringSet(k, emptySet()).orEmpty() +
                    jsonSet(gf.optJSONArray(k)))
            for (k in listOf("v16_gf_done", "v17_gf_done", "v35_gf_done"))
                if (gf.optBoolean(k)) e.putBoolean(k, true)
            for (k in listOf("v16_gf_stars", "v17_gf_stars", "v35_gf_stars"))
                e.putInt(k, maxOf(sp.getInt(k, 0), gf.optInt(k)))
        }
        state.optJSONObject("secrets")?.let { s ->
            e.putStringSet("sec",
                sp.getStringSet("sec", emptySet()).orEmpty() +
                    jsonSet(s.optJSONArray("sec")))
            s.optJSONObject("badges")?.let { b ->
                b.keys().forEach { song ->
                    e.putStringSet("bdg_$song",
                        sp.getStringSet("bdg_$song", emptySet())
                            .orEmpty() + jsonSet(b.optJSONArray(song)))
                }
            }
            if (s.optBoolean("a_full")) e.putBoolean("a_full", true)
            if (s.optBoolean("a_shuffle")) e.putBoolean("a_shuffle", true)
            s.optJSONObject("genreClears")?.let { gc ->
                gc.keys().forEach { k ->
                    if (k.startsWith("b35_genre_clears_"))
                        e.putInt(k, maxOf(sp.getInt(k, 0), gc.optInt(k)))
                }
            }
            val genres = sp.getStringSet("b35_genre_cleared_set",
                emptySet()).orEmpty() +
                jsonSet(s.optJSONArray("genresCleared"))
            if (genres.isNotEmpty()) {
                e.putStringSet("b35_genre_cleared_set", genres)
                e.putInt("b35_genres_cleared", maxOf(
                    sp.getInt("b35_genres_cleared", 0), genres.size))
            }
            val clearDays = sp.getStringSet("b35_clear_days",
                emptySet()).orEmpty() +
                jsonSet(s.optJSONArray("clearDays"))
            if (clearDays.isNotEmpty())
                e.putStringSet("b35_clear_days", clearDays)
        }
        state.optJSONObject("bests")?.let { b ->
            b.keys().forEach { k ->
                val incoming = b.optString(k)
                val local = sp.getString(k, null)
                fun score(v: String?) =
                    v?.split("|")?.getOrNull(1)?.toIntOrNull() ?: -1
                if (score(incoming) > score(local))
                    e.putString(k, incoming)
            }
        }
        state.optJSONObject("playsPer")?.let { p ->
            p.keys().forEach { song ->
                e.putInt("plays_$song", maxOf(
                    sp.getInt("plays_$song", 0), p.optInt(song)))
            }
        }
        state.optJSONObject("tiers")?.let { t ->
            t.keys().forEach { song ->
                if (!sp.contains("tier28_$song"))
                    e.putInt("tier28_$song", t.optInt(song))
            }
        }
        state.optJSONObject("dayCounters")?.let { d ->
            d.keys().forEach { k ->
                when (val v = d.opt(k)) {
                    is Boolean -> if (v) e.putBoolean(k, true)
                    is Number -> e.putInt(k,
                        maxOf(sp.getInt(k, 0), v.toInt()))
                }
            }
        }
        state.optJSONObject("shuffle")?.let { s ->
            s.keys().forEach { k ->
                val incoming = s.optString(k)
                val local = sp.getString(k, null)
                fun score(v: String?) =
                    v?.substringBefore("|")?.toIntOrNull() ?: -1
                if (score(incoming) > score(local))
                    e.putString(k, incoming)
            }
        }
        state.optJSONObject("boards")?.let { b ->
            b.keys().forEach { e.putString(it, b.optString(it)) } }
        val grants = sp.getStringSet("v13_grants", emptySet())
            .orEmpty() + jsonSet(state.optJSONArray("grants"))
        if (grants.isNotEmpty()) e.putStringSet("v13_grants", grants)
        val owned = sp.getStringSet("v13_owned", emptySet())
            .orEmpty() + jsonSet(state.optJSONArray("owned"))
        if (owned.isNotEmpty()) e.putStringSet("v13_owned", owned)
        val seasonKey = runCatching { v13SeasonNow().second }.getOrNull()
        if (seasonKey != null &&
            seasonKey in jsonSet(state.optJSONArray("seasons")))
            e.putString("v13_season_claimed", seasonKey)
        e.apply()
        canonicalStarPrefs(sp)
        // history: import now if the DB exists, else stash for
        // HistoryDb.get to import on first creation
        state.optJSONObject("history")?.takeIf { it.length() > 0 }
            ?.let { h ->
                h.optJSONObject("totals")?.let {
                    sp.edit().putString("sb_restored_totals",
                        it.toString()).apply()
                }
                h.optJSONArray("top")?.let {
                    sp.edit().putString("sb_restored_top",
                        it.toString()).apply()
                }
                val db = HistoryDb.peek()
                if (db != null) runCatching { db.importRestore(h) }
                else sp.edit().putString("sb_pending_history",
                    h.toString()).apply()
            }
        // section hashes/stamps now describe the applied state,
        // so the next export does not re-stamp it as changed
        val hashes = JSONObject(); val stamps = JSONObject()
        for (section in listOf("equipped", "settings", "library",
                "challenges")) {
            val s = state.optJSONObject(section) ?: continue
            hashes.put(section,
                (s.optJSONObject("data") ?: JSONObject())
                    .toString().hashCode())
            stamps.put(section, s.optLong("at"))
        }
        if (hashes.length() > 0) sp.edit()
            .putString("sb_state_hashes", hashes.toString())
            .putString("sb_state_stamps", stamps.toString()).apply()
    }

    private fun trimStateToFit(state: JSONObject): JSONObject {
        // server cap is 1MB; oldest attempts go first (totals
        // floor still carries their aggregate)
        while (state.toString().length > 900_000) {
            val att = state.optJSONObject("history")
                ?.optJSONArray("attempts") ?: break
            if (att.length() == 0) break
            val keep = JSONArray()
            for (i in att.length() / 4 until att.length())
                keep.put(att.optJSONArray(i))
            state.optJSONObject("history")?.put("attempts", keep)
        }
        return state
    }

    /**
     * Pull-merge-apply-push the state blob. While a restore is
     * pending the server's LWW sections win outright and the
     * push is held until the caller clears pending. Returns
     * true when the pull landed (or there is nothing to pull),
     * false when RESTORE.sql is not run yet. Blocking.
     */
    fun syncState(sp: SharedPreferences, force: Boolean = false): Boolean {
        if (!stateSyncing.compareAndSet(false, true)) return false
        try {
            val now = System.currentTimeMillis()
            val pending = restorePending(sp)
            if (!force && !pending &&
                now - sp.getLong("sb_state_try", 0L) < 600_000L)
                return true
            sp.edit().putLong("sb_state_try", now).apply()
            repeat(2) { attempt ->
                val pulled = try {
                    rpc(sp, "get_profile_state")
                } catch (e: Exception) {
                    if (isNotSetup(e)) {
                        markRestoreReady(sp, false); return false
                    }
                    throw e
                }
                markRestoreReady(sp, true)
                val version = pulled.optLong("version")
                val serverState = if (pulled.isNull("state")) null
                    else pulled.optJSONObject("state")
                val local = exportState(sp, serverState != null)
                val merged = trimStateToFit(
                    mergeState(serverState, local, pending))
                applyState(sp, merged)
                sp.edit().putLong("sb_state_version", version).apply()
                if (pending) return true // push held by caller
                val serverHash = serverState?.let {
                    JSONObject(it.toString()).put("updated_at", 0)
                        .toString().hashCode() }
                val mergedHash = JSONObject(merged.toString())
                    .put("updated_at", 0).toString().hashCode()
                if (serverHash == mergedHash) return true
                merged.put("updated_at", System.currentTimeMillis())
                try {
                    val res = rpc(sp, "put_profile_state", JSONObject()
                        .put("p_state", merged)
                        .put("p_base_version", version))
                    sp.edit().putLong("sb_state_version",
                        res.optLong("version")).apply()
                    return true
                } catch (e: Exception) {
                    if (e.message == "state_conflict" && attempt == 0)
                        return@repeat // re-pull, re-merge, retry
                    if (isNotSetup(e)) {
                        markRestoreReady(sp, false); return false
                    }
                    throw e
                }
            }
            return true
        } finally { stateSyncing.set(false) }
    }

    /** Coin + state sync, throttled inside each half. Called
     *  from connect/results/equip via syncProfileSnapshot and
     *  from refreshRestore. Never throws. Blocking. */
    fun syncCoinsAndState(sp: SharedPreferences, force: Boolean = false) {
        if (restorePending(sp)) return
        runCatching { syncCoins(sp, force) }
        runCatching { syncState(sp, force) }
    }

    fun popularSongs(sp: SharedPreferences, limit: Int = 30): JSONArray =
        rpcArray(sp, "get_popular_songs", JSONObject().put("p_limit", limit))

    fun leaderboard(sp: SharedPreferences, songKey: String, scope: String = "global"): JSONObject =
        rpc(sp, "get_leaderboard", JSONObject()
            .put("p_song_key", songKey).put("p_scope", scope).put("p_limit", 50))

    /** Board for a song on this phone: registers its alias +
     *  fingerprint first (merging split boards server-side), then
     *  reads the canonical board. Falls back to the legacy key
     *  plainly while SANITY.sql is not run. Blocking. */
    fun leaderboard(
        sp: SharedPreferences, title: String, artist: String,
        durSec: Double, scope: String = "global", fingerprint: String? = null,
    ): JSONObject {
        val legacy = songKey(title, artist, durSec)
        val canon = try {
            registerAlias(sp, legacy, aliasKey(title, artist, durSec),
                fingerprint, (durSec * 1000).toInt())
        } catch (e: Exception) { legacy }
        return leaderboard(sp, canon, scope)
    }

    // ---------- tournaments ----------
    fun currentTournament(sp: SharedPreferences): JSONObject =
        rpc(sp, "get_current_tournament")

    fun tournamentBoard(sp: SharedPreferences, limit: Int = 50): JSONObject =
        rpc(sp, "get_tournament_leaderboard", JSONObject().put("p_limit", limit))

    /** Body shape shared by submit_score / submit_tournament_score.
     *  "_alias"/"_fp" are internal queue fields (stripped before
     *  the RPC): the improved-normalisation key and, when the
     *  caller passes [Backend.fingerprint] of the analysis, the
     *  audio fingerprint used to merge this song's boards. */
    // Backward-compat grace: score payloads keep the legacy
    // field set forever (p_perfect/p_great/p_ok/p_miss), so
    // old and new clients share leaderboards/tournaments/
    // race/ranked with no forced update. New judgements map
    // into the legacy buckets (Perfect+Perfect, Too Early/
    // Late as ok) at the call sites. Never add a required
    // RPC param without a server default — old clients would
    // break, and PostgREST rejects unknown params.
    fun scoreBody(
        songKey: String, title: String, artist: String, durationMs: Int,
        score: Int, percent: Double, stars: Int, medal: String?,
        maxCombo: Int, perfect: Int, great: Int, ok: Int, miss: Int,
        noteCount: Int, chartVersion: Int = 1, fingerprint: String? = null,
        oneHand: Boolean = false,
    ): JSONObject = JSONObject()
        .put("p_song_key", songKey).put("p_title", title).put("p_artist", artist)
        .put("p_duration_ms", durationMs).put("p_score", score)
        .put("p_percent", percent).put("p_stars", stars)
        .put("p_medal", medal ?: JSONObject.NULL)
        .put("p_max_combo", maxCombo).put("p_perfect", perfect)
        .put("p_great", great).put("p_ok", ok).put("p_miss", miss)
        .put("p_note_count", noteCount).put("p_chart_version", chartVersion)
        .put("_alias", aliasKey(title, artist, durationMs / 1000.0))
        .also {
            if (!fingerprint.isNullOrBlank()) it.put("_fp", fingerprint)
            // V35: one-hand runs are marked and never queued
            // for leaderboard/tournament (see enqueue).
            if (oneHand) it.put("_one_hand", true)
        }

    fun submitTournamentScore(sp: SharedPreferences, body: JSONObject): JSONObject {
        // strip internal queue fields; PostgREST rejects unknown params
        val clean = JSONObject(body.toString())
        clean.keys().asSequence().filter { it.startsWith("_") }
            .toList().forEach { clean.remove(it) }
        return rpc(sp, "submit_tournament_score", clean)
    }

    /** Queue a tournament submit (best pending per song); flushed with
     *  the normal queue. Dropped if SQL missing or the week rolled. */
    fun queueTournamentScore(sp: SharedPreferences, body: JSONObject) =
        enqueue(sp, "sb_tqueue", body)


    // ---------- live room race (RACE.sql) ----------
    // Room/invite/song/ready/start/final state is server-owned;
    // live score/combo rides Realtime broadcast (Race.kt). Every
    // call throws with isNotSetup() until RACE.sql is run, which
    // the race UI turns into plain "Race not set up yet".
    fun userId(sp: SharedPreferences): String? =
        sp.getString("sb_uid", null)?.takeIf { it.isNotBlank() }

    /** Session JWT for the Realtime private-channel join. Call
     *  after any race RPC (its 401-refresh keeps this fresh). */
    fun accessToken(sp: SharedPreferences): String? =
        sp.getString("sb_access", null)?.takeIf { it.isNotBlank() }

    /** Force a token refresh (Realtime join said unauthorized). */
    fun refreshSession(sp: SharedPreferences): String? {
        sp.edit().remove("sb_access").apply()
        ensureSession(sp)
        return accessToken(sp)
    }

    fun createRaceRoom(sp: SharedPreferences, invitedId: String?): JSONObject =
        rpc(sp, "create_race_room", JSONObject()
            .put("p_invited_id", invitedId ?: JSONObject.NULL))

    fun joinRaceRoom(sp: SharedPreferences, code: String): JSONObject =
        rpc(sp, "join_race_room", JSONObject().put("p_code", code))

    fun getRaceRoom(sp: SharedPreferences, code: String): JSONObject =
        rpc(sp, "get_race_room", JSONObject().put("p_code", code))

    fun raceInvites(sp: SharedPreferences): JSONArray =
        rpcArray(sp, "list_race_invites")

    fun declineRaceInvite(sp: SharedPreferences, code: String) {
        rpc(sp, "decline_race_invite", JSONObject().put("p_code", code))
    }

    fun setRaceSong(sp: SharedPreferences, body: JSONObject): JSONObject =
        rpc(sp, "set_race_song", body)

    fun setRaceReady(
        sp: SharedPreferences, code: String, ready: Boolean,
        fingerprint: String?,
    ): JSONObject = rpc(sp, "set_race_ready", JSONObject()
        .put("p_code", code).put("p_ready", ready)
        .put("p_fingerprint", fingerprint ?: JSONObject.NULL))

    fun submitRaceResult(sp: SharedPreferences, body: JSONObject): JSONObject =
        rpc(sp, "submit_race_result", body)

    fun claimRaceWin(sp: SharedPreferences, code: String): JSONObject =
        rpc(sp, "claim_race_win", JSONObject().put("p_code", code))

    fun rematchRace(sp: SharedPreferences, code: String): JSONObject =
        rpc(sp, "rematch_race", JSONObject().put("p_code", code))

    fun leaveRaceRoom(sp: SharedPreferences, code: String) {
        rpc(sp, "leave_race_room", JSONObject().put("p_code", code))
    }

    /** V34 match history (MATCH_HISTORY.sql): newest first, from
     *  this player's side — opponent, song, both scores,
     *  win/loss/draw, quit flags, finished_at_ms. Server-written
     *  when a round is decided/claimed, so it survives the room
     *  being destroyed after both players leave. Throws with
     *  isNotSetup() until MATCH_HISTORY.sql is run, which the
     *  history UI turns into plain "Match history not set up yet"
     *  (rooms keep the old leave/expiry behaviour until then). */
    // ---------- ranked match (RANKED.sql) ----------
    fun rankedStatus(sp: SharedPreferences): JSONObject = rpc(sp, "ranked_status")
    fun rankedQueueJoin(sp: SharedPreferences): JSONObject = rpc(sp, "ranked_queue_join")
    fun rankedQueueLeave(sp: SharedPreferences) { rpc(sp, "ranked_queue_leave") }
    fun rankedSettle(sp: SharedPreferences, code: String) {
        rpc(sp, "ranked_settle", JSONObject().put("p_code", code))
    }

    fun matchHistory(sp: SharedPreferences, limit: Int = 30): JSONArray =
        rpcArray(sp, "list_match_history", JSONObject().put("p_limit", limit))

    // ---------- notifications + server challenges (V30) ----------
    // In-app inbox (bell/badge) fed by NOTIFICATIONS.sql:
    // race invites, challenges + beaten, friend added, score
    // beaten, tournament ending. Server triggers write the rows;
    // Realtime postgres_changes nudges the bell, these RPCs are
    // the read/mark path and the poll fallback. Until the SQL is
    // run every call throws isNotSetup() and the UI says plain
    // "Notifications not set up yet" / "Offline". FCM is later.
    fun notifications(sp: SharedPreferences, limit: Int = 50): JSONObject =
        rpc(sp, "list_notifications", JSONObject().put("p_limit", limit))

    fun unreadNotifications(sp: SharedPreferences): Int =
        rpc(sp, "unread_notification_count").optInt("unread", 0)

    /** Mark [ids] read, or everything when [ids] is null/empty. */
    fun markNotificationsRead(sp: SharedPreferences, ids: List<String>? = null) {
        val body = JSONObject()
        if (!ids.isNullOrEmpty())
            body.put("p_ids", org.json.JSONArray(ids))
        rpc(sp, "mark_notifications_read", body)
    }

    /** Send a server challenge: friend must beat [targetScore]
     *  (the sender's own best on the song) before it expires. */
    fun createChallenge(
        sp: SharedPreferences, toId: String, songKey: String,
        title: String, artist: String, targetScore: Int,
    ): JSONObject = rpc(sp, "create_challenge", JSONObject()
        .put("p_to_id", toId).put("p_song_key", songKey)
        .put("p_title", title).put("p_artist", artist)
        .put("p_target_score", targetScore))

    fun challenges(sp: SharedPreferences): JSONObject =
        rpc(sp, "list_challenges")

    fun declineChallenge(sp: SharedPreferences, challengeId: String) {
        rpc(sp, "decline_challenge",
            JSONObject().put("p_challenge_id", challengeId))
    }

    // ---------- TAP-XXXXXX short challenge codes ----------
    // A shareable short code for the offline challenge (song,
    // title, artist, tier, target, challenger) stored server-side
    // by CHALLENGE_CODES.sql, so a friend types TAP-ABC234
    // instead of pasting the long AT1| code. Until that SQL is
    // run both calls throw isNotSetup() and the caller falls
    // back to the offline AT1 share text — sharing never blocks
    // on the server. Blocking — call off the main thread.

    /** Create (or reuse the live one for the same challenge) a
     *  TAP-XXXXXX code. Returns {code, expires_at}. */
    fun createChallengeCode(
        sp: SharedPreferences, song: String, title: String,
        artist: String, tier: Int, targetScore: Int, fromName: String,
    ): JSONObject = rpc(sp, "create_challenge_code", JSONObject()
        .put("p_song", song).put("p_title", title)
        .put("p_artist", artist).put("p_tier", tier.coerceIn(0, 2))
        .put("p_target_score", targetScore.coerceAtLeast(0))
        .put("p_from_name", fromName))

    /** Resolve a TAP-XXXXXX code to its challenge:
     *  {code, song, title, artist, tier, target_score, from_name,
     *  expires_at}. Throws challenge_code_not_found /
     *  challenge_code_expired / challenge_code_invalid. */
    fun resolveChallengeCode(
        sp: SharedPreferences, code: String,
    ): JSONObject = rpc(sp, "resolve_challenge_code",
        JSONObject().put("p_code", code))

    // ---------- account linking: email ----------
    /**
     * Link an email to the current guest account (progress kept).
     * Supabase emails a confirmation/magic link; tapping it returns via
     * [AUTH_REDIRECT] (coordinator deep link -> [handleAuthRedirect]),
     * or the player types the code from the email into
     * [verifyEmailCode] (needs {{ .Token }} in the email template —
     * GOOGLE_SETUP.md).
     */
    fun linkEmail(sp: SharedPreferences, email: String) {
        val clean = email.trim().lowercase()
        // Google and email are two doors to ONE identity: they
        // must be the same address, never two different ones.
        val g = googleEmail(sp)?.trim()?.lowercase()
        if (googleLinked(sp) && !g.isNullOrBlank() && g != clean)
            throw BackendException("email_mismatch")
        val resp = linkRequest(sp, "PUT", "/auth/v1/user",
            JSONObject().put("email", clean))
        sp.edit().putString("sb_pending_email", clean).apply()
        // Relink case: the address is already the account email
        // (it was linked before, or Google carried it in), so the
        // PUT is a no-op and Supabase sends NO confirmation —
        // that was the missing-code bug. When no email change is
        // pending, email a sign-in code instead; verifying it
        // re-creates the email identity on this same account.
        val pendingChange = runCatching {
            JSONObject(resp).optString("new_email")
        }.getOrDefault("")
        if (pendingChange.isBlank()) sendEmailCode(sp, clean)
    }

    /** Link email + password to THIS account. Same address as
     *  Google when Google is linked. Sets the password on the
     *  current user — no magic link needed to use it. Returns
     *  true when Supabase still wants email confirmation. */
    fun linkEmailPassword(
        sp: SharedPreferences, email: String, password: String,
    ): Boolean {
        val clean = email.trim().lowercase()
        if (password.length < 8) throw BackendException("password_short")
        val g = googleEmail(sp)?.trim()?.lowercase()
        if (googleLinked(sp) && !g.isNullOrBlank() && g != clean)
            throw BackendException("email_mismatch")
        val resp = linkRequest(sp, "PUT", "/auth/v1/user",
            JSONObject().put("email", clean).put("password", password))
        val user = runCatching { JSONObject(resp) }.getOrNull()
        if (user != null) saveSession(sp,
            JSONObject().put("user", user))
        // A guest converting to email+password may still owe an
        // email confirmation: Supabase parks the address in
        // new_email and emails a code (templates send {{ .Token }}).
        // Until that code is entered the email is NOT linked yet,
        // so keep it pending instead of claiming "linked" — the
        // account screen shows the code entry from sb_pending_email.
        val confirm = !(user?.optString("new_email").isNullOrBlank()) ||
            (user?.optString("email")?.trim()?.lowercase() == clean &&
                user.optString("email_confirmed_at").isBlank() &&
                !googleLinked(sp))
        if (confirm) {
            sp.edit().putString("sb_pending_email", clean)
                .remove("sb_email_pw")
                .putBoolean("save_prompt_seen", true).apply()
            return true
        }
        sp.edit().putString("sb_email_pw", clean)
            .remove("sb_pending_email")
            .putBoolean("save_prompt_seen", true).apply()
        // Password alone creates no email identity row (see
        // ensureEmailIdentity) — heal it now so unlink works.
        ensureEmailIdentity(sp)
        runCatching { fetchMe(sp) }
        // fetchMe may clear sb_email when no email identity row
        // exists yet; the password credential still works.
        sp.edit().putString("sb_email_pw", clean)
            .remove("sb_pending_email").apply()
        return false
    }

    /** Sign in with email + password (switches to that account). */
    fun signInEmailPassword(
        sp: SharedPreferences, email: String, password: String,
    ): String {
        val session = post(sp, "/auth/v1/token?grant_type=password",
            JSONObject().put("email", email.trim().lowercase())
                .put("password", password), auth = false)
        if (session.optString("access_token").isBlank())
            throw BackendException(
                session.optString("error_code")
                    .ifBlank { "invalid_credentials" })
        saveSession(sp, session)
        sp.edit().putString("sb_email_pw", email.trim().lowercase())
            .putBoolean("save_prompt_seen", true).apply()
        ensureEmailIdentity(sp)
        return connect(sp).first
    }

    /** Forgot password: email a reset code. */
    fun sendPasswordReset(sp: SharedPreferences, email: String) {
        post(sp, "/auth/v1/recover",
            JSONObject().put("email", email.trim().lowercase()),
            auth = false)
    }

    /** Reset password with the emailed code, then sign in. */
    fun resetPasswordWithCode(
        sp: SharedPreferences, email: String,
        code: String, newPassword: String,
    ): String {
        if (newPassword.length < 8)
            throw BackendException("password_short")
        val clean = email.trim().lowercase()
        val session = post(sp, "/auth/v1/verify", JSONObject()
            .put("type", "recovery").put("email", clean)
            .put("token", code.trim()), auth = false)
        if (session.optString("access_token").isBlank())
            throw BackendException("otp_expired")
        saveSession(sp, session)
        linkRequest(sp, "PUT", "/auth/v1/user",
            JSONObject().put("password", newPassword))
        sp.edit().putString("sb_email_pw", clean).apply()
        return connect(sp).first
    }

    /** Email a sign-in code/link for an already-linked account (new phone). */
    fun sendEmailCode(sp: SharedPreferences, email: String) {
        val clean = email.trim().lowercase()
        post(sp, "/auth/v1/otp",
            JSONObject().put("email", clean).put("create_user", false), auth = false)
        sp.edit().putString("sb_pending_email", clean).apply()
    }

    /** Email a fresh confirmation code for a pending guest link. */
    fun resendEmailConfirmation(sp: SharedPreferences, email: String) {
        val clean = email.trim().lowercase()
        try {
            post(sp, "/auth/v1/resend", JSONObject()
                .put("type", "email_change").put("email", clean),
                auth = false)
        } catch (e: BackendException) {
            // Address parked as an unconfirmed signup instead of an
            // email change: resend under that type.
            post(sp, "/auth/v1/resend", JSONObject()
                .put("type", "signup").put("email", clean),
                auth = false)
        }
        sp.edit().putString("sb_pending_email", clean).apply()
    }

    /** Verify an emailed code; signs in / finishes linking, syncs profile.
     *  Returns the username. Blocking — off main thread. */
    fun verifyEmailCode(sp: SharedPreferences, email: String, code: String): String {
        val clean = email.trim().lowercase(); val token = code.trim()
        val session = try {
            post(sp, "/auth/v1/verify", JSONObject()
                .put("type", "email").put("email", clean).put("token", token), auth = false)
        } catch (e: BackendException) {
            // Code from a link-email confirmation uses the email_change type.
            post(sp, "/auth/v1/verify", JSONObject()
                .put("type", "email_change").put("email", clean).put("token", token), auth = false)
        }
        saveSession(sp, session)
        sp.edit().remove("sb_pending_email")
            .putString("sb_email_pw", clean)
            .putBoolean("save_prompt_seen", true).apply()
        ensureEmailIdentity(sp)
        return connect(sp).first
    }

    // ---------- account linking: Google ----------
    /**
     * V43 native Google sign-in: exchange a Google ID token
     * (Credential Manager account picker, GoogleNative.kt) for a
     * Supabase session — POST /auth/v1/token?grant_type=id_token.
     * No browser, so users never see the Supabase project ref.
     * Signs into the existing Google-linked account (or creates
     * one); saveSession's account-switch handling marks restore
     * pending exactly like the browser sign-in. [nonce] is the
     * RAW nonce whose SHA-256 was given to Google. Blocking.
     */
    fun signInWithGoogleIdToken(
        sp: SharedPreferences, idToken: String, nonce: String?,
    ): String {
        val body = JSONObject()
            .put("provider", "google")
            .put("id_token", idToken)
        if (!nonce.isNullOrBlank()) body.put("nonce", nonce)
        val session = post(sp, "/auth/v1/token?grant_type=id_token",
            body, auth = false)
        if (session.optString("access_token").isBlank())
            throw BackendException(
                session.optString("error_code")
                    .ifBlank { "google_signin_failed" })
        saveSession(sp, session)
        sp.edit().putBoolean("save_prompt_seen", true).apply()
        return connect(sp).first
    }

    /**
     * V43 native Google LINK onto the current guest (progress,
     * friend code kept): same id_token grant with the current
     * session's Authorization header and link_identity=true
     * (Supabase manual linking, native form). Refuses the
     * fresh-guest fallback like every linking path. If that
     * Google identity already belongs to another account the
     * server refuses (identity_already_exists) and nothing
     * changes. Blocking — off main thread.
     */
    fun linkGoogleIdToken(
        sp: SharedPreferences, idToken: String, nonce: String?,
    ): String {
        // Same-address rule: the Google account being linked must
        // match the already-linked email. The id token payload is
        // read only for this guard; Supabase verifies the token.
        val linked = linkedEmail(sp)?.trim()?.lowercase()
        val tokenEmail = jwtEmail(idToken)
        if (!linked.isNullOrBlank() && tokenEmail != null &&
            tokenEmail != linked)
            throw BackendException("email_mismatch")
        ensureSession(sp, allowFreshGuest = false)
        val body = JSONObject()
            .put("provider", "google")
            .put("id_token", idToken)
            .put("link_identity", true)
        if (!nonce.isNullOrBlank()) body.put("nonce", nonce)
        val session = try {
            post(sp, "/auth/v1/token?grant_type=id_token",
                body, auth = true)
        } catch (e: BackendException) {
            if (e.httpCode == 401 || e.message?.contains("JWT") == true) {
                sp.edit().remove("sb_access").apply()
                ensureSession(sp, allowFreshGuest = false)
                post(sp, "/auth/v1/token?grant_type=id_token",
                    body, auth = true)
            } else throw e
        }
        if (session.optString("access_token").isBlank())
            throw BackendException(
                session.optString("error_code")
                    .ifBlank { "google_link_unavailable" })
        saveSession(sp, session)
        sp.edit().putBoolean("save_prompt_seen", true).apply()
        return connect(sp).first
    }

    /** Plain Google sign-in URL (recovery on a new phone). Coordinator
     *  opens it in the browser; the redirect lands in [handleAuthRedirect]. */
    fun googleSignInUrl(sp: SharedPreferences): String =
        base(sp) + "/auth/v1/authorize?provider=google&redirect_to=" +
            URLEncoder.encode(AUTH_REDIRECT, "UTF-8")

    /**
     * Google link URL for the current guest (progress kept; needs
     * "manual linking" on in Supabase — GOOGLE_SETUP.md). Blocking.
     * Throws if linking is not enabled — deliberately no silent
     * fallback to a fresh account.
     */
    fun googleLinkUrl(sp: SharedPreferences): String {
        // identities/authorize attaches Google to the CURRENT guest
        // (manual linking) — same uid, so progress, scores and the
        // friend code carry over. linkRequest refuses to fall back
        // to a fresh guest if the session cannot be refreshed.
        sp.edit().putBoolean("sb_pending_google_link", true).apply()
        val path = "/auth/v1/user/identities/authorize?provider=google&redirect_to=" +
            URLEncoder.encode(AUTH_REDIRECT, "UTF-8")
        val j = JSONObject(linkRequest(sp, "GET", path, null))
        return j.optString("url").takeIf { it.isNotBlank() }
            ?: throw BackendException("google_link_unavailable")
    }

    /**
     * Unlink Google / email from this account (V28/V29). Supabase manual
     * linking: DELETE /auth/v1/user/identities/{identity_id} with
     * the session token. The account, progress, scores and friend
     * code all stay — only the Google sign-in goes. Supabase
     * refuses to delete the ONLY identity, so when Google is the
     * sole saved sign-in this throws "<provider>_only_identity" and
     * the UI asks for an email link first instead of pretending.
     * Blocking — off main thread.
     */
    // ---------- fresh re-authentication ----------
    // Unlink and Delete are the account-theft moves: a stolen
    // unlocked phone must not be able to unlink the owner's
    // Google/email, link its own, and walk away with the
    // progress. Both require a code emailed to the linked
    // address within 5 minutes — picking the same Google
    // account again proves nothing on a stolen unlocked phone.
    // The proof is consumed by the action.
    // Supabase has no server-side reauth gate for unlink, so
    // this gate lives here and in the UI flow.
    private fun markReauth(sp: SharedPreferences) {
        sp.edit().putLong("sb_reauth_at",
            System.currentTimeMillis()).apply()
    }

    private fun requireReauth(sp: SharedPreferences) {
        val at = sp.getLong("sb_reauth_at", 0L)
        sp.edit().remove("sb_reauth_at").apply()
        if (System.currentTimeMillis() - at > 5 * 60 * 1000L)
            throw BackendException("reauth_required")
    }

    /** Email claim from a Google id token (guard use only). */
    private fun jwtEmail(idToken: String): String? = runCatching {
        val payload = idToken.split(".").getOrNull(1) ?: return null
        val json = String(android.util.Base64.decode(payload,
            android.util.Base64.URL_SAFE or
                android.util.Base64.NO_WRAP or
                android.util.Base64.NO_PADDING), Charsets.UTF_8)
        JSONObject(json).optString("email").trim().lowercase()
            .takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Address a reauth code can go to: the linked email, else
     *  the Google address (same identity, same address rule). */
    fun reauthEmail(sp: SharedPreferences): String? =
        linkedEmail(sp) ?: googleEmail(sp)

    fun sendReauthCode(sp: SharedPreferences) {
        val email = reauthEmail(sp)
            ?: throw BackendException("reauth_required")
        sendEmailCode(sp, email)
    }

    /** Verify an emailed reauth code. Must land on THIS account;
     *  a code for another account never switches the session. */
    fun verifyReauthCode(sp: SharedPreferences, code: String) {
        val email = reauthEmail(sp)
            ?: throw BackendException("reauth_required")
        val uid = sp.getString("sb_uid", null)
        val session = post(sp, "/auth/v1/verify", JSONObject()
            .put("type", "email").put("email", email.trim().lowercase())
            .put("token", code.trim()), auth = false)
        val newUid = session.optJSONObject("user")
            ?.optString("id")?.takeIf { it.isNotBlank() }
        if (uid.isNullOrBlank() || newUid != uid)
            throw BackendException("reauth_mismatch")
        saveSession(sp, session)
        markReauth(sp)
    }

    fun unlinkGoogle(sp: SharedPreferences) =
        unlinkIdentity(sp, "google")

    fun unlinkEmail(sp: SharedPreferences) =
        unlinkIdentity(sp, "email")

    /** True when [provider] is the only saved sign-in. */
    fun isOnlyIdentity(sp: SharedPreferences, provider: String): Boolean {
        val providers = identityProviders(sp)
            .filter { it != "anonymous" }
        return when (provider) {
            "google" -> googleLinked(sp) &&
                (providers.isEmpty() || providers.all { it == "google" }) &&
                linkedEmail(sp) == null
            "email" -> linkedEmail(sp) != null &&
                (providers.isEmpty() || providers.all { it == "email" }) &&
                !googleLinked(sp)
            else -> false
        }
    }

    /** Replace the account password with a random one nobody
     *  knows, so email+password sign-in stops working. Used by
     *  unlink email; linking email again sets a fresh password. */
    private fun killPassword(sp: SharedPreferences) {
        val rnd = java.security.SecureRandom()
        val alphabet =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val pw = (1..40).map { alphabet[rnd.nextInt(alphabet.length)] }
            .joinToString("")
        linkRequest(sp, "PUT", "/auth/v1/user",
            JSONObject().put("password", pw))
    }

    private fun unlinkIdentity(
        sp: SharedPreferences, provider: String,
        skipReauth: Boolean = false,
    ) {
        if (!skipReauth) requireReauth(sp)
        // A password set on a Google account has no email
        // identity row until healed — without this, Google
        // reads as the only sign-in and email as not linked.
        ensureEmailIdentity(sp)
        // Fresh identities first: never unlink from a stale local
        // flag, and never via a fresh-guest fallback session.
        val me = JSONObject(linkRequest(sp, "GET", "/auth/v1/user", null))
        saveSession(sp, JSONObject().put("user", me))
        val ids = me.optJSONArray("identities")
        var target: String? = null
        var count = 0
        if (ids != null) for (i in 0 until ids.length()) {
            val id = ids.optJSONObject(i) ?: continue
            val data = id.optJSONObject("identity_data")
            val p = id.optString("provider")
                .ifBlank { data?.optString("provider") ?: "" }
                .trim().lowercase()
            if (p.isBlank() || p == "anonymous") continue
            count++
            if (p == provider)
                target = id.optString("identity_id").takeIf { it.isNotBlank() }
                    ?: id.optString("id").takeIf { it.isNotBlank() }
        }
        if (target == null) {
            // Email linked by password only (no identity row and
            // the heal SQL not run yet): unlinking email means
            // killing that password. Google must remain, or this
            // would strand the account with no way back in.
            if (provider == "email" &&
                sp.getString("sb_email_pw", null) != null &&
                googleLinked(sp)) {
                killPassword(sp)
                sp.edit().remove("sb_email").remove("sb_email_pw")
                    .apply()
                return
            }
            throw BackendException("${provider}_not_linked")
        }
        if (count < 2)
            throw BackendException("${provider}_only_identity")
        linkRequest(sp, "DELETE",
            "/auth/v1/user/identities/" +
                URLEncoder.encode(target, "UTF-8"), null)
        // Unlinking email must also kill the password, or the
        // old password could still sign in after "unlink".
        if (provider == "email") runCatching { killPassword(sp) }
        // Unlink landed. Refresh local identity state; if that read
        // fails the unlink still happened — do not retry the DELETE.
        if (provider == "email")
            sp.edit().remove("sb_email_pw").apply()
        try {
            val after = JSONObject(linkRequest(sp, "GET", "/auth/v1/user", null))
            saveSession(sp, JSONObject().put("user", after))
        } catch (e: Exception) {
            val e2 = sp.edit().putString("sb_providers",
                identityProviders(sp).filter { it != provider }
                    .joinToString(","))
            if (provider == "google") e2.putBoolean("sb_google_linked", false)
                .remove("sb_google_email")
            if (provider == "email") { e2.remove("sb_email"); e2.remove("sb_email_pw") }
            e2.apply()
        }
    }

    /**
     * Log out of the saved account on this phone. Best-effort
     * final sync first (scores, coins, snapshot), then the
     * server session is revoked. The account and its progress
     * stay saved server-side; the caller resets local account
     * progress and reconnects as a fresh guest. Unlink is a
     * different thing (removes one sign-in, keeps the session).
     * Blocking — off main thread.
     */
    fun logout(sp: SharedPreferences) {
        runCatching { flushQueue(sp) }
        runCatching { syncCoins(sp, force = true) }
        runCatching { syncProfileSnapshot(sp, force = true) }
        runCatching {
            linkRequest(sp, "POST", "/auth/v1/logout", JSONObject())
        }
    }

    /**
     * Delete this account permanently (profile, scores, friends,
     * coins — server cascades from auth.users). Needs the
     * delete_account RPC (DELETE_ACCOUNT.sql); until it is run
     * this throws "delete_not_setup" and nothing is cleared, so
     * the UI never pretends a deletion happened. The caller
     * resets local progress and reconnects as guest on success.
     * Blocking — off main thread.
     */
    fun deleteAccount(sp: SharedPreferences) {
        // Saved accounts need fresh proof; a pure guest has no
        // identity to steal, confirmation alone is enough there.
        if (googleLinked(sp) || linkedEmail(sp) != null)
            requireReauth(sp)
        try {
            linkRequest(sp, "POST", "/rest/v1/rpc/delete_account",
                JSONObject())
        } catch (e: BackendException) {
            if (isNotSetup(e)) throw BackendException("delete_not_setup")
            throw e
        }
    }

    /**
     * Coordinator: pass the full afrotap://auth-callback URI string from
     * the deep link (onCreate/onNewIntent). Saves the session, syncs
     * profile + username. Returns username. Blocking — off main thread.
     */
    fun handleAuthRedirect(sp: SharedPreferences, uri: String): String {
        val params = (uri.substringAfter('#', "") + "&" + uri.substringAfter('?', ""))
            .split('&').mapNotNull {
                val i = it.indexOf('='); if (i <= 0) null
                else it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
        // Provider refusal (already-linked identity, cancelled…):
        // surface its code so friendlyError can say it plainly —
        // never the raw error_description.
        val access = params["access_token"]?.takeIf { it.isNotBlank() }
            ?: throw BackendException(
                params["error_code"]?.takeIf { it.isNotBlank() }
                    ?: params["error"]?.takeIf { it.isNotBlank() }
                    ?: "auth_redirect_empty")
        saveSession(sp, JSONObject()
            .put("access_token", access)
            .put("refresh_token", params["refresh_token"] ?: ""))
        try { fetchMe(sp) } catch (e: Exception) { /* profile sync below still runs */ }
        sp.edit().remove("sb_pending_email").apply()
        // Browser Google link: same-address rule enforced on
        // return. A mismatched Google is unlinked again at once
        // and the player is told plainly; nothing else changes.
        if (sp.getBoolean("sb_pending_google_link", false)) {
            sp.edit().remove("sb_pending_google_link").apply()
            val g = googleEmail(sp)?.trim()?.lowercase()
            val e2 = linkedEmail(sp)?.trim()?.lowercase()
            if (!g.isNullOrBlank() && !e2.isNullOrBlank() && g != e2) {
                runCatching { unlinkIdentity(sp, "google", skipReauth = true) }
                throw BackendException("email_mismatch")
            }
        }
        return connect(sp).first
    }

    // ---------- song identity ----------
    /** Legacy board identity: artist|title|5s duration bucket.
     *  Never change this — existing boards are keyed by it. It
     *  stays as one alias of the song (see [aliasKey]). */
    fun songKey(title: String, artist: String, durSec: Double): String {
        fun norm(s: String) = s.lowercase()
            .replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "")
            .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val bucket = (Math.round(durSec / 5.0) * 5).toInt()
        val raw = "${norm(artist)}|${norm(title)}|$bucket"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun sha32(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)

    /**
     * Improved-normalisation alias key: the same song under messy
     * filename/tags lands on the same alias even when the legacy
     * key differs — "(Official Video)" / "[Lyrics]" / remaster
     * tags stripped, track numbers and file extensions dropped,
     * "Artist - Title" filenames split, unknown artist ignored,
     * 10s duration bucket. Version words (remix/live/acoustic)
     * are kept: those are different boards. Registered server-
     * side next to the legacy key + fingerprint (SANITY.sql),
     * which merges every board known for the song into one.
     */
    fun aliasKey(title: String, artist: String, durSec: Double): String {
        fun base(s: String) = s.lowercase()
            .replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        fun normArtist(s: String): String {
            val a = base(s).removePrefix("the ")
            return if (a in setOf("", "unknown", "unknown artist",
                    "various", "various artists", "va")) "" else a
        }
        var t = title.trim()
            .replace(Regex("""(?i)\.(mp3|m4a|aac|ogg|opus|flac|wav)$"""), "")
            .replace(Regex("""^\s*\d{1,3}\s*[-._)]\s*"""), "")
        // bracketed junk: (Official Video), [Lyrics], (Remastered 2021)…
        t = t.replace(Regex(
            """(?i)[\(\[][^)\]]*\b(official|lyrics?|visualizer|audio|video|remaster(ed)?|explicit|clean|hd|4k|mv)\b[^)\]]*[\)\]]"""),
            " ")
        // dash-suffix junk: "Title - Official Audio"
        t = t.replace(Regex(
            """(?i)\s*[-–—]\s*(official\s*)?(music\s*)?(video|audio|lyrics?|visualizer)\s*$"""),
            "")
        var a = normArtist(artist)
        // "Artist - Title" sitting in the title field
        val dash = t.indexOf(" - ")
        if (dash > 0) {
            val head = normArtist(t.substring(0, dash))
            if (a.isEmpty() && head.isNotEmpty()) {
                a = head; t = t.substring(dash + 3)
            } else if (head == a) {
                t = t.substring(dash + 3)
            }
        }
        val bucket = (Math.round(durSec / 10.0) * 10).toInt()
        return sha32("v2|$a|${base(t)}|$bucket")
    }

    /**
     * Lightweight audio fingerprint from the analysis the game
     * already ran: the bass+voice onset envelopes (lo/mid, 20ms
     * frames) averaged into 96 equal time bins, each bin
     * quantised to 2 bits against the median bin (so overall
     * volume/encode gain cancels), grouped as 12 segment hashes.
     * The server matches 9+ of 12 segments at the same position
     * with duration within 4s, so a different encode of the
     * same song still correlates while a different song does
     * not. Null when the analysis is too thin — callers fall
     * back to the legacy/alias keys. No new dependencies, and
     * the fingerprint never leaves the phone except as these
     * hashes. Coordinator wiring at results/leaderboard:
     *   Backend.scoreBody(..., fingerprint = Backend.fingerprint(l.a))
     * or .put("_fp", Backend.fingerprint(l.a)) on a hand-built body.
     */
    fun fingerprint(a: Analysis): String? {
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
        val q = IntArray(bins) { b ->
            val r = v[b] / median
            when { r < 0.35 -> 0; r < 0.8 -> 1; r < 1.6 -> 2; else -> 3 }
        }
        return (0 until 12).joinToString("-") { seg ->
            var bits = 0
            for (i in 0 until 8) bits = (bits shl 2) or q[seg * 8 + i]
            sha32("fp1|$seg|$bits").take(8)
        }
    }

    /**
     * Register this phone's keys + fingerprint for a song and
     * return the canonical board key (register_song_alias,
     * SANITY.sql). Throws with [isNotSetup] until it is run —
     * callers fall back to the legacy key. Blocking.
     */
    fun registerAlias(
        sp: SharedPreferences, songKey: String, aliasKey: String?,
        fingerprint: String?, durationMs: Int,
    ): String {
        val j = try {
            rpc(sp, "register_song_alias", JSONObject()
                .put("p_song_key", songKey)
                .put("p_alt_key", aliasKey ?: JSONObject.NULL)
                .put("p_fingerprint", fingerprint ?: JSONObject.NULL)
                .put("p_duration_ms", durationMs))
        } catch (e: Exception) {
            if (isNotSetup(e)) markSanityNotSetup(sp)
            throw e
        }
        sp.edit().putBoolean("sb_sanity_ready", true).apply()
        return j.optString("canonical_key").ifBlank { songKey }
    }

    // ---------- offline score queue ----------
    // Durable (commit, not apply), best-per-song dedupe, one
    // entry per song. Entries wrap the RPC body with an id +
    // queued-at so a flush can remove exactly what it sent and
    // never lose a score queued mid-flush; pre-V24 bare-body
    // entries migrate on read. Internal "_alias"/"_fp" body
    // fields are stripped before the RPC (PostgREST would
    // reject unknown parameters) after registering the alias.
    private val queueLock = Any()
    private val flushing = AtomicBoolean(false)

    private fun loadQueue(sp: SharedPreferences, pref: String): MutableList<JSONObject> {
        val arr = try { JSONArray(sp.getString(pref, "[]")) }
            catch (e: Exception) { JSONArray() }
        val out = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.has("body")) out.add(o) else out.add(JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("at", System.currentTimeMillis()).put("body", o))
        }
        return out
    }

    private fun saveQueue(sp: SharedPreferences, pref: String, q: List<JSONObject>) {
        val arr = JSONArray()
        q.forEach { arr.put(it) }
        sp.edit().putString(pref, arr.toString()).commit()
    }

    /** Scores still waiting to reach the server (both queues). */
    fun pendingScores(sp: SharedPreferences): Int = synchronized(queueLock) {
        loadQueue(sp, "sb_queue").size + loadQueue(sp, "sb_tqueue").size
    }

    /** Plain note from the last permanent rejection, if any. */
    fun lastRejection(sp: SharedPreferences): String? =
        sp.getString("sb_last_reject", null)

    private fun enqueue(sp: SharedPreferences, pref: String, body: JSONObject) {
        // V35 one-hand: marked runs earn no leaderboard or
        // tournament advantage. The mark is explicit when the
        // caller passes it; hand-built bodies are gated on the
        // live "two" setting at queue time (results banking is
        // immediate, so the setting is the run's own). Personal
        // best/stars/history are untouched — only the boards.
        if (body.optBoolean("_one_hand") ||
            !sp.getBoolean("two", true)) return
        // hand-built bodies (Screens results) get their alias too
        if (!body.has("_alias")) {
            val title = body.optString("p_title")
            if (title.isNotBlank()) body.put("_alias", aliasKey(
                title, body.optString("p_artist"),
                body.optInt("p_duration_ms") / 1000.0))
        }
        synchronized(queueLock) {
            val q = loadQueue(sp, pref)
            val key = body.optString("p_song_key")
            val existing = q.firstOrNull {
                it.optJSONObject("body")?.optString("p_song_key") == key
            }
            if (existing != null &&
                (existing.optJSONObject("body")?.optInt("p_score") ?: 0) >=
                body.optInt("p_score")) return // best already queued
            if (existing != null) q.remove(existing)
            q.add(JSONObject().put("id", UUID.randomUUID().toString())
                .put("at", System.currentTimeMillis()).put("body", body))
            // hard cap: keep the newest bests, never grow forever
            while (q.size > 100) q.removeAt(0)
            saveQueue(sp, pref, q)
        }
    }

    /** Queue a best-score submit; flushed on connect/results/reconnect. */
    fun queueScore(sp: SharedPreferences, body: JSONObject) =
        enqueue(sp, "sb_queue", body)

    private enum class FlushOutcome { DONE, DROP, STOP }

    /**
     * Send one queued body: register alias/fingerprint first
     * (merging boards, canonical key swapped in), then submit.
     * DONE/DROP remove the entry; STOP keeps it and halts the
     * flush (offline or rate-limited — the rest would fail too).
     */
    private fun sendQueued(
        sp: SharedPreferences, entry: JSONObject, tournament: Boolean,
    ): FlushOutcome {
        val body = entry.optJSONObject("body") ?: return FlushOutcome.DROP
        if (body.optBoolean("_one_hand")) return FlushOutcome.DROP
        // a tournament score from a past week can never land
        if (tournament && System.currentTimeMillis() -
            entry.optLong("at") > 8L * 24 * 3600 * 1000) return FlushOutcome.DROP
        try {
            val alias = body.optString("_alias").takeIf { it.isNotBlank() }
            val fp = body.optString("_fp").takeIf { it.isNotBlank() }
            if (alias != null || fp != null) {
                try {
                    val canon = registerAlias(sp, body.optString("p_song_key"),
                        alias, fp, body.optInt("p_duration_ms"))
                    body.put("p_song_key", canon)
                    body.remove("_alias"); body.remove("_fp")
                } catch (e: Exception) {
                    // SANITY.sql not run yet: submit under the
                    // legacy key exactly as before, keep no grudge
                    if (!isNotSetup(e)) throw e
                    body.remove("_alias"); body.remove("_fp")
                }
            }
            val clean = JSONObject(body.toString())
            clean.keys().asSequence().filter { it.startsWith("_") }
                .toList().forEach { clean.remove(it) }
            rpc(sp, if (tournament) "submit_tournament_score" else "submit_score",
                clean)
            sp.edit().remove("sb_last_reject").apply()
            return FlushOutcome.DONE
        } catch (e: Exception) {
            val m = e.message ?: ""
            return when {
                m == "too_many_submissions" -> FlushOutcome.STOP
                tournament && (isNotSetup(e) ||
                    m == "tournament_song_mismatch" ||
                    m == "tournament_not_open") -> FlushOutcome.DROP
                isPermanentRejection(e) -> {
                    if (m == "score_rejected" || m.endsWith("_invalid"))
                        sp.edit().putString("sb_last_reject",
                            "Score not accepted").apply()
                    FlushOutcome.DROP
                }
                else -> FlushOutcome.STOP // offline / server hiccup: keep
            }
        }
    }

    private fun flushOne(sp: SharedPreferences, pref: String, tournament: Boolean) {
        val snapshot = synchronized(queueLock) { loadQueue(sp, pref) }
        if (snapshot.isEmpty()) return
        val removeIds = mutableSetOf<String>()
        val updated = mutableMapOf<String, JSONObject>()
        for (entry in snapshot) {
            val id = entry.optString("id")
            when (sendQueued(sp, entry, tournament)) {
                FlushOutcome.DONE, FlushOutcome.DROP -> removeIds.add(id)
                FlushOutcome.STOP -> {
                    updated[id] = entry // keep alias-stripped body state
                    break
                }
            }
        }
        synchronized(queueLock) {
            // re-read: scores queued during the flush survive
            val q = loadQueue(sp, pref)
                .filter { it.optString("id") !in removeIds }
                .map { updated[it.optString("id")] ?: it }
            saveQueue(sp, pref, q)
        }
    }

    /**
     * Flush both queues. Safe from any thread, never overlaps
     * itself, never throws: offline simply keeps the queue for
     * the next connect/reconnect. Blocking — off main thread.
     */
    fun flushQueue(sp: SharedPreferences) {
        if (!flushing.compareAndSet(false, true)) return
        try {
            flushOne(sp, "sb_queue", tournament = false)
            flushOne(sp, "sb_tqueue", tournament = true)
        } catch (e: Exception) { /* queue stays for next time */ }
        finally { flushing.set(false) }
    }

    /** Fire-and-forget flush (reconnect callback, results). */
    fun flushQueueAsync(sp: SharedPreferences) {
        if (pendingScores(sp) == 0) return
        Thread { flushQueue(sp) }.start()
    }
}

/**
 * Account portal (V29; was the Settings Online card): username,
 * friend code, Google/email identities with link + unlink always
 * visible, and backup export/restore access. One home — profile
 * banner, YOU and Settings all route here.
 * Fresh phone (no local progress): Continue with Google / Sign in
 * with email sign INTO the existing account and restore it.
 * Established guest: Link Google / Link email attach to this
 * account so progress and friend code carry over.
 * Coordinator passes [onOpenUrl] (true = browser opened) for the
 * Google flow; the afrotap://auth-callback deep link returns to
 * [Backend.handleAuthRedirect]. Backup launchers stay in Main.
 */
@androidx.compose.runtime.Composable
fun OnlineCard(
    sp: SharedPreferences,
    onOpenUrl: (String) -> Boolean = { true },
    onUsernameChanged: ((String) -> Unit)? = null,
    onExportBackup: (() -> Unit)? = null,
    onImportBackup: (() -> Unit)? = null,
    backupMsg: String = "",
) {
    var name by remember { mutableStateOf(Backend.username(sp) ?: "") }
    var code by remember { mutableStateOf(Backend.friendCode(sp) ?: "") }
    var email by remember {
        mutableStateOf(Backend.linkedEmail(sp)
            ?: sp.getString("sb_pending_email", null)
            ?: Backend.googleEmail(sp) ?: "")
    }
    var otp by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    var forgotMode by remember { mutableStateOf(false) }
    // Fresh guest (signInMode) can still save THIS guest with
    // email+password, no Google needed: Create account with
    // email switches the email form from sign-in to link.
    // The Save-account prompt's "Use email" lands here directly.
    var createEmailMode by remember {
        mutableStateOf(sp.getBoolean("sb_email_create_mode", false)
            .also { if (it) sp.edit()
                .remove("sb_email_create_mode").apply() })
    }
    var pendingEmail by remember {
        mutableStateOf(Backend.pendingEmail(sp)) }
    var confirmCode by remember { mutableStateOf("") }
    var linked by remember { mutableStateOf(Backend.linkedEmail(sp)) }
    var google by remember { mutableStateOf(Backend.googleLinked(sp)) }
    var googleEmail by remember { mutableStateOf(Backend.googleEmail(sp)) }
    var providers by remember { mutableStateOf(Backend.identityProviders(sp)) }
    var signInMode by remember { mutableStateOf(Backend.googleSignInMode(sp)) }
    var ghostCount by remember { mutableStateOf(Backend.cachedGhosts(sp).size) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(Backend.friendCode(sp).isNullOrBlank()) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var pending by remember { mutableStateOf(Backend.pendingScores(sp)) }
    var rejected by remember { mutableStateOf(Backend.lastRejection(sp)) }
    var sanity by remember { mutableStateOf(Backend.sanityReady(sp)) }
    var restoreReady by remember {
        mutableStateOf(Backend.restoreSqlReady(sp)) }
    var confirmUnlink by remember { mutableStateOf<String?>(null) }
    var confirmAccount by remember { mutableStateOf<String?>(null) }
    // Fresh-proof gate for unlink/delete: the pending action
    // only runs after an emailed code proves
    // the owner, never from the stored session alone.
    var pendingAction by remember { mutableStateOf<String?>(null) }
    var reauthCode by remember { mutableStateOf("") }
    var reauthSent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    fun refresh(keepTypedName: Boolean = false) {
        if (!keepTypedName) name = Backend.username(sp) ?: name
        code = Backend.friendCode(sp) ?: ""
        linked = Backend.linkedEmail(sp)
        google = Backend.googleLinked(sp)
        googleEmail = Backend.googleEmail(sp)
        providers = Backend.identityProviders(sp)
        signInMode = Backend.googleSignInMode(sp)
        pendingEmail = if (linked == null)
            Backend.pendingEmail(sp) else null
        ghostCount = Backend.cachedGhosts(sp).size
        pending = Backend.pendingScores(sp)
        rejected = Backend.lastRejection(sp)
        sanity = Backend.sanityReady(sp)
        restoreReady = Backend.restoreSqlReady(sp)
    }
    fun saveUsername(want: String) {
        if (busy) return; busy = true; status = ""; suggestions = emptyList()
        scope.launch(Dispatchers.IO) {
            var msg: String
            var sugg: List<String> = emptyList()
            try {
                Backend.autoConnect(sp) // guest first (fresh install)
                val check = try { Backend.checkUsername(sp, want) }
                    catch (e: Exception) {
                        if (Backend.isNotSetup(e)) null else throw e
                    }
                if (check != null && !check.optBoolean("available")) {
                    msg = Backend.friendlyError(Backend.BackendException(
                        check.optString("reason", "username_taken")))
                    val a = check.optJSONArray("suggestions")
                    sugg = (0 until (a?.length() ?: 0)).mapNotNull {
                        a?.optString(it)?.takeIf { s -> s.isNotBlank() } }
                } else {
                    Backend.setUsername(sp, want); msg = "Username saved"
                }
            } catch (e: Exception) {
                msg = Backend.friendlyError(e)
                if (e.message == "username_taken" ||
                    e.message == "username_blocked")
                    sugg = Backend.usernameSuggestions(sp, want)
            }
            withContext(Dispatchers.Main) {
                refresh(); status = msg; suggestions = sugg; busy = false
            }
        }
    }
    fun run(block: () -> String) {
        if (busy) return; busy = true; status = ""
        scope.launch(Dispatchers.IO) {
            val msg = try { block() } catch (e: Exception) { Backend.friendlyError(e) }
            withContext(Dispatchers.Main) { refresh(); status = msg; busy = false }
        }
    }
    // Google: fresh = plain sign-in OAuth into the existing
    // account (no guest created/linked); established = manual
    // link onto this guest. Failure is plain and stays here.
    fun openGoogleBrowser(signIn: Boolean) {
        scope.launch(Dispatchers.IO) {
            var err: String? = null
            val url = try {
                if (signIn) Backend.googleSignInUrl(sp)
                else { Backend.autoConnect(sp); Backend.googleLinkUrl(sp) }
            } catch (e: Exception) {
                err = Backend.friendlyError(e); null
            }
            withContext(Dispatchers.Main) {
                busy = false; refresh()
                when {
                    url == null -> status = err ?: "Offline"
                    !onOpenUrl(url) -> status = "Could not open browser"
                }
            }
        }
    }
    // V43: native account picker first (no browser, no Supabase
    // project ref on a consent page). Browser flow is the
    // automatic fallback when native is not configured yet or
    // the picker is unavailable; cancelling the picker is a
    // plain no-op, and a server refusal (already linked etc.)
    // is shown plainly without bouncing to the browser.
    fun openGoogle(signInOverride: Boolean? = null) {
        if (busy) return; busy = true; status = ""
        val signIn = signInOverride ?: Backend.googleSignInMode(sp)
        if (!GoogleNative.available(sp)) {
            openGoogleBrowser(signIn); return
        }
        scope.launch {
            try {
                if (!signIn) withContext(Dispatchers.IO) {
                    Backend.autoConnect(sp)
                }
                val r = GoogleNative.requestIdToken(ctx, sp)
                val user = withContext(Dispatchers.IO) {
                    if (signIn) Backend.signInWithGoogleIdToken(
                        sp, r.idToken, r.rawNonce)
                    else Backend.linkGoogleIdToken(
                        sp, r.idToken, r.rawNonce)
                }
                busy = false; refresh()
                status = "Signed in as $user"
            } catch (e: GoogleNative.Cancelled) {
                busy = false; refresh()
            } catch (e: GoogleNative.Unavailable) {
                openGoogleBrowser(signIn)
            } catch (e: Exception) {
                busy = false; refresh()
                status = Backend.friendlyError(e)
            }
        }
    }
    fun executePending(action: String): String = when (action) {
        "unlink_google" -> { Backend.unlinkGoogle(sp); "Google unlinked" }
        "unlink_email" -> { Backend.unlinkEmail(sp); "Email unlinked" }
        "delete" -> {
            Backend.deleteAccount(sp)
            resetLocalAccount(ctx, sp)
            Backend.autoConnect(sp, force = true)
            "Account deleted"
        }
        else -> ""
    }
    // Keyed on appResumes: account open and every return from the
    // Google/email browser flow re-read identities from the server
    // (fetchMe, not just prefs) and refresh the restore/ghost
    // cache, so linked state never shows stale-false.
    var firstResume by remember { mutableStateOf(true) }
    LaunchedEffect(appResumes) {
        if (onUsernameChanged != null) Backend.onUsernameChanged = onUsernameChanged
        connecting = Backend.friendCode(sp).isNullOrBlank()
        withContext(Dispatchers.IO) {
            Backend.autoConnect(sp)
            runCatching { Backend.fetchMe(sp) }
            runCatching { Backend.refreshRestore(sp, force = true) }
        }
        connecting = false
        refresh(keepTypedName = !firstResume); firstResume = false
        sp.getString("sb_auth_notice", null)?.takeIf { it.isNotBlank() }?.let {
            status = it; sp.edit().remove("sb_auth_notice").apply()
        }
    }

    @androidx.compose.runtime.Composable
    fun field(value: String, hint: String, onChange: (String) -> Unit) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth()
                .gameSurface(Color(0xFF160A10), radius = 14.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (value.isEmpty()) Text(hint, color = Mat.Cream.copy(alpha = .78f), fontSize = 13.sp)
            androidx.compose.foundation.text.BasicTextField(value, onChange,
                Modifier.fillMaxWidth(), singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Mat.Cream, fontSize = 13.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Mat.Rose))
        }
    }
    @androidx.compose.runtime.Composable
    fun passwordField(value: String, hint: String,
                      onChange: (String) -> Unit) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth()
                .gameSurface(Color(0xFF160A10), radius = 14.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (value.isEmpty()) Text(hint,
                color = Mat.Cream.copy(alpha = .78f), fontSize = 13.sp)
            androidx.compose.foundation.text.BasicTextField(value, onChange,
                Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation =
                    androidx.compose.ui.text.input.PasswordVisualTransformation(),
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = Mat.Cream, fontSize = 13.sp),
                cursorBrush =
                    androidx.compose.ui.graphics.SolidColor(Mat.Rose))
        }
    }
    @androidx.compose.runtime.Composable
    fun identityRow(label: String, value: String) {
        Text("$label · $value", color = Mat.Cream.copy(alpha = .88f),
            fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    }

    GameCard {
        Text("ACCOUNT", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp)
        Text(
            when {
                google || linked != null -> "Saved account"
                code.isNotEmpty() -> "Guest account — not saved yet"
                connecting -> "Connecting…"
                else -> Backend.connectState(sp).ifBlank { "Offline" }
            },
            color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        if (status.isNotEmpty()) Text(status, color = Mat.Rose, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
        if (backupMsg.isNotEmpty()) Text(backupMsg, color = Mat.Rose, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
        identityRow("Google", when { google && !googleEmail.isNullOrBlank() -> "linked · $googleEmail"; google -> "linked"; "google" in providers -> "linked"; else -> "not linked" })
        identityRow("Email", linked?.let { "linked · $it" } ?: "not linked")
        if (!google && linked == null) identityRow("Guest", "progress on this phone only")
        Spacer(Modifier.height(10.dp))
        if (code.isEmpty() && !connecting) {
            GameButton("Retry connect", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = !busy) {
                if (!busy) { busy = true; connecting = true; status = ""
                    scope.launch(Dispatchers.IO) {
                        val ok = Backend.autoConnect(sp, force = true)
                        if (ok) runCatching { Backend.fetchMe(sp) }
                        withContext(Dispatchers.Main) {
                            refresh(); connecting = false; busy = false
                            if (!ok) status =
                                Backend.connectState(sp).ifBlank { "Offline" }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        field(name, "Username") { name = it.take(16) }
        Spacer(Modifier.height(8.dp))
        GameButton(if (busy) "…" else "Save username", Modifier.fillMaxWidth(),
            color = Mat.PanelHi, enabled = !busy && name.isNotBlank()) {
            saveUsername(name.trim())
        }
        suggestions.forEach { sugg ->
            Spacer(Modifier.height(8.dp))
            GameChip(sugg, selected = false, iconKind = "user") {
                name = sugg; saveUsername(sugg)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("FRIEND CODE", color = Mat.Cream, fontFamily = Display,
            fontSize = 12.sp, letterSpacing = 2.sp)
        Text(
            if (code.isNotEmpty()) code.chunked(4).joinToString("-")
            else if (connecting) "Connecting…" else "Offline",
            color = Mat.Cream.copy(alpha = .88f), fontSize = 15.sp,
            modifier = Modifier.padding(top = 4.dp))
        if (ghostCount > 0) Text(
            "$ghostCount saved ${if (ghostCount == 1) "song" else "songs"} in All Songs",
            color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp))
        if (pending > 0) Text(
            "$pending ${if (pending == 1) "score" else "scores"} waiting to send",
            color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp))
        if (rejected != null) Text(rejected!!, color = Mat.Rose, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp))
        if (restoreReady == false) Text("Coin backup not set up yet",
            color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp))
        if (sanity == false) Text("Server checks not set up yet",
            color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp))

        // Fresh-proof panel for unlink/delete, at the top of the
        // sign-in section so it is seen without scrolling.
        pendingAction?.let { action ->
            Spacer(Modifier.height(16.dp))
            Text("CONFIRM IT'S YOU", color = Mat.Rose, fontFamily = Display,
                fontSize = 12.sp, letterSpacing = 2.sp,
                fontWeight = FontWeight.SemiBold)
            Text(when (action) {
                "unlink_google" -> "Unlink Google? Confirm first — progress stays on this account."
                "unlink_email" -> "Unlink email? Confirm first — progress stays on this account."
                else -> "Delete account permanently? Confirm first. This cannot be undone."
            }, color = Mat.Cream.copy(alpha = .88f), fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp))
            if (Backend.reauthEmail(sp) != null) {
                Spacer(Modifier.height(8.dp))
                GameButton(if (busy) "…" else if (reauthSent)
                    "Email a new code" else "Email me a code",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) {
                    run { Backend.sendReauthCode(sp)
                        reauthSent = true; "Check your email" }
                }
                if (reauthSent) {
                    Spacer(Modifier.height(8.dp))
                    field(reauthCode, "Code from email") {
                        reauthCode = it.filter { c -> c.isDigit() }.take(8) }
                    Spacer(Modifier.height(8.dp))
                    GameButton("Use code", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi,
                        enabled = !busy && reauthCode.length >= 6) {
                        val code = reauthCode
                        run { Backend.verifyReauthCode(sp, code)
                            val msg = executePending(action)
                            pendingAction = null; reauthSent = false
                            reauthCode = ""; msg }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            GameButton("Cancel", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = !busy) {
                pendingAction = null; reauthSent = false; reauthCode = ""
            }
        }

        // Identities: always visible, linked or not.
        Spacer(Modifier.height(16.dp))
        Text("SIGN-IN", color = Mat.Cream, fontFamily = Display,
            fontSize = 12.sp, letterSpacing = 2.sp)

        // Google action / unlink
        Spacer(Modifier.height(10.dp))
        if (google) {
            if (confirmUnlink == "google") {
                Text("Unlink Google? Progress stays on this account.",
                    color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                GameButton(if (busy) "…" else "Unlink Google",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) {
                    confirmUnlink = null
                    pendingAction = "unlink_google"
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    confirmUnlink = null
                }
            } else {
                GameButton("Unlink Google", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    if (Backend.isOnlyIdentity(sp, "google"))
                        status = "Link email first — Google is your only saved sign-in"
                    else confirmUnlink = "google"
                }
                if (linked == null) Text(
                    "Google is your only saved sign-in",
                    color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        } else if (Backend.googleReady(sp)) {
            GameButton(
                if (busy) "…"
                else if (signInMode) "Continue with Google"
                else "Link Google",
                Modifier.fillMaxWidth(), color = Mat.PanelHi,
                enabled = !busy) { openGoogle() }
            if (signInMode) Text(
                "Already have an account? This signs you in and restores it.",
                color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp))
            else {
                // Established guest, but the Google account may
                // already be the real one (cleared phone, played a
                // little): plain sign-in switches and restores it.
                Spacer(Modifier.height(8.dp))
                GameButton("Sign in with Google instead",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) { openGoogle(signInOverride = true) }
            }
        } else {
            GameButton("Google — not set up", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = false) {}
        }

        // Email: sign in to existing vs link new, plainly split.
        Spacer(Modifier.height(16.dp))
        Text("EMAIL", color = Mat.Cream, fontFamily = Display,
            fontSize = 12.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(8.dp))
        if (linked != null) {
            if (confirmUnlink == "email") {
                Text("Unlink email? Progress stays on this account.",
                    color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                GameButton(if (busy) "…" else "Unlink email",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) {
                    confirmUnlink = null
                    pendingAction = "unlink_email"
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    confirmUnlink = null
                }
            } else {
                GameButton("Unlink email", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    if (Backend.isOnlyIdentity(sp, "email"))
                        status = "Link Google first — email is your only saved sign-in"
                    else confirmUnlink = "email"
                }
                if (!google) Text(
                    "Email is your only saved sign-in",
                    color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        } else if (pendingEmail != null && !forgotMode) {
            // Guest link waiting on its emailed confirmation code.
            Text("Check your email", color = Mat.Cream,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(pendingEmail!!, color = Mat.Cream.copy(alpha = .82f),
                fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            field(confirmCode, "Code from email") {
                confirmCode = it.filter { c -> c.isDigit() }.take(8) }
            Spacer(Modifier.height(8.dp))
            GameButton("Verify code", Modifier.fillMaxWidth(),
                color = Mat.PanelHi,
                enabled = !busy && confirmCode.length >= 6) {
                val target = pendingEmail!!
                val entered = confirmCode
                run {
                    Backend.verifyEmailCode(sp, target, entered)
                    confirmCode = ""; createEmailMode = false
                    "Email linked"
                }
            }
            Spacer(Modifier.height(8.dp))
            GameButton("Email a new code", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = !busy) {
                val target = pendingEmail!!
                run { Backend.resendEmailConfirmation(sp, target)
                    "Check your email" }
            }
            Spacer(Modifier.height(8.dp))
            GameButton("Use a different email", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, enabled = !busy) {
                sp.edit().remove("sb_pending_email").apply()
                pendingEmail = null; confirmCode = ""; email = ""
                createEmailMode = true; status = ""
            }
        } else {
            field(email, "Email") { email = it.trim() }
            if (google && !googleEmail.isNullOrBlank()) Text(
                "Same address as Google: $googleEmail",
                color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(8.dp))
            passwordField(password, "Password") { password = it }
            if ((!signInMode || createEmailMode) && !forgotMode) {
                Spacer(Modifier.height(8.dp))
                passwordField(password2, "Confirm password") {
                    password2 = it }
            }
            Spacer(Modifier.height(8.dp))
            if (forgotMode) {
                GameButton("Email reset code", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@")) {
                    run { Backend.sendPasswordReset(sp, email)
                        "Check your email" }
                }
                Spacer(Modifier.height(8.dp))
                field(otp, "Code from email") {
                    otp = it.filter { c -> c.isDigit() }.take(8) }
                Spacer(Modifier.height(8.dp))
                GameButton("Reset password", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@") &&
                        otp.length >= 6 && password.length >= 8) {
                    run {
                        val u = Backend.resetPasswordWithCode(
                            sp, email, otp, password)
                        otp = ""; password = ""; forgotMode = false
                        "Signed in as $u"
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Back", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    forgotMode = false }
            } else if (signInMode && !createEmailMode) {
                GameButton("Sign in with email", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@") &&
                        password.isNotEmpty()) {
                    run {
                        val u = Backend.signInEmailPassword(
                            sp, email, password)
                        password = ""; "Signed in as $u"
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Create account with email",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) {
                    createEmailMode = true; status = ""
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Forgot password", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@")) {
                    forgotMode = true
                    run { Backend.sendPasswordReset(sp, email)
                        "Check your email" }
                }
            } else {
                GameButton("Link email", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@") &&
                        password.length >= 8) {
                    if (password != password2)
                        status = "Passwords do not match"
                    else run {
                        Backend.autoConnect(sp)
                        val confirm = Backend.linkEmailPassword(
                            sp, email, password)
                        password = ""; password2 = ""
                        if (confirm) "Check your email"
                        else { createEmailMode = false
                            "Email linked" }
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Sign in with email instead",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy && (signInMode ||
                        (email.contains("@") &&
                            password.isNotEmpty()))) {
                    if (signInMode) {
                        createEmailMode = false; status = ""
                    } else run {
                        val u = Backend.signInEmailPassword(
                            sp, email, password)
                        password = ""; "Signed in as $u"
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Forgot password", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi,
                    enabled = !busy && email.contains("@")) {
                    forgotMode = true
                    run { Backend.sendPasswordReset(sp, email)
                        "Check your email" }
                }
            }
        }

        // Logout / Delete: separate from Unlink. Logout keeps the
        // saved account server-side and continues as guest; Delete
        // removes the account permanently. Both confirm first, and
        // both reset local account progress so the guest inherits
        // nothing (songs/settings stay).
        Spacer(Modifier.height(16.dp))
        Text("ACCOUNT ACTIONS", color = Mat.Cream, fontFamily = Display,
            fontSize = 12.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(10.dp))
        when (confirmAccount) {
            "logout" -> {
                Text("Log out? Your saved account and progress stay " +
                    "saved. This phone continues as a guest; songs stay.",
                    color = Mat.Cream.copy(alpha = .88f), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                GameButton(if (busy) "…" else "Log out",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    enabled = !busy) {
                    confirmAccount = null
                    run {
                        Backend.logout(sp)
                        resetLocalAccount(ctx, sp)
                        Backend.autoConnect(sp, force = true)
                        "Logged out"
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    confirmAccount = null
                }
            }
            "delete" -> {
                Text("Delete account permanently? Profile, scores, " +
                    "friends and coins are removed. This cannot be undone.",
                    color = Mat.Rose, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                GameButton(if (busy) "…" else "Delete forever",
                    Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    textColor = Color(0xFFFF5A5A),
                    enabled = !busy) {
                    confirmAccount = null
                    if (google || linked != null)
                        pendingAction = "delete"
                    else run {
                        Backend.deleteAccount(sp)
                        resetLocalAccount(ctx, sp)
                        Backend.autoConnect(sp, force = true)
                        "Account deleted"
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, enabled = !busy) {
                    confirmAccount = null
                }
            }
            else -> {
                if (google || linked != null) {
                    GameButton("Log out", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, enabled = !busy) {
                        confirmAccount = "logout"
                    }
                    Spacer(Modifier.height(8.dp))
                }
                GameButton("Delete account", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Color(0xFFFF5A5A),
                    enabled = !busy && code.isNotEmpty()) {
                    confirmAccount = "delete"
                }
            }
        }

        // Backup access lives here too (Settings keeps its card).
        if (onExportBackup != null || onImportBackup != null) {
            Spacer(Modifier.height(16.dp))
            Text("BACKUP", color = Mat.Cream, fontFamily = Display,
                fontSize = 12.sp, letterSpacing = 2.sp)
            Spacer(Modifier.height(8.dp))
            if (onExportBackup != null) {
                GameButton("Export backup", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, iconKind = "share",
                    enabled = !busy) { onExportBackup() }
                Spacer(Modifier.height(8.dp))
            }
            if (onImportBackup != null) {
                GameButton("Restore backup", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, iconKind = "disc",
                    enabled = !busy) { onImportBackup() }
            }
        }
    }
}
