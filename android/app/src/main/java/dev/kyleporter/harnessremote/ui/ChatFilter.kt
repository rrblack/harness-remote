package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicProject
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.baseName
import dev.kyleporter.harnessremote.net.providerLabel
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

// ---------------------------------------------------------------- Chats filter (right-side drawer)

/** Last-activity window for the When filter, in local time. */
enum class WhenRange(val label: String) {
    All("All time"),
    Today("Today"),
    Yesterday("Yesterday"),
    Last7Days("Last 7 days"),
    Last30Days("Last 30 days"),
    ;

}

fun chatDateRangeMatches(range: WhenRange, updatedAt: Long, now: Long): Boolean {
    if (updatedAt <= 0L) return range == WhenRange.All
    val zone = ZoneId.systemDefault()
    val todayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
    return when (range) {
        WhenRange.All -> true
        WhenRange.Today -> updatedAt >= todayStart
        WhenRange.Yesterday -> updatedAt >= todayStart - Duration.ofDays(1).toMillis() && updatedAt < todayStart
        WhenRange.Last7Days -> updatedAt >= now - Duration.ofDays(7).toMillis()
        WhenRange.Last30Days -> updatedAt >= now - Duration.ofDays(30).toMillis()
    }
}

enum class ChatSortOrder(val label: String) { Newest("Newest"), Oldest("Oldest"), Title("Title A–Z") }

data class ChatFilter(
    val query: String = "",
    val dateRange: WhenRange = WhenRange.All,
    // Models / Harnesses / Projects are single-select pull-downs (null = Any), not chip sets:
    // the lists change as chats come and go, so a dropdown stays compact. Period / Status /
    // Sort keep rectangular option rows.
    val model: String? = null,
    val harness: String? = null,
    val project: String? = null,
    val states: Set<String> = emptySet(),
    val sortMode: ChatSortOrder = ChatSortOrder.Newest,
) {
    val isActive get() = query.isNotBlank() || dateRange != WhenRange.All || model != null ||
        harness != null || project != null || states.isNotEmpty() || sortMode != ChatSortOrder.Newest
    /** Badge count: one per filter kind in use (the search counts as one, a pull-down as one). */
    val activeCount get() = listOf(
        query.isNotBlank(), dateRange != WhenRange.All, model != null,
        harness != null, project != null, states.isNotEmpty(), sortMode != ChatSortOrder.Newest,
    ).count { it }
}

data class ChatFilterOptions(
    val models: List<String>,
    val harnesses: List<Pair<String, String>>, // harness id to display name
    val projects: List<Pair<String, String>>,  // project id to name
    val states: List<String>,
)

val STATE_ORDER = listOf("running", "waiting", "idle", "exited", "errored")

fun ChatRow.rowTitle(): String = when (this) {
    is ChatRow.Bridge -> s.title.ifBlank { "Untitled chat" }
    is ChatRow.Desktop -> title
}

fun ChatRow.rowUpdatedAt(): Long = when (this) {
    is ChatRow.Bridge -> s.updatedAt
    is ChatRow.Desktop -> updatedAt
}

fun ChatRow.rowModel(): String = when (this) {
    is ChatRow.Bridge -> s.model
    is ChatRow.Desktop -> chat.model
}

fun ChatRow.rowHarness(): String = when (this) {
    is ChatRow.Bridge -> s.harness
    is ChatRow.Desktop -> "bionic"
}

fun ChatRow.rowProjectId(): String = when (this) {
    is ChatRow.Bridge -> s.bionicProject
    is ChatRow.Desktop -> project.id
}

fun ChatRow.rowStateKey(): String = when (this) {
    is ChatRow.Bridge -> s.state.ifBlank { "idle" }
    is ChatRow.Desktop -> if (chat.running) "running" else "idle"
}

/** Everything the search box can match: titles, model, folder, project, and the last-message
 *  preview / AI summary the bridge already carries (full chat text lives on the PC). */
fun ChatRow.searchText(): String = when (this) {
    is ChatRow.Bridge -> listOf(s.title, s.model, s.provider, s.harness, s.cwd, s.preview, s.summary, s.reply).joinToString(" ")
    is ChatRow.Desktop -> listOf(title, chat.model, chat.effort, project.name).joinToString(" ")
}

// Built-in Bionic projects the driver hides from the catalog (No Project is listed, the other
// two are not): a bridge session in one of them must never show a raw UUID in the UI.
private val BUILTIN_BIONIC_PROJECTS = mapOf(
    "d49037d8-47f4-5808-9028-c707de117f8f" to "No Project",
    "635e2fda-18a1-5f72-b988-792a1a749cac" to "Orchestration",
    "default-project-identifier" to "Default",
)

/** Name of a Bionic project id: the catalog's name when it lists the project, then the known
 *  built-ins; blank when nothing is known (see [bionicProjectLabel] for the filter-chip form). */
