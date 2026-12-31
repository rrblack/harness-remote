package dev.kyleporter.harnessremote.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

// Photos go out at original quality (Kyle zooms in on them):
//  - A JPEG, PNG or WebP that fits PHOTO_MAX_BYTES (and MAX_EDGE_PX / MAX_DECODE_PIXELS) is sent as the picked
//    file's own bytes, untouched: no decode, no re-encode. Exception: on Android 9+ a JPEG whose EXIF says
//    "rotate" is re-encoded, because its pixels are stored sideways and would show sideways anywhere EXIF is
//    ignored; ImageDecoder applies the rotation. (Android 8 cannot apply it, so there the original goes as is.)
//  - Anything else (HEIC, GIF, a rotated JPEG, a photo over a cap) is decoded at full resolution and encoded as
//    JPEG q95. If that is over the cap, the quality steps down to q80 at full resolution first; only then does the
//    picture get smaller.
// Only the 200 px thumb (preview strip and chat bubble) is made small on purpose.

/** Photos per message (raised from 4 to 10 at Kyle's request; keep in step with MAX_IMAGES in harness-bridge.mjs). */
const val MAX_PHOTOS = 10

/**
 * Per-photo cap in raw bytes (about 1.1 MiB with 10 photos). A full message of [MAX_PHOTOS] photos must fit in one
 * WebSocket send: BridgeClient.MAX_SEND_BYTES (15 MiB, under OkHttp's 16 MiB send-queue limit; the bridge itself
 * takes up to 24 MiB per message and has no per-photo cap), leaving 1 MiB for thumbs, text and JSON. Base64 grows
 * data by a third, hence * 3 / 4. It also keeps every photo under the vision APIs' 5 MB per-image limit.
 */
val PHOTO_MAX_BYTES: Int = ((BridgeClient.MAX_SEND_BYTES - 1024 * 1024) / MAX_PHOTOS * 3 / 4).toInt()

/** Longest side sent: some vision APIs reject images over 8000 px. */
private const val MAX_EDGE_PX = 8000

/**
 * Most pixels sent or decoded (16 MP, 64 MB as a bitmap). Bigger photos could not fit the byte cap at full size
 * anyway, and it keeps the full-screen preview under Android's 100 MB bitmap drawing limit.
 */
private const val MAX_DECODE_PIXELS = 16_000_000L

private const val THUMB_EDGE = 200

/** Qualities tried at full resolution, best first. */
private val FULL_SIZE_QUALITIES = intArrayOf(95, 92, 88, 84, 80)

/** Quality used once the picture has to get smaller. */
private const val SHRUNK_QUALITY = 85

/** Types the bridge accepts as images; these can go out as the original bytes. */
private val ORIGINAL_TYPES = setOf("image/jpeg", "image/png", "image/webp")

suspend fun loadPhoto(context: Context, uri: Uri): Photo = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val type = resolver.getType(uri)?.lowercase()?.let { if (it == "image/jpg") "image/jpeg" else it }
    val original = if (type != null && ORIGINAL_TYPES.contains(type)) readUpTo(resolver, uri, PHOTO_MAX_BYTES) else null
    val rotated = original != null && type == "image/jpeg" && Build.VERSION.SDK_INT >= 28 && isRotated(original)
    if (original != null && type != null && !rotated && withinPixelLimits(original)) {
        val thumb = scaled(decode(context, uri, 4L * THUMB_EDGE * THUMB_EDGE), THUMB_EDGE)
        return@withContext Photo(data = base64(original), mimeType = type, thumb = base64(compress(opaque(thumb), 70)))
    }
    val full = decode(context, uri, MAX_DECODE_PIXELS)
    val thumb = scaled(full, THUMB_EDGE)
    Photo(data = base64(fitJpeg(full, PHOTO_MAX_BYTES)), mimeType = "image/jpeg", thumb = base64(compress(opaque(thumb), 70)))
}

