package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.net.HttpURLConnection
import java.io.File
import java.net.URL

/** A newer public release found on GitHub. */
class AppUpdate(val version: String, val downloadUrl: String, val notesUrl: String)

/** Manual Settings check result: [ok] false = could not check
 *  (offline/rate limit/bad reply), [latest] = newest public
 *  version seen even when it is not newer than this build. */
class ManualUpdateCheck(val update: AppUpdate?, val latest: String?, val ok: Boolean)

/**
 * In-app update check for the GitHub-distributed beta.
 *
 * Checked on open, on every return to foreground, and every
 * 30 minutes while open (MainActivity drives the cadence) —
 * never the old once-a-day gate that left 1.0.2 blind to
 * 1.0.4. Later snoozes that version for 4 hours, never
 * forever. Any failure (offline, rate limit, bad JSON) is
 * silent — the game never blocks on this, and online play
 * is never gated on updating (backward-compat grace).
 */
object UpdateCheck {
    private const val LATEST =
        "https://api.github.com/repos/aburosinzu/afrotap/releases/latest"
    private const val SNOOZE_MS = 4L * 60 * 60 * 1000 // Later = 4h, not a day

    fun currentVersion(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: "0"

    /** Numeric dotted compare: "1.0.10" > "1.0.9" > "1.0". */
    fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v")
            .split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(latest); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Blocking; call from IO. Null = no update or check failed. */
    fun fetch(ctx: Context, sp: SharedPreferences): AppUpdate? =
        fetchInternal(ctx, sp, ignoreSnooze = false).update

    /**
     * Manual "Check for update" from Settings: ignores the
     * Later snooze and checks immediately, so tapping Later on
     * the automatic prompt never leaves the player with no way
     * to ask again. Blocking; call from IO.
     */
    fun fetchManual(ctx: Context, sp: SharedPreferences): ManualUpdateCheck =
        fetchInternal(ctx, sp, ignoreSnooze = true)

    private fun fetchInternal(ctx: Context, sp: SharedPreferences,
                              ignoreSnooze: Boolean): ManualUpdateCheck {
        val now = System.currentTimeMillis()
        sp.edit().putLong("update_checked_at", now).apply() // check on every open; Later still snoozes
        val body = runCatching {
            val c = URL(LATEST).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "AfroTap-Android")
            if (c.responseCode != 200) null
            else c.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull() ?: return ManualUpdateCheck(null, null, false)
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return ManualUpdateCheck(null, null, false)
        val tag = json.optString("tag_name").removePrefix("v")
        if (json.optBoolean("draft") || json.optBoolean("prerelease"))
            return ManualUpdateCheck(null, tag.ifEmpty { null }, true)
        if (tag.isEmpty()) return ManualUpdateCheck(null, null, false)
        if (!isNewer(tag, currentVersion(ctx)))
            return ManualUpdateCheck(null, tag, true)
        // Snoozed version stays quiet for 4 hours, then asks again.
        // A manual Settings check ignores the snooze.
        if (!ignoreSnooze &&
            sp.getString("update_snoozed_version", "") == tag &&
            now - sp.getLong("update_snoozed_at", 0L) < SNOOZE_MS)
            return ManualUpdateCheck(null, tag, true)
        val assets = json.optJSONArray("assets")
        var apk: String? = null
        if (assets != null) for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                apk = a.optString("browser_download_url"); break
            }
        }
        val notes = json.optString("html_url")
        val url = apk?.takeIf { it.isNotEmpty() } ?: notes
        if (url.isEmpty()) return ManualUpdateCheck(null, tag, false)
        return ManualUpdateCheck(AppUpdate(tag, url, notes), tag, true)
    }

    /**
     * Download the release APK inside the app. Blocking; call
     * from IO. [onProgress] receives 0f..1f, or -1f when the
     * server sends no length. Returns the finished APK file in
     * cache/updates, ready for the Android install prompt.
     * A partial file is never returned.
     */
    fun download(ctx: Context, update: AppUpdate,
                 onProgress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "AfroTap-v${update.version}.apk")
        val part = File(dir, out.name + ".part")
        part.delete()
        val c = URL(update.downloadUrl).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "AfroTap-Android")
        check(c.responseCode in 200..299) { "Download failed (${c.responseCode})" }
        val total = c.contentLengthLong
        var done = 0L
        c.inputStream.use { input ->
            part.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n); done += n
                    onProgress(if (total > 0) done.toFloat() / total else -1f)
                }
            }
        }
        check(done > 0 && (total <= 0 || done == total)) { "Download incomplete" }
        out.delete()
        check(part.renameTo(out)) { "Could not save update" }
        onProgress(1f)
        return out
    }

    fun snooze(sp: SharedPreferences, version: String) {
        sp.edit().putString("update_snoozed_version", version)
            .putLong("update_snoozed_at", System.currentTimeMillis()).apply()
    }
}