fun bionicProjectDisplayName(id: String, projects: List<BionicProject>): String {
    if (id.isBlank()) return ""
    return projects.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
        ?: BUILTIN_BIONIC_PROJECTS[id]
        ?: ""
}

/** Filter-chip label for a project id: its name, or a short placeholder for unknown ids. */
fun bionicProjectLabel(id: String, projects: List<BionicProject>): String =
    bionicProjectDisplayName(id, projects).ifBlank { "Project ${id.take(8)}" }

/**
 * The subtitle under a chat card title, one format for bridge sessions and desktop-only
 * Bionic chats alike: "harness · model · project or folder".
 *
 * The last slot is the Bionic project name when the chat has one ("No Project", "Android Pai
 * App", ...), otherwise the working folder's name.
 */
fun chatSubtitle(
    harnessName: String,
    model: String,
    provider: String = "",
    projectName: String = "",
    folder: String = "",
): String {
    val place = projectName.ifBlank { folder }.trim()
    val modelPart = model.ifBlank { "" }.let { m ->
        when {
            m.isEmpty() -> ""
            provider.isNotBlank() -> "$m (${providerLabel(provider)})"
            else -> m
        }
    }
    return listOf(harnessName, modelPart, place).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * Subtitle for a merged overview row. Bridge rows resolve their Bionic project through
 * [projects], falling back to the working folder when the session has no project (or an unknown
 * one); desktop-only rows are always Bionic chats labeled with their project.
 */
fun ChatRow.rowSubtitle(
    harnessNames: Map<String, String> = emptyMap(),
    projects: List<BionicProject> = emptyList(),
): String = when (this) {
    is ChatRow.Bridge -> chatSubtitle(
        harnessName = harnessNames[s.harness] ?: s.harness,
        model = s.model,
        provider = s.provider,
        projectName = bionicProjectDisplayName(s.bionicProject, projects),
        folder = baseName(s.cwd),
    )
    is ChatRow.Desktop -> chatSubtitle(
        harnessName = harnessNames["bionic"] ?: "Bionic",
        model = chat.model,
        projectName = project.name,
    )
}

fun List<ChatRow>.applyChatFilter(criteria: ChatFilter, now: Long): List<ChatRow> {
    val q = criteria.query.trim().lowercase()
    val filtered = this.filter { row ->
        (criteria.model == null || row.rowModel() == criteria.model) &&
            (criteria.harness == null || row.rowHarness() == criteria.harness) &&
            (criteria.project == null || row.rowProjectId() == criteria.project) &&
            (criteria.states.isEmpty() || row.rowStateKey() in criteria.states) &&
            chatDateRangeMatches(criteria.dateRange, row.rowUpdatedAt(), now) &&
            (q.isEmpty() || row.searchText().lowercase().contains(q))
    }
    fun sortRows(rows: List<ChatRow>): List<ChatRow> = when (criteria.sortMode) {
        ChatSortOrder.Newest -> rows.sortedByDescending { it.rowUpdatedAt() }
        ChatSortOrder.Oldest -> rows.sortedBy { it.rowUpdatedAt() }
        ChatSortOrder.Title -> rows.sortedBy { it.rowTitle().lowercase() }
    }
    // Running chats always pin to the top, no matter the sort mode or a refresh.
    // Within each group the selected sort still applies.
    val (running, rest) = filtered.partition { it.rowStateKey() == "running" }
    return sortRows(running) + sortRows(rest)
}

fun <T> toggleIn(set: Set<T>, value: T): Set<T> = if (value in set) set - value else set + value

// Rectangular option for Period / Status / Sort (no pill bubbles): a 6dp-corner button,
// RedDeep when selected, like the rest of the app's action buttons.
@Composable
fun RectOption(selected: Boolean, onClick: () -> Unit, label: String) {
    Row(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (selected) RedDeep else SurfaceHigh.copy(alpha = 0.35f))
            .border(1.dp, if (selected) RedDeep else Gray.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, color = if (selected) OffWhite else Gray)
    }
}

