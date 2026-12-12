package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.Hub
import dev.kyleporter.harnessremote.Route
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.ConnState
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.baseName
import dev.kyleporter.harnessremote.net.paidLabel
import dev.kyleporter.harnessremote.net.plainText
import dev.kyleporter.harnessremote.net.providerLabel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionsScreen(hub: Hub, client: BridgeClient) {
    val conn by client.conn.collectAsState()
    val hello by client.hello.collectAsState()
    val sessions by client.sessions.collectAsState()
    val scope = rememberCoroutineScope()
    val harnessNames = hello?.harnesses?.associate { it.id to it.name }.orEmpty()
    val harnessById = hello?.harnesses?.associateBy { it.id }.orEmpty()
    val bionic = hello?.harnesses?.any { it.id == "bionic" && it.available } == true
    val snackbar = remember { SnackbarHostState() }
    var menuFor by remember { mutableStateOf<String?>(null) } // session id whose dropdown is open
    var renameTarget by remember { mutableStateOf<SessionSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<SessionSummary?>(null) }
    var approvalTarget by remember { mutableStateOf<SessionSummary?>(null) }

    fun say(text: String) {
        scope.launch { snackbar.showSnackbar(text, withDismissAction = true) }
    }

    // Bionic chats renamed in the desktop app while nothing watched them: ask the bridge to pull the current
    // names from Bionic, so the list is fresh on open. Fire and forget (an older bridge just says no). The bridge
    // reuses a sync from the last minute unless forced (the Refresh button).
    fun syncBionicNames(force: Boolean = false) {
        if (!bionic || conn != ConnState.Connected) return
        scope.launch { runCatching { client.request("bionic-sync-names", timeoutMs = 45_000) { put("force", force) } } }
    }
    LaunchedEffect(conn, bionic) { syncBionicNames() }

    Scaffold(
        containerColor = Black,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { hub.disconnect() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Disconnect") }
                },
                title = {
                    Column {
                        Text(client.server.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ConnLine(conn, hello?.version)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        if (conn == ConnState.Connected) {
                            scope.launch { runCatching { client.request("list") } }
                            syncBionicNames(force = true)
                        } else client.reconnectNow()
                    }) { Icon(Icons.Filled.Refresh, "Refresh") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
        },
        floatingActionButton = {
            if (conn == ConnState.Connected) {
                ExtendedFloatingActionButton(
                    onClick = { hub.route.value = Route.NewSession },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("New session") },
                    containerColor = Red,
                    contentColor = OffWhite,
                )
            }
        },
    ) { pad ->
        val failed = conn as? ConnState.Failed
        when {
            failed != null -> Column(Modifier.fillMaxSize().padding(pad).padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text(failed.reason, color = Red)
                TextButton(onClick = { hub.disconnect() }) { Text("Back to computers") }
            }
            sessions.isEmpty() -> Column(Modifier.fillMaxSize().padding(pad).padding(24.dp), verticalArrangement = Arrangement.Center) {
                if (bionic) {
                    BionicCard { hub.route.value = Route.Bionic }
                    Spacer(Modifier.height(16.dp))
                }
                Text("No sessions yet", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Start one with New session: pick a harness, a local model and a project folder.",
                    color = Gray,
                )
                hello?.let { h ->
                    Spacer(Modifier.height(16.dp))
                    Text(
                        h.harnesses.joinToString("\n") { "${if (it.available) "●" else "○"} ${it.name}${if (it.available) "" else "  (${it.reason ?: "not installed"})"}" },
                        fontFamily = Mono, fontSize = 13.sp, color = Gray,
                    )
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                if (bionic) item(key = "bionic-hub") { BionicCard { hub.route.value = Route.Bionic } }
                items(sessions, key = { it.id }) { s ->
                    Card(
                        // Tap opens the chat; a long press (or the menu on the right) renames it.
                        Modifier.fillMaxWidth().padding(bottom = 10.dp).combinedClickable(
                            onClick = { hub.route.value = Route.Session(s.id) },
                            onLongClick = { renameTarget = s },
                            onLongClickLabel = "Rename",
                        ),
                        colors = CardDefaults.cardColors(containerColor = Surface),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    s.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(8.dp))
                                StateChip(s.state)
                                Box {
                                    IconButton(onClick = { menuFor = s.id }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Filled.MoreVert, "Chat options", tint = Gray)
                                    }
                                    DropdownMenu(expanded = menuFor == s.id, onDismissRequest = { menuFor = null }) {
                                        DropdownMenuItem(text = { Text("Rename\u2026") }, onClick = { menuFor = null; renameTarget = s })
                                        if (s.harness == "bionic") DropdownMenuItem(text = { Text("Approval method\u2026") }, onClick = { menuFor = null; approvalTarget = s })
                                        DropdownMenuItem(text = { Text("Delete", color = Red) }, onClick = { menuFor = null; deleteTarget = s })
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                // A paid harness (vibe) names the Claude being billed: "Claude opus · effort high · spends credits · folder".
                                paidLabel(harnessById[s.harness], s.model, s.thinking)?.let { "$it · ${baseName(s.cwd)}" }
                                    ?: listOfNotNull(harnessNames[s.harness] ?: s.harness, s.model.ifBlank { null }?.let { m -> if (s.provider.isNotBlank()) "$m (${providerLabel(s.provider)})" else m }, baseName(s.cwd))
                                        .joinToString(" · "),
                                color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (s.preview.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    plainText(s.preview).trim().lines().takeLast(2).joinToString("\n"),
                                    Modifier.fillMaxWidth().background(Black).padding(8.dp),
                                    fontFamily = Mono, fontSize = 11.sp, color = OffWhite.copy(alpha = 0.75f),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.updatedAt)),
                                color = Gray, fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    // Per-chat approval method (Bionic shell mode), mirroring the desktop composer's dropdown: off,
    // manual review, auto review, allow all. The bridge forwards to the driver, which writes Bionic's
    // own sessionConfig, so the change takes effect in the desktop app immediately.
    approvalTarget?.let { s ->
        val modes = listOf("off" to "Off", "manualReview" to "Manual review", "autoReview" to "Auto review", "allowAll" to "Allow all")
        AlertDialog(
            onDismissRequest = { approvalTarget = null },
            containerColor = Surface,
            title = { Text("Approval method") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("How command approvals are handled for this chat.", color = Gray, fontSize = 12.sp)
                    modes.forEach { (value, label) ->
                        TextButton(onClick = {
                            approvalTarget = null
                            scope.launch {
                                runCatching { client.bionicSetShellMode(s.id, value) }
                                    .onSuccess { say("Approval method: $label") }
                                    .onFailure { say(it.message ?: "Could not change the approval method") }
                            }
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { approvalTarget = null }) { Text("Cancel") } },
        )
    }

    // A Bionic chat is renamed in Bionic itself (the bridge then updates every copy of it); any other
    // session only on the bridge.
    renameTarget?.let { s ->
        key(s.id) {
            RenameChatDialog(
                current = s.title,
                failText = if (s.harness == "bionic") "Bionic could not rename the chat" else "Could not rename the chat",
                onRename = { name -> if (s.harness == "bionic") client.bionicRename(s.id, name) else client.rename(s.id, name) },
                onDone = { name -> renameTarget = null; say("Renamed to \u201c$name\u201d") },
                onDismiss = { renameTarget = null },
                onFailure = { msg -> renameTarget = null; say(msg) },
            )
        }
    }

    // The generic delete does the right thing per harness: a Bionic chat is only closed on the bridge (it stays
    // in Bionic on the PC); any other session is stopped and its transcript removed. The bridge then sends the
    // new list, so the row goes away on its own.
    deleteTarget?.let { s ->
        val isBionic = s.harness == "bionic"
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Surface,
            title = { Text(if (isBionic) "Close chat?" else "Delete session?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (isBionic) "Close this chat from the phone? The chat itself stays in Bionic on your PC."
                        else "Stops the process if it is running and removes the transcript from the bridge. Files the agent changed stay as they are.",
                    )
                    Text(s.title, color = Gray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        runCatching { client.delete(s.id) }
                            .onSuccess { say("Deleted") }
                            .onFailure { say(it.message ?: "Could not delete the session") }
                    }
                }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }
}

/** Entry to the Bionic hub: every project and chat of the Bionic desktop app on this computer. */
@Composable
private fun BionicCard(onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Surface),
        border = BorderStroke(1.dp, Red.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("Bionic · desktop app chats", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(4.dp))
            Text("All projects and chats on this PC", color = Gray, fontSize = 12.sp)
        }
    }
}

@Composable
fun ConnLine(conn: ConnState, bridgeVersion: String? = null) {
    val (text, color) = when (conn) {
        ConnState.Connected -> (if (bridgeVersion.isNullOrBlank()) "Connected" else "Connected · bridge $bridgeVersion") to Green
        ConnState.Connecting -> "Connecting…" to Amber
        is ConnState.Retrying -> "Reconnecting in ${conn.seconds}s · ${conn.reason}" to Amber
        is ConnState.Failed -> "Not authorized" to Red
        ConnState.Closed -> "Disconnected" to Gray
    }
    Text(text, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
