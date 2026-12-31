package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.Hub
import dev.kyleporter.harnessremote.Route
import dev.kyleporter.harnessremote.net.BionicCatalog
import dev.kyleporter.harnessremote.net.BIONIC_FALLBACK_EFFORTS
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.levelsFor
import dev.kyleporter.harnessremote.net.offeredModels
import dev.kyleporter.harnessremote.net.DirListing
import dev.kyleporter.harnessremote.net.ModelCatalog
import dev.kyleporter.harnessremote.net.providerLabel
import dev.kyleporter.harnessremote.net.baseName
import dev.kyleporter.harnessremote.net.childPath
import dev.kyleporter.harnessremote.net.completionTarget
import dev.kyleporter.harnessremote.net.isFilesystemRoot
import dev.kyleporter.harnessremote.net.rankFolders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewSessionScreen(hub: Hub, client: BridgeClient) {
    val hello by client.hello.collectAsState()
    val scope = rememberCoroutineScope()
    val harnesses = hello?.harnesses.orEmpty()
    // Bionic first when it is available: it is the harness Kyle starts chats from, and the others
    // (pi, aider, ...) are fallbacks.
    var harnessId by remember { mutableStateOf(harnesses.firstOrNull { it.id == "bionic" && it.available }?.id ?: harnesses.firstOrNull { it.available }?.id) }
    var catalog by remember { mutableStateOf<ModelCatalog?>(null) }
    var model by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf("") }
    var startingLms by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<DirListing?>(null) }
    var askPermission by remember { mutableStateOf(true) }
    var review by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var folderError by remember { mutableStateOf<String?>(null) }
    var typedPath by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<String>?>(null) }
    var busy by remember { mutableStateOf(false) }

    val recent = remember { hub.recentFolders(client.server.id) }

    fun browse(path: String?, fallback: Boolean = false) {
        scope.launch {
            runCatchingCancellable { client.listDir(path) }
                .onSuccess { listing = it; folderError = null; typedPath = "" }
                .onFailure { if (fallback) browse(null) else folderError = it.message }
        }
    }

    // Folders matching what is typed, refreshed as you type: a bare name filters the open folder,
    // a path like C:\Prog lists C:\ and keeps the folders that start with "Prog".
    LaunchedEffect(typedPath, listing?.path) {
        val target = completionTarget(typedPath, listing?.path)
        if (target == null) { suggestions = null; return@LaunchedEffect }
        delay(150)
        val dir = runCatchingCancellable { client.listDir(target.first) }.getOrNull()
        suggestions = dir?.let { d -> rankFolders(d.dirs, target.second).take(40).map { childPath(d.path, it) } }.orEmpty()
    }

    fun openTyped() {
        val target = completionTarget(typedPath, listing?.path) ?: return
        browse(if (target.second.isEmpty()) target.first else suggestions?.firstOrNull() ?: childPath(target.first, target.second))
    }

    LaunchedEffect(hello) {
        if (harnessId == null) harnessId = hello?.harnesses?.firstOrNull { it.id == "bionic" && it.available }?.id ?: hello?.harnesses?.firstOrNull { it.available }?.id
    }
    LaunchedEffect(Unit) {
        browse(recent.firstOrNull(), fallback = true)
        catalog = runCatchingCancellable { client.models() }.getOrElse { error = it.message; ModelCatalog(emptyList(), emptyMap(), false) }
    }

    val harness = harnesses.find { it.id == harnessId }
    val isBionic = harness?.id == "bionic"
    // Seed from the shared Bionic catalog the Chats list keeps warm: the screen is ready the instant
    // it opens instead of waiting seconds on a fresh bionic-list round trip. A background fetch still
    // runs underneath so projects or models added on the PC show up.
    // The last model picked on this screen (and its remembered effort) is the default selection, not
    // the built-in Qwen/Basalt pick. Cleared once the user touches the model before the fresh list lands.
    val savedModel = remember { hub.savedNewChatModel() }
    var modelTouched by remember { mutableStateOf(false) }
    val seedCatalog = hub.bionicCatalog.value
    var bCatalog by remember { mutableStateOf<BionicCatalog?>(seedCatalog) }
    var bProject by remember { mutableStateOf(seedCatalog?.defaultProjectId()) }
    var bModel by remember {
        mutableStateOf(
            savedModel?.takeIf { it.isNotBlank() && (seedCatalog == null || it in seedCatalog.offeredModels()) }
                ?: seedCatalog?.let { defaultNewChatModel(it) } ?: ""
        )
    }
    var bEffort by remember { mutableStateOf("") }
    var bErr by remember { mutableStateOf<String?>(null) }
    var listLanded by remember { mutableStateOf(false) }
    LaunchedEffect(isBionic) {
        if (!isBionic) return@LaunchedEffect
        runCatchingCancellable { parseBionicList(client.bionicList()) }
            .onSuccess { c ->
                val sorted = c.copy(projects = c.projects.sortedBy { p -> if (p.name == "No Project") 1 else 0 })
                bCatalog = sorted
                hub.bionicCatalog.value = sorted // keep the shared cache fresh for the Chats list and Projects tab
                if (bProject == null) bProject = sorted.defaultProjectId()
                // Default model: the last one picked if Bionic still offers it, else the built-in pick.
                if (!modelTouched && !listLanded) {
                    val offered = sorted.offeredModels()
                    bModel = savedModel?.takeIf { it in offered } ?: defaultNewChatModel(sorted)
                }
                listLanded = true
            }
            .onFailure { if (bCatalog == null) bErr = it.message ?: "Could not read Bionic's projects" }
    }
    // The effort chip preselects the level Kyle last picked for this model (here or in a chat's
    // settings), so a new chat starts on his usual effort. Keyed off the model, not the chip, so
    // tapping the selected chip to clear it still works; a level the model would drop is never
    // offered selected.
    LaunchedEffect(bModel, bCatalog, harness) {
        val levels = bCatalog?.levelsFor(bModel) ?: bCatalog?.effortLevels?.ifEmpty { null } ?: harness?.effortLevels ?: BIONIC_FALLBACK_EFFORTS
        val remembered = hub.lastEffortFor(bModel)
        bEffort = if (remembered.isNotEmpty() && remembered in levels) remembered else ""
    }

    LaunchedEffect(harnessId, catalog) {
        val providers = harness?.models ?: return@LaunchedEffect
        if (provider !in providers) provider = providers.first()
        val known = catalog?.models.orEmpty().filter { it.provider in providers }
        if (known.none { it.name == model && it.provider == provider }) {
            known.minByOrNull { providers.indexOf(it.provider) }?.let { model = it.name; provider = it.provider }
        }
    }

    Scaffold(
        containerColor = Black,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { hub.route.value = Route.Sessions }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = { Text("New session") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding(),
        ) {
            // The form scrolls; the Start button below is pinned to the bottom of the screen.
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            // A compact picker instead of one card per harness: the list runs a dozen deep and pushed
            // everything else off the screen. Bionic (where Kyle's Basalt models run) is preselected.
            Section("Harness")
            var harnessMenu by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(BorderStroke(1.dp, Surface), RoundedCornerShape(10.dp))
                        .background(Surface, RoundedCornerShape(10.dp))
                        .clickable { harnessMenu = true }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(harness?.name ?: "Harness", fontWeight = FontWeight.SemiBold, color = OffWhite)
                        harness?.let { h ->
                            val mode = if (h.mode == "interactive") "interactive" else "per message"
                            Text(
                                if (h.description.isNotBlank()) "$mode · ${h.description}" else mode,
                                color = Gray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(Icons.Filled.ArrowDropDown, "Pick a harness", tint = Gray)
                }
                DropdownMenu(
                    expanded = harnessMenu,
                    onDismissRequest = { harnessMenu = false },
                    modifier = Modifier.fillMaxWidth(0.9f),
                ) {
                    harnesses.forEach { h ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(h.name, color = if (h.available) OffWhite else Gray, modifier = Modifier.weight(1f))
                                    Text(if (h.mode == "interactive") "interactive" else "per message", color = Gray, fontSize = 11.sp)
                                }
                            },
                            onClick = { harnessId = h.id; harnessMenu = false },
                            enabled = h.available,
                            trailingIcon = { if (h.id == harnessId) Icon(Icons.Filled.Check, null, tint = Red) },
                        )
                    }
                }
            }
            val providers = harness?.models
            if (providers != null) {
                Section("Model")
                when (val cat = catalog) {
                    null -> Text("Asking LM Studio and Ollama…", color = Gray, fontSize = 13.sp)
                    else -> providers.forEach { p ->
                        val list = cat.models.filter { it.provider == p }
                        Text(providerLabel(p), color = OffWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        cat.errors[p]?.let { msg ->
                            Text(msg, color = Gray, fontSize = 12.sp)
                            if (p == "lmstudio" && cat.lms) {
                                TextButton(enabled = !startingLms, onClick = {
                                    startingLms = true
                                    scope.launch {
                                        runCatchingCancellable { client.startLmStudio() }
                                            .onSuccess { catalog = it }
                                            .onFailure { error = it.message }
                                        startingLms = false
                                    }
                                }) { Text(if (startingLms) "Starting LM Studio server…" else "Start LM Studio server", color = Red) }
                            }
                        }
                        if (list.isEmpty() && cat.errors[p] == null) Text("No models downloaded", color = Gray, fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            list.forEach { info ->
                                FilterChip(
                                    selected = model == info.name && provider == p,
                                    onClick = { model = info.name; provider = p },
                                    label = { Text(info.name + if (info.params.isNotBlank()) " · ${info.params}" else "", fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                                )
                            }
                        }
                    }
                }
                if (providers.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Served by", color = Gray, fontSize = 12.sp)
                        providers.forEach { p ->
                            FilterChip(
                                selected = provider == p,
                                onClick = { provider = p },
                                label = { Text(providerLabel(p), fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = model, onValueChange = { model = it.trim() },
                    label = { Text("Model name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }

            if (harness?.mode == "rpc" && !isBionic) {
                Section("Permissions")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ask before commands and edits", color = OffWhite, fontSize = 14.sp)
                        Text(
                            if (askPermission) "You approve every command and file change from the phone. Reads and searches run without asking."
                            else "Commands and edits run without asking. Deletes still always ask, and deletes of your user folders are always blocked.",
                            color = Gray, fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = askPermission, onCheckedChange = { askPermission = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = OffWhite),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reviewer", color = OffWhite, fontSize = 14.sp)
                        Text(
                            "A second pass by the model checks each command and file change against your request before it runs. A concern always asks you first. Adds a few seconds per command.",
                            color = Gray, fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = review, onCheckedChange = { review = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = OffWhite),
                    )
                }
            }

            if (isBionic) {
                Section("Bionic project")
                val bc = bCatalog
                when {
                    bErr != null -> Text(bErr!!, color = Red, fontSize = 13.sp)
                    bc == null -> Text("Loading Bionic's projects…", color = Gray, fontSize = 13.sp)
                    else -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            bc.projects.forEach { p ->
                                FilterChip(
                                    selected = bProject == p.id,
                                    onClick = { bProject = p.id },
                                    label = { Text(p.name, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                                )
                            }
                        }
                        Section("Model (optional)")
                        val offered = bc.offeredModels()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            offered.forEach { m ->
                                FilterChip(
                                    selected = bModel == m,
                                    onClick = {
                                        modelTouched = true
                                        bModel = if (bModel == m) "" else m
                                        if (bModel.isNotEmpty()) hub.rememberNewChatModel(bModel)
                                    },
                                    label = { Text(m, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                                )
                            }
                        }
                        OutlinedTextField(
                            value = bModel, onValueChange = { modelTouched = true; bModel = it },
                            label = { Text("Model name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        Section("Effort (optional)")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            (bCatalog?.levelsFor(bModel) ?: bCatalog?.effortLevels?.ifEmpty { null } ?: harness?.effortLevels?.ifEmpty { null } ?: BIONIC_FALLBACK_EFFORTS).forEach { level ->
                                FilterChip(
                                    selected = bEffort == level,
                                    onClick = {
                                        bEffort = if (bEffort == level) "" else level
                                        hub.rememberEffort(bModel, bEffort)
                                    },
                                    label = { Text(level, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                                )
                            }
                        }
                        Text("You can change the model later in the chat's settings, in place - the conversation carries over. Effort can be changed there too.", color = Gray, fontSize = 11.sp)
                    }
                }
            } else {
            Section("Project folder")
            if (recent.isNotEmpty()) {
                Text("Recent", color = Gray, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    recent.forEach { r ->
                        FilterChip(
                            selected = listing?.path == r,
                            onClick = { browse(r) },
                            label = { Text(baseName(r), fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                        )
                    }
                }
            }
            listing?.let { l ->
                val roots = hello?.roots.orEmpty()
                FlowRow(verticalArrangement = Arrangement.Center) {
                    pathCrumbs(l.path).forEachIndexed { i, (label, full) ->
                        val allowed = roots.any { root -> full.length >= root.trimEnd('/', '\\').length && full.startsWith(root.trimEnd('/', '\\'), ignoreCase = true) }
                        if (i > 0) Text(" › ", color = Gray, fontSize = 12.sp)
                        Text(
                            label, fontFamily = Mono, fontSize = 12.sp,
                            color = if (full == l.path) OffWhite else if (allowed) Red else Gray,
                            modifier = Modifier.clickable(enabled = allowed && full != l.path) { browse(full) },
                        )
                    }
                }
                if (l.parent == null && !isFilesystemRoot(l.path)) {
                    val v = hello?.version.orEmpty()
                    val old = v.split('.').mapNotNull { it.toIntOrNull() }.let { (it.getOrElse(0) { 0 } * 1000 + it.getOrElse(1) { 0 }) * 1000 + it.getOrElse(2) { 0 } } < 9001
                    Text(
                        if (old) "Can't go above this folder: the bridge on your PC is version ${v.ifBlank { "unknown" }}, which only allows ${roots.joinToString()}. Close its window, start the new harness-bridge.mjs, and the whole drive opens up."
                        else "Can't go above this folder: the bridge only allows ${roots.joinToString()}. Set \"roots\": \"all\" in .harness-remote\\config.json on your PC and restart the bridge to open the whole drive.",
                        color = Amber, fontSize = 12.sp,
                    )
                }
                if (l.drives.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        l.drives.forEach { d ->
                            FilterChip(
                                selected = l.path.startsWith(d, ignoreCase = true),
                                onClick = { browse(d) },
                                label = { Text(d.trimEnd('\\', '/'), fontSize = 12.sp, fontFamily = Mono) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = typedPath,
                    onValueChange = { typedPath = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontFamily = Mono, fontSize = 13.sp),
                    placeholder = { Text("Type a folder name or a path, e.g. C:\\Prog…", fontSize = 13.sp, color = Gray) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { openTyped() }),
                    trailingIcon = {
                        if (typedPath.isNotBlank()) IconButton(onClick = { openTyped() }) { Icon(Icons.Filled.Check, "Open this path", tint = Red) }
                    },
                )
                folderError?.let { Text(it, color = Red, fontSize = 12.sp) }
                Text(
                    "Selected: ${l.path}${if (l.git) "  (git repo)" else ""} · tap a folder below to open it",
                    color = Gray, fontSize = 11.sp,
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 320.dp).background(Surface, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState()),
                ) {
                    val matches = suggestions
                    if (typedPath.isNotBlank() && matches != null) {
                        matches.forEach { full ->
                            val parent = full.trimEnd('/', '\\').dropLast(baseName(full).length)
                            Row(
                                Modifier.fillMaxWidth().clickable { browse(full) }.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("${baseName(full)}/", fontFamily = Mono, fontSize = 13.sp, color = OffWhite)
                                Text("  $parent", fontFamily = Mono, fontSize = 11.sp, color = Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (matches.isEmpty()) Text("No folders match", Modifier.padding(12.dp), color = Gray, fontSize = 13.sp)
                    } else {
                        l.parent?.let { parent ->
                            DirRow("↑  up to ${baseName(parent)}") { browse(parent) }
                        }
                        l.dirs.forEach { d -> DirRow("$d/") { browse(childPath(l.path, d)) } }
                        if (l.dirs.isEmpty()) Text("No subfolders", Modifier.padding(12.dp), color = Gray, fontSize = 13.sp)
                    }
                }
            } ?: Text(folderError ?: "Loading…", color = if (folderError != null) Red else Gray)
            }

            error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }

            // Start lives pinned at the bottom of the screen, never below the fold: however many
            // chips the project, model and effort lists add, the tap is always one reach away.
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 8.dp),
            ) {
                Button(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    enabled = !busy && harness?.available == true && (if (isBionic) bProject != null else listing != null) && (!harness.requiresModel || model.isNotBlank()),
                    onClick = {
                        val h = harness ?: return@Button
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                if (isBionic) {
                                    val proj = bProject ?: return@launch
                                    // Remember this screen's pick so the next New session starts on it (model + effort).
                                    hub.rememberNewChatModel(bModel.trim())
                                    hub.rememberEffort(bModel.trim(), bEffort)
                                    val s = client.bionicCreate(proj, bModel.trim(), bEffort)
                                    hub.route.value = Route.Session(s.id)
                                } else {
                                    val dir = listing?.path ?: return@launch
                                    val s = client.create(h.id, dir, if (h.models != null) model else "", if (h.models != null) provider else "", "", askPermission, review)
                                    hub.rememberFolder(client.server.id, dir)
                                    hub.route.value = Route.Session(s.id)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    val bProj = if (isBionic) bCatalog?.projects?.find { it.id == bProject } else null
                    // The project-less bucket is not really a project: say just "Start new chat", not "Start in No Project".
                    val noProject = bProj?.id == "default-project-identifier" || bProj?.name == "No Project"
                    val dest = if (isBionic) bProj?.name else listing?.path?.let(::baseName)
                    Text(if (isBionic && noProject) "Start new chat" else if (isBionic) "Start in $dest" else "Start in ${dest ?: "…"}")
                }
                TextButton(onClick = { hub.route.value = Route.Sessions }, modifier = Modifier.fillMaxWidth()) { Text("Cancel", color = Gray) }
            }
        }
    }
}

private fun pathCrumbs(path: String): List<Pair<String, String>> {
    val windows = '\\' in path && '/' !in path
    val sep = if (windows) '\\' else '/'
    var acc = if (windows) "" else "/"
    return path.split('/', '\\').filter { it.isNotEmpty() }.mapIndexed { i, part ->
        acc = when {
            windows && i == 0 -> "$part\\"
            acc.endsWith(sep) -> acc + part
            else -> "$acc$sep$part"
        }
        part to acc
    }
}

// A new chat always defaults to the project-less bucket ("No Project"), never whatever named
// project happens to sort first (the catalog keeps recency order with "No Project" last).
private fun BionicCatalog.defaultProjectId(): String? =
    projects.firstOrNull { it.id == "default-project-identifier" || it.name == "No Project" }?.id
        ?: projects.firstOrNull()?.id

// Start a new chat on Kyle's Basalt engine instead of a blank model (Bionic would fill its own
// default otherwise). Prefer the Qwen4 pack among the Basalt models on offer.
private fun defaultNewChatModel(c: BionicCatalog): String {
    val offered = c.offeredModels()
    val basalt = offered.filter { it.contains("Basalt", ignoreCase = true) }
    return basalt.firstOrNull { it.contains("Qwen", ignoreCase = true) } ?: basalt.firstOrNull() ?: ""
}

@Composable
private fun Section(text: String) {
    Text(text.uppercase(), color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun DirRow(name: String, onClick: () -> Unit) {
    Text(
        name,
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        fontFamily = Mono, fontSize = 13.sp,
    )
}
