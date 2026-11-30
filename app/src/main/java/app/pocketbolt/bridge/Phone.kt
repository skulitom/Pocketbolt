package app.pocketbolt.bridge

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import app.pocketbolt.Notify
import app.pocketbolt.appState
import app.pocketbolt.guest.Guest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** The `phone` command. Anything that leaves the app (opening, sharing) waits for the person's tap. */
class Phone(private val app: Application, private val guest: Guest) {
    class Confirm(val title: String, val text: String, val reply: CompletableDeferred<Boolean>)

    var confirm by mutableStateOf<Confirm?>(null)
        private set

    /** Set by the activity. */
    var onScreen = false

    fun answer(yes: Boolean) {
        confirm?.reply?.complete(yes)
        confirm = null
    }

    suspend fun run(argv: List<String>): Pair<Int, String> {
        // Reached as `open-url X` / `xdg-open X` too; the CLIs use those names.
        val args = if (argv[0] == "phone") argv.drop(1) else listOf("open") + argv.drop(1)
        val rest = args.drop(1)
        return when (args.firstOrNull()) {
            "info" -> 0 to info()
            "open" -> open(rest.firstOrNull() ?: return usage())
            "share" -> if (rest.isEmpty()) usage() else share(rest)
            "copy" -> {
                withContext(Dispatchers.Main) {
                    app.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Pocketbolt", rest.joinToString(" ")))
                }
                0 to "Copied."
            }
            "notify" -> {
                Notify.message(app, rest.joinToString(" "))
                0 to ""
            }
            "scan" -> scan(rest)
            "apps" -> 0 to apps()
            "miui-backup" -> withContext(Dispatchers.IO) { MiuiBackup.run(rest, ::file) }
            "settings" -> settings(rest.firstOrNull() ?: "main", rest.getOrElse(1) { "" })
            "update" -> 0 to withContext(Dispatchers.Main) { app.appState.updater.check() }
            else -> usage()
        }
    }

    private fun usage() = 64 to "usage: phone info | open <path|url> | share <path>... | copy <text> | notify <text> | scan <path>... | apps | settings [<page> [<package>]] | miui-backup list|get|put ... | update"

