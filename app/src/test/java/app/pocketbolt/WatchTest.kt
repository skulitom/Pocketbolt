package app.pocketbolt

import android.app.ApplicationExitInfo
import android.security.keystore.KeyProperties
import app.pocketbolt.control.Keep
import app.pocketbolt.control.Lost
import app.pocketbolt.control.Watch
import app.pocketbolt.control.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTest {
    private fun why(reason: Int?, words: String = "", updated: Boolean = false, restarted: Boolean = false) = Why.of(reason, words, updated, restarted)

    @Test fun `an update is told apart from being stopped`() {
        // As recorded by Android 14, and by Android 13, which has no reason of its own for it.
        assertEquals(Why.UPDATE, why(16, "stop app.pocketbolt due to installPackageLI"))
        assertEquals(Why.UPDATE, why(ApplicationExitInfo.REASON_USER_REQUESTED, "stop app.pocketbolt due to installPackageLI"))
        assertEquals(Why.STOPPED, why(ApplicationExitInfo.REASON_USER_REQUESTED, "stop app.pocketbolt due to from pid 5081"))
        assertEquals(Why.STOPPED, why(ApplicationExitInfo.REASON_OTHER, "SwipeUpClean", updated = true))
        assertEquals(Why.STOPPED, why(ApplicationExitInfo.REASON_OTHER, "stop app.pocketbolt due to OneKeyClean"))
    }

    @Test fun `without a record, what else has changed decides`() {
        assertEquals(Why.UPDATE, why(null, updated = true))
        assertEquals(Why.RESTART, why(null, restarted = true))
        assertEquals(Why.RESTART, why(null, updated = true, restarted = true))
        assertEquals(Why.UNKNOWN, why(null))
        assertEquals(Why.UNKNOWN, why(ApplicationExitInfo.REASON_OTHER, "empty for 1803s"))
        assertEquals(Why.MEMORY, why(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals(Why.CRASH, why(ApplicationExitInfo.REASON_CRASH))
    }

    @Test fun `every loss is a sentence`() {
        for (w in Why.entries) for (stuck in listOf(true, false)) for (what in listOf(Watch.HANDS, Watch.ADB)) {
            val t = Lost(what, stuck, w, 1).text
            assertTrue(t, t.endsWith(".") && "  " !in t && " ." !in t && "null" !in t)
        }
        assertEquals("It was on, but went off when Pocketbolt was updated.", Lost(Watch.HANDS, false, Why.UPDATE, 1).text)
        assertEquals("It was started from a computer, and ended when the phone restarted. Turned on here on the phone, it stays on.", Lost(Watch.ADB, false, Why.RESTART, 1).text)
    }

    @Test fun `only a key that Android made and that asks every time counts`() {
        assertTrue(Keep.fits(KeyProperties.ORIGIN_GENERATED, asks = true, seconds = 0))
        assertTrue(Keep.fits(KeyProperties.ORIGIN_GENERATED, asks = true, seconds = -1))
        assertFalse("of which an agent has a copy", Keep.fits(KeyProperties.ORIGIN_IMPORTED, asks = true, seconds = 0))
        assertFalse(Keep.fits(KeyProperties.ORIGIN_SECURELY_IMPORTED, asks = true, seconds = 0))
        assertFalse("which an agent can use", Keep.fits(KeyProperties.ORIGIN_GENERATED, asks = false, seconds = 0))
        assertFalse("open for a while after any unlocking", Keep.fits(KeyProperties.ORIGIN_GENERATED, asks = true, seconds = 30))
    }
}