/** The file's bytes, or null when it is bigger than [max] (stops reading as soon as it passes [max]). */
private fun readUpTo(resolver: ContentResolver, uri: Uri, max: Int): ByteArray? {
    val input = resolver.openInputStream(uri) ?: return null
    return input.use {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
}

/** True when the image's size can be read and is within [MAX_EDGE_PX] and [MAX_DECODE_PIXELS] (reads only the header). */
private fun withinPixelLimits(bytes: ByteArray): Boolean {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    if (o.outWidth <= 0 || o.outHeight <= 0) return false
    return maxOf(o.outWidth, o.outHeight) <= MAX_EDGE_PX && o.outWidth.toLong() * o.outHeight <= MAX_DECODE_PIXELS
}

/** True when a JPEG's EXIF asks viewers to rotate or flip it. */
private fun isRotated(jpeg: ByteArray): Boolean = runCatchingCancellable {
    val o = ExifInterface(ByteArrayInputStream(jpeg)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    o != ExifInterface.ORIENTATION_NORMAL && o != ExifInterface.ORIENTATION_UNDEFINED
}.getOrDefault(false)

/**
 * The photo at full resolution, shrunk only if it has more than [maxPixels] pixels or a side over [MAX_EDGE_PX].
 * On Android 9+ ImageDecoder also applies the EXIF rotation; older versions decode the pixels as stored (as before).
 */
private fun decode(context: Context, uri: Uri, maxPixels: Long): Bitmap =
    if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val f = minOf(1.0, Math.sqrt(maxPixels.toDouble() / (w.toLong() * h)), MAX_EDGE_PX.toDouble() / maxOf(w, h))
            if (f < 1.0) decoder.setTargetSize((w * f).toInt().coerceAtLeast(1), (h * f).toInt().coerceAtLeast(1))
        }
    } else {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > maxPixels ||
            maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE_PX) sample *= 2
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: error("Could not read that image")
    }

/**
 * A JPEG of [source] no bigger than [maxBytes]: full resolution at the best quality that fits (q95 down to q80),
 * and only if none fits, smaller sizes (85% per step) at q85.
 */
private fun fitJpeg(source: Bitmap, maxBytes: Int): ByteArray {
    val full = opaque(source) // flatten transparency once, not on every try
    var bmp = full
    while (true) {
        val qualities = if (bmp === full) FULL_SIZE_QUALITIES else intArrayOf(SHRUNK_QUALITY)
        var bytes = ByteArray(0)
        for (q in qualities) {
            bytes = compress(bmp, q)
            if (bytes.size <= maxBytes) return bytes
        }
        val w = (bmp.width * 0.85f).toInt().coerceAtLeast(1)
        val h = (bmp.height * 0.85f).toInt().coerceAtLeast(1)
        if (w == bmp.width && h == bmp.height) return bytes // cannot shrink any further (never happens for real photos)
        val next = Bitmap.createScaledBitmap(bmp, w, h, true)
        if (bmp !== full) bmp.recycle()
        bmp = next
    }
}

private fun scaled(bitmap: Bitmap, maxEdge: Int): Bitmap {
    val edge = maxOf(bitmap.width, bitmap.height)
    if (edge <= maxEdge) return bitmap
    val f = maxEdge.toFloat() / edge
    return Bitmap.createScaledBitmap(bitmap, (bitmap.width * f).toInt().coerceAtLeast(1), (bitmap.height * f).toInt().coerceAtLeast(1), true)
}

/** [bitmap] with transparent areas put on white (JPEG has no alpha and would turn them black); itself if opaque. */
private fun opaque(bitmap: Bitmap): Bitmap {
    if (!bitmap.hasAlpha()) return bitmap
    return Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
        android.graphics.Canvas(it).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(bitmap, 0f, 0f, null)
        }
    }
}

private fun compress(bitmap: Bitmap, quality: Int): ByteArray {
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
    return out.toByteArray()
}

private fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

/**
 * A sent photo from a file, at full resolution for the zoom viewer. Only a photo over [MAX_DECODE_PIXELS] or
 * [MAX_EDGE_PX] (which the app never sends) is subsampled, so the bitmap stays under Android's drawing limit.
 * Null when the file is not a readable image. Call off the main thread.
 */
