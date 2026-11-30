package app.pocketbolt.control

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import app.pocketbolt.BuildConfig

/** The door [Main] knocks on. Nothing is stored here, and only adb's uid (or the system's) may use it. */
class ControlProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != Wire.SHELL_UID && uid != 0) throw SecurityException("Only adb may call this.")
        if (method != Wire.HELLO) return null
        val b = extras?.getBinder(Wire.BINDER) ?: return null
        Control.attach(b, extras.getBoolean(Wire.FULL))
        return Bundle().apply {
            putInt(Wire.VERSION, BuildConfig.VERSION_CODE)
            putBinder(Wire.ALIVE, Control.alive)
        }
    }

    override fun onCreate() = true
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
