package app.pocketbolt.guest

import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/** A fully resolved host command: what to exec, with which environment, where. */
class Cmd(val argv: List<String>, val env: Map<String, String>, val cwd: String, val proot: Boolean)

/** A child process, on a pty or on pipes, in a session of its own. */
class Proc private constructor(
    val pid: Int,
    private val proot: Boolean,
    val stdin: OutputStream,
    val stdout: InputStream,
    val stderr: InputStream?,
) {
    private val exit = CompletableDeferred<Int>()
    private val lock = Any()
    private var reaped = false

    init {
        thread(name = "wait-$pid", isDaemon = true) {
            val code = Native.waitFor(pid)
            synchronized(lock) { reaped = true }
            exit.complete(code)
        }
    }

    suspend fun await(): Int = exit.await()

    private fun signal(target: Int, sig: Int) {
        // Under the lock, so that a pid the kernel has recycled is never signalled.
        synchronized(lock) { if (!reaped) Native.kill(target, sig) }
    }

    /** Ctrl-C on a pty. */
    fun interrupt() {
        try {
            stdin.write(3)
            stdin.flush()
        } catch (_: IOException) {
        }
    }

    /**
     * Ends the process and everything under it. proot ignores SIGTERM and SIGINT,
     * but on SIGQUIT it kills every guest process it traces, including ones that
     * moved to a session of their own.
     */
    fun stop() {
        if (proot) signal(pid, Native.SIGQUIT) else signal(-pid, Native.SIGTERM)
        thread(name = "kill-$pid", isDaemon = true) {
            Thread.sleep(1500)
            signal(-pid, Native.SIGKILL)
            signal(pid, Native.SIGKILL)
        }
    }

    companion object {
        fun start(cmd: Cmd, cols: Int = 0, rows: Int = 0): Proc {
            val fds = IntArray(3) { -1 }
            val env = cmd.env.map { (k, v) -> "$k=$v" }.toTypedArray()
            val pid = Native.spawn(cmd.argv.toTypedArray(), env, cmd.cwd, cols, rows, fds)
            if (pid < 0) throw IOException("could not start ${cmd.argv.first()}: errno ${-pid}")
            return if (cols > 0) {
                val master = ParcelFileDescriptor.adoptFd(fds[0])
                Proc(
                    pid, cmd.proot,
                    ParcelFileDescriptor.AutoCloseOutputStream(master.dup()),
                    PtyInput(ParcelFileDescriptor.AutoCloseInputStream(master)),
                    null,
                )
            } else {
                Proc(
                    pid, cmd.proot,
                    ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.adoptFd(fds[0])),
                    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(fds[1])),
                    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(fds[2])),
                )
            }
        }
    }

    /** Reading a pty whose other side has closed fails with EIO; that is its end of file. */
    private class PtyInput(private val inner: InputStream) : InputStream() {
        override fun read(): Int = try {
            inner.read()
        } catch (_: IOException) {
            -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = try {
            inner.read(b, off, len)
        } catch (_: IOException) {
            -1
        }

        override fun close() = inner.close()
    }
}
