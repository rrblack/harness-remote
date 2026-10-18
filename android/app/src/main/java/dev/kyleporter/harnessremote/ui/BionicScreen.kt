package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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

/** Every project and chat of the Bionic desktop app on the connected computer, like Bionic's own sidebar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BionicScreen(hub: Hub, client: BridgeClient) {
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<BionicCatalog?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var newProject by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    var menuChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var renameChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }
    var moveChat by remember { mutableStateOf<Pair<BionicProject, BionicChat>?>(null) }

    // A refresh asked for while one is running (e.g. right after creating a project) runs once more after it.
    fun refresh() {
        if (loading) { again = true; return }
        scope.launch {
            loading = true
            do {
                again = false
                runCatching { parseBionicList(client.bionicList()) }
                    .onSuccess { catalog = it; error = null }
                    .onFailure { error = it.message ?: "Could not read Bionic's chats" }
            } while (again)
            loading = false
        }
    }

    // Opening a chat or starting one creates a bridge session; then the normal chat screen takes over.
    fun open(label: String, block: suspend () -> SessionSummary) {
        if (busy != null) return
        scope.launch {
            busy = label
            error = null
            runCatching { block() }
                .onSuccess { hub.route.value = Route.Session(it.id) }
                .onFailure { error = it.message ?: "Could not open the chat" }
            busy = null
        }
    }

    // Rename and move act on the chat inside Bionic; when done the hub list refreshes.
    fun act(label: String, block: suspend () -> Unit) {
        if (busy != null) return
        scope.launch {
            busy = label
            error = null
            runCatching { block() }
                .onSuccess { refresh() }
                .onFailure { error = it.message ?: "Bionic did not do that" }
            busy = null
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        containerColor = Black,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { hub.route.value = Route.Sessions }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = { Text("Bionic", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(onClick = { newProject = true }) {
                        Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New project")
                    }
                    IconButton(onClick = { refresh() }) { Icon(Icons.Filled.Refresh, "Refresh") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = { refresh() }, modifier = Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp)) {
                error?.let { e -> item(key = "error") { Text(e, color = Red, modifier = Modifier.padding(bottom = 12.dp)) } }
                busy?.let { b ->
                    item(key = "busy") {
                        Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = OffWhite)
                            Spacer(Modifier.width(10.dp))
                            Text(b, color = Gray)
                        }
                    }
                }
                val c = catalog
                when {
                    c == null -> item(key = "loading") {
                        Text(if (loading) "Asking Bionic for its projects…" else "Pull down to load Bionic's projects.", color = Gray)
                    }
                    c.projects.isEmpty() -> item(key = "empty") {
                        Text("No Bionic projects yet — create one or open Bionic on your PC.", color = Gray)
                    }
                    else -> c.projects.forEach { p ->
                        item(key = "p:${p.id}") {
                            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(p.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { open("Starting a new chat in ${p.name}…") { client.bionicCreate(p.id) } }, enabled = busy == null) {
                                    Text("New chat")
                                }
                            }
                        }
                        val chats = c.sessionsByProject[p.id].orEmpty()
                        if (chats.isEmpty()) item(key = "none:${p.id}") { Text("No chats yet", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                        items(chats, key = { "c:${p.id}:${it.id}" }) { chat ->
                            Card(
                                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = Surface),
                            ) {
                                Row(Modifier.fillMaxWidth().clickable(enabled = busy == null) {
                                    open("Opening ${chat.name}…") { client.bionicOpen(p.id, chat.id, chat.name) }
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).weight(1f)) {
                                        Text(chat.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            listOfNotNull(
                                                chat.model.ifBlank { null },
                                                if (chat.updatedAt > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(chat.updatedAt)) else null,
                                            ).joinToString(" · "),
                                            color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { menuChat = p to chat }, enabled = busy == null) {
                                        Icon(Icons.Filled.MoreVert, "Chat options", tint = Gray)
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
            refresh()
        })
    }

    // Chat options: rename, move, side chat. All act inside Bionic; the hub list follows.
    menuChat?.let { (p, chat) ->
        AlertDialog(
            onDismissRequest = { menuChat = null },
            containerColor = Surface,
            title = { Text(chat.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = { Text("What do you want to do with this chat?", color = Gray, fontSize = 13.sp) },
            confirmButton = {},
            dismissButton = {
                Column {
                    TextButton(onClick = { menuChat = null; renameChat = p to chat }) { Text("Rename") }
                    if (catalog?.projects.orEmpty().size > 1) {
                        TextButton(onClick = { menuChat = null; moveChat = p to chat }) { Text("Move to another project") }
                    }
                    TextButton(onClick = {
                        menuChat = null
                        open("Starting a side chat…") { client.bionicSideChatIn(p.id, chat.id) }
                    }) { Text("New side chat") }
                    TextButton(onClick = { menuChat = null }) { Text("Cancel", color = Gray) }
                }
            },
        )
    }

    renameChat?.let { (p, chat) ->
        var name by remember(chat.id) { mutableStateOf(chat.name) }
        AlertDialog(
            onDismissRequest = { if (busy == null) renameChat = null },
            containerColor = Surface,
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(120) }, label = { Text("Name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busy == null && name.isNotBlank(),
                    onClick = {
                        renameChat = null
                        act("Renaming in Bionic…") { client.bionicRenameChat(p.id, chat.id, name.trim()) }
                    },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameChat = null }, enabled = busy == null) { Text("Cancel") } },
        )
    }

    moveChat?.let { (p, chat) ->
        MoveChatDialog(
            projects = catalog?.projects.orEmpty(),
            currentProject = p,
            chatName = chat.name,
            busy = busy != null,
            onMove = { dest -> moveChat = null; act("Moving to ${dest.name}…") { client.bionicMoveChat(p.id, chat.id, dest.id) } },
            onDismiss = { if (busy == null) moveChat = null },
        )
    }
}

/** Pick the destination project for a Bionic chat move. Bionic re-IDs the chat on a cross-project move. */
@Composable
private fun MoveChatDialog(
    projects: List<BionicProject>,
    currentProject: BionicProject,
    chatName: String,
    busy: Boolean,
    onMove: (dest: BionicProject) -> Unit,
    onDismiss: () -> Unit,
) {
    val others = projects.filter { it.id != currentProject.id }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        containerColor = Surface,
        title = { Text("Move \u201c${chatName}\u201d to…") },
        text = {
            Column {
                if (others.isEmpty()) {
                    Text("There is no other project to move it to.", color = Gray, fontSize = 13.sp)
                } else {
                    others.forEach { dest ->
                        Text(
                            dest.name,
                            Modifier.fillMaxWidth().clickable(enabled = !busy) { onMove(dest) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        HorizontalDivider(color = SurfaceHigh)
                    }
                }
                Text("Moving re-IDs the chat in Bionic. The conversation itself is unchanged.", color = Gray, fontSize = 11.sp)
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
            runCatching { client.listDir(path) }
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
                        runCatching { client.bionicNewProject(name.trim(), folder.trim()) }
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
