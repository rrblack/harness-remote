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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
                when {
                    c == null || route == Route.Servers -> ServersScreen(hub)
                    route == Route.Sessions -> SessionsScreen(hub, c)
                    route == Route.NewSession -> NewSessionScreen(hub, c)
                    route == Route.Bionic -> BionicScreen(hub, c)
                    route is Route.Session -> SessionScreen(hub, c, (route as Route.Session).id)
                }
                openFile?.let { f -> LocalFileViewerDialog(f) { openFile = null } }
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
