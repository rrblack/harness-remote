package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.Hub
import dev.kyleporter.harnessremote.Route
import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicCatalog
import dev.kyleporter.harnessremote.net.BionicProject
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.DirListing
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.childPath
import dev.kyleporter.harnessremote.net.parseBionicList
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Every project and chat of the Bionic desktop app on the connected computer, like Bionic's own sidebar.
 * Screen actions live in the top bar, a chat's actions in the dropdown on its ⋮, and results and errors
 * in a snackbar, so the list only ever holds projects and chats.
 */
/** One row of the chat overview: a top-level chat, or a side chat nested under its parent. */
private data class OverviewRow(val chat: BionicChat, val isSide: Boolean, val lastChild: Boolean)

/**
 * A side chat under its parent: a guide rail (vertical line + elbow) in a 28dp gutter, then a
 * compact card. The rail is drawn behind the whole row (card + its top/bottom padding) on a Box
 * whose height IS the row's height, so the vertical runs continuously from the parent card
 * through every child — a fillMaxHeight Box inside a Row in a LazyColumn item collapses to
 * zero height and the line never draws. The rail stops at mid-height for the last child so
 * the tree does not dangle.
 */
@Composable
private fun SideChatRow(p: BionicProject, chat: BionicChat, lastChild: Boolean, enabled: Boolean, onOpen: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().drawBehind {
            val cx = 14.dp.toPx()
            val cy = size.height / 2
            drawLine(Gray.copy(alpha = 0.55f), Offset(cx, 0f), Offset(cx, if (lastChild) cy else size.height), strokeWidth = 2.dp.toPx())
            drawLine(Gray.copy(alpha = 0.55f), Offset(cx, cy), Offset(28.dp.toPx(), cy), strokeWidth = 2.dp.toPx())
        }.padding(top = 8.dp, bottom = 8.dp),
    ) {
        Card(Modifier.fillMaxWidth().padding(start = 28.dp), colors = CardDefaults.cardColors(containerColor = Surface)) {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp).weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(chat.name, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (chat.updatedAt > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(chat.updatedAt)), color = Gray, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(desktopChatSubtitle(p, chat), color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Gray, modifier = Modifier.padding(end = 8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BionicScreen(hub: Hub, client: BridgeClient, embedded: Boolean = false) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val catalog by hub.bionicCatalog.collectAsState()
    var loading by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var newProject by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) } // chat id whose dropdown is open
    var renameChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var moveChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var deleteChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var projectMenuFor by remember { mutableStateOf<String?>(null) } // project id whose dropdown is open
    var deleteProject by remember { mutableStateOf<BionicProject?>(null) }

    fun say(text: String) {
        scope.launch { snackbar.showSnackbar(text, withDismissAction = true) }
    }

    // A refresh asked for while one is running (e.g. right after a rename) runs once more after it.
    fun refresh() {
        if (loading) { again = true; return }
        loading = true
        scope.launch {
            do {
                again = false
                // Joins a catalog refresh already in flight (e.g. from the Chats tab) instead of
                // racing a second one-shot driver against Bionic's debug port.
                runCatchingCancellable { hub.refreshCatalog(client).await() }
                    .onSuccess { loadFailed = false }
                    .onFailure { loadFailed = true; say(it.message ?: "Could not read Bionic's chats") }
            } while (again)
            loading = false
        }
    }

    // Opening a chat or starting one creates a bridge session; then the normal chat screen takes over.
    // busy is set before launching, so a second tap in the same frame can't start a second chat.
    fun open(label: String, block: suspend () -> SessionSummary) {
        if (busy != null) return
        busy = label
        scope.launch {
            runCatchingCancellable { block() }
                .onSuccess { hub.route.value = Route.Session(it.id) }
                .onFailure {
                    say(it.message ?: "Could not open the chat")
                    refresh() // the row may be stale (chat deleted in Bionic): bring the hub list up to date
                }
            busy = null
        }
    }

    LaunchedEffect(Unit) { if (hub.bionicCatalog.value == null) refresh() } // cached catalog shows instantly on return

    // Remember where the user was scrolled so coming back from a chat lands on the same rows,
    // not the top. Lives in the Hub: this screen leaves composition on navigation.
    // Seed from the saved position so the FIRST frame is already where the user left off; a
    // LaunchedEffect restore paints one frame at the top before jumping (the back-out flash).
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = hub.overviewScrollProjects?.first ?: 0,
        initialFirstVisibleItemScrollOffset = hub.overviewScrollProjects?.second ?: 0,
    )
    var restoredScroll by remember { mutableStateOf(false) }
    LaunchedEffect(catalog) {
        if (!restoredScroll && catalog != null) {
            restoredScroll = true
            hub.overviewScrollProjects?.let { (index, offset) -> runCatchingCancellable { listState.scrollToItem(index, offset) } }
        }
    }
    DisposableEffect(Unit) {
        onDispose { hub.overviewScrollProjects = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
    }

    Scaffold(
        containerColor = Black,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (embedded) {
                // The Projects tab lives inside the home screen's tabs: no back arrow or title here.
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { newProject = true }) {
                        Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New project")
                    }
                }
                if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
            } else Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { hub.route.value = Route.Sessions }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    },
                    title = {
                        Column {
                            Text("Bionic", fontWeight = FontWeight.SemiBold)
                            busy?.let { Text(it, color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    },
                    actions = {
                        TextButton(onClick = { newProject = true }) {
                            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New project")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
                )
                // Work in progress shows here, under the title, never as a row in the list.
                if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
            }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = { refresh() }, modifier = Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp)) {
                val c = catalog
                when {
                    c == null -> item(key = "loading") {
                        Text(
                            when {
                                loading -> "Asking Bionic for its projects…"
                                loadFailed -> "Could not load Bionic's projects. Pull down to try again."
                                else -> "Pull down to load Bionic's projects."
                            },
                            color = Gray,
                        )
                    }
                    c.projects.isEmpty() -> item(key = "empty") {
                        Text("No Bionic projects yet. Create one with New project, or open Bionic on your PC.", color = Gray)
                    }
                    else -> c.projects.forEach { p ->
                        item(key = "p:${p.id}") {
                            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(p.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Box {
                                    IconButton(onClick = { projectMenuFor = p.id }, enabled = busy == null) {
                                        Icon(Icons.Filled.MoreVert, "Project options", tint = Gray)
                                    }
                                    DropdownMenu(expanded = projectMenuFor == p.id, onDismissRequest = { projectMenuFor = null }) {
                                        DropdownMenuItem(text = { Text("Delete project…", color = Red) }, onClick = { projectMenuFor = null; deleteProject = p })
                                    }
                                }
                                // No Project is the project-less bucket, not a project: no "in No Project".
                                TextButton(onClick = { open(if (p.id == "default-project-identifier" || p.name == "No Project") "Starting a new chat…" else "Starting a new chat in ${p.name}…") { client.bionicCreate(p.id) } }, enabled = busy == null) {
                                    Text("New chat")
                                }
                            }
                        }
                        val chats = c.sessionsByProject[p.id].orEmpty()
                        if (chats.isEmpty()) item(key = "none:${p.id}") { Text("No chats yet", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                        // Side chats sit indented under the chat they branched from, linked by
                        // guide lines; one whose parent is not in this list is a top-level row.
                        val childOf = { ch: BionicChat -> ch.subSessionType == "sideChat" && ch.parentSessionId.isNotBlank() && chats.any { it.id == ch.parentSessionId } }
                        val kidsByParent = chats.filter(childOf).groupBy { it.parentSessionId }
                        val display = chats.filterNot(childOf).flatMap { parentChat ->
                            val kids = kidsByParent[parentChat.id].orEmpty()
                            listOf(OverviewRow(parentChat, false, false)) + kids.mapIndexed { i, k -> OverviewRow(k, true, i == kids.lastIndex) }
                        }
                        items(display, key = { "c:${p.id}:${it.chat.id}" }) { row ->
                            if (row.isSide) {
                                SideChatRow(p, row.chat, row.lastChild, busy == null) {
                                    open("Opening ${row.chat.name}…") { client.bionicOpen(p.id, row.chat.id, row.chat.name, row.chat.model, row.chat.effort) }
                                }
                            } else {
                                val chat = row.chat
                                // No bottom gap when children follow: the first child's guide rail
                                // starts at its row's top, directly under this card, so the line is
                                // continuous from the parent into the tree.
                                val hasKids = kidsByParent[chat.id]?.isNotEmpty() == true
                            Card(
                                Modifier.fillMaxWidth().padding(bottom = if (hasKids) 0.dp else 8.dp),
                                colors = CardDefaults.cardColors(containerColor = Surface),
                            ) {
                                Row(Modifier.fillMaxWidth().clickable(enabled = busy == null) {
                                    open("Opening ${chat.name}…") { client.bionicOpen(p.id, chat.id, chat.name, chat.model, chat.effort) }
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp).weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(chat.name, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (chat.updatedAt > 0) {
                                                Spacer(Modifier.width(8.dp))
                                                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(chat.updatedAt)), color = Gray, fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(desktopChatSubtitle(p, chat), color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Box {
                                        IconButton(onClick = { menuFor = chat.id }, enabled = busy == null) {
                                            Icon(Icons.Filled.MoreVert, "Chat options", tint = Gray)
                                        }
                                        val canMove = c.projects.size > 1
                                        DropdownMenu(expanded = menuFor == chat.id, onDismissRequest = { menuFor = null }) {
                                            DropdownMenuItem(text = { Text("Rename…") }, onClick = { menuFor = null; renameChat = p to chat })
                                            DropdownMenuItem(
                                                text = { Text(if (canMove) "Move to another project…" else "Move (no other project)") },
                                                enabled = canMove,
                                                onClick = { menuFor = null; moveChat = p to chat },
                                            )
                                            DropdownMenuItem(text = { Text("New side chat") }, onClick = {
                                                menuFor = null
                                                open("Starting a side chat…") { client.bionicSideChatIn(p.id, chat.id) }
                                            })
                                            DropdownMenuItem(text = { Text("Delete", color = Red) }, onClick = { menuFor = null; deleteChat = p to chat })
                                        }
                                    }
                                    // The whole card opens the chat; the chevron says so.
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Gray, modifier = Modifier.padding(end = 10.dp))
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }

    if (newProject) {
        NewBionicProjectDialog(hub, client, onDismiss = { newProject = false }, onCreated = {
            newProject = false
            say("Project created")
            refresh()
        })
    }

    renameChat?.let { (p, chat) ->
        key(chat.id) {
            RenameChatDialog(
                current = chat.name,
                failText = "Bionic could not rename the chat",
                onRename = { name -> client.bionicRenameChat(p.id, chat.id, name) },
                onDone = { name -> renameChat = null; say("Renamed to \u201c$name\u201d"); refresh() },
                onDismiss = { renameChat = null },
            )
        }
    }

    moveChat?.let { (p, chat) ->
        key(chat.id) {
            MoveChatDialog(
                projects = catalog?.projects.orEmpty(),
                currentProject = p,
                chat = chat,
                onMove = { dest -> client.bionicMoveChat(p.id, chat.id, dest.id) },
                onDone = { dest -> moveChat = null; say("Moved to ${dest.name}"); refresh() },
                onDismiss = { moveChat = null },
            )
        }
    }

    deleteChat?.let { (p, chat) ->
        key(chat.id) {
            DeleteChatDialog(
                chat = chat,
                onDelete = { client.bionicDeleteChat(p.id, chat.id, force = true) },
                onDone = { deleteChat = null; say("Deleted"); refresh() },
                onDismiss = { deleteChat = null },
            )
        }
    }

    deleteProject?.let { p ->
        key(p.id) {
            DeleteProjectDialog(
                project = p,
                chatCount = catalog?.sessionsByProject[p.id].orEmpty().size,
                onDelete = { client.bionicDeleteProject(p.id) },
                onDone = { deleteProject = null; say("Deleted \u201c${p.name}\u201d and its chats"); refresh() },
                onDismiss = { deleteProject = null },
            )
        }
    }
}

/** Confirm, then delete the chat in Bionic. A failure shows Bionic's error as it came back. */
@Composable
fun DeleteChatDialog(chat: BionicChat, onDelete: suspend () -> Unit, onDone: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Surface,
        title = { Text("Delete chat?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Delete this chat? It is removed from Bionic on the PC.")
                Text(chat.name, color = Gray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    runCatchingCancellable { onDelete() }
                        .onSuccess { onDone() }
                        .onFailure { error = it.message ?: "Bionic could not delete the chat"; busy = false }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OffWhite) else Text("Delete", color = Red)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** Confirm, then delete the project in Bionic together with every chat inside it. */
@Composable
private fun DeleteProjectDialog(project: BionicProject, chatCount: Int, onDelete: suspend () -> Unit, onDone: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Surface,
        title = { Text("Delete project?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Delete \u201c${project.name}\u201d? The project is removed from Bionic on the PC.", maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    if (chatCount > 0) "All $chatCount chat${if (chatCount == 1) "" else "s"} in it are deleted too. This cannot be undone."
                    else "There are no chats in it. This cannot be undone.",
                    color = Gray, fontSize = 13.sp,
                )
                error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    runCatchingCancellable { onDelete() }
                        .onSuccess { onDone() }
                        .onFailure { error = it.message ?: "Bionic could not delete the project"; busy = false }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OffWhite) else Text("Delete", color = Red)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** "project · model · effort", as Bionic reports them for this chat (the project view's own
 *  subtitle; the Chats overview uses the unified [rowSubtitle] format). */
internal fun desktopChatSubtitle(p: BionicProject, chat: BionicChat): String =
    listOf(p.name, chat.model.ifBlank { "default model" }, "effort ${chat.effort.ifBlank { "default" }}").joinToString(" · ")

/**
 * Pick a destination, read what the move does, then confirm. Bionic gives a chat a new id when it moves
 * across projects; the bridge re-points an open copy on the phone, so the user only needs the plain effect.
 */
@Composable
private fun MoveChatDialog(
    projects: List<BionicProject>,
    currentProject: BionicProject,
    chat: BionicChat,
    onMove: suspend (dest: BionicProject) -> Unit,
    onDone: (dest: BionicProject) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val others = projects.filter { it.id != currentProject.id }
    var dest by remember { mutableStateOf(others.singleOrNull()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Surface,
        title = { Text("Move \u201c${chat.name}\u201d", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (others.isEmpty()) {
                    Text("There is no other project to move it to.", color = Gray, fontSize = 13.sp)
                } else {
                    Text("From ${currentProject.name} to:", color = Gray, fontSize = 13.sp)
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        others.forEach { p ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(selected = dest?.id == p.id, enabled = !busy, role = Role.RadioButton) { dest = p; error = null }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = dest?.id == p.id, onClick = null, enabled = !busy, colors = RadioButtonDefaults.colors(selectedColor = Red))
                                Spacer(Modifier.width(8.dp))
                                Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider(color = SurfaceHigh)
                        }
                    }
                    dest?.let { d ->
                        Text("The chat keeps its history. It will open in ${d.name}.", color = OffWhite, fontSize = 13.sp)
                        Text("If this chat is open on the phone, it follows the move.", color = Gray, fontSize = 11.sp)
                    }
                }
                error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && dest != null,
                onClick = {
                    val d = dest ?: return@TextButton
                    busy = true
                    error = null
                    scope.launch {
                        runCatchingCancellable { onMove(d) }
                            .onSuccess { onDone(d) }
                            .onFailure { error = it.message ?: "Bionic could not move the chat"; busy = false }
                    }
                },
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OffWhite) else Text("Move")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** Name + working folder for a new Bionic project. The folder is browsed with the bridge's folder listing. */
@Composable
private fun NewBionicProjectDialog(hub: Hub, client: BridgeClient, onDismiss: () -> Unit, onCreated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var listing by remember { mutableStateOf<DirListing?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun browse(path: String?, fallback: Boolean = false) {
        scope.launch {
            runCatchingCancellable { client.listDir(path) }
                .onSuccess { listing = it; folder = it.path; error = null }
                .onFailure { if (fallback) browse(null) else error = it.message }
        }
    }

    LaunchedEffect(Unit) { browse(hub.recentFolders(client.server.id).firstOrNull(), fallback = true) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Surface,
        title = { Text("New Bionic project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = folder, onValueChange = { folder = it }, label = { Text("Working folder") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { TextButton(onClick = { browse(folder.ifBlank { null }) }) { Text("Open") } },
                )
                val l = listing
                if (l != null) {
                    Text(l.path, color = Gray, fontSize = 12.sp, fontFamily = Mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                        l.parent?.let { up -> item(key = "up") { FolderRow("..") { browse(up) } } }
                        if (l.parent == null) items(l.drives.filter { it != l.path }, key = { "d:$it" }) { d -> FolderRow(d) { browse(d) } }
                        items(l.dirs, key = { "f:$it" }) { d -> FolderRow(d) { browse(childPath(l.path, d)) } }
                    }
                }
                Text("Bionic uses this folder as the project's working folder. It must exist and must not be inside LM Studio's own folder.", color = Gray, fontSize = 12.sp)
                error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank() && folder.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        runCatchingCancellable { client.bionicNewProject(name.trim(), folder.trim()) }
                            .onSuccess { hub.rememberFolder(client.server.id, folder.trim()); onCreated() }
                            .onFailure { error = it.message ?: "Bionic could not create the project" }
                        busy = false
                    }
                },
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OffWhite) else Text("Create")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
private fun FolderRow(label: String, onClick: () -> Unit) {
    Column {
        Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        HorizontalDivider(color = SurfaceHigh)
    }
}
