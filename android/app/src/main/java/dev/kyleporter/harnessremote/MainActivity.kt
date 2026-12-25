package dev.kyleporter.harnessremote

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.service.EXTRA_SESSION
import dev.kyleporter.harnessremote.ui.BionicScreen
import dev.kyleporter.harnessremote.ui.EXTRA_OPEN_FILE_NAME
import dev.kyleporter.harnessremote.ui.EXTRA_OPEN_FILE_URI
import dev.kyleporter.harnessremote.ui.HarnessTheme
import dev.kyleporter.harnessremote.ui.LocalFile
import dev.kyleporter.harnessremote.ui.LocalFileViewerDialog
import dev.kyleporter.harnessremote.ui.NewSessionScreen
import dev.kyleporter.harnessremote.ui.ServersScreen
import dev.kyleporter.harnessremote.ui.SessionScreen
import dev.kyleporter.harnessremote.ui.SessionsScreen

class MainActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // A saved text file opened from its download notification, shown over whatever screen is up.
    private var openFile by mutableStateOf<LocalFile?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hub = hub
        if (savedInstanceState == null && hub.route.value == Route.Servers) hub.resume()
        savedInstanceState?.getString(EXTRA_OPEN_FILE_URI)?.let { u ->
            openFile = LocalFile(Uri.parse(u), savedInstanceState.getString(EXTRA_OPEN_FILE_NAME).orEmpty())
        }
        // After a rotation the launch intent comes back unchanged: its open-file extra was already handled.
        handleIntent(intent, openFiles = savedInstanceState == null)
        if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        setContent {
            HarnessTheme {
                val route by hub.route.collectAsState()
                val client by hub.client.collectAsState()
                val c = client
                BackHandler(enabled = route != Route.Servers) {
                    hub.route.value = when (route) {
                        is Route.Session, Route.NewSession, Route.Bionic -> Route.Sessions
                        else -> Route.Servers
                    }
                }
                // A crash on the last run wrote its trace to filesDir; show it here so it can be
                // copied out without adb. Dismissing keeps the file — it shows again until cleared.
                var crashReport by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) {
                    val f = java.io.File(filesDir, "last-crash.txt")
                    if (f.isFile) crashReport = runCatching { f.readText() }.getOrNull()
                }
                when {
                    c == null || route == Route.Servers -> ServersScreen(hub)
                    route == Route.Sessions -> SessionsScreen(hub, c)
                    route == Route.NewSession -> NewSessionScreen(hub, c)
                    route == Route.Bionic -> BionicScreen(hub, c)
                    route is Route.Session -> SessionScreen(hub, c, (route as Route.Session).id)
                }
                openFile?.let { f -> LocalFileViewerDialog(f) { openFile = null } }
                crashReport?.let { trace ->
                    val clipboard = LocalClipboardManager.current
                    AlertDialog(
                        onDismissRequest = { crashReport = null },
                        title = { Text("App crashed last run") },
                        text = {
                            Column {
                                Text("Copy this trace and send it over — it pinpoints what broke. It stays until you hit Clear.", fontSize = 13.sp)
                                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
                                    SelectionContainer { Text(trace, fontSize = 11.sp) }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(trace)) }) { Text("Copy") } },
                        dismissButton = { TextButton(onClick = { runCatching { java.io.File(filesDir, "last-crash.txt").delete() }; crashReport = null }) { Text("Clear") } },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        openFile?.let { outState.putString(EXTRA_OPEN_FILE_URI, it.uri.toString()); outState.putString(EXTRA_OPEN_FILE_NAME, it.name) }
    }

    private fun handleIntent(intent: Intent?, openFiles: Boolean = true) {
        // Only a saved download (MediaStore, or this app's FileProvider on Android 8/9): this activity is exported,
        // so another app must not get it to show e.g. file:// paths into the app's private storage. A relaunch from
        // Recents replays the notification's intent: not a new request.
        val fromHistory = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val file = intent?.getStringExtra(EXTRA_OPEN_FILE_URI)?.let { Uri.parse(it) }
            ?.takeIf { it.scheme == "content" && (it.authority == "media" || it.authority == "$packageName.files") }
        if (openFiles && !fromHistory && file != null) openFile = LocalFile(file, intent.getStringExtra(EXTRA_OPEN_FILE_NAME) ?: "file")
        val id = intent?.getStringExtra(EXTRA_SESSION) ?: return
        if (hub.client.value != null) hub.route.value = Route.Session(id)
    }
}
