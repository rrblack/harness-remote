package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.BIONIC_FALLBACK_EFFORTS
import dev.kyleporter.harnessremote.net.BionicCatalog
import dev.kyleporter.harnessremote.net.DirListing
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.saneModelNames
import kotlinx.coroutines.launch
import dev.kyleporter.harnessremote.net.EFFORT_LEVELS
import dev.kyleporter.harnessremote.net.ModelCatalog
import dev.kyleporter.harnessremote.net.childPath
import dev.kyleporter.harnessremote.net.providerLabel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionSettingsDialog(
    client: BridgeClient,
    harnessModels: List<String>,
    apiModels: List<String>? = null,
    defaultModel: String = "",
    showEffort: Boolean,
    showReviewer: Boolean,
    reviewOn: Boolean,
    reviewModel: String,
    currentModel: String,
    currentProvider: String,
    currentEffort: String,
    busy: Boolean,
    bionic: Boolean = false,
    cwd: String = "",
    /** The harness's default effort, selected while the session has none (vibe: high). */
    defaultEffort: String = "",
    /** Effort levels this harness accepts; null = [EFFORT_LEVELS]. */
    effortLevels: List<String>? = null,
    /** Bionic: levels a new chat may use, as last reported in hello (the section asks Bionic itself too). */
    bionicEffortLevels: List<String>? = null,
    /** Bionic "new chat with…": the request is in flight / why it failed (shown inside this dialog). */
    bionicCreating: Boolean = false,
    bionicError: String? = null,
    onBionicNewChat: (model: String, effort: String) -> Unit = { _, _ -> },
    onBionicDownload: (path: String) -> Unit = {},
    /** Bionic chats only: sets the per-chat approval method (Bionic shell mode). */
    onApprovalMode: ((mode: String) -> Unit)? = null,
    /** Bionic chats only: sets this chat's effort IN PLACE (Bionic setSessionModel) - no new chat needed. */
    onBionicEffort: ((level: String) -> Unit)? = null,
    /** Bionic: the chat's real current approval method as reported by the bridge ("" = unknown). */
    bionicApprovalMode: String = "",
    /** Bionic: the chat's effort as Bionic reports it ("" = default or unknown). */
    bionicCurrentEffort: String = "",
    onDismiss: () -> Unit,
    onModel: (model: String, provider: String) -> Unit,
    onEffort: (level: String) -> Unit,
    onReview: (enabled: Boolean, model: String?, provider: String?) -> Unit,
) {
    var catalog by remember { mutableStateOf<ModelCatalog?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var approvalSel by remember { mutableStateOf<String?>(null) }
    var bionicEffortSel by remember { mutableStateOf<String?>(null) } // optimistic highlight for the effort chips
    var bionicCatalog by remember { mutableStateOf<BionicCatalog?>(null) }
    var bionicModelsErr by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { client.models() }.onSuccess { catalog = it }.onFailure { failed = it.message }
    }
    LaunchedEffect(bionic) {
        if (!bionic) return@LaunchedEffect
        runCatching { parseBionicList(client.bionicList()) }
            .onSuccess { bionicCatalog = it }
            .onFailure { bionicModelsErr = it.message ?: "Could not read Bionic's models" }
    }
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f))

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        title = { Text("Session settings") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (bionic && onApprovalMode != null) {
                    // Per-chat approval method (Bionic shell mode), the phone-side twin of the desktop
                    // composer's dropdown. The write goes bridge -> driver -> Bionic sessionConfig, so it
                    // takes effect in the desktop app immediately too. The dialog fetches the chat's real
                    // mode when it opens (driver chat-status probe), so the current chip is highlighted.
                    Text("APPROVAL METHOD", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    val currentApproval = approvalSel ?: bionicApprovalMode
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("off" to "Off", "manualReview" to "Manual review", "autoReview" to "Auto review", "allowAll" to "Allow all").forEach { (value, label) ->
                            FilterChip(
                                selected = currentApproval == value,
                                onClick = { approvalSel = value; onApprovalMode(value) },
                                label = { Text(label, fontSize = 12.sp) },
                                colors = chipColors,
                            )
                        }
                    }
                    Text("How command approvals are handled for this chat. Off means the guard alone decides and no confirm card appears.", color = Gray, fontSize = 11.sp)
                }
                if (bionic && onBionicEffort != null) {
                    // The chat's own effort, changed IN PLACE via Bionic setSessionModel - no new chat needed.
                    // Same optimistic pattern as approvalSel: the tap highlights immediately, the bridge write follows.
                    Text("EFFORT", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    val currentBionicEffort = bionicEffortSel ?: bionicCurrentEffort
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (bionicEffortLevels?.ifEmpty { null } ?: BIONIC_FALLBACK_EFFORTS).forEach { level ->
                            FilterChip(
                                selected = currentBionicEffort == level,
                                onClick = { bionicEffortSel = level; onBionicEffort(level) },
                                label = { Text(level, fontSize = 12.sp) },
                                colors = chipColors,
                            )
                        }
                    }
                    Text(
                        if (bionicCurrentEffort.isNotBlank()) "How much this chat's model thinks. Applies right away - no new chat." else "This chat uses Bionic's default effort. Tap a level to set one - it applies right away.",
                        color = Gray, fontSize = 11.sp,
                    )
                }
                if (bionic) {
                    // The chat's own model, changed IN PLACE via Bionic setSessionModel - same pattern as the
                    // effort chips and the cloud harness MODEL section: the conversation carries over.
                    Text("MODEL", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    val knownBionic = bionicCatalog?.let { saneModelNames(it.sessionsByProject.values.flatten().map { chat -> chat.model }, it.externalModels) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (knownBionic ?: emptyList()).forEach { m ->
                            FilterChip(
                                selected = currentModel == m,
                                onClick = { if (currentModel != m) onModel(m, "") },
                                label = { Text(m, fontSize = 12.sp) },
                                colors = chipColors,
                            )
                        }
                    }
                    if (knownBionic == null) Text(bionicModelsErr ?: "Loading models…", color = Gray, fontSize = 12.sp)
                    Text(
                        if (busy) "The new model answers from the next message; a cold model loads first. The conversation carries over."
                        else "Switches right away: the new model answers the next message and the conversation carries over.",
                        color = Gray, fontSize = 11.sp,
                    )
                }
                if (bionic) BionicSection(client, cwd, busy, bionicEffortLevels, bionicCatalog, bionicModelsErr, bionicCreating, bionicError, onBionicNewChat, onBionicDownload)
                if (apiModels != null) {
                    // Cloud API models (vibe): switched in place, like /model on the PC. The bridge forwards it live.
                    Text("MODEL", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    val selectedModel = currentModel.ifBlank { defaultModel }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        apiModels.forEach { m ->
                            FilterChip(
                                selected = selectedModel == m,
                                onClick = { if (selectedModel != m) onModel(m, "") },
                                label = { Text(m, fontSize = 12.sp) },
                                colors = chipColors,
                            )
                        }
                    }
                    Text(
                        if (busy) "The new model answers from the next message. The conversation carries over."
                        else "Switches right away. The conversation carries over.",
                        color = Gray, fontSize = 11.sp,
                    )
                }
                if (showEffort) {
                    Text("EFFORT", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (effortLevels ?: EFFORT_LEVELS).forEach { level ->
                            FilterChip(
                                selected = currentEffort.ifBlank { defaultEffort.ifBlank { "medium" } } == level,
                                onClick = { onEffort(level) },
                                label = { Text(level, fontSize = 12.sp) },
                                colors = chipColors,
                            )
                        }
                    }
                    Text("How much the model thinks before answering. Applies right away.", color = Gray, fontSize = 11.sp)
                }
                if (showReviewer) {
                    Text("REVIEWER", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Check each command and file change before it runs",
                            color = OffWhite, fontSize = 13.sp, modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = reviewOn, onCheckedChange = { onReview(it, null, null) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = OffWhite),
                        )
                    }
                    if (reviewOn) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = reviewModel.isBlank(),
                                onClick = { onReview(true, "", null) },
                                label = { Text("Same as session", fontSize = 12.sp) },
                                colors = chipColors,
                            )
                            catalog?.models?.filter { it.provider in harnessModels }?.forEach { m ->
                                FilterChip(
                                    selected = m.name == reviewModel,
                                    onClick = { onReview(true, m.name, m.provider) },
                                    label = { Text(m.name, fontSize = 12.sp) },
                                    colors = chipColors,
                                )
                            }
                        }
                        Text("A smaller, faster model works well as the reviewer.", color = Gray, fontSize = 11.sp)
                    }
                }
                if (harnessModels.isNotEmpty() && !bionic && apiModels == null) {
                    Text("MODEL", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    when (val cat = catalog) {
                        null -> Text(failed ?: "Loading models…", color = Gray, fontSize = 13.sp)
                        else -> harnessModels.forEach { p ->
                            val list = cat.models.filter { it.provider == p }
                            Text(providerLabel(p), color = OffWhite, fontSize = 13.sp)
                            cat.errors[p]?.let { Text(it, color = Gray, fontSize = 11.sp) }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                list.forEach { m ->
                                    FilterChip(
                                        selected = m.name == currentModel && p == currentProvider,
                                        onClick = { onModel(m.name, p) },
                                        label = { Text(m.name + if (m.vision) " · vision" else "", fontSize = 12.sp) },
                                        colors = chipColors,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (busy) "A new model takes over after the current step finishes. The conversation carries over."
                        else "Switching keeps the conversation. Pick a vision model to send photos.",
                        color = Gray, fontSize = 11.sp,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

private fun fmtSize(b: Long): String = when {
    b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0)
    b >= 1_024 -> "${b / 1_024} KB"
    else -> "$b B"
}

/**
 * Starts a NEW chat in the same project with the chosen model and/or effort. The open chat itself can now
 * switch both in place (the MODEL and EFFORT sections above), so this is only for a fresh history. The model
 * chips are the models already in use in Bionic on this computer; the effort chips are only the levels this
 * Bionic accepts for a new chat (it reports them on bionic-list), so nothing offered here gets dropped.
 * The file browser lists a folder's files and taps one to download it through the bridge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BionicSection(
    client: BridgeClient,
    cwd: String,
    busy: Boolean,
    helloEffortLevels: List<String>?,
    catalog: BionicCatalog?,
    modelsErr: String?,
    creating: Boolean,
    createError: String?,
    onNewChat: (model: String, effort: String) -> Unit,
    onDownload: (path: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var model by remember { mutableStateOf("") }
    var effort by remember { mutableStateOf("") }
    // Models offered as chips: usable models in use in Bionic, plus Bionic's enabled external API
    // models (e.g. a local Basalt engine) which no existing chat shows. Stale names are filtered out.
    val knownModels = catalog?.let { saneModelNames(it.sessionsByProject.values.flatten().map { chat -> chat.model }, it.externalModels) }
    val levels = catalog?.effortLevels?.ifEmpty { null } ?: helloEffortLevels ?: BIONIC_FALLBACK_EFFORTS
    LaunchedEffect(levels) { if (effort.isNotEmpty() && effort !in levels) effort = "" } // never keep a level this Bionic would drop

    Text("NEW CHAT WITH…", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Text("This starts a NEW chat with a fresh history. The open chat keeps its model and effort above (both change in place); use this only when you want a separate conversation.", color = Gray, fontSize = 11.sp)
    when (val m = knownModels) {
        null -> Text(modelsErr ?: "Loading models…", color = Gray, fontSize = 13.sp)
        else -> if (m.isEmpty()) {
            Text("No model in Bionic yet. Type one below.", color = Gray, fontSize = 12.sp)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                m.forEach { id ->
                    FilterChip(
                        selected = model == id,
                        onClick = { model = if (model == id) "" else id },
                        enabled = !creating,
                        label = { Text(id, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
                    )
                }
            }
        }
    }
    androidx.compose.material3.OutlinedTextField(
        value = model, onValueChange = { model = it }, label = { Text("Model id (publisher/name)") },
        singleLine = true, enabled = !creating, modifier = Modifier.fillMaxWidth(),
    )
    Text("EFFORT (NEW CHAT)", color = Gray, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        levels.forEach { level ->
            FilterChip(
                selected = effort == level,
                onClick = { effort = if (effort == level) "" else level },
                enabled = !creating,
                label = { Text(level, fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Red.copy(alpha = 0.25f)),
            )
        }
    }
    val choice = listOf(model.trim(), effort).filter { it.isNotBlank() }.joinToString(" · ")
    TextButton(enabled = !creating && choice.isNotEmpty(), onClick = { onNewChat(model.trim(), effort) }) {
        if (creating) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = OffWhite)
        else Text(if (choice.isEmpty()) "New chat with…" else "New chat with $choice", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    createError?.let { Text(it, color = Red, fontSize = 12.sp) }

    Text("DOWNLOAD A FILE FROM THE COMPUTER", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    var path by remember { mutableStateOf(cwd) }
    var listing by remember { mutableStateOf<DirListing?>(null) }
    var dErr by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.OutlinedTextField(
        value = path, onValueChange = { path = it }, label = { Text("Folder or file") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            TextButton(onClick = {
                scope.launch {
                    dErr = null
                    runCatching { client.listDir(path.trim().ifBlank { null }) }
                        .onSuccess { listing = it }
                        .onFailure { dErr = it.message }
                }
            }) { Text("List") }
        },
    )
    listing?.let { l ->
        if (l.files.isEmpty()) {
            Text("No files in ${l.path}", color = Gray, fontSize = 12.sp)
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                items(l.files, key = { it.name }) { f ->
                    Text(
                        "${f.name} · ${fmtSize(f.size)}",
                        Modifier.fillMaxWidth().clickable { onDownload(childPath(l.path, f.name)) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text("Tap a file to download it to the phone.", color = Gray, fontSize = 11.sp)
        }
    }
    dErr?.let { Text(it, color = Red, fontSize = 12.sp) }
    TextButton(enabled = !busy && path.isNotBlank(), onClick = { onDownload(path.trim()) }) { Text("Download this path") }
}
