package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.net.HttpURLConnection
import java.io.File
import java.net.URL

/** A newer public release found on GitHub. */
class AppUpdate(val version: String, val downloadUrl: String, val notesUrl: String)

/**
 * In-app update check for the GitHub-distributed beta.
 *
 * Once a day at most, ask GitHub for the latest release of
 * aburosinzu/afrotap and compare its tag with the installed
 * versionName. A newer release prompts once per version per day
 * with a direct APK download; Later snoozes that version for a
 * day, never forever. Any failure (offline, rate limit, bad
 * JSON) is silent — the game never blocks on this.
 */
object UpdateCheck {
    private const val LATEST =
        "https://api.github.com/repos/aburosinzu/afrotap/releases/latest"
    private const val DAY_MS = 24L * 60 * 60 * 1000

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
    fun fetch(ctx: Context, sp: SharedPreferences): AppUpdate? {
        val now = System.currentTimeMillis()
        if (now - sp.getLong("update_checked_at", 0L) < DAY_MS) return null
        sp.edit().putLong("update_checked_at", now).apply()
        val body = runCatching {
            val c = URL(LATEST).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "AfroTap-Android")
            if (c.responseCode != 200) null
            else c.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull() ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.optString("tag_name").removePrefix("v")
        if (tag.isEmpty() || !isNewer(tag, currentVersion(ctx))) return null
        // Snoozed version stays quiet for a day, then asks again.
        if (sp.getString("update_snoozed_version", "") == tag &&
            now - sp.getLong("update_snoozed_at", 0L) < DAY_MS) return null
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
        if (url.isEmpty()) return null
        return AppUpdate(tag, url, notes)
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
