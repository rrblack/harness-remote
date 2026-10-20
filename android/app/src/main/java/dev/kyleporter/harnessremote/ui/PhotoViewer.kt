package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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

/**
 * Full-screen photo preview with pinch-to-zoom (1x to 4x) and pan. [base64] is a JPEG/PNG in base64
 * (a full-res photo before sending, or a chat thumbnail). Closes on back, the close button, or a tap
 * while not zoomed in. Double tap toggles zoom.
 *
 * With [loadFull] (a sent photo: [base64] is then its 200 px thumb), the thumb shows at once while the
 * full-resolution file is fetched and decoded off the main thread; it then replaces the thumb in place (same
 * aspect ratio, so the current zoom and pan carry over). If that fails the thumb stays, with a note. The full
 * bitmap is decoded only here, once per opening, and is dropped when the dialog closes.
 */
@Composable
fun ZoomableImageDialog(base64: String, loadFull: (suspend () -> File)? = null, onDismiss: () -> Unit) {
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
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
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
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).background(Black.copy(alpha = 0.6f), CircleShape),
            ) { Icon(Icons.Filled.Close, "Close", tint = OffWhite) }
        }
    }
}
