package dev.kyleporter.harnessremote.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.DOWNLOAD_MAX_BYTES
import dev.kyleporter.harnessremote.net.DownloadManager
import dev.kyleporter.harnessremote.net.DownloadPhase
import dev.kyleporter.harnessremote.net.DownloadState
import dev.kyleporter.harnessremote.net.FileEntry
import dev.kyleporter.harnessremote.net.downloadProgressText
import dev.kyleporter.harnessremote.net.humanSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// A LAN round trip for the file list takes a few ms; the refresh spinner stays up at least this long so a refresh
// is visibly a refresh even when the list comes back unchanged.
private const val MIN_REFRESH_SPIN_MS = 450L

// Material icons that are only in material-icons-extended (not a dependency here), drawn from their paths.
private fun pathIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
        .build()

private val AndroidIcon by lazy {
    pathIcon(
        "Android",
        "M17.6,9.48l1.84,-3.18c0.16,-0.31 0.04,-0.69 -0.26,-0.85c-0.29,-0.15 -0.65,-0.06 -0.83,0.22l-1.88,3.24" +
            "c-2.86,-1.21 -6.08,-1.21 -8.94,0L5.65,5.67c-0.19,-0.29 -0.58,-0.38 -0.87,-0.2C4.5,5.65 4.41,6.01 4.56,6.3L6.4,9.48" +
            "C3.3,11.25 1.28,14.44 1,18h22C22.72,14.44 20.7,11.25 17.6,9.48z" +
            "M7,15.25c-0.69,0 -1.25,-0.56 -1.25,-1.25c0,-0.69 0.56,-1.25 1.25,-1.25S8.25,13.31 8.25,14C8.25,14.69 7.69,15.25 7,15.25z" +
            "M17,15.25c-0.69,0 -1.25,-0.56 -1.25,-1.25c0,-0.69 0.56,-1.25 1.25,-1.25s1.25,0.56 1.25,1.25C18.25,14.69 17.69,15.25 17,15.25z",
    )
}

private val DescriptionIcon by lazy {
    pathIcon(
        "Description",
        "M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6z" +
            "M16,18H8v-2h8v2zM16,14H8v-2h8v2zM13,9V3.5L18.5,9H13z",
    )
}

private val CodeIcon by lazy {
    pathIcon("Code", "M9.4,16.6L4.8,12l4.6,-4.6L8,6l-6,6 6,6 1.4,-1.4zM14.6,16.6l4.6,-4.6 -4.6,-4.6L16,6l6,6 -6,6 -1.4,-1.4z")
}

private val DriveFileIcon by lazy {
    pathIcon("InsertDriveFile", "M6,2c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6H6zM13,9V3.5L18.5,9H13z")
}

private val CODE_EXTS = setOf(
    "kt", "kts", "java", "js", "mjs", "cjs", "ts", "tsx", "jsx", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cc", "cs",
    "swift", "sh", "bat", "cmd", "ps1", "json", "xml", "html", "htm", "css", "scss", "yml", "yaml", "toml", "gradle", "sql", "lua", "php",
)

private fun iconFor(name: String): ImageVector = when (fileExtension(name)) {
    "apk" -> AndroidIcon
    "png", "jpg", "jpeg", "webp", "gif" -> PhotoIcon
    "md", "markdown", "txt" -> DescriptionIcon
    in CODE_EXTS -> CodeIcon
    else -> DriveFileIcon
}

/**
 * The chat's side panel, sliding in from the right over the chat: the files in the chat's folder (a Bionic chat:
 * its project workspace) to download to the phone, and Delete chat at the bottom. It stays composed while hidden,
 * so the list survives closing and reopening it. Downloads run in [DownloadManager], not here, so they keep going
 * after the chat is left; the rows only show its state. Snackbars show on [snackbar] (the chat's; its own host is
 * drawn here while the panel is open, above the scrim).
 */