    private suspend fun ask(title: String, text: String): Boolean {
        if (!onScreen) return false
        val reply = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            confirm?.reply?.complete(false)
            confirm = Confirm(title, text, reply)
        }
        val yes = withTimeoutOrNull(120_000) { reply.await() } ?: false
        withContext(Dispatchers.Main) { if (confirm?.reply === reply) confirm = null }
        return yes
    }

    private val refused get() = 1 to if (onScreen) "The user said no." else "Pocketbolt is not on screen, so the user could not be asked."

    /** A guest path as Android sees it. */
    fun file(path: String): File {
        val p = if (path.startsWith("/")) path else "/root/$path"
        val ext = Environment.getExternalStorageDirectory()
        return when {
            p == "/sdcard" -> ext
            p.startsWith("/sdcard/") -> File(ext, p.removePrefix("/sdcard/"))
            p.startsWith("/storage/") -> File(p)
            p.startsWith("/pocketbolt/") -> File(guest.shared, p.removePrefix("/pocketbolt/"))
            else -> guest.host(p)
        }
    }

    private fun mime(f: File) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"

    private fun uri(f: File): Uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)

    private suspend fun open(what: String): Pair<Int, String> {
        if (what.startsWith("http://") || what.startsWith("https://")) {
            if (!ask("Open this page?", what)) return refused
            return browse(what)
        }
        val f = file(what)
        if (!f.exists()) return 1 to "No such file: $what"
        if (!ask("Open this file?", what)) return refused
        return launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri(f), mime(f)))
    }

    suspend fun browse(url: String): Pair<Int, String> {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return 1 to "not a web address"
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private suspend fun share(paths: List<String>): Pair<Int, String> {
        val files = paths.map(::file)
        files.firstOrNull { !it.isFile }?.let { return 1 to "Not a file: ${paths[files.indexOf(it)]}" }
        if (!ask(if (files.size == 1) "Share this file?" else "Share these ${files.size} files?", paths.joinToString("\n"))) return refused
        val uris = ArrayList(files.map(::uri))
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType(mime(files[0])).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.clipData = ClipData.newUri(app.contentResolver, "files", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        return launch(Intent.createChooser(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }

    /** A page of Android's settings, for the person to change something on it. */
    private suspend fun settings(page: String, pkg: String): Pair<Int, String> {
        if (page !in PAGES) return 64 to "usage: phone settings [<page> [<package>]]   pages: ${PAGES.keys.joinToString(", ")}"
        val perApp = page in PER_APP
        if (perApp && page(page, pkg) == null) return 64 to "usage: phone settings $page <package>"
        val label = if (pkg.isEmpty()) "" else try {
            app.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)) }.toString()
        } catch (_: Exception) {
            pkg
        }
        if (!ask("Open this page of the settings?", page.replace('-', ' ') + if (perApp) ": $label" else "")) return refused
        return launch(page(page, pkg)!!).let { (code, text) -> if (code == 0) 0 to "Opened. The user changes it there; you cannot see it." else code to text }
    }

    private suspend fun launch(i: Intent): Pair<Int, String> = withContext(Dispatchers.Main) {
        try {
            app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            0 to ""
        } catch (e: Exception) {
            1 to "No app can open that."
        }
    }

    private suspend fun scan(paths: List<String>): Pair<Int, String> {
        val files = paths.map(::file).flatMap { f -> if (f.isDirectory) f.walk().filter { it.isFile }.take(5000).toList() else listOf(f) }
        if (files.isEmpty()) return 1 to "Nothing to scan."
        val done = CompletableDeferred<Unit>()
        var left = files.size
        MediaScannerConnection.scanFile(app, files.map { it.path }.toTypedArray(), null) { _, _ ->
            synchronized(done) { if (--left == 0) done.complete(Unit) }
        }
        withTimeoutOrNull(60_000) { done.await() }
        return 0 to "Scanned ${files.size} files."
    }

    private fun apps(): String {
        val pm = app.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { "${it.loadLabel(pm)}\t${it.activityInfo.packageName}" }.distinct().sortedBy { it.lowercase() }.joinToString("\n")
    }

    private fun info(): String {
        val bm = app.getSystemService(BatteryManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val st = StatFs(Environment.getDataDirectory().path)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "online"
        } + if (cm.isActiveNetworkMetered) " (metered)" else ""

        fun gb(b: Long) = "%.1f GB".format(java.util.Locale.ROOT, b / 1e9)
        return """
            model: ${Build.MANUFACTURER} ${Build.MODEL}
            android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}
            battery: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (bm.isCharging) ", charging" else ""}
            storage: ${gb(st.availableBytes)} free of ${gb(st.totalBytes)}
            memory: ${gb(mem.availMem)} free of ${gb(mem.totalMem)}
            network: $net
            shared storage: ${if (guest.hasStorageAccess()) "readable and writable at /sdcard" else "no access"}
        """.trimIndent()
    }

    companion object {
        /** Null for a page there is none of, or one that needs a package. */
        fun page(page: String, pkg: String): Intent? {
            val i = Intent(PAGES[page] ?: return null)
            if (page !in PER_APP) return i
            if (!pkg.matches(Regex("[A-Za-z][\\w.]*"))) return null
            return if (page == "notifications") i.putExtra(Settings.EXTRA_APP_PACKAGE, pkg) else i.setData(Uri.fromParts("package", pkg, null))
        }

        val PER_APP = setOf("app", "notifications")
        val PAGES = linkedMapOf(
            "main" to Settings.ACTION_SETTINGS,
            "app" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "notifications" to Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            "apps" to Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS,
            "default-apps" to Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
            "all-files-access" to Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
            "usage-access" to Settings.ACTION_USAGE_ACCESS_SETTINGS,
            "notification-access" to Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
            "display-over-apps" to Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "battery-optimization" to Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            "data-usage" to Settings.ACTION_DATA_USAGE_SETTINGS,
            "network" to Settings.ACTION_WIRELESS_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "display" to Settings.ACTION_DISPLAY_SETTINGS,
            "sound" to Settings.ACTION_SOUND_SETTINGS,
            "privacy" to Settings.ACTION_PRIVACY_SETTINGS,
            "security" to Settings.ACTION_SECURITY_SETTINGS,
            "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
            "date" to Settings.ACTION_DATE_SETTINGS,
            "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            "about" to Settings.ACTION_DEVICE_INFO_SETTINGS,
        )
    }
}
