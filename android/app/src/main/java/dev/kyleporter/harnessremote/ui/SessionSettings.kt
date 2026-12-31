package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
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
import dev.kyleporter.harnessremote.net.ContextUsage
import dev.kyleporter.harnessremote.net.contextUsageLong
import dev.kyleporter.harnessremote.net.BionicCatalog
import dev.kyleporter.harnessremote.net.DirListing
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.offeredModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import dev.kyleporter.harnessremote.net.EFFORT_LEVELS
import dev.kyleporter.harnessremote.net.ModelCatalog
import dev.kyleporter.harnessremote.net.childPath
import dev.kyleporter.harnessremote.net.levelsFor
import dev.kyleporter.harnessremote.net.providerLabel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionSettingsDialog(
    client: BridgeClient,
    harnessModels: List<String>,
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
    /** Effort levels this harness accepts; null = [EFFORT_LEVELS]. */
    effortLevels: List<String>? = null,
    /** Bionic: levels a new chat may use, as last reported in hello (the section asks Bionic itself too). */
    bionicEffortLevels: List<String>? = null,
    /** Suspending: BionicSection shows a failure inline instead of a snackbar hidden behind the dialog. */
    onBionicDownload: (suspend (path: String) -> Unit) = {},
    /** Bionic chats only: sets the per-chat approval method (Bionic shell mode). Suspends so the dialog
     *  can revert its optimistic highlight and show the failure inside the dialog when the write fails. */
    onApprovalMode: (suspend (mode: String) -> Unit)? = null,
    /** Bionic chats only: sets this chat's effort IN PLACE (Bionic setSessionModel) - no new chat needed. */
    onBionicEffort: (suspend (level: String) -> Unit)? = null,
    /** Bionic: the chat's real current approval method as reported by the bridge ("" = unknown). */
    bionicApprovalMode: String = "",
    /** Bionic: the chat's effort as Bionic reports it ("" = default or unknown). */
    bionicCurrentEffort: String = "",
    /** Bionic: live token usage (used vs the model's context window), null until the first read lands. */
    contextUsage: ContextUsage? = null,
    onDismiss: () -> Unit,
    /** Suspending: a failed write shows its error inside this dialog instead of on a snackbar behind it. */
    onModel: suspend (model: String, provider: String) -> Unit,
    onEffort: suspend (level: String) -> Unit,
    onReview: suspend (enabled: Boolean, model: String?, provider: String?) -> Unit,
) {
    var catalog by remember { mutableStateOf<ModelCatalog?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var approvalSel by remember { mutableStateOf<String?>(null) }
    var bionicEffortSel by remember { mutableStateOf<String?>(null) } // optimistic highlight for the effort chips
    // A failed in-place write used to leave the chip highlighted as if it had worked (the snackbar
    // rendered behind the dialog): the selection now reverts and the error shows here.
    val scope = rememberCoroutineScope()
    var actionError by remember { mutableStateOf<String?>(null) }
    // Runs one settings write, reporting its failure inside the dialog (the screen's snackbar renders
    // behind a dialog window, so an error shown there was invisible while the dialog stayed open).
    fun runAction(block: suspend () -> Unit) {
        actionError = null
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                actionError = e.message ?: "That setting could not be changed"
            }
        }
    }
    // Seed from the last bionic-list the client saw (SessionsScreen fills it on connect), so the
    // chips and effort tiers are there on the first frame; the fetch below refreshes behind the seed
    // and only reports an error when there was nothing to seed from.
    var bionicCatalog by remember { mutableStateOf(client.cachedBionicList()?.let { runCatchingCancellable { parseBionicList(it) }.getOrNull() }) }
    var bionicModelsErr by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatchingCancellable { client.models() }.onSuccess { catalog = it }.onFailure { failed = it.message }
    }
    LaunchedEffect(bionic) {
        if (!bionic) return@LaunchedEffect
        runCatchingCancellable { parseBionicList(client.bionicList()) }
            .onSuccess { bionicCatalog = it }
            .onFailure { if (bionicCatalog == null) bionicModelsErr = it.message ?: "Could not read Bionic's models" }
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
                actionError?.let { Text(it, color = Red, fontSize = 12.sp) }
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
                                onClick = {
                                    val prev = approvalSel
                                    approvalSel = value
                                    actionError = null
                                    scope.launch {
                                        try { onApprovalMode(value) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                                            approvalSel = prev
                                            actionError = e.message ?: "Could not update the approval method"
                                        }
                                    }
                                },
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
                    // The chips are the selected model's own tiers (Bionic's settings define them per model),
                    // so a model with xhigh offers xhigh and one without an off tier never shows off.
                    val currentBionicEffort = bionicEffortSel ?: bionicCurrentEffort
                    val bionicLevels = bionicCatalog?.levelsFor(currentModel)
                        ?: bionicCatalog?.effortLevels?.ifEmpty { null }
                        ?: bionicEffortLevels?.ifEmpty { null }
                        ?: BIONIC_FALLBACK_EFFORTS
                    Text("EFFORT", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    if (bionicCatalog == null) {
                        // The per-model tiers live in the catalog; show its loading state instead of flashing
                        // the fallback list before the fetch lands.
                        Text(bionicModelsErr ?: "Loading models…", color = Gray, fontSize = 12.sp)
                    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        bionicLevels.forEach { level ->
                            FilterChip(
                                selected = currentBionicEffort == level,
                                onClick = {
                                    val prev = bionicEffortSel
                                    bionicEffortSel = level
                                    actionError = null
                                    scope.launch {
                                        try { onBionicEffort(level) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                                            bionicEffortSel = prev
                                            actionError = e.message ?: "Could not set the effort"
                                        }
                                    }
                                },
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
                    val knownBionic = bionicCatalog?.offeredModels()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (knownBionic ?: emptyList()).forEach { m ->
                            FilterChip(
                                selected = currentModel == m,
                                onClick = { if (currentModel != m) runAction { onModel(m, "") } },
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
                if (bionic) {
                    // Token usage: Bionic's context estimate for this chat against the model's context window.
                    Text("CONTEXT", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    val u = contextUsage
                    if (u == null || u.used <= 0) {
                        Text("No token estimate for this chat yet.", color = Gray, fontSize = 12.sp)
                    } else {
                        val barColor = when { u.fraction >= 0.9f -> Red; u.fraction >= 0.75f -> Amber; else -> Green }
                        Text(contextUsageLong(u), color = OffWhite, fontSize = 13.sp)
                        if (u.max > 0) {
                            // Material3's determinate bar draws a stop-indicator dot at the end of
                            // the track; Kyle wants the plain bar, so no dot and no track gap (1.6.220).
                            LinearProgressIndicator(
                                progress = { u.fraction },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = barColor,
                                trackColor = SurfaceHigh,
                                gapSize = 0.dp,
                                drawStopIndicator = {},
                            )
                        }
                        if (u.model.isNotBlank()) Text(u.model, color = Gray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (bionic) BionicSection(client, cwd, busy, onBionicDownload)
                if (showEffort) {
                    Text("EFFORT", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (effortLevels ?: EFFORT_LEVELS).forEach { level ->
                            FilterChip(
                                selected = currentEffort.ifBlank { "medium" } == level,
                                onClick = { runAction { onEffort(level) } },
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
                            checked = reviewOn, onCheckedChange = { v -> runAction { onReview(v, null, null) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = OffWhite),
                        )
                    }
                    if (reviewOn) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = reviewModel.isBlank(),
                                onClick = { runAction { onReview(true, "", null) } },
                                label = { Text("Same as session", fontSize = 12.sp) },
                                colors = chipColors,
                            )
                            catalog?.models?.filter { it.provider in harnessModels }?.forEach { m ->
                                FilterChip(
                                    selected = m.name == reviewModel,
                                    onClick = { runAction { onReview(true, m.name, m.provider) } },
                                    label = { Text(m.name, fontSize = 12.sp) },
                                    colors = chipColors,
                                )
                            }
                        }
                        Text("A smaller, faster model works well as the reviewer.", color = Gray, fontSize = 11.sp)
                    }
                }
                if (harnessModels.isNotEmpty() && !bionic) {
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
                                        onClick = { runAction { onModel(m.name, p) } },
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
 * Bionic-only file browser: lists a folder's files and taps one to download it through the bridge.
 * The model and effort switches live above and change the open chat IN PLACE (Bionic setSessionModel),
 * so there is no new-chat section here anymore: a fresh conversation starts from the chat list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BionicSection(
    client: BridgeClient,
    cwd: String,
    busy: Boolean,
    onDownload: suspend (path: String) -> Unit,
) {
    val scope = rememberCoroutineScope()

    Text("DOWNLOAD A FILE FROM THE COMPUTER", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    var path by remember { mutableStateOf(cwd) }
    var listing by remember { mutableStateOf<DirListing?>(null) }
    var dErr by remember { mutableStateOf<String?>(null) }
    // A download failure shows here in the dialog (a screen snackbar would render behind it).
    fun download(p: String) {
        dErr = null
        scope.launch {
            try { onDownload(p) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                dErr = e.message ?: "Could not download that file"
            }
        }
    }
    androidx.compose.material3.OutlinedTextField(
        value = path, onValueChange = { path = it }, label = { Text("Folder or file") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            TextButton(onClick = {
                scope.launch {
                    dErr = null
                    runCatchingCancellable { client.listDir(path.trim().ifBlank { null }) }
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
                        Modifier.fillMaxWidth().clickable { download(childPath(l.path, f.name)) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text("Tap a file to download it to the phone.", color = Gray, fontSize = 11.sp)
        }
    }
    dErr?.let { Text(it, color = Red, fontSize = 12.sp) }
    TextButton(enabled = !busy && path.isNotBlank(), onClick = { download(path.trim()) }) { Text("Download this path") }
}
