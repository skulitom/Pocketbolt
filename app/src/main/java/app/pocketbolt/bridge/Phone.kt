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
            "update" -> 0 to withContext(Dispatchers.Main) { app.appState.updater.check() }
            else -> usage()
        }
    }

    private fun usage() = 64 to "usage: phone info | open <path|url> | share <path>... | copy <text> | notify <text> | scan <path>... | apps | update"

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
}
