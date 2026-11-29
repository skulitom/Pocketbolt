package app.pocketbolt.guest

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.system.Os
import java.io.File
import java.util.TimeZone

/**
 * The Linux userland: an Ubuntu root filesystem in app-private storage, entered
 * through proot. Nothing here knows about any particular agent.
 */
class Guest(private val ctx: Context) {
    // Canonical: filesDir is /data/user/0/..., a symlink to /data/data/..., and
    // proot only recognises its own emulated hard links under the resolved path.
    private val files = ctx.filesDir.canonicalFile
    val rootfs = File(files, "ubuntu")
    private val stamp = File(files, "ubuntu.ready")

    /** Visible in the guest as /pocketbolt. */
    val shared = File(files, "pocketbolt")
    val runsDir = File(shared, "runs")
    val socket = File(shared, "bridge.sock")
    private val bin = File(shared, "bin")
    private val fake = File(files, "fakeproc")

    private val lib = ctx.applicationInfo.nativeLibraryDir
    private val tmp = File(ctx.cacheDir.canonicalFile, "proot")

    val installed: Boolean get() = stamp.exists()

    fun markInstalled(version: String) = stamp.writeText(version)

    fun markRemoved() {
        stamp.delete()
    }

    fun hasStorageAccess(): Boolean = Environment.isExternalStorageManager()

    /** A path inside the guest, as the app sees it. */
    fun host(path: String): File = File(rootfs, path.trimStart('/'))

    /** Idempotent; cheap enough to run at every app start. */
    fun prepare() {
        listOf(shared, runsDir, bin, fake, tmp).forEach { it.mkdirs() }
        // A mount point for the bridge binary, whose real path changes with every app update.
        File(bin, "pocketbolt-bridge").apply { if (!exists()) createNewFile() }
        for (name in listOf("phone", "android", "open-url", "xdg-open")) {
            val link = File(bin, name)
            try {
                Os.symlink("pocketbolt-bridge", link.path)
            } catch (_: Exception) {
                // exists
            }
        }
        // Android hides these from apps; common tools refuse to start without them.
        for ((name, text) in FAKE_PROC) File(fake, name).apply { if (!exists()) writeText(text) }
    }

    /** Files inside the rootfs that depend on the phone rather than on the distribution. */
    fun configure() {
        host("/etc/apt/apt.conf.d").mkdirs()
        host("/etc/apt/apt.conf.d/99pocketbolt").writeText(
            // There is no second uid to drop to under proot, and nobody reads man pages here.
            "APT::Sandbox::User \"root\";\nAPT::Install-Recommends \"false\";\nAcquire::Languages \"none\";\nDpkg::Use-Pty \"0\";\n",
        )
        host("/etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        host("/etc/hostname").writeText("phone\n")
        host("/sdcard").mkdirs()
        host("/pocketbolt").mkdirs()
        host("/storage").mkdirs()
        host("/root/.local/bin").mkdirs()
        // Give the app's supplementary groups names, or every login shell complains.
        val group = host("/etc/group")
        val text = group.readText()
        val known = text.lines().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        val mine = File("/proc/self/status").readLines().firstOrNull { it.startsWith("Groups:") }
            ?.removePrefix("Groups:")?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }.orEmpty() + Os.getgid()
        val add = mine.distinct().filter { it !in known }.joinToString("") { "android_$it:x:$it:\n" }
        if (add.isNotEmpty()) group.appendText(add)
    }

