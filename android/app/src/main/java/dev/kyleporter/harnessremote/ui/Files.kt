package dev.kyleporter.harnessremote.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.net.FileAttachment
import dev.kyleporter.harnessremote.net.INLINE_FILE_BYTES
import dev.kyleporter.harnessremote.net.humanSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Largest file the phone sends (per file). Files over INLINE_FILE_BYTES never travel inside a WebSocket message:
 * they stream to the bridge in 1 MiB chunks over POST /upload (net/FileUpload.kt), so memory stays flat and the
 * size is not bound by OkHttp's 16 MiB message limit. Same value as the bridge's MAX_FILE_BYTES; keep them in step.
 */
const val PHONE_MAX_FILE_BYTES = 1024L * 1024 * 1024

/** Files per message (the bridge's MAX_FILES). */
const val MAX_ATTACHED_FILES = 8
// Only files up to INLINE_FILE_BYTES go as base64 inside the send: 8 of them stay well under
// BridgeClient.MAX_SEND_BYTES, which refuses anything bigger with an error instead of letting OkHttp drop the socket.

/** The picked file is larger than [limit] bytes ([size] is -1 when the provider did not report a size). */
class FileTooBig(val name: String, val size: Long, val limit: Long) :
    Exception("$name is too big: files up to ${humanSize(limit)} can be sent from the phone")

/**
 * Reads a picked document (any type): its display name, MIME type and size, refusing anything over [maxBytes].
 * A file up to INLINE_FILE_BYTES is read into base64 now; a bigger one keeps only its uri and is streamed to
 * the bridge in chunks when the message goes out (never loaded whole into memory).
 */
suspend fun loadFile(context: Context, uri: Uri, maxBytes: Long): FileAttachment = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    var name = ""
    var size = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni).orEmpty()
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
        }
    }
    if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
    if (size > maxBytes) throw FileTooBig(name, size, maxBytes)
    val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() && it != "*/*" }
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"
    // The reported size can be missing or wrong, so the read itself stops past the inline limit too.
    if (size <= INLINE_FILE_BYTES) {
        val stream = resolver.openInputStream(uri) ?: error("Could not open $name")
        val bytes = stream.use { readCapped(it, INLINE_FILE_BYTES) }
        if (bytes != null) {
            return@withContext FileAttachment(name = name, mimeType = mimeType, data = Base64.encodeToString(bytes, Base64.NO_WRAP), size = bytes.size.toLong())
        }
    }
    // Big (or of unknown size and more than the inline limit): count it without keeping the bytes. Keep read access
    // past this screen, so a message queued while offline can still upload it (given back after the send).
    runCatchingCancellable { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    val total = if (size > INLINE_FILE_BYTES) size else {
        val stream = resolver.openInputStream(uri) ?: error("Could not open $name")
        stream.use { countCapped(it, maxBytes) } ?: throw FileTooBig(name, -1, maxBytes)
    }
    FileAttachment(name = name, mimeType = mimeType, data = "", size = total, uri = uri.toString())
}

/** How many bytes [input] holds, or null as soon as it passes [max]. */
private fun countCapped(input: InputStream, max: Long): Long? {
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) return total
        total += n
        if (total > max) return null
    }
}

/** All of [input], or null as soon as it passes [max] bytes. */
private fun readCapped(input: InputStream, max: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Material "attach file" (paperclip); material-icons-core does not include it. */
val AttachFileIcon: ImageVector by lazy {
    ImageVector.Builder(name = "AttachFile", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = addPathNodes(
                "M16.5,6v11.5c0,2.21 -1.79,4 -4,4s-4,-1.79 -4,-4V5c0,-1.38 1.12,-2.5 2.5,-2.5s2.5,1.12 2.5,2.5v10.5" +
                    "c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V6H10v9.5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V5" +
                    "c0,-2.21 -1.79,-4 -4,-4S7,2.79 7,5v12.5c0,3.04 2.46,5.5 5.5,5.5s5.5,-2.46 5.5,-5.5V6h-1.5z",
            ),
            fill = SolidColor(Color.Black),
        )
        .build()
}

/** A file attached to a message: paperclip, name and size; with [onRemove] it gets the same ✕ as a photo chip. */
@Composable
fun FileChip(name: String, size: Long?, onRemove: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Row(
        modifier.widthIn(max = 280.dp).background(SurfaceHigh, RoundedCornerShape(8.dp))
            .padding(start = 8.dp, end = if (onRemove != null) 6.dp else 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AttachFileIcon, null, Modifier.size(16.dp), tint = Gray)
        Spacer(Modifier.width(6.dp))
        Text(name, color = OffWhite, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (size != null) Text("  \u00b7  ${humanSize(size)}", color = Gray, fontSize = 12.sp, maxLines = 1)
        if (onRemove != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                "\u2715", color = OffWhite, fontSize = 11.sp,
                modifier = Modifier.background(Black.copy(alpha = 0.7f), CircleShape)
                    .clickable(onClick = onRemove).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}