// Pull-down selector for Models / Harnesses / Projects: one full-width rectangular row
// showing the current pick ("Any" = no restriction), opening a menu that can be changed
// at any time. Replaces the chip grids, which grew with every new model/harness/project.
@Composable
fun FilterDropdown(
    selectedId: String?,
    options: List<Pair<String, String>>, // id to display label
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selectedId }?.second ?: "Any"
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .background(SurfaceHigh.copy(alpha = 0.35f))
                .border(1.dp, Gray.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                selectedLabel, Modifier.weight(1f),
                fontSize = 12.sp, color = if (selectedId == null) Gray else OffWhite,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.ArrowDropDown, "Choose", tint = Gray, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Any", fontSize = 12.sp) },
                onClick = { expanded = false; onSelect(null) },
                leadingIcon = if (selectedId == null) { { Icon(Icons.Filled.Check, null, tint = RedDeep, modifier = Modifier.size(18.dp)) } } else null,
            )
            options.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(label, fontSize = 12.sp) },
                    onClick = { expanded = false; onSelect(id) },
                    leadingIcon = if (id == selectedId) { { Icon(Icons.Filled.Check, null, tint = RedDeep, modifier = Modifier.size(18.dp)) } } else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatFilterPanel(
    filter: ChatFilter,
    onFilterChange: (ChatFilter) -> Unit,
    options: ChatFilterOptions,
    shown: Int,
    total: Int,
    onDone: () -> Unit,
) {
    // Fixed header + search: Done and the search stay visible no matter how far the
    // chip sections below are scrolled. Only the sections scroll. statusBarsPadding
    // plus the top padding keep Clear all / Done out from under the status icons.
    Column(
        Modifier.fillMaxSize().background(Surface).statusBarsPadding()
            .padding(horizontal = 12.dp).padding(top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // "Filter" is the centered title at the top; Clear all sits left, Done sits right.
        Row(
            Modifier.heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (filter.isActive) TextButton(onClick = { onFilterChange(ChatFilter()) }) {
                    Text("Clear all", fontSize = 14.sp)
                }
            }
            // Explicit OffWhite: the drawer inherits a dark content color, which made
            // this title blend into the black background.
            Text(
                "Filter",
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = OffWhite,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Button(
                    onClick = onDone,
                    shape = FloatingActionButtonDefaults.shape, // same shape as the New session button
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RedDeep, contentColor = OffWhite),
                ) { Text("Done", fontSize = 13.sp) }
            }
        }
        Text("Showing $shown of $total chats", color = Gray, fontSize = 11.sp)
        // Small gap so the search sits a little lower, clear of the header.
        Spacer(Modifier.height(2.dp))
        // Smaller search (~32dp, not the 56dp OutlinedTextField) so the filters below stay visible.
        Row(
            Modifier.fillMaxWidth()
                .background(SurfaceHigh.copy(alpha = 0.6f), RoundedCornerShape(9.dp))
                .border(1.dp, Gray.copy(alpha = 0.4f), RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, null, tint = Gray, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = filter.query,
                onValueChange = { onFilterChange(filter.copy(query = it)) },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = OffWhite, fontSize = 11.5.sp),
                cursorBrush = SolidColor(OffWhite),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (filter.query.isEmpty()) Text("Search title, model, folder, last message…", color = Gray, fontSize = 11.5.sp)
                    inner()
                },
            )
            if (filter.query.isNotEmpty()) {
                IconButton(onClick = { onFilterChange(filter.copy(query = "")) }, modifier = Modifier.size(22.dp)) {
                    Icon(Icons.Filled.Close, "Clear search", tint = Gray, modifier = Modifier.size(14.dp))
                }
            }
        }
        // Only the filter sections scroll; the header and search above never move.
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        FilterSection("Period") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(WhenRange.All, WhenRange.Today, WhenRange.Yesterday, WhenRange.Last7Days, WhenRange.Last30Days).forEach { range ->
                    RectOption(selected = filter.dateRange == range, onClick = { onFilterChange(filter.copy(dateRange = range)) }, label = range.label)
                }
            }
        }
if (options.states.isNotEmpty()) FilterSection("Status") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                options.states.forEach { state ->
                    RectOption(selected = state in filter.states, onClick = { onFilterChange(filter.copy(states = toggleIn(filter.states, state))) }, label = stateLabel(state))
                }
            }
        }
        // Sort is 3rd, right after Period and Status.
        FilterSection("Sort") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(ChatSortOrder.Newest, ChatSortOrder.Oldest, ChatSortOrder.Title).forEach { sort ->
                    RectOption(selected = filter.sortMode == sort, onClick = { onFilterChange(filter.copy(sortMode = sort)) }, label = sort.label)
                }
            }
        }
        if (options.models.isNotEmpty()) FilterSection("Models") {
            FilterDropdown(filter.model, options.models.map { it to it }) { onFilterChange(filter.copy(model = it)) }
        }
        if (options.harnesses.isNotEmpty()) FilterSection("Harnesses") {
            FilterDropdown(filter.harness, options.harnesses) { onFilterChange(filter.copy(harness = it)) }
        }
        if (options.projects.isNotEmpty()) FilterSection("Projects") {
            FilterDropdown(filter.project, options.projects) { onFilterChange(filter.copy(project = it)) }
        }
        }
    }
}

@Composable
fun FilterSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Explicit light color: inheriting the drawer content color made these read as
        // near-invisible dark gray against the surface.
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = OffWhite)
        content()
    }
}

