package com.ghosttunes.mobile.data.update

import android.content.Context
import com.ghosttunes.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

/**
 * "A new version is out": the app reads `version.json` from the Ghosttunes GitHub repo (the file next to
 * the `android/` folder) and compares it with its own version. Plain HTTPS to GitHub, nothing else.
 *
 * version.json: {"versionCode": 45, "versionName": "3.0.1", "apk": "android/Ghosttunes-3.0.1.apk", "notes": "..."}
 */
object UpdateChecker {
    const val REPO = "papa24-afk/Ghostunes"
    private val BRANCHES = listOf("main", "master")
    private const val PREFS = "updates"
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    @Serializable
    data class Release(val versionCode: Int, val versionName: String = "", val apk: String = "", val notes: String = "")

    data class Update(val versionName: String, val notes: String, val downloadUrl: String)

    private val json = Json { ignoreUnknownKeys = true }

    /** Pure: is [r] newer than this app ([current] = its versionCode)? Download link for its APK. */
    fun evaluate(r: Release, current: Int, branch: String): Update? {
        if (r.versionCode <= current || r.apk.isBlank()) return null
        val path = r.apk.trimStart('/').split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return Update(r.versionName.ifBlank { r.versionCode.toString() }, r.notes, "https://github.com/$REPO/raw/$branch/$path")
    }

    fun parse(text: String): Release? = runCatching { json.decodeFromString(Release.serializer(), text) }.getOrNull()

    /**
     * Checks GitHub (at most once a day unless [force]). Returns the update, or null when this is the
     * newest version, there's no internet, or the repo isn't there.
     */
    suspend fun check(context: Context, force: Boolean = false): Update? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong("last_check", 0) < DAY_MS) {
            // Still tell them about one found earlier today (until they install it).
            val name = prefs.getString("found_name", null)
            val code = prefs.getInt("found_code", 0)
            val url = prefs.getString("found_url", null)
            return@withContext if (name != null && url != null && code > BuildConfig.VERSION_CODE) Update(name, prefs.getString("found_notes", "") ?: "", url) else null
        }
        for (branch in BRANCHES) {
            val text = runCatching { get("https://raw.githubusercontent.com/$REPO/$branch/version.json") }.getOrNull() ?: continue
            val release = parse(text) ?: continue
            prefs.edit().putLong("last_check", now).apply()
            val update = evaluate(release, BuildConfig.VERSION_CODE, branch)
            prefs.edit()
                .putString("found_name", update?.versionName).putInt("found_code", if (update != null) release.versionCode else 0)
                .putString("found_url", update?.downloadUrl).putString("found_notes", update?.notes).apply()
            return@withContext update
        }
        null
    }

    /** "Later": don't ask again about this version today. */
    fun snooze(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("found_name", null).putString("found_url", null).apply()
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6_000
        c.readTimeout = 6_000
        c.setRequestProperty("Cache-Control", "no-cache")
        return try {
            if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