@Composable
fun ChatSidePanel(
    visible: Boolean,
    client: BridgeClient,
    sessionId: String,
    createdAt: Long,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { DownloadManager.restoreSaved(context) }
    val scope = rememberCoroutineScope()
    // The permission gate can fire after this panel leaves composition; launching on the
    // rememberCoroutineScope then throws "The coroutine scope left the composition".
    // lifecycleScope outlives composition (it dies with the Activity).
    val lifeScope = LocalLifecycleOwner.current.lifecycleScope
    var root by remember(sessionId) { mutableStateOf("") }
    var files by remember(sessionId) { mutableStateOf<List<FileEntry>>(emptyList()) }
    var loading by remember(sessionId) { mutableStateOf(false) }
    var loadError by remember(sessionId) { mutableStateOf<String?>(null) }
    var refresh by remember(sessionId) { mutableIntStateOf(0) }
    var loadedAt by remember(sessionId) { mutableStateOf(0L) } // wall clock of the last successful listing
    var viewLocal by remember { mutableStateOf<LocalFile?>(null) } // a saved text file open in the viewer
    var query by remember(sessionId) { mutableStateOf("") } // artifacts search: filters by file name or path
    val shownFiles = remember(files, query) {
        val q = query.trim()
        if (q.isEmpty()) files else files.filter { it.name.contains(q, ignoreCase = true) || it.path.contains(q, ignoreCase = true) }
    }
    val downloads by DownloadManager.states.collectAsState()
    val storageGate = rememberStorageGate { lifeScope.launch { snackbar.showSnackbar("Storage permission is needed to save to Downloads") } }
    val slide = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            shown = true
            slide.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
        } else if (shown) {
            slide.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            shown = false
        }
    }
    // Fetch on every open and on refresh.
    LaunchedEffect(visible, refresh, sessionId) {
        if (!visible) return@LaunchedEffect
        loading = true
        loadError = null
        val began = SystemClock.elapsedRealtime()
        suspend fun holdSpinner() = delay((MIN_REFRESH_SPIN_MS - (SystemClock.elapsedRealtime() - began)).coerceAtLeast(0))
        try {
            val r = client.sessionFiles(sessionId)
            root = r.root
            files = r.files
            loadedAt = System.currentTimeMillis()
            holdSpinner()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Could not list the files"
            holdSpinner()
        } finally {
            loading = false
        }
    }

    // A saved copy whose computer file has been replaced since (newer mtime or different size): the row
    // should download again, not reopen the old copy. Unknown mtime/size (pre-1.6.8 saves) counts as current.
    fun isStale(f: FileEntry, st: DownloadState?): Boolean =
        st?.phase == DownloadPhase.Done && ((st.sourceMtime > 0 && f.mtime > st.sourceMtime) || (st.sourceSize >= 0 && f.size != st.sourceSize))
    fun startDownload(f: FileEntry) {
        if (f.over) {
            scope.launch { snackbar.showSnackbar("${humanSize(f.size)} is over the ${humanSize(DOWNLOAD_MAX_BYTES)} download cap; open it on the PC") }
            return
        }
        // Android 8 and 9 need the storage permission to write to Downloads; on 10+ this runs at once.
        storageGate { DownloadManager.start(context, client, f.name, f.path, f.mtime, f.size) }
    }

    // Row taps: not downloaded (or failed) starts it, downloading or saving cancels it, paused resumes it, saved opens it.
    fun onRowTap(f: FileEntry) {
        val st = downloads[f.path]
        when {
            st?.phase == DownloadPhase.Downloading || st?.phase == DownloadPhase.Saving -> DownloadManager.cancel(context, f.path)
            st?.phase == DownloadPhase.Paused -> DownloadManager.resume(context, f.path)
            st?.phase == DownloadPhase.Done && !isStale(f, st) -> {
                val uri = st.savedUri
                if (uri == null || !savedUriStillExists(context, uri)) {
                    // The saved copy was deleted from Downloads: drop the stale Done state and fetch it again.
                    DownloadManager.forget(context, f.path)
                    scope.launch { snackbar.showSnackbar("${f.name} was deleted from Downloads; downloading again") }
                    startDownload(f)
                } else if (!openSavedFile(context, uri, f.name) { viewLocal = it }) {
                    scope.launch { snackbar.showSnackbar(noAppMessage(f.name)) }
                }
            }
            else -> startDownload(f)
        }
    }

    if (!shown && !visible) return
    BackHandler(enabled = visible) { onClose() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidth = maxWidth * 0.72f
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = slide.value }
                .background(Color.Black.copy(alpha = 0.55f))
                .pointerInput(Unit) { detectTapGestures { onClose() } },
        )
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(panelWidth)
                .graphicsLayer { translationX = size.width * (1f - slide.value) }
                .background(Surface)
                .pointerInput(Unit) { detectTapGestures { } } // taps on the panel must not reach the scrim
                .statusBarsPadding().navigationBarsPadding().imePadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Chat options", color = OffWhite, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Gray) }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(SurfaceHigh))
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Artifacts", color = OffWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                IconButton(onClick = { refresh++ }, enabled = !loading, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Refresh, "Refresh files", tint = Gray, modifier = Modifier.size(20.dp))
                }
            }
            val focusManager = LocalFocusManager.current
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search files…", color = Gray, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, "Search files", tint = Gray, modifier = Modifier.size(20.dp)) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, "Clear search", tint = Gray) } }
                } else null,
                singleLine = true,
                maxLines = 1,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Red, unfocusedBorderColor = SurfaceHigh,
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (root.isNotEmpty()) {
                Text(
                    root, color = Gray, fontSize = 11.sp, fontFamily = Mono, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            if (loadedAt > 0) {
                val at = remember(loadedAt) { SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(loadedAt)) }
                Text(
                    if (loading) "Refreshing\u2026"
                    else if (query.isNotBlank()) "${shownFiles.size} of ${files.size} file${if (files.size == 1) "" else "s"}  \u00b7  updated $at"
                    else "${files.size} file${if (files.size == 1) "" else "s"}  \u00b7  updated $at",
                    color = Gray, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    loading && files.isEmpty() -> Text("Listing files\u2026", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                    loadError != null -> Text(loadError.orEmpty(), color = Red, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                    files.isEmpty() -> Text("No files yet in this folder.", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                    shownFiles.isEmpty() -> Text("No files match \"${query.trim()}\".", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(shownFiles, key = { it.path }) { f ->
                            val st = downloads[f.path]
                            val stale = isStale(f, st)
                            // A replaced file shows as new again (and downloads fresh on tap); otherwise a saved file is just Saved.
                            ArtifactRow(f, isNew = stale || (createdAt > 0 && f.mtime >= createdAt && st == null), state = if (stale) null else st) { onRowTap(f) }
                        }
                    }
                }
                if (loading) {
                    CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(8.dp).size(18.dp), color = Red, strokeWidth = 2.dp)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(SurfaceHigh))
            TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Text("Delete chat", color = Red, fontSize = 15.sp)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 56.dp))
    }
    viewLocal?.let { f -> LocalFileViewerDialog(f) { viewLocal = null } }
}

