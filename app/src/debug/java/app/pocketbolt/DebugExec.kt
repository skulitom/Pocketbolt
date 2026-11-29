package app.pocketbolt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import kotlin.concurrent.thread

/**
 * adb-only: runs a script in the app's own process tree, i.e. with the zygote
 * seccomp filter and the untrusted_app SELinux domain. `run-as` has neither, so
 * it cannot be used to prove that anything works on a real device.
 */
class DebugExec : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val script = intent.getStringExtra("script") ?: return
        val files = context.filesDir
        val log = File(files, "debug.log")
        log.writeText("")
        val pending = goAsync()
        thread {
            try {
                val p = ProcessBuilder("/system/bin/sh", script)
                    .directory(files)
                    .redirectErrorStream(true)
                    .redirectOutput(log)
                p.environment()["FILES"] = files.path
                p.environment()["CACHE"] = context.cacheDir.path
                p.environment()["LIB"] = context.applicationInfo.nativeLibraryDir
                val proc = p.start()
                proc.outputStream.close()
                val code = proc.waitFor()
                log.appendText("\n[exit $code]\n")
            } catch (e: Throwable) {
                log.appendText("\n[failed $e]\n")
            } finally {
                pending.finish()
            }
        }
    }
}
