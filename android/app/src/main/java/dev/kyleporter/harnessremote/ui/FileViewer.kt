package dev.kyleporter.harnessremote.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.baseName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/** Files the in-app viewer shows as text; .md and .markdown render as Markdown. */
val VIEWABLE_TEXT_EXTS = setOf("md", "markdown", "txt", "json", "csv")

private val schemeRe = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val driveRe = Regex("^[A-Za-z]:[\\\\/]")
private val extRe = Regex("\\.[A-Za-z0-9]{1,10}$")

/** Opens an http(s) link in the phone's browser; false when no app can. */
fun openInBrowser(context: android.content.Context, url: String): Boolean =
    runCatchingCancellable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

/**
 * The computer path a chat link points at, or null when it is not a local file link. Takes absolute Windows or
 * POSIX paths, file: URLs, and paths relative to the chat's folder [cwd]. A link "looks like a path" when it holds
 * a slash or backslash or ends in a file extension; other schemes (mailto:, tel:, #anchors) are not paths.
 */
fun localPathOf(link: String, cwd: String?): String? {
    var p = link.trim().removeSurrounding("<", ">").trim()
    // [text](path "title"): drop the quoted title (a bare " (" can be part of a Windows folder name)
    Regex("^(.*?)\\s+([\"'])[^\"']*\\2$").find(p)?.let { p = it.groupValues[1] }
    if (p.isEmpty() || p.startsWith("#")) return null
    if (p.startsWith("file:", ignoreCase = true)) {
        p = Uri.parse(p).path ?: return null
        if (Regex("^/[A-Za-z]:[\\\\/]").containsMatchIn(p)) p = p.substring(1) // file:///C:/x -> C:/x
    } else if (schemeRe.containsMatchIn(p) && !driveRe.containsMatchIn(p)) {
        return null
    }
    if (!('\\' in p || '/' in p || extRe.containsMatchIn(p))) return null
    val absolute = driveRe.containsMatchIn(p) || p.startsWith("/") || p.startsWith("\\\\") || p.startsWith("~")
    if (absolute || cwd.isNullOrBlank()) return p
    val sep = if ('\\' in cwd) '\\' else '/'
    return cwd.trimEnd('\\', '/') + sep + p.removePrefix("./").removePrefix(".\\").replace(if (sep == '\\') '/' else '\\', sep)
}

/**
 * A text file from the computer, full screen (styled like the photo viewer): Markdown renders as Markdown, other
 * text as monospace. Fetched over GET /file (up to 2 MB shown); "Save to phone" downloads the whole file into
 * Downloads. Closes on back or the close button.
 */
@Composable
fun FileViewerDialog(client: BridgeClient, path: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The storage gate invokes its action from the permission-result callback, which can land
    // after this dialog is gone; launching on the composition scope there threw "The coroutine
    // scope left the composition". lifecycleScope outlives composition.
    val lifeScope = LocalLifecycleOwner.current.lifecycleScope
    val snackbar = remember { SnackbarHostState() }
    val name = remember(path) { baseName(path).ifBlank { path } }
    var attempt by remember(path) { mutableIntStateOf(0) }
    var text by remember(path) { mutableStateOf<String?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    var saving by remember(path) { mutableStateOf(false) }
    val storageGate = rememberStorageGate { lifeScope.launch { snackbar.showSnackbar("Storage permission is needed to save to Downloads") } }

    LaunchedEffect(path, attempt) {
        text = null
        error = null
        try {
            text = client.fetchText(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load the file"
        }
    }

    fun save() = storageGate {
        saving = true
        lifeScope.launch {
            val tmp = File(context.cacheDir, "artifacts/${name.replace('/', '_').replace('\\', '_')}")
            try {
                client.downloadFile(path, tmp)
                saveToDownloads(context, name, tmp, mimeForName(name))
                snackbar.showSnackbar("Saved to Downloads: $name")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbar.showSnackbar("Could not save $name: ${e.message ?: "download failed"}")
            } finally {
                tmp.delete()
                saving = false
            }
        }
    }

    TextFileDialog(
        name = name, subtitle = path, text = text, error = error, onRetry = { attempt++ },
        actionLabel = if (saving) "Saving\u2026" else "Save to phone", actionBusy = saving, onAction = { save() },
        snackbar = snackbar, onDismiss = onDismiss,
    )
}

/**
 * A text file already saved on the phone (a Downloads content Uri), in the same full-screen viewer, read through
 * the ContentResolver (up to 2 MB shown) instead of fetched from the computer. Opened by tapping a saved file in
 * the chat panel or the download notification; Share hands the file to another app.
 */
@Composable
fun LocalFileViewerDialog(file: LocalFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var attempt by remember(file) { mutableIntStateOf(0) }
    var text by remember(file) { mutableStateOf<String?>(null) }
    var error by remember(file) { mutableStateOf<String?>(null) }

    LaunchedEffect(file, attempt) {
        text = null
        error = null
        try {
            text = readLocalText(context, file.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not open the file"
        }
    }

    TextFileDialog(
        name = file.name, subtitle = "Saved in Downloads", text = text, error = error, onRetry = { attempt++ },
        actionLabel = "Share", actionBusy = false,
        onAction = { if (!shareSavedFile(context, file)) scope.launch { snackbar.showSnackbar("No app on the phone can take it") } },
        snackbar = snackbar, onDismiss = onDismiss,
    )
}

/** The full-screen text viewer both dialogs share: title bar, Markdown or monospace body, one action button. */
@Composable
private fun TextFileDialog(
    name: String,
    subtitle: String,
    text: String?,
    error: String?,
    onRetry: () -> Unit,
    actionLabel: String,
    actionBusy: Boolean,
    onAction: () -> Unit,
    snackbar: SnackbarHostState,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val markdown = fileExtension(name) in setOf("md", "markdown")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.97f))) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, color = OffWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, color = Gray, fontSize = 11.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.background(Black.copy(alpha = 0.6f), CircleShape)) {
                        Icon(Icons.Filled.Close, "Close", tint = OffWhite)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val t = text
                    when {
                        error != null -> Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(error.orEmpty(), color = Red, fontSize = 14.sp)
                            TextButton(onClick = onRetry) { Text("Retry") }
                        }
                        t == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Red)
                        else -> SelectionContainer {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                                if (markdown) {
                                    MarkdownText(t, onLink = { url ->
                                        if (url.startsWith("http://", true) || url.startsWith("https://", true)) openInBrowser(context, url)
                                    })
                                } else {
                                    Text(t, color = OffWhite, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp)
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = onAction,
                    enabled = !actionBusy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = OffWhite),
                ) {
                    if (actionBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = OffWhite, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(actionLabel)
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 64.dp))
        }
    }
}