    /** Android has no resolv.conf, and musl, Go and Bun resolvers all insist on one. */
    private fun writeResolvConf() {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val found = cm.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers.orEmpty()
            .mapNotNull { it.hostAddress }
            .filter { '%' !in it } // scoped link-local addresses: few resolvers parse them
        val servers = (found + listOf("1.1.1.1", "8.8.8.8")).distinct().take(3)
        val f = host("/etc/resolv.conf")
        val text = servers.joinToString("") { "nameserver $it\n" }
        try {
            // A symlink into /run in some images; replace rather than follow it.
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) f.delete()
            if (!f.exists() || f.readText() != text) f.writeText(text)
        } catch (_: Exception) {
        }
    }

    /** A command inside the guest. */
    fun linux(argv: List<String>, cwd: String = "/root", env: Map<String, String> = emptyMap()): Cmd {
        check(installed) { "Linux is not installed yet" }
        return proot(argv, cwd, env)
    }

    internal fun proot(argv: List<String>, cwd: String, env: Map<String, String>): Cmd {
        prepare()
        writeResolvConf()
        val args = mutableListOf(
            "$lib/libproot.so",
            // -v -1: its errors only. Its remarks would land in the middle of a command's output.
            "-v", "-1", "--kill-on-exit", "--link2symlink", "--sysvipc", "-L", "-0",
            "-r", rootfs.path,
        )

        fun bind(host: String, guest: String = host) {
            args += "-b"
            args += if (host == guest) host else "$host:$guest"
        }
        bind("/dev")
        bind("/dev/urandom", "/dev/random")
        bind("/proc")
        bind("/proc/self/fd", "/dev/fd")
        bind("/proc/self/fd/0", "/dev/stdin")
        bind("/proc/self/fd/1", "/dev/stdout")
        bind("/proc/self/fd/2", "/dev/stderr")
        bind("/sys")
        bind(host("/tmp").path, "/dev/shm")
        for (name in FAKE_PROC.keys) {
            if (!readable("/proc/$name")) bind(File(fake, name).path, "/proc/$name")
        }
        bind(shared.path, "/pocketbolt")
        bind("$lib/libpocketbolt_bridge.so", "/pocketbolt/bin/pocketbolt-bridge")
        if (hasStorageAccess()) {
            bind("/storage")
            bind(Environment.getExternalStorageDirectory().path, "/sdcard")
        }
        args += listOf("-w", cwd, "/usr/bin/env", "-i")
        val guestEnv = linkedMapOf(
            "HOME" to "/root",
            "USER" to "root",
            "SHELL" to "/bin/bash",
            "PATH" to "/root/.local/bin:/pocketbolt/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "TERM" to "dumb",
            "TMPDIR" to "/tmp",
            "TZ" to TimeZone.getDefault().id,
            "BROWSER" to "/pocketbolt/bin/open-url",
            "POCKETBOLT_SOCK" to "/pocketbolt/bridge.sock",
            "DEBIAN_FRONTEND" to "noninteractive",
        )
        guestEnv += env
        args += guestEnv.map { (k, v) -> "$k=$v" }
        args += argv
        val hostEnv = mapOf(
            "PROOT_TMP_DIR" to tmp.path,
            "PROOT_LOADER" to "$lib/libproot_loader.so",
            "PROOT_L2S_DIR" to File(rootfs, ".l2s").apply { mkdirs() }.path,
            "PATH" to "/system/bin",
            "HOME" to files.path,
        )
        return Cmd(args, hostEnv, files.path, proot = true)
    }

    /** A command in Android's own shell, with this app's permissions and no proot. */
    fun android(script: String, cwd: String? = null): Cmd {
        val env = HashMap(System.getenv())
        env["TERM"] = "dumb"
        env["HOME"] = files.path
        env["TMPDIR"] = ctx.cacheDir.path
        val dir = cwd?.let { File(it) }?.takeIf { it.isDirectory }
            ?: Environment.getExternalStorageDirectory().takeIf { hasStorageAccess() }
            ?: files
        return Cmd(listOf("/system/bin/sh", "-c", script), env, dir.path, proot = false)
    }

    private fun readable(path: String): Boolean = try {
        File(path).inputStream().use { it.read() >= 0 }
    } catch (_: Exception) {
        false
    }

    private companion object {
        val FAKE_PROC = mapOf(
            "loadavg" to "0.10 0.10 0.10 1/100 1000\n",
            "stat" to "cpu  1000 0 1000 100000 0 0 0 0 0 0\ncpu0 1000 0 1000 100000 0 0 0 0 0 0\nintr 1\nctxt 1\nbtime 1700000000\nprocesses 1\nprocs_running 1\nprocs_blocked 0\n",
            "uptime" to "1000.00 1000.00\n",
            "version" to "Linux version 6.6.0 (pocketbolt@phone) #1 SMP\n",
            "vmstat" to "nr_free_pages 100000\n",
        )
    }
}
