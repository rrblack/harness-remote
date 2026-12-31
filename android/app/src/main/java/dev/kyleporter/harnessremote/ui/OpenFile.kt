package dev.kyleporter.harnessremote.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.kyleporter.harnessremote.net.humanSize
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** MainActivity extras: a saved text file to show in the in-app viewer (set by the download notification). */
const val EXTRA_OPEN_FILE_URI = "open_file_uri"
const val EXTRA_OPEN_FILE_NAME = "open_file_name"
/** The computer-side path the saved file came from, so a dead URI can drop its stale Done state. */
const val EXTRA_OPEN_FILE_PATH = "open_file_path"

/** A file already saved on the phone (a content Uri from the Downloads save), for the local text viewer. */
data class LocalFile(val uri: Uri, val name: String)

/** "No app on the phone opens .pdf files" */
fun noAppMessage(name: String): String {
    val ext = fileExtension(name)
    return if (ext.isEmpty()) "No app on the phone opens this file" else "No app on the phone opens .$ext files"
}

/**
 * Opens a file saved to Downloads: an APK goes to the package installer, a text file (md, txt, json, csv) to
 * [onText] (the in-app viewer), anything else to the app Android picks for its type. False when no app can.
 */
/** Whether a saved Downloads URI still resolves: the user may have deleted the file, leaving the
 *  persisted Done state pointing at a dead grant (opening it then throws SecurityException). */
fun savedUriStillExists(context: Context, uri: Uri): Boolean = try {
    context.contentResolver.openInputStream(uri)?.use { true } ?: false
} catch (e: Exception) {
    false
}

fun openSavedFile(context: Context, uri: Uri, name: String, mime: String = mimeForName(name), onText: (LocalFile) -> Unit): Boolean {
    // Probe first: firing an intent at a deleted Downloads entry throws SecurityException from startActivity
    // (and a raw PendingIntent has no caller to catch it), so every entry point goes through here.
    if (!savedUriStillExists(context, uri)) return false
    val ext = fileExtension(name)
    if (ext in VIEWABLE_TEXT_EXTS) {
        onText(LocalFile(uri, name)) // read back through the ContentResolver, which the owner can always do
        return true
    }
    // Handing a MediaStore Downloads URI to another app is not guaranteed: the app's own read probe can pass
    // (it owns the row) while the grant check for the other app throws SecurityException. Try the saved URI
    // first, then fall back to a cache copy handed out as a FileProvider URI, which we can always grant.
    return openExternal(context, uri, name) ||
        cachedFileProviderUri(context, uri, name)?.let { openExternal(context, it, name) } == true
}

private fun openExternal(context: Context, uri: Uri, name: String): Boolean = try {
    if (fileExtension(name) == "apk") context.startActivity(installApkIntent(uri))
    else context.startActivity(
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeForName(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
} catch (e: Exception) {
    // No app for the type, a dead grant, a missing file: the caller reports it instead of crashing.
    false
}

/** Copies a saved file into the app cache and returns a FileProvider URI for it, or null if it cannot be read. */
private fun cachedFileProviderUri(context: Context, uri: Uri, name: String): Uri? = try {
    val safe = name.replace(Regex("[\\\\/:*?\"<>|\u0000-\u001f]"), "_").trim().ifEmpty { "file" }
    val dir = File(context.cacheDir, "open").apply { mkdirs() }
    val dest = File(dir, "${safe.hashCode()}-$safe")
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { FileOutputStream(dest).use { out -> it.copyTo(out, 256 * 1024) } }
    FileProvider.getUriForFile(context, "${context.packageName}.files", dest)
} catch (e: Exception) {
    null
}

/** A saved text file read back through the ContentResolver, as UTF-8; past [maxBytes] it is cut off with a note. */
suspend fun readLocalText(context: Context, uri: Uri, maxBytes: Int = 2_000_000): String = withContext(Dispatchers.IO) {
    val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("The file is no longer in Downloads")
    val buf = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(64 * 1024)
    var cut = false
    input.use {
        while (true) {
            val n = it.read(chunk)
            if (n < 0) break
            val room = maxBytes - buf.size()
            if (n > room) { buf.write(chunk, 0, room); cut = true; break }
            buf.write(chunk, 0, n)
        }
    }
    val text = String(buf.toByteArray(), Charsets.UTF_8)
    if (cut) text + "\n\n\u2026 (cut off: only the first ${humanSize(maxBytes.toLong())} are shown)" else text
}

/** Hands a saved file to another app (share sheet); false when nothing could take it. */
fun shareSavedFile(context: Context, file: LocalFile): Boolean = runCatchingCancellable {
    val send = Intent(Intent.ACTION_SEND)
        .setType(mimeForName(file.name))
        .putExtra(Intent.EXTRA_STREAM, file.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess
