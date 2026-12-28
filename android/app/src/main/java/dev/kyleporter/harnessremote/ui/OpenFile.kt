package dev.kyleporter.harnessremote.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.kyleporter.harnessremote.net.humanSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** MainActivity extras: a saved text file to show in the in-app viewer (set by the download notification). */
const val EXTRA_OPEN_FILE_URI = "open_file_uri"
const val EXTRA_OPEN_FILE_NAME = "open_file_name"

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
    val ext = fileExtension(name)
    return try {
        when {
            ext == "apk" -> context.startActivity(installApkIntent(uri))
            ext in VIEWABLE_TEXT_EXTS -> onText(LocalFile(uri, name))
            else -> context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        // The saved file was deleted (or its grant expired): the caller re-downloads instead of crashing.
        false
    } catch (e: java.io.FileNotFoundException) {
        false
    }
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
fun shareSavedFile(context: Context, file: LocalFile): Boolean = runCatching {
    val send = Intent(Intent.ACTION_SEND)
        .setType(mimeForName(file.name))
        .putExtra(Intent.EXTRA_STREAM, file.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess
