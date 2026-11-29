package app.pocketbolt.guest

/** See native/src/pocketbolt.c. */
object Native {
    init {
        System.loadLibrary("pocketbolt")
    }

    /** cols > 0 allocates a pty (fds = {master}); otherwise pipes (fds = {in, out, err}). pid, or -errno. */
    @JvmStatic
    external fun spawn(argv: Array<String>, env: Array<String>, cwd: String, cols: Int, rows: Int, fds: IntArray): Int

    /** Blocks. Exit code, or 128 + signal. */
    @JvmStatic
    external fun waitFor(pid: Int): Int

    @JvmStatic
    external fun kill(pid: Int, sig: Int): Int

    const val SIGINT = 2
    const val SIGQUIT = 3
    const val SIGKILL = 9
    const val SIGTERM = 15
}
