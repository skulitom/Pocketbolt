package app.pocketbolt.update

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketbolt.AppState
import app.pocketbolt.BuildConfig
import app.pocketbolt.Notify
import app.pocketbolt.appState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Keeps the app up to date from its own GitHub releases. A file is only offered to Android
 * once its size and SHA-256 match the release, it is this very app, it is newer, and it is
 * signed with the certificate this copy is signed with. Android checks the last three again.
 */
class Updater(private val state: AppState) {
    private val app = state.app
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, "updates")
    private val lock = Mutex()

    /** What to tell the person, in Settings. */
    var status by mutableStateOf("")
        private set

    /** A downloaded and verified version that waits to be installed. */
    var ready by mutableStateOf<String?>(null)
        private set
    private var file: File? = null

    var auto by mutableStateOf(prefs.getBoolean("autoUpdate", true))
        private set

    /** Android's per-app switch "Install unknown apps". Without it there can be no updates. */
    var allowed by mutableStateOf(false)
        private set

    fun putAuto(v: Boolean) {
        auto = v
        prefs.edit().putBoolean("autoUpdate", v).apply()
        if (v) state.scope.launch { checkIfDue() }
    }

    fun refresh() {
        allowed = app.packageManager.canRequestPackageInstalls()
    }

    fun start() {
        refresh()
        UpdateJob.schedule(app)
        state.scope.launch {
            restore()
            checkIfDue()
        }
    }

    /** A version downloaded before the process last ended. */
    private suspend fun restore() = lock.withLock {
        val f = withContext(Dispatchers.IO) {
            dir.listFiles().orEmpty().firstOrNull { it.name.startsWith("pocketbolt-") && it.name.endsWith(".apk") && verify(it) == null }
        } ?: return@withLock
        file = f
        ready = f.name.removePrefix("pocketbolt-").removeSuffix(".apk")
        status = "Version $ready is downloaded."
    }

    /** The app has left the screen: a good moment, unless the person is back within seconds. */
    fun leftScreen() {
        if (auto && ready != null) state.scope.launch {
            delay(20_000)
            install(asked = false)
        }
    }

    suspend fun checkIfDue() {
        if (auto && System.currentTimeMillis() - prefs.getLong("updateChecked", 0) > CHECK_MS / 2) check()
    }

    /** Looks for a newer version and downloads it. Returns what happened, in a sentence. */
    suspend fun check(): String = lock.withLock {
        status = "Checking"
        status = try {
            val r = latest()
            prefs.edit().putLong("updateChecked", System.currentTimeMillis()).apply()
            when {
                r == null -> "No release to update to."
                !Release.newer(r.version, BuildConfig.VERSION_NAME) -> {
                    withContext(Dispatchers.IO) { dir.deleteRecursively() }
                    "Up to date."
                }
                else -> {
                    val f = withContext(Dispatchers.IO) { fetch(r) }
                    withContext(Dispatchers.IO) { verify(f) }?.let { f.delete(); throw IOException(it) }
                    file = f
                    ready = r.version
                    refresh()
                    if (!allowed) "Version ${r.version} is downloaded. Allow Pocketbolt to install updates first."
                    else "Version ${r.version} is downloaded. It is installed when nothing is running and Pocketbolt is not on screen."
                }
            }
        } catch (e: Exception) {
            "Could not update: ${e.message ?: e.javaClass.simpleName}"
        }
        status
    }

    private suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val c = open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest")
        try {
            when (c.responseCode) {
                200 -> Release.parse(Json.parseToJsonElement(c.inputStream.use { firstMegabyte(it) }).jsonObject, BuildConfig.REPO)
                404 -> null
                else -> throw IOException("GitHub answered ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    /** More than this is not what was asked for. (readNBytes would do it, from Android 13 on.) */
    private fun firstMegabyte(i: InputStream): String {
        val b = ByteArray(1 shl 20)
        var n = 0
        while (n < b.size) n += i.read(b, n, b.size - n).also { if (it < 0) return String(b, 0, n) }
        return String(b, 0, n)
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
        setRequestProperty("User-Agent", "pocketbolt/${BuildConfig.VERSION_NAME}")
        setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
    }

    private fun fetch(r: Release): File {
        dir.mkdirs()
        val f = File(dir, "pocketbolt-${r.version}.apk")
        if (f.length() == r.size && sha256(f) == r.sha256) return f
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, "part")
        val c = open(r.url)
        try {
            if (c.responseCode != 200) throw IOException("the download answered ${c.responseCode}")
            part.outputStream().use { out ->
                c.inputStream.use { input ->
                    val b = ByteArray(1 shl 16)
                    var got = 0L
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        got += n
                        if (got > r.size) throw IOException("the file is larger than the release says")
                        out.write(b, 0, n)
                        status = "Downloading ${r.version}: ${got * 100 / r.size}%"
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (part.length() != r.size) throw IOException("the download is incomplete")
        if (sha256(part) != r.sha256) throw IOException("the download does not match the release's checksum")
        if (!part.renameTo(f)) throw IOException("could not store the download")
        return f
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** Null if [f] may replace this app, else why not. */
    private fun verify(f: File): String? {
        val pm = app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val new = pm.getPackageArchiveInfo(f.path, flags) ?: return "the download is not an app"
        val old = pm.getPackageInfo(app.packageName, flags)
        if (new.packageName != old.packageName) return "the download is another app"
        if (new.longVersionCode <= old.longVersionCode) return "the download is not newer"
        if (signers(new).isEmpty() || signers(new) != signers(old)) return "the download is signed by someone else"
        return null
    }

    private fun signers(p: PackageInfo): Set<String> =
        p.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

    /** What an update would cut off right now, in words; empty if nothing. */
    val inTheWay: String
        get() = listOfNotNull(
            state.chats.filter { it.busy }.takeIf { it.isNotEmpty() }?.joinToString(", ") { state.agent(it.meta.engine).spec.label + " in \u201c" + it.meta.title + "\u201d" },
            if (state.runs.running) "a command" else null,
        ).joinToString(" and ")

    private val idle get() = !state.runs.running && state.setupStep.isEmpty() && state.chats.none { it.busy && !it.stuck } && state.agents.none { it.login.running }

    /** [asked]: the person pressed the button. Otherwise it waits for a quiet moment. */
    suspend fun install(asked: Boolean) = lock.withLock {
        val version = ready ?: return@withLock
        val f = file ?: return@withLock
        refresh()
        if (!allowed) return@withLock
        if (!asked && (!auto || !idle || state.phone.onScreen || prefs.getString("updateDeclined", "") == version)) return@withLock
        if (asked) withContext(Dispatchers.Main) {
            // The person has been told what this ends.
            state.chats.filter { it.busy }.forEach { it.sleep() }
            state.runs.all.value.values.filter { !it.over && it.started > 0 }.forEach { state.runs.stop(it.id) }
        }
        status = "Installing $version"
        try {
            withContext(Dispatchers.IO) { hand(f) }
        } catch (e: Exception) {
            status = "Could not install: ${e.message}"
        }
    }

    private fun hand(f: File) {
        val pi = app.packageManager.packageInstaller
        pi.mySessions.forEach { try { pi.abandonSession(it.sessionId) } catch (_: Exception) { } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(f.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("pocketbolt.apk", 0, f.length()).use { out ->
                f.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val done = PendingIntent.getBroadcast(
                app, id, Intent(app, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            s.commit(done.intentSender)
        }
    }

    /** The button: whatever is newest, now. */
    suspend fun updateNow() {
        check()
        if (ready != null) install(asked = true)
    }

    /** Android's answer. Never reached after a successful update: the process is replaced. */
    internal fun answer(i: Intent) {
        val version = ready ?: ""
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                status = "Version $version needs your tap."
                if (state.phone.onScreen) app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else Notify.install(app, "Pocketbolt $version is ready", "Tap to install it.", confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                // Someone said no, or let a question pass: Android's, the phone maker's or Play Protect's,
                // which asks to scan an app it has not seen before. The same version is not put to them
                // again by itself, but they are told where to find it.
                prefs.edit().putString("updateDeclined", version).apply()
                status = "Version $version was not installed. Press Update now, and allow Play Protect to scan it if it asks."
                if (!state.phone.onScreen) Notify.install(app, "Pocketbolt $version is ready", "It was not installed. To install it, open Settings in Pocketbolt and press Update now.", null)
            }
            else -> status = "Could not install $version: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android refused it"}"
        }
    }

    companion object {
        const val CHECK_MS = 6 * 60 * 60_000L
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = ctx.appState.updater.answer(i)
}

/** After an update: the new version starts once, which is enough to bring its schedule back. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Notify.quiet(ctx, "Updated to ${BuildConfig.VERSION_NAME}")
    }
}

/** Looks for updates a few times a day, whether or not the app is open. */
class UpdateJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        val s = appState
        work = s.scope.launch {
            try {
                s.updater.checkIfDue()
                s.updater.install(asked = false)
            } finally {
                jobFinished(p, false)
            }
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val ID = 1

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, UpdateJob::class.java))
                    .setPeriodic(Updater.CHECK_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
