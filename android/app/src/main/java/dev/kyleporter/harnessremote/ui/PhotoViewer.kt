package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Material "photo" (picture); material-icons-core does not include it. */
val PhotoIcon: ImageVector by lazy {
    ImageVector.Builder(name = "Photo", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = addPathNodes(
                "M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2z" +
                    "M8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z",
            ),
            fill = SolidColor(Color.Black),
        )
        .build()
}

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 4f

/** One photo of a chat message in the pager: [base64] is a JPEG/PNG in base64 (a full-res photo before sending, or a chat thumbnail); [photo] is its bridge name when sent. */
data class ZoomItem(val base64: String, val photo: String?)

/** Full-screen single photo preview with pinch-to-zoom (1x to 4x) and pan. Closes on back, the close button, or a tap while not zoomed in. Double tap toggles zoom. */
@Composable
fun ZoomableImageDialog(base64: String, loadFull: (suspend () -> File)? = null, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ZoomSurface(base64, loadFull, onDismiss, swipeEnabled = false, onSwipe = {}, counter = null)
    }
}

/**
 * Full-screen pager for a message's photos: swipe horizontally (while not zoomed) between them, or tap the
 * counter-free close button / back to leave. [start] is the photo that was tapped. Each page keeps its own
 * pinch-zoom; swiping resets it so the next photo opens at 1x.
 */
@Composable
fun PhotoPagerDialog(items: List<ZoomItem>, start: Int, onDismiss: () -> Unit, fullLoader: (suspend (ZoomItem) -> File)? = null) {
    if (items.isEmpty()) return
    var page by remember(items.size) { mutableIntStateOf(start.coerceIn(0, items.size - 1)) }
    val item = items[page]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ZoomSurface(
            item.base64, fullLoader?.let { l -> suspend { l(item) } }, onDismiss,
            swipeEnabled = items.size > 1,
            onSwipe = { step -> page = (page + step).coerceIn(0, items.size - 1) },
            counter = if (items.size > 1) "${page + 1} / ${items.size}" else null,
        )
    }
}

/** The zoomable surface itself: pinch-zoom, pan, double-tap zoom, tap-to-close, optional horizontal page swipe and "n / N" counter. */
@Composable
private fun ZoomSurface(base64: String, loadFull: (suspend () -> File)?, onDismiss: () -> Unit, swipeEnabled: Boolean, onSwipe: (Int) -> Unit, counter: String?) {
    val thumb = remember(base64) { decodeThumb(base64) }
    var full by remember(base64) { mutableStateOf<ImageBitmap?>(null) }
    var note by remember(base64) { mutableStateOf<String?>(null) }
    if (loadFull != null) {
        LaunchedEffect(base64) {
            note = "Loading full photo\u2026"
            note = try {
                val file = loadFull()
                val decoded = withContext(Dispatchers.IO) { decodePhotoFile(file) }
                full = decoded
                if (decoded == null) "Showing the small preview: the full photo could not be read" else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Showing the small preview: ${e.message ?: "the full photo could not be loaded"}"
            }
        }
    }
    // Release the full-size bitmap (up to 64 MB) as soon as the viewer closes rather than holding it in state.
    DisposableEffect(base64) { onDispose { full = null } }
    val bmp = full ?: thumb
    var scale by remember(base64) { mutableFloatStateOf(1f) }
    var offset by remember(base64) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    // How far the zoomed image may move before its edge leaves the screen edge.
    fun clampOffset(o: Offset, s: Float): Offset {
        if (bmp == null || box.width == 0 || box.height == 0) return Offset.Zero
        val fit = min(box.width.toFloat() / bmp.width, box.height.toFloat() / bmp.height)
        val maxX = max(0f, (bmp.width * fit * s - box.width) / 2f)
        val maxY = max(0f, (bmp.height * fit * s - box.height) / 2f)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.95f))
            .onSizeChanged { box = it }
            .then(if (swipeEnabled) Modifier.swipePager(onSwipe = onSwipe, canSwipe = { scale <= MIN_ZOOM }) else Modifier)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        if (scale > MIN_ZOOM) {
                            scale = MIN_ZOOM
                            offset = Offset.Zero
                        } else {
                            val s = 2.5f
                            val q = tap - Offset(box.width / 2f, box.height / 2f)
                            offset = clampOffset(q - q * s, s)
                            scale = s
                        }
                    },
                    onTap = { if (scale <= MIN_ZOOM) onDismiss() },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val s = (scale * zoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    // Keep the point under the fingers in place while zooming, then add the pan.
                    val q = centroid - Offset(box.width / 2f, box.height / 2f)
                    val next = q - (q - offset) * (s / scale) + pan
                    offset = clampOffset(next, s)
                    scale = s
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bmp,
                "Photo",
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
                contentScale = ContentScale.Fit,
            )
        } else {
            Text("Could not show this photo", color = Gray)
        }
        note?.let {
            Text(
                it,
                color = OffWhite,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                    .background(Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        counter?.let {
            Text(
                it, color = OffWhite, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                    .background(Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).background(Black.copy(alpha = 0.6f), CircleShape),
        ) { Icon(Icons.Filled.Close, "Close", tint = OffWhite) }
    }
}

/**
 * Single-finger horizontal swipes page the photo pager: only while the page is at 1x (zoomed means pan), and
 * only for a clearly horizontal drag. The gesture observes without consuming, so pinch-zoom and tap-to-close
 * keep working underneath; a second finger cancels paging (that is a pinch).
 */
private fun Modifier.swipePager(onSwipe: (Int) -> Unit, canSwipe: () -> Boolean): Modifier = pointerInput(Unit) {
    val slop = with(density) { 40.dp.toPx() }
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        if (!canSwipe()) return@awaitEachGesture
        var multi = false
        var startX = 0f
        var startY = 0f
        var lastX = 0f
        var lastY = 0f
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = ev.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) { multi = true; break }
            val p = pressed[0].position
            if (startX == 0f && lastX == 0f) { startX = p.x; startY = p.y }
            lastX = p.x; lastY = p.y
        }
        if (!multi) {
            val dx = lastX - startX
            val dy = lastY - startY
            if (kotlin.math.abs(dx) >= slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) onSwipe(if (dx > 0) -1 else 1)
        }
    }
}