@Composable
private fun ArtifactRow(f: FileEntry, isNew: Boolean, state: DownloadState?, onClick: () -> Unit) {
    val busy = state?.active == true
    val saved = state?.phase == DownloadPhase.Done
    val paused = state?.phase == DownloadPhase.Paused
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            val pct = state?.percent ?: -1
            if (busy && state?.phase == DownloadPhase.Downloading && pct >= 0) {
                CircularProgressIndicator(
                    progress = { pct / 100f }, modifier = Modifier.size(20.dp), color = Red, strokeWidth = 2.dp, trackColor = SurfaceHigh,
                )
            } else if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Red, strokeWidth = 2.dp)
            else if (paused) {
                CircularProgressIndicator(
                    progress = { pct.coerceAtLeast(0) / 100f }, modifier = Modifier.size(20.dp), color = Gray, strokeWidth = 2.dp, trackColor = SurfaceHigh,
                )
            }
            else Icon(iconFor(f.name), null, tint = if (f.over) Gray.copy(alpha = 0.5f) else Gray, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    f.name, color = if (f.over) Gray else OffWhite, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isNew && !saved) { // a saved file is not "new" any more
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "new", color = OffWhite, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(Red, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
                if (saved) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Saved", color = Black, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(Green, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            when (state?.phase) {
                DownloadPhase.Downloading -> Text(
                    (if (state.percent >= 0) "${state.percent}%  \u00b7  " else "") + downloadProgressText(state.received, state.total),
                    color = Gray, fontSize = 11.sp, maxLines = 1,
                )
                DownloadPhase.Saving -> Text("Saving...", color = Gray, fontSize = 11.sp, maxLines = 1)
                DownloadPhase.Paused -> Text(
                    "Paused  \u00b7  " + downloadProgressText(state.received, state.total) + "  \u00b7  tap to resume",
                    color = Gray, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                DownloadPhase.Failed -> Text(
                    (state.error ?: "Download failed") + "  \u00b7  tap to retry", color = Red, fontSize = 11.sp, maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    if (f.rel != f.name) {
                        Text(f.rel, color = Gray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Text("  \u00b7  ", color = Gray, fontSize = 11.sp)
                    }
                    Text(humanSize(f.size) + if (f.over) " \u00b7 over ${humanSize(DOWNLOAD_MAX_BYTES)}" else "", color = Gray, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}
