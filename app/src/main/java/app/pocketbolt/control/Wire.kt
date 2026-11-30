package app.pocketbolt.control

import app.pocketbolt.BuildConfig

/** What the app and [Main] have to agree on. [HELLO] may not change: it is how an older [Main] finds out that it is older. */
internal object Wire {
    const val AUTHORITY = BuildConfig.APPLICATION_ID + ".control"
    const val NAME = BuildConfig.APPLICATION_ID + ".control"
    const val HELLO = "hello"
    const val BINDER = "control"
    const val VERSION = "version"
    const val ALIVE = "alive"
    const val FULL = "full"

    const val EXEC = 1
    const val KILL = 2
    const val QUIT = 3
    const val SET_FULL = 4

    const val SHELL_UID = 2000

    /** What the status pipe says instead of an exit code. */
    const val LATE = "late"
}
