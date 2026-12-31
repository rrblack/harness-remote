package dev.kyleporter.harnessremote.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

const val APK_MIME = "application/vnd.android.package-archive"

/** Downloads filename safe for MediaStore and the filesystem: forbidden characters become "_",
 *  surrounding whitespace is trimmed, and a blank name falls back to "download". */
fun sanitizeDownloadName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim()
        .let { if (it.isEmpty() || it.all { c -> c == '_' }) "download" else it }

fun fileExtension(name: String): String = name.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "").lowercase()

/**
 * The MIME type a saved file is filed under. Taken from Android's own table where it knows the extension, so
 * MediaStore does not append a second extension to the name; an APK is always the package type (the installer
 * needs it), and anything unknown is plain bytes.
 */
fun mimeForName(name: String): String {
    val ext = fileExtension(name)
    if (ext == "apk") return APK_MIME
    if (ext.isEmpty()) return "application/octet-stream"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

/** Android 8 and 9 write to the shared Downloads folder directly, which needs the storage permission. */
fun needsStoragePermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

/**
 * Copies [sourceFile] into the phone's Downloads folder as [name] and returns a content Uri for it (usable for an
 * install or open intent). Android 10+ goes through MediaStore (no permission needed; a clashing name gets " (1)");
 * Android 8 and 9 write the file into the public Downloads folder (see [rememberStorageGate] for the permission).
 */
suspend fun saveToDownloads(context: Context, name: String, sourceFile: File, mime: String): Uri = withContext(Dispatchers.IO) {
    val safeName = sanitizeDownloadName(name)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        // A same-named file already in Downloads (e.g. a previous build of this APK) makes
        // MediaProvider fail the insert with "Failed to build unique file" instead of
        // uniquifying. Clear the old row first; retry with an explicit unique name as
        // a fallback if the insert still refuses.
        deleteExistingDownloads(resolver, safeName)
        var nameToUse = safeName
        var inserted: Uri? = null
        var attempt = 0
        while (inserted == null && attempt < 5) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nameToUse)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            try {
                inserted = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } catch (e: Exception) {
                // fall through: retried below with a unique name
            }
            // insert() can also return null without throwing; retry either way, or a null
            // result would leave attempt unchanged and the loop would spin forever.
            if (inserted == null) {
                nameToUse = uniquifyName(safeName, attempt + 1)
                attempt++
            }
        }
        val uri = inserted ?: throw java.io.IOException("Android would not create the file in Downloads")
        try {
            val out = resolver.openOutputStream(uri) ?: throw java.io.IOException("Could not write to Downloads")
            out.use { o -> sourceFile.inputStream().use { it.copyTo(o, 256 * 1024) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatchingCancellable { resolver.delete(uri, null, null) }
            throw e
        }
        uri
    } else {
        saveToDownloadsLegacy(context, safeName, sourceFile, mime)
    }
}

/** Delete any MediaStore Downloads rows already filed under [name], so a fresh insert
 *  does not collide with them (see saveToDownloads). */
private fun deleteExistingDownloads(resolver: android.content.ContentResolver, name: String) {
    val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)"
    resolver.query(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
        selection, arrayOf(name, "Download/", "Download"), null,
    )?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        while (c.moveToNext()) {
            runCatchingCancellable { resolver.delete(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(idCol)), null, null) }
        }
    }
}

/** Name for the nth retry of a clashing download: "file.apk" with n=1 becomes "file (1).apk". */
internal fun uniquifyName(name: String, n: Int): String {
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
    return "$base ($n)$ext"
}

@Suppress("DEPRECATION")
private fun saveToDownloadsLegacy(context: Context, name: String, sourceFile: File, mime: String): Uri {
    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("The Downloads folder is not available")
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
    var dest = File(dir, name)
    var n = 1
    while (dest.exists()) dest = File(dir, "$base ($n)$ext").also { n++ }
    sourceFile.inputStream().use { input -> dest.outputStream().use { input.copyTo(it, 256 * 1024) } }
    MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mime), null)
    return FileProvider.getUriForFile(context, "${context.packageName}.files", dest)
}

/**
 * The intent that hands a saved APK to Android's package installer (it asks to allow installs from this app the
 * first time). Fired by the download notification's Install action (see DownloadManager).
 */
fun installApkIntent(uri: Uri): Intent = Intent(Intent.ACTION_VIEW).apply {
    setDataAndType(uri, APK_MIME)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Returns a runner for actions that write to Downloads: on Android 10+ the action runs at once; on Android 8 and 9
 * the storage permission is asked for first (the action runs once granted, [onDenied] runs otherwise).
 */
@Composable
fun rememberStorageGate(onDenied: () -> Unit): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val denied by rememberUpdatedState(onDenied)
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = waiting
        waiting = null
        if (granted) action?.invoke() else denied()
    }
    return remember(launcher) {
        { action: () -> Unit ->
            if (!needsStoragePermission(context)) action()
            else {
                waiting = action
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
}
