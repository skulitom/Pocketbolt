package app.pocketbolt

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.pocketbolt.chat.Attachment
import app.pocketbolt.guest.Guest
import java.io.File

/** Files from other apps, on their way to an agent. */
object Inbox {
    /** What another app shared: files, text, or both. */
    class Shared(val files: List<Uri>, val text: String)

    @Suppress("DEPRECATION")
    fun read(i: Intent): Shared? {
        val files = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return null
        }
        val text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()).distinct().joinToString("\n")
        // Only what another app hands over through a content provider. A file: link could name this app's own private files.
        return Shared(files.filter { it.scheme == "content" }, text).takeIf { it.files.isNotEmpty() || it.text.isNotBlank() }
    }

    /**
     * Blocking. Where the agent finds the file: the original if it is in shared storage that the
     * agent can reach, so that work happens on the real file, otherwise a copy of it.
     */
    fun take(ctx: Context, guest: Guest, uri: Uri, chat: String): Attachment? {
        val type = ctx.contentResolver.getType(uri).orEmpty()
        val image = type.startsWith("image/")
        original(ctx, guest, uri)?.let { return Attachment("/sdcard/" + it, File(it).name, image) }
        // Never from this app's own provider: that would hand an agent a file it was not given.
        if (uri.authority?.startsWith(ctx.packageName) == true) return null
        return try {
            val dir = File(guest.shared, "inbox/$chat").apply { mkdirs() }
            val to = free(dir, safe(name(ctx, uri), type))
            ctx.contentResolver.openInputStream(uri)?.use { i -> to.outputStream().use { o -> i.copyTo(o) } } ?: return null
            Attachment("/pocketbolt/inbox/$chat/${to.name}", to.name, image)
        } catch (_: Exception) {
            null
        }
    }

    /** The path below shared storage, if this is a file there. */
    private fun original(ctx: Context, guest: Guest, uri: Uri): String? {
        if (!guest.hasStorageAccess()) return null
        val root = android.os.Environment.getExternalStorageDirectory().canonicalPath + "/"
        val path = try {
            when {
                DocumentsContract.isDocumentUri(ctx, uri) && uri.authority == "com.android.externalstorage.documents" ->
                    DocumentsContract.getDocumentId(uri).takeIf { it.startsWith("primary:") }?.let { root + it.removePrefix("primary:") }
                // The photo picker's links hide where the file is, but name its id.
                uri.authority == MediaStore.AUTHORITY && uri.pathSegments.firstOrNull()?.startsWith("picker") == true ->
                    uri.lastPathSegment?.toLongOrNull()?.takeIf { "com.android.providers.media.photopicker" in uri.pathSegments }
                        ?.let { @Suppress("DEPRECATION") column(ctx, MediaStore.Files.getContentUri("external", it), MediaStore.MediaColumns.DATA) }
                uri.authority == MediaStore.AUTHORITY -> @Suppress("DEPRECATION") column(ctx, uri, MediaStore.MediaColumns.DATA)
                else -> null
            }
        } catch (_: Exception) {
            null
        } ?: return null
        val f = File(path).canonicalFile
        return f.path.removePrefix(root).takeIf { f.path.startsWith(root) && f.isFile && f.canRead() }
    }

    private fun name(ctx: Context, uri: Uri) = try {
        column(ctx, uri, OpenableColumns.DISPLAY_NAME)
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment.orEmpty()

    private fun column(ctx: Context, uri: Uri, name: String): String? =
        ctx.contentResolver.query(uri, arrayOf(name), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    /** A name is the other app's choice: no path parts, nothing hidden, nothing a shell trips over. */
    internal fun safe(name: String, type: String = ""): String {
        val last = name.substringAfterLast('/').substringAfterLast('\\')
        val clean = last.map { if (it.isLetterOrDigit() || it in "._- ()") it else '_' }.joinToString("").trim().trimStart('.', '-').takeLast(120)
        if (clean.isNotBlank()) return clean
        return "file" + when { type.startsWith("image/") -> ".jpg"; type == "application/pdf" -> ".pdf"; type.startsWith("text/") -> ".txt"; else -> "" }
    }

    private fun free(dir: File, name: String): File {
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else "$stem ($it)$ext") }.first { !it.exists() }
    }

    fun forget(guest: Guest, chat: String) {
        if (chat.isNotBlank() && '/' !in chat && ".." !in chat) File(guest.shared, "inbox/$chat").deleteRecursively()
    }
}
