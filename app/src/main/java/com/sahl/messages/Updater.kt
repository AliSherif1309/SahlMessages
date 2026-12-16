package com.sahl.messages

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Checks GitHub Releases for a newer APK, downloads it in-app and hands it to the package installer. */
object Updater {
    private const val REPO = "AliSherif1309/SahlMessages"
    private const val ENDPOINT = "https://api.github.com/repos/$REPO/releases/latest"
    private const val LIMIT = 100L * 1024 * 1024
    private const val INTERVAL = 20 * 3600_000L
    data class Release(val tag: String, val apk: String, val page: String, val notes: String) {
        val name: String get() = tag
    }

    /** Numeric dotted versions ("v1.62", "1.62.0"); null when either side is not a clean version. */
    fun compareVersions(left: String, right: String): Int? {
        fun parse(s: String): List<Int>? {
            val t = s.trim()
            if (!t.matches(Regex("[vV]?[0-9]+(?:\\.[0-9]+)*"))) return null
            return t.removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: return null }
        }
        val a = parse(left) ?: return null
        val b = parse(right) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun validAsset(value: String): Boolean = try {
        val u = URI(value)
        u.scheme == "https" && u.host == "github.com" && u.port == -1 && u.userInfo == null &&
            u.query == null && u.fragment == null && u.rawPath.startsWith("/$REPO/releases/download/") &&
            !u.rawPath.contains('%') && !u.rawPath.contains('\\') && u.rawPath.split('/').none { it == "." || it == ".." }
    } catch (_: Exception) { false }

