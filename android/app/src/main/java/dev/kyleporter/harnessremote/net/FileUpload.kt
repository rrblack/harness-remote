package dev.kyleporter.harnessremote.net

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Files up to this size ride inside the send message as base64 (the old path). Anything bigger is streamed to the
 * bridge first over POST /upload in [UPLOAD_CHUNK_BYTES] chunks, and the send only names it by upload id.
 */
const val INLINE_FILE_BYTES = 1024L * 1024

/** Bytes per POST /upload request. The bridge accepts up to 4 MiB per chunk. */
const val UPLOAD_CHUNK_BYTES = 1024 * 1024

/** How long the app trusts an upload id: the bridge drops finished uploads that were not sent after 10 minutes. */
const val UPLOAD_REUSE_MS = 8 * 60 * 1000L

/** A file the bridge has stored after a chunked upload; a send refers to it by [id]. */
data class UploadedFile(val id: String, val name: String, val size: Long)

private val OCTET = "application/octet-stream".toMediaType()
private val random = SecureRandom()

/** 16 hex characters, the same for every chunk of one file. */
private fun newUploadId(): String {
    val b = ByteArray(8)
    random.nextBytes(b)
    return b.joinToString("") { "%02x".format(it) }
}

/**
 * Streams [uri] to the bridge in 1 MiB chunks: only one chunk is in memory at a time, so a 250 MB APK costs
 * the same memory as a 2 MB one. [size] is the size the picker reported (-1 if unknown); when known the bridge
 * checks the total against it. [onProgress] gets the bytes sent so far after every chunk. [keepGoing] is asked
 * before every chunk; false stops the upload with [UploadCancelled].
 * Throws [BridgeException] with the bridge's error text when it refuses a chunk.
 */
suspend fun uploadChunked(
    http: OkHttpClient,
    server: Server,
    resolver: ContentResolver,
    uri: Uri,
    name: String,
    mime: String,
    size: Long,
    session: String,
    onProgress: (Long) -> Unit = {},
    keepGoing: () -> Boolean = { true },
): UploadedFile = withContext(Dispatchers.IO) {
    // The shared client never times out a read (the WebSocket needs that); a chunk reply must not hang forever.
    // No silent retries: a chunk resent after a reset could be appended twice.
    val client = http.newBuilder().readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
    val url = server.baseUrl.trimEnd('/') + "/upload"
    val id = newUploadId()
    // Header values must be ASCII; the bridge percent-decodes the name.
    val encodedName = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    val safeMime = mime.takeIf { it.length <= 100 && Regex("^[\\w.+-]+/[\\w.+-]+$").matches(it) } ?: "application/octet-stream"
    val input: InputStream = try {
        resolver.openInputStream(uri) ?: throw BridgeException("Could not open $name")
    } catch (e: BridgeException) {
        throw e
    } catch (e: Exception) {
        throw BridgeException("Could not open $name: ${e.message}")
    }
    PushbackInputStream(input, 1).use { stream ->
        val block = ByteArray(UPLOAD_CHUNK_BYTES)
        var sent = 0L
        var done: UploadedFile? = null
        while (done == null) {
            ensureActive()
            if (!keepGoing()) throw UploadCancelled("Upload of $name cancelled")
            val n = readBlock(stream, block, name)
            // A full block may still be the last one: peek one byte to know before sending.
            val final = n < block.size || peekEof(stream, name)
            val req = Request.Builder().url(url)
                .header("Authorization", "Bearer ${server.token}")
                .header("x-hr-upload", id)
                .header("x-hr-name", encodedName)
                .header("x-hr-mime", safeMime)
                .header("x-hr-session", session)
                .header("x-hr-final", if (final) "1" else "0")
                .apply { if (size >= 0) header("x-hr-size", size.toString()) }
                .post(block.toRequestBody(OCTET, 0, n))
                .build()
            val reply = try {
                client.newCall(req).execute().use { res ->
                    val o = runCatching { JSONObject(res.body?.string().orEmpty()) }.getOrNull()
                    if (res.code == 404 || res.code == 405) {
                        throw BridgeException("This bridge is too old for files this big; restart the bridge on the PC")
                    }
                    if (!res.isSuccessful || o == null || !o.optBoolean("ok")) {
                        throw BridgeException(o?.str("error")?.ifBlank { null } ?: "The bridge refused $name (HTTP ${res.code})")
                    }
                    o
                }
            } catch (e: IOException) {
                throw UploadNetworkError("Could not upload $name: ${e.message ?: e.javaClass.simpleName}")
            }
            sent += n
            onProgress(sent)
            if (final) {
                val f = reply.optJSONObject("file") ?: throw BridgeException("The bridge did not confirm $name")
                done = UploadedFile(f.str("id").ifBlank { id }, f.str("name").ifBlank { name }, f.optLong("size", sent))
            }
        }
        done
    }
}

/** The network under the upload failed (as opposed to the bridge refusing it). */
class UploadNetworkError(message: String) : BridgeException(message)

/** The message was cancelled while its files were uploading. */
class UploadCancelled(message: String) : BridgeException(message)

/** Fills [block] as far as the stream allows; fewer bytes only at the end of the file. */
private fun readBlock(stream: InputStream, block: ByteArray, name: String): Int {
    var off = 0
    try {
        while (off < block.size) {
            val n = stream.read(block, off, block.size - off)
            if (n < 0) break
            off += n
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw BridgeException("Could not read $name: ${e.message}")
    }
    return off
}

private fun peekEof(stream: PushbackInputStream, name: String): Boolean = try {
    val b = stream.read()
    if (b >= 0) stream.unread(b)
    b < 0
} catch (e: Exception) {
    throw BridgeException("Could not read $name: ${e.message}")
}
