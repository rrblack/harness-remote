package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicProject
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.ConnState
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.baseName
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.paidLabel
import dev.kyleporter.harnessremote.net.plainText
import dev.kyleporter.harnessremote.net.providerLabel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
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
    var desktopMenuFor by remember { mutableStateOf<String?>(null) } // desktop (Bionic-only) chat id whose dropdown is open
    var desktopRename by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var desktopDelete by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var holdPreview by remember { mutableStateOf<HoldPreviewData?>(null) } // chat shown while a row is held (LINE style)
    var holdToken by remember { mutableStateOf(0) } // bumps on every hold start; a preview fetch only paints while its token is still the newest
    val haptic = LocalHapticFeedback.current
    val tab by hub.homeTab.collectAsState() // 0 = Chats (flat, newest first), 1 = Projects (grouped, like Bionic's sidebar); lives in the Hub so it survives opening a chat
    var busy by remember { mutableStateOf<String?>(null) } // opening a desktop-only chat
    val bionicCatalog by hub.bionicCatalog.collectAsState()

    // Opening a chat that only exists in Bionic (never opened through the bridge) attaches it first.
    fun openDesktop(p: BionicProject, chat: BionicChat) {
        if (busy != null) return
        busy = "Opening ${chat.name}…"
        scope.launch {
            runCatching { client.bionicOpen(p.id, chat.id, chat.name) }
                .onSuccess { hub.route.value = Route.Session(it.id) }
                .onFailure { snackbar.showSnackbar(it.message ?: "Could not open the chat", withDismissAction = true) }
            busy = null
        }
    }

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
    fun loadBionicCatalog() {
        if (!bionic || conn != ConnState.Connected) return
        scope.launch { runCatching { parseBionicList(client.bionicList()) }.onSuccess { hub.bionicCatalog.value = it.copy(projects = it.projects.sortedBy { p -> if (p.name == "No Project") 1 else 0 }) } }
    }
    LaunchedEffect(conn, bionic) { syncBionicNames(); loadBionicCatalog() }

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
                            loadBionicCatalog()
                        } else client.reconnectNow()
                    }) { Icon(Icons.Filled.Refresh, "Refresh") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
        },
        floatingActionButton = {
            if (conn == ConnState.Connected && tab == 0) {
                ExtendedFloatingActionButton(
                    onClick = { hub.route.value = Route.NewSession },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("New session") },
                    containerColor = RedDeep,
                    contentColor = OffWhite,
                )
            }
        },
    ) { pad ->
        val failed = conn as? ConnState.Failed
        if (failed != null) {
            Column(Modifier.fillMaxSize().padding(pad).padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text(failed.reason, color = Red)
                TextButton(onClick = { hub.disconnect() }) { Text("Back to computers") }
            }
        } else {
            // Every chat on the phone and on the PC in one flat list, newest first. Desktop-only Bionic
            // chats (never opened through the bridge) join in; tapping one attaches it and opens it.
            val rows = remember(sessions, bionicCatalog) {
                val attached = sessions.filter { it.bionicSession.isNotBlank() }.map { it.bionicSession }.toSet()
                val desktop = bionicCatalog?.projects.orEmpty().flatMap { p ->
                    bionicCatalog?.sessionsByProject?.get(p.id).orEmpty()
                        .filter { it.id !in attached }
                        .map { chat ->
                            ChatRow.Desktop(
                                key = "d:${p.id}:${chat.id}",
                                title = chat.name.ifBlank { "Untitled chat" },
                                subtitle = chatSubtitle(p, chat),
                                updatedAt = chat.updatedAt,
                                project = p, chat = chat,
                            )
                        }
                }
                (sessions.map { ChatRow.Bridge(key = it.id, s = it) } + desktop)
                    .sortedByDescending { when (it) { is ChatRow.Bridge -> it.s.updatedAt; is ChatRow.Desktop -> it.updatedAt } }
            }
            Column(Modifier.fillMaxSize().padding(pad)) {
                TabRow(selectedTabIndex = tab, containerColor = Black, contentColor = OffWhite) {
                    Tab(selected = tab == 0, onClick = { hub.homeTab.value = 0 }, text = { Text("Chats") })
                    Tab(selected = tab == 1, onClick = { hub.homeTab.value = 1 }, enabled = bionic, text = { Text("Projects") })
                }
                // The LINE-style card a held row shows (set in onHoldStart, cleared on lift). It was
                // defined but never called from here until 1.6.65, so holding only ever vibrated.
                holdPreview?.let { data -> HoldPreviewOverlay(data, onDismiss = { holdPreview = null }) }
                if (tab == 1 && bionic) {
                    BionicScreen(hub, client, embedded = true)
                } else if (rows.isEmpty()) {
                    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                        Text("No sessions yet", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text("Start one with New session, or chat in Bionic on your PC and it shows up here.", color = Gray)
                        hello?.let { h ->
                            Spacer(Modifier.height(16.dp))
                            Text(
                                h.harnesses.joinToString("\n") { "${if (it.available) "●" else "○"} ${it.name}${if (it.available) "" else "  (${it.reason ?: "not installed"})"}" },
                                fontFamily = Mono, fontSize = 13.sp, color = Gray,
                            )
                        }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                        items(rows, key = { it.key }) { row ->
                            when (row) {
                                is ChatRow.Bridge -> {
                                    val s = row.s
                                    Card(
                        // Tap opens the chat; holding shows a quick preview of it (rename and delete live in the menu).
                        Modifier.fillMaxWidth().padding(bottom = 10.dp).holdGesture(
                            onTap = { hub.route.value = Route.Session(s.id) },
                            onHoldStart = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val token = ++holdToken
                                holdPreview = HoldPreviewData(
                                    title = s.title,
                                    subtitle = paidLabel(harnessById[s.harness], s.model, s.thinking)?.let { "$it · ${baseName(s.cwd)}" }
                                        ?: listOfNotNull(harnessNames[s.harness] ?: s.harness, s.model.ifBlank { null }?.let { m -> if (s.provider.isNotBlank()) "$m (${providerLabel(s.provider)})" else m }, baseName(s.cwd))
                                            .joinToString(" · "),
                                    stateLabel = s.state,
                                    updatedText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.updatedAt)),
                                )
                                // The look inside the chat: the bridge keeps every session's recent events in
                                // memory (subscribed or not), so this is a cheap slice, not a transcript rebuild.
                                scope.launch {
                                    val lines = runCatching { parsePreviewLines(client.entries(s.id)) }.getOrDefault(emptyList())
                                    if (holdToken == token) holdPreview = holdPreview?.copy(loading = false, lines = lines)
                                }
                            },
                            onHoldEnd = { holdPreview = null },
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
                            if (s.state == "waiting" && s.ask.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Waiting: " + plainText(s.ask).trim().lines().firstOrNull().orEmpty(),
                                    Modifier.fillMaxWidth().background(Black).padding(8.dp),
                                    fontFamily = Mono, fontSize = 11.sp, color = Amber,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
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
                                is ChatRow.Desktop -> Card(
                                    Modifier.fillMaxWidth().padding(bottom = 10.dp).holdGesture(
                                        onTap = { openDesktop(row.project, row.chat) },
                                        onHoldStart = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            val token = ++holdToken
                                            holdPreview = HoldPreviewData(
                                                title = row.title,
                                                subtitle = row.subtitle,
                                                stateLabel = if (row.chat.running) "running" else "idle",
                                                updatedText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.updatedAt)),
                                            )
                                            // Desktop-only chat: nothing in the bridge holds it yet, so the bridge
                                            // asks the driver for one --entries page (seconds; loading line meanwhile).
                                            scope.launch {
                                                val lines = runCatching { parsePreviewLines(client.bionicEntries(row.project.id, row.chat.id)) }.getOrDefault(emptyList())
                                                if (holdToken == token) holdPreview = holdPreview?.copy(loading = false, lines = lines)
                                            }
                                        },
                                        onHoldEnd = { holdPreview = null },
                                    ),
                                    colors = CardDefaults.cardColors(containerColor = Surface),
                                ) {
                                    Column(Modifier.padding(14.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(row.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Spacer(Modifier.width(8.dp))
                                            StateChip(if (row.chat.running) "running" else "idle")
                                            Box {
                                                IconButton(onClick = { desktopMenuFor = row.chat.id }, modifier = Modifier.size(32.dp)) {
                                                    Icon(Icons.Filled.MoreVert, "Chat options", tint = Gray)
                                                }
                                                DropdownMenu(expanded = desktopMenuFor == row.chat.id, onDismissRequest = { desktopMenuFor = null }) {
                                                    DropdownMenuItem(text = { Text("Rename\u2026") }, onClick = { desktopMenuFor = null; desktopRename = row.project to row.chat })
                                                    DropdownMenuItem(text = { Text("Delete", color = Red) }, onClick = { desktopMenuFor = null; desktopDelete = row.project to row.chat })
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(row.subtitle, color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.updatedAt)),
                                            color = Gray, fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Desktop (Bionic-only) rows: rename and delete act on the chat in Bionic itself, then the catalog
    // refetches so the merged list reflects it. Mirrors the bridge-row menu.
    desktopRename?.let { (p, chat) ->
        key(chat.id) {
            RenameChatDialog(
                current = chat.name,
                failText = "Bionic could not rename the chat",
                onRename = { name -> client.bionicRenameChat(p.id, chat.id, name) },
                onDone = { name -> desktopRename = null; say("Renamed to \u201c$name\u201d"); loadBionicCatalog() },
                onDismiss = { desktopRename = null },
                onFailure = { msg -> desktopRename = null; say(msg) },
            )
        }
    }
    desktopDelete?.let { (p, chat) ->
        DeleteChatDialog(
            chat = chat,
            onDelete = { client.bionicDeleteChat(p.id, chat.id, force = true) },
            onDone = { desktopDelete = null; say("Deleted"); loadBionicCatalog() },
            onDismiss = { desktopDelete = null },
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

/** One row of the home list: a bridge session, or a Bionic chat that never ran through the bridge. */
private sealed interface ChatRow {
    val key: String
    data class Bridge(override val key: String, val s: SessionSummary) : ChatRow
    data class Desktop(override val key: String, val title: String, val subtitle: String, val updatedAt: Long, val project: BionicProject, val chat: BionicChat) : ChatRow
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

// ---------------------------------------------------------------- hold-to-preview

/** One line of the hold-preview transcript: who said what, when. */
private data class PreviewLine(val kind: String, val text: String, val ts: Long)

private data class HoldPreviewData(
    val title: String,
    val subtitle: String,
    val stateLabel: String,
    val updatedText: String,
    val loading: Boolean = true,
    val lines: List<PreviewLine> = emptyList(),
)

/** The bridge's entries/bionic-entries reply (["entries"]: [{ kind, text, ts }]) into preview lines. */
private fun parsePreviewLines(arr: JSONArray?): List<PreviewLine> {
    if (arr == null) return emptyList()
    val out = mutableListOf<PreviewLine>()
    for (i in 0 until arr.length()) {
        val e = arr.optJSONObject(i) ?: continue
        val kind = e.optString("kind")
        val text = e.optString("text")
        if (kind.isBlank() || text.isBlank()) continue
        val prev = out.lastOrNull()
        // A streamed message arrives as several deltas of the same kind and the chat screen merges
        // them into one bubble, so the preview merges them too. Without this a running chat's tail is
        // five half-sentence "Thinking…" boxes instead of one thinking block (Kyle, 1.6.66 review).
        if (prev != null && prev.kind == kind && (kind == "think" || kind == "text")) {
            val ts = e.optLong("ts")
            out[out.lastIndex] = prev.copy(text = "${prev.text} $text", ts = if (ts > 0) ts else prev.ts)
            continue
        }
        out += PreviewLine(kind, text, e.optLong("ts"))
    }
    return out
}

private const val HOLD_TIMEOUT_MS = 420L
private const val HOLD_SLOP_PX = 24f

/**
 * Tap fires onTap once the finger lifts quickly. Holding about 400 ms without moving fires
 * onHoldStart once and keeps firing onHoldEnd when the finger lifts, so the caller can show a
 * LINE-style preview for exactly as long as the row is held. Scrolling or dragging cancels both.
 * An event an inner clickable consumed (the 3-dot menu) is never a row tap: the child owns that
 * gesture. Events after the hold starts are consumed so an inner clickable cannot fire either.
 */
private fun Modifier.holdGesture(onTap: () -> Unit, onHoldStart: () -> Unit, onHoldEnd: () -> Unit): Modifier =
    pointerInput(onTap, onHoldStart, onHoldEnd) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = down.position
            var result = 0 // 0 pending, 1 quick lift (tap), 2 moved or taken over (cancel)
            withTimeoutOrNull(HOLD_TIMEOUT_MS) {
                while (result == 0) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull() ?: continue
                    when {
                        // Consumed first: a tap on the row's 3-dot menu is taken by the IconButton
                        // (the Main pass runs child before parent), and the row must not also fire
                        // onTap and navigate the menu away. Only an unconsumed quick lift is a tap.
                        ch.isConsumed || (ch.position - start).getDistance() > HOLD_SLOP_PX -> result = 2
                        ev.type == PointerEventType.Release -> result = 1
                    }
                }
            }
            if (result == 1) { onTap(); return@awaitEachGesture }
            if (result != 0) return@awaitEachGesture
            onHoldStart()
            while (true) {
                val ev = awaitPointerEvent()
                val ch = ev.changes.firstOrNull() ?: continue
                ev.changes.forEach { it.consume() }
                if (ev.type == PointerEventType.Release || (ch.position - start).getDistance() > HOLD_SLOP_PX * 3) break
            }
            onHoldEnd()
        }
    }

/**
 * The floating card a held row shows: a LINE-style mini transcript of the chat itself (your lines on
 * the right in a red-tinted bubble, the agent's on the left), not the overview card's fragment. The
 * header stays; the body fills in once the bridge (or, for a desktop-only chat, the driver behind it)
 * answers. Scrollable while held, so a long tail is readable.
 */
@Composable
private fun HoldPreviewOverlay(data: HoldPreviewData, onDismiss: () -> Unit) {
    Popup(
        alignment = Alignment.Center,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = Surface)) {
            Column(Modifier.widthIn(max = 340.dp).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(data.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(8.dp))
                    StateChip(data.stateLabel)
                }
                if (data.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(data.subtitle, color = Gray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                when {
                    data.loading -> Text("Loading\u2026", color = Gray, fontSize = 12.sp)
                    data.lines.isEmpty() -> Text("No messages yet", color = Gray, fontSize = 12.sp)
                    else -> Column(
                        // A black panel inside the card, like the chat screen itself: the transcript
                        // floats on the same black the messages sit on, not on the card's surface.
                        Modifier.fillMaxWidth().background(Black).clip(RoundedCornerShape(10.dp))
                            .heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        data.lines.takeLast(12).forEach { line -> PreviewBubble(line) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(data.updatedText, color = Gray, fontSize = 11.sp)
            }
        }
    }
}

/**
 * One message of the mini transcript, built like the chat screen itself: your lines right-aligned in
 * a red-tinted rounded bubble under a You label, the agent's reply as plain text on the left (no box,
 * the chat has none either), thinking and tool noise as dim lines. Deltas are merged before this, so
 * a thinking block is one line, not five fragments.
 */
@Composable
private fun PreviewBubble(line: PreviewLine) {
    val user = line.kind == "user"
    val body = when (line.kind) {
        "think" -> "Thinking\u2026 " + line.text
        "tool" -> "Tool: " + line.text
        "toolres" -> line.text
        "ask" -> "Asking: " + line.text
        "answer" -> line.text
        "review" -> "Review: " + line.text
        "err" -> line.text
        else -> line.text
    }
    val (color, maxLines) = when (line.kind) {
        "think" -> Gray to 3
        "toolres" -> Gray to 1
        "tool" -> OffWhite.copy(alpha = 0.75f) to 1
        "ask" -> Amber to 3
        "err" -> Red to 2
        "user" -> OffWhite to 6
        else -> OffWhite to 6
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        if (user) {
            Column(
                Modifier.widthIn(max = 290.dp).clip(RoundedCornerShape(12.dp))
                    .background(RedDeep.copy(alpha = 0.4f)).padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text("You", color = Red, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text(body, color = color, fontSize = 13.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Column(Modifier.widthIn(max = 300.dp)) {
                Text(body, color = color, fontSize = 13.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