    /** Release JSON is untrusted: only a published release's own, expected APK asset is accepted. */
    fun parseRelease(json: String): Release {
        val o = JSONObject(json)
        val tag = o.getString("tag_name")
        require(compareVersions(tag, tag) != null && !o.optBoolean("draft") && !o.optBoolean("prerelease"))
        val assets = o.getJSONArray("assets")
        val expected = "SahlMessages-v${tag.removePrefix("v").removePrefix("V")}.apk"
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull {
            it.optString("name") == expected && it.optString("state", "uploaded") == "uploaded" &&
                validAsset(it.optString("browser_download_url"))
        }?.getString("browser_download_url") ?: throw IOException("No release asset")
        require(URI(apk).rawPath == "/$REPO/releases/download/$tag/$expected")
        val notes = o.optString("body").lineSequence().firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }?.trim()?.take(400) ?: ""
        return Release(tag, apk, "https://github.com/$REPO/releases/tag/$tag", notes)
    }

    fun isNewer(tag: String, current: String): Boolean = (compareVersions(tag, current) ?: 0) > 0
    fun due(now: Long, last: Long): Boolean = last <= 0 || now < last || now - last >= INTERVAL

    private fun connection(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 8000; readTimeout = 8000
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "SahlMessages-Android")
    }

    /** Blocking — call off the main thread. Success(null) = up to date; failure = network/parse error. */
    fun check(): Result<Release?> = runCatching {
        val c = connection(ENDPOINT)
        try {
            if (c.responseCode != 200) throw IOException("Release check failed: ${c.responseCode}")
            val text = c.inputStream.use { it.readBytes().also { b -> if (b.size > 1024 * 1024) throw IOException("Response too large") } }.toString(Charsets.UTF_8)
            parseRelease(text).takeIf { isNewer(it.tag, BuildConfig.VERSION_NAME) }
        } finally { c.disconnect() }
    }

    /** Background-safe variant for automatic checks: errors are treated as "no update". */
    fun fetchNewer(): Release? = check().getOrNull()

    /** Once a day from the background: post a notification if an update exists. */
    fun dailyCheck(ctx: Context) {
        val p = ctx.getSharedPreferences("sahl", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!due(now, p.getLong("lastUpdateCheck", 0))) return
        p.edit().putLong("lastUpdateCheck", now).apply()
        Thread {
            val r = fetchNewer() ?: return@Thread
            val c = Sahl.wrap(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("updates", c.getString(R.string.check_updates), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(ctx, 5, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(500, SahlNotif.apply(ctx, Notification.Builder(ctx, "updates"))
                .setContentTitle(c.getString(R.string.update_available, r.name))
                .setContentText(c.getString(R.string.install_update))
                .setContentIntent(open).setAutoCancel(true).build())
        }.start()
    }

    private var checkedOnStart = false

    /** Checks GitHub on app open and shows a pop-up dialog once per run if a newer release exists. */
    fun checkOnStart(a: Activity) {
        if (checkedOnStart) return
        checkedOnStart = true
        Thread {
            val r = fetchNewer() ?: return@Thread
            a.runOnUiThread { if (!a.isFinishing && !a.isDestroyed) offer(a, r) }
        }.start()
    }

    fun offer(a: Activity, r: Release) {
        a.sahlAlertDialog(
            title = a.getString(R.string.update_available, r.name),
            message = r.notes.ifBlank { a.getString(R.string.install_update) },
            positiveText = a.getString(R.string.install),
            negativeText = a.getString(R.string.later),
            onPositive = { downloadAndInstall(a, r) }
        )
    }

    private fun allowedRedirect(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && u.port == -1 && u.userInfo == null && u.fragment == null &&
            (u.host == "release-assets.githubusercontent.com" || u.host == "github.com" || u.host == "objects.githubusercontent.com")
    } catch (_: Exception) { false }

    private var pending: Release? = null

    /** Downloads the APK to the app cache, verifies it, then opens the installer. Falls back to the release page. */
    fun downloadAndInstall(a: Activity, r: Release) {
        a.toastText(a.getString(R.string.update_downloading))
        Thread {
            val ok = runCatching { download(a, r) }.getOrDefault(false)
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (!ok) failed(a, r) else { pending = r; if (!install(a)) failed(a, r) }
            }
        }.start()
    }

    private fun failed(a: Activity, r: Release) {
        pending = null
        a.sahlAlertDialog(
            title = a.getString(R.string.update_error),
            message = a.getString(R.string.update_open_browser),
            positiveText = a.getString(R.string.update_browser),
            negativeText = a.getString(R.string.later),
            onPositive = { openPage(a, r) }
        )
    }

    /** Call from onResume: continues the install after the user grants "install unknown apps". */
    fun resumeInstall(a: Activity) {
        val r = pending ?: return
        if (a.packageManager.canRequestPackageInstalls()) { if (!install(a)) failed(a, r) }
    }

    private fun download(a: Activity, r: Release): Boolean {
        require(validAsset(r.apk))
        val dir = File(a.cacheDir, "updates"); dir.mkdirs()
        val temp = File(dir, "update.tmp"); val apk = File(dir, "update.apk")
        temp.delete(); apk.delete()
        try {
            var url = r.apk
            var conn: HttpURLConnection? = null
            for (i in 0..5) {
                val c = connection(url)
                if (c.responseCode in 300..399) {
                    val next = URI(url).resolve(c.getHeaderField("Location") ?: throw IOException("Missing redirect")).toString()
                    c.disconnect(); if (!allowedRedirect(next)) throw IOException("Unsafe redirect"); url = next
                } else { conn = c; break }
            }
            val c = conn ?: throw IOException("Too many redirects")
            try {
                if (c.responseCode != 200 || c.contentLengthLong > LIMIT) throw IOException("Download failed")
                val size = c.contentLengthLong
                var total = 0L
                c.inputStream.use { input -> temp.outputStream().use { out ->
                    val b = ByteArray(32768)
                    while (true) { val n = input.read(b); if (n < 0) break; total += n; if (total > LIMIT) throw IOException("APK too large"); out.write(b, 0, n) }
                } }
                if (total == 0L || (size > 0 && total != size)) throw IOException("Incomplete download")
            } finally { c.disconnect() }
            if (!validPackage(a, temp, r) || !temp.renameTo(apk)) throw IOException("APK verification failed")
        } finally { temp.delete() }
        return true
    }

    @Suppress("DEPRECATION")
    private fun validPackage(c: Context, file: File, r: Release): Boolean {
        val pm = c.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return false
        val installed = pm.getPackageInfo(c.packageName, flags)
        fun signers(i: android.content.pm.PackageInfo) =
            (if (Build.VERSION.SDK_INT >= 28) i.signingInfo?.apkContentsSigners else i.signatures)?.map { it.toCharsString() }?.toSet().orEmpty()
        val a = signers(archive); val b = signers(installed)
        val ac = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val ic = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        return archive.packageName == c.packageName && ac > ic &&
            compareVersions(archive.versionName ?: "", r.tag) == 0 && a.isNotEmpty() && a == b
    }

    /** Opens the package installer, or the "install unknown apps" screen first when that is not yet allowed. */
    fun install(a: Activity): Boolean = runCatching {
        if (!a.packageManager.canRequestPackageInstalls()) {
            a.toastText(a.getString(R.string.update_allow_install))
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
        } else {
            pending = null
            val uri = Uri.parse("content://${a.packageName}.updates/update.apk")
            a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }.isSuccess

    fun openPage(a: Activity, r: Release) { runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.page))) } }

    private fun Activity.toastText(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()
}

/** Only the one verified update file may be opened, and only for reading. */
class UpdateProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r" || uri.path != "/update.apk") throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(File(requireNotNull(context).cacheDir, "updates/update.apk"), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