fun decodePhotoFile(file: java.io.File): ImageBitmap? = runCatchingCancellable {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatchingCancellable null
    var sample = 1
    while (bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > MAX_DECODE_PIXELS ||
        maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE_PX) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/** First frame of [file] as a downsampled poster for the inline video player. Call off the main thread. */
fun videoPoster(file: java.io.File, maxEdge: Int = 1200): ImageBitmap? = runCatchingCancellable {
    val retriever = android.media.MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.path)
        val frame = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@runCatchingCancellable null
        val scale = maxEdge.toFloat() / maxOf(frame.width, frame.height)
        if (scale >= 1f) frame.asImageBitmap()
        else Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true).asImageBitmap()
    } finally { runCatchingCancellable { retriever.release() } }
}.getOrNull()

/** Width/height of a video file from its metadata only. Null when unreadable. */
fun videoAspectFile(file: java.io.File): Float? = runCatchingCancellable {
    val retriever = android.media.MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.path)
        val w = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull()
        val h = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull()
        if (w != null && h != null && h > 0f) w / h else null
    } finally { runCatchingCancellable { retriever.release() } }
}.getOrNull()

fun decodeThumb(base64: String): ImageBitmap? = runCatchingCancellable {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

/** Decoded chat pictures keyed by URL, so scrolling back up shows them instantly instead of re-decoding. Small on purpose: each entry is a downsampled (~1200 px) bitmap. */
object ImageBitmapCache {
    private const val MAX = 6
    private val map = object : LinkedHashMap<String, ImageBitmap>(MAX + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean = size > MAX
    }
    @Synchronized fun get(url: String): ImageBitmap? = map[url]
    @Synchronized fun put(url: String, bmp: ImageBitmap) { map[url] = bmp }
}

/** Width/height of an image from its header only (no pixel decode), so a placeholder can reserve the right space while it loads. Null when not a readable image. */
fun imageAspect(bytes: ByteArray): Float? = runCatchingCancellable {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else null
}.getOrNull()

fun imageAspectFile(file: java.io.File): Float? = runCatchingCancellable {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, o)
    if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else null
}.getOrNull()

/** Decode near [maxEdge], then finish with a filtering resize. inSampleSize alone drops pixels
 *  (jagged/aliased on PNGs, which model images are); decoding to at most 2x the target and scaling
 *  with a filter keeps the chat preview smooth without decoding full-size. */
internal fun filteredDownsample(w: Int, h: Int, maxEdge: Int, decode: (sample: Int) -> Bitmap?): ImageBitmap? {
    var sample = 1
    while (maxOf(w, h) / sample > maxEdge * 2) sample *= 2
    val bmp = decode(sample) ?: return null
    val scale = maxEdge.toFloat() / maxOf(bmp.width, bmp.height)
    return if (scale >= 1f) bmp.asImageBitmap()
        else Bitmap.createScaledBitmap(
            bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true
        ).asImageBitmap()
}

/** Decodes [bytes] downsampled so no side exceeds [maxEdge] (a 4K model image must not decode full-size in a chat row). Null when not a readable image. */
fun decodeDownsampled(bytes: ByteArray, maxEdge: Int): ImageBitmap? = runCatchingCancellable {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatchingCancellable null
    filteredDownsample(bounds.outWidth, bounds.outHeight, maxEdge) { s ->
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }
}.getOrNull()

/** Like [decodeDownsampled] but reads from a file (a cached picture fetched from the bridge). */
fun decodeDownsampledFile(file: java.io.File, maxEdge: Int): ImageBitmap? = runCatchingCancellable {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatchingCancellable null
    filteredDownsample(bounds.outWidth, bounds.outHeight, maxEdge) { s ->
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })
    }
}.getOrNull()

/** A small JPEG preview of [file] as base64, for opening the full-screen viewer on a picture fetched from the bridge. */
fun thumbBase64Of(file: java.io.File): String? = runCatchingCancellable {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatchingCancellable null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
    val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatchingCancellable null
    val out = ByteArrayOutputStream()
    opaque(bmp).compress(Bitmap.CompressFormat.JPEG, 70, out)
    base64(out.toByteArray())
}.getOrNull()
