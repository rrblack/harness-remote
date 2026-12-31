package dev.kyleporter.harnessremote.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.Hub
import dev.kyleporter.harnessremote.Route
import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicProject
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.ConnState
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.plainText
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    // Hold-to-select (Kyle's call after the hold-preview experiment): holding a row opens
    // multi-select, a checkbox appears on the left of every chat and the held one starts checked;
    // tapping a row toggles it and the top bar's delete button removes the selection.
    var selecting by remember { mutableStateOf(false) }
    val selectedRows = remember { mutableStateListOf<ChatRow>() }
    // The chat just backed out of (captured on the previous instance's dispose). If it is
    // already running, it is pinned at the top: seed 0 so the first frame is not the stale spot.
    val returnedFromId = remember { hub.returnedFromChatId.also { hub.returnedFromChatId = null } }
    // Seed from the saved position so the FIRST frame is already where the user left off; a
    // LaunchedEffect restore paints one frame at the top before jumping (the back-out flash).
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = if (returnedFromId != null && sessions.any { it.id == returnedFromId && it.state == "running" }) 0 else hub.overviewScrollChats?.first ?: 0,
        initialFirstVisibleItemScrollOffset = if (returnedFromId != null && sessions.any { it.id == returnedFromId && it.state == "running" }) 0 else hub.overviewScrollChats?.second ?: 0,
    ) // the rows' hold gesture watches it: a scrolling list cancels a hold
    var deleteConfirm by remember { mutableStateOf(false) }

    fun toggleRow(row: ChatRow) {
        val existing = selectedRows.indexOfFirst { it.key == row.key }
        if (existing >= 0) selectedRows.removeAt(existing) else selectedRows.add(row)
        if (selectedRows.isEmpty()) selecting = false
    }

    fun startSelecting(row: ChatRow) {
        if (!selecting) { selecting = true; selectedRows.clear() }
        if (selectedRows.none { it.key == row.key }) selectedRows.add(row)
    }

    fun exitSelecting() { selecting = false; selectedRows.clear(); deleteConfirm = false }
    val haptic = LocalHapticFeedback.current
    val tab by hub.homeTab.collectAsState() // 0 = Chats (flat, newest first), 1 = Projects (grouped, like Bionic's sidebar); lives in the Hub so it survives opening a chat
    var refreshing by remember { mutableStateOf(false) } // pull-to-refresh / refresh button on the Chats tab
    // Opening a chat from the overview (1.6.219): the same thin red bar the Projects tab shows
    // while a project chat opens. It runs while the chat is prepared (the Bionic attach for a
    // desktop-only row, or the history subscribe for a bridge row whose events are not in memory
    // yet) and the chat screen opens once the chat can paint. One open at a time; the bar waits
    // OPENING_BAR_DELAY_MS so a chat that opens quickly never flashes it.
    var opening by remember { mutableStateOf<OpeningState>(OpeningState.Idle) }
    var openingBar by remember { mutableStateOf(false) }
    var openingJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(opening) {
        val o = opening
        if (o !is OpeningState.Opening) { openingBar = false; return@LaunchedEffect }
        openingBar = false
        delay(OPENING_BAR_DELAY_MS)
        if (opening == o) openingBar = openingBarShown(o, SystemClock.uptimeMillis())
    }
    val bionicCatalog by hub.bionicCatalog.collectAsState()
    // Chats-tab filters (left drawer): the drawer filters/sorts the merged bridge + desktop list live.
    var chatFilter by remember { mutableStateOf(ChatFilter()) }
    val filterDrawerState = rememberDrawerState(DrawerValue.Closed)
    // Compose the drawer content only after the first open: otherwise it is laid out on every
    // screen entry and the header flashes for a frame before the slide offset hides it.
    var drawerOpenedOnce by remember { mutableStateOf(false) }

    fun say(text: String) {
        scope.launch { snackbar.showSnackbar(text, withDismissAction = true) }
    }

    // Bionic chats renamed in the desktop app while nothing watched them: ask the bridge to pull the current
    // names from Bionic, so the list is fresh on open. Fire and forget (an older bridge just says no). The bridge
    // reuses a sync from the last minute unless forced (the Refresh button).
    fun syncBionicNames(force: Boolean = false) {
        if (!bionic || conn != ConnState.Connected) return
        scope.launch { runCatchingCancellable { client.request("bionic-sync-names", timeoutMs = 45_000) { put("force", force) } } }
    }
    // [notify] surfaces a failed catalog read (pull-to-refresh, the Refresh button); the automatic
    // loads on entry / after a delete stay quiet, they run on every visit and Projects shows its own state.
    fun loadBionicCatalog(notify: Boolean = false) {
        if (!bionic || conn != ConnState.Connected) return
        scope.launch {
            runCatchingCancellable { hub.refreshCatalog(client).await() }
                .onFailure { if (notify) say(it.message ?: "Could not read Bionic's chats") }
        }
    }
    // A back press during an open cancels it cleanly instead of leaving the bar running.
    fun cancelOpening() {
        openingJob?.cancel()
        openingJob = null
        opening = OpeningState.Idle
    }

    // Starts one open from the overview: the bar comes up after the short flash delay and runs
    // until [work] finishes. The state clears when it ends, whether it opened the chat screen,
    // failed (the message is shown as a snackbar) or was cancelled.
    fun beginOpening(work: suspend (OpeningState.Opening) -> Unit) {
        if (opening is OpeningState.Opening) return
        val o = OpeningState.Opening(SystemClock.uptimeMillis())
        opening = o
        openingJob = scope.launch {
            try {
                work(o)
            } finally {
                if (opening == o) opening = OpeningState.Idle
            }
        }
    }

    // A tap on a chat card. A bridge chat whose events are already in memory (visible rows are
    // prefetched) or whose history is synced, and whose Bionic replay is not still running, opens at
    // once with no bar. Anything else waits under the bar until its history has landed, then opens
    // the chat screen populated. A desktop-only Bionic chat (never opened through the bridge) is
    // attached first; the catalog row's model/effort go along, so the new session's header is right
    // on the first frame.
    fun openChat(row: ChatRow) {
        if (opening is OpeningState.Opening) return
        when (row) {
            is ChatRow.Bridge -> {
                val id = row.s.id
                if (chatOpensInstantly(client.events(id).value.isNotEmpty(), client.isSynced(id), row.s.bionicReplayed)) {
                    hub.route.value = Route.Session(id)
                    return
                }
                beginOpening { o ->
                    awaitChatHistory(client, id, o, row.s.bionicReplayed)
                    hub.route.value = Route.Session(id)
                }
            }
            is ChatRow.Desktop -> {
                val p = row.project
                val chat = row.chat
                beginOpening { o ->
                    runCatchingCancellable { client.bionicOpen(p.id, chat.id, chat.name, chat.model, chat.effort) }
                        .onSuccess { s ->
                            awaitChatHistory(client, s.id, o, s.bionicReplayed)
                            hub.route.value = Route.Session(s.id)
                        }
                        .onFailure {
                            // A row that will not open may be a chat deleted in Bionic since the list was read:
                            // refresh the catalog so the stale row goes away instead of lingering.
                            loadBionicCatalog()
                            say(it.message ?: "Could not open the chat")
                        }
                }
            }
        }
    }
    // Pull-to-refresh (and the top-bar button): re-pull the bridge session list and the Bionic
    // catalog in parallel, so the wait is the slowest one (the catalog driver run), not the sum
    // of three sequential round trips. Name sync stays non-forced here (the bridge reuses a sync
    // from the last minute); the top-bar button forces it via refreshChats(forceNames = true).
    // Awaits everything before clearing the spinner, so the pull visibly waits for the data.
    fun refreshChats(forceNames: Boolean = false) {
        if (refreshing) return
        if (conn != ConnState.Connected) { client.reconnectNow(); return }
        refreshing = true
        scope.launch {
            // The spinner tracks the session list (the thing being refreshed): it lands in ~16 ms.
            // The Bionic catalog (sync-names + bionic-list, ~1.5 s each) finishes behind it in
            // parallel, so the pull is a quick spin like Projects instead of waiting on both.
            // Both halves report a failure instead of swallowing it (the pull used to spin and finish
            // silently with a stale list when the bridge refused or the socket dropped).
            runCatchingCancellable { client.request("list") }
                .onFailure { say(it.message ?: "Could not refresh the chats") }
            refreshing = false
            if (!bionic) return@launch
            // Behind the spinner: joins any catalog refresh already in flight (e.g. from Projects)
            // instead of racing a second one-shot driver against Bionic's debug port.
            runCatchingCancellable { hub.refreshCatalog(client, forceNames).await() }
                .onFailure { say(it.message ?: "Could not read Bionic's chats") }
        }
    }
    LaunchedEffect(conn, bionic) { syncBionicNames(); loadBionicCatalog() }

    BackHandler(enabled = selecting) { exitSelecting() }
    BackHandler(enabled = opening is OpeningState.Opening) { cancelOpening() }
    // Switching to the Projects tab drops an open still waiting in the Chats tab.
    LaunchedEffect(tab) { if (tab != 0 && opening is OpeningState.Opening) cancelOpening() }

    // Merged bridge + desktop-only chats, built once so the filter drawer and the list share it.
    val allRows = remember(sessions, bionicCatalog, harnessNames) {
        val attached = sessions.filter { it.bionicSession.isNotBlank() }.map { it.bionicSession }.toSet()
        val desktop = bionicCatalog?.projects.orEmpty().flatMap { p ->
            bionicCatalog?.sessionsByProject?.get(p.id).orEmpty()
                .filter { it.id !in attached }
                .map { chat ->
                    ChatRow.Desktop(
                        key = "d:${p.id}:${chat.id}",
                        title = chat.name.ifBlank { "Untitled chat" },
                        // Same subtitle format as a bridge row: harness · model · project.
                        subtitle = chatSubtitle(
                            harnessName = harnessNames["bionic"] ?: "Bionic",
                            model = chat.model,
                            projectName = p.name,
                        ),
                        updatedAt = chat.updatedAt,
                        project = p, chat = chat,
                    )
                }
        }
        sessions.map { ChatRow.Bridge(key = it.id, s = it) } + desktop
    }
    val rows = remember(allRows, chatFilter) { allRows.applyChatFilter(chatFilter, System.currentTimeMillis()) }

    // Side chats sit indented under the chat they branched from (guide-line tree), like the Projects
    // tab. Parentage comes from the catalog: Desktop rows carry it directly, bridge rows through
    // their bionicSession. A side chat whose parent is filtered out, or is itself a side chat,
    // stays top-level.
    val catalogByBionicId = remember(bionicCatalog) {
        bionicCatalog?.projects.orEmpty().flatMap { p ->
            bionicCatalog?.sessionsByProject?.get(p.id).orEmpty().map { it.id to it }
        }.toMap()
    }
    val display = remember(rows, catalogByBionicId) {
        val bionicIdOf: (ChatRow) -> String = { when (it) { is ChatRow.Bridge -> it.s.bionicSession; is ChatRow.Desktop -> it.chat.id } }
        val parentOf: (ChatRow) -> String? = { row ->
            val chat = when (row) {
                is ChatRow.Desktop -> row.chat
                is ChatRow.Bridge -> catalogByBionicId[row.s.bionicSession]
            }
            chat?.takeIf { it.subSessionType == "sideChat" && it.parentSessionId.isNotBlank() }?.parentSessionId
        }
        val present = rows.map { bionicIdOf(it) }.toSet()
        val candidateTop = rows.filter { val p = parentOf(it); p == null || p !in present }
        val candidateTopIds = candidateTop.map { bionicIdOf(it) }.toSet()
        val children = rows.filter { parentOf(it) in candidateTopIds }
        val childSet = children.toSet()
        rows.filter { it !in childSet }.flatMap { parent ->
            val kids = children.filter { parentOf(it) == bionicIdOf(parent) }
            listOf(ChatDisplayEntry(parent, false, false, kids.isNotEmpty())) +
                kids.mapIndexed { i, k -> ChatDisplayEntry(k, true, i == kids.lastIndex, false) }
        }
    }

    // Remember where the user was scrolled so coming back from a chat lands on the same rows,
    // not the top. Lives in the Hub: this screen leaves composition on navigation.
    var restoredScroll by remember { mutableStateOf(false) }
    LaunchedEffect(rows.isNotEmpty()) {
        if (!restoredScroll && rows.isNotEmpty()) {
            restoredScroll = true
            hub.overviewScrollChats?.let { (index, offset) -> runCatchingCancellable { listState.scrollToItem(index, offset) } }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            // Route is already the opened Session here: remember which chat we left for, so the
            // return trip can go to the top if it started running while we were away.
            hub.returnedFromChatId = (hub.route.value as? Route.Session)?.id
            hub.overviewScrollChats = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
    }
    // Backed out of a chat that has become running: it is pinned to the top, so the saved
    // position (where it used to sit) is wrong. Land at the top instead, once per return.
    var runningTopDone by remember { mutableStateOf(false) }
    LaunchedEffect(rows) {
        if (!runningTopDone && returnedFromId != null) {
            val openedRunning = rows.any { row ->
                (row is ChatRow.Bridge && row.s.id == returnedFromId && row.rowStateKey() == "running") ||
                    (row is ChatRow.Desktop && row.chat.id == returnedFromId && row.chat.running)
            }
            if (openedRunning) {
                runningTopDone = true
                runCatchingCancellable { listState.scrollToItem(0, 0) }
            }
        }
    }

    // Preload every bridge chat already in the viewport: their history lands in the event flows
    // before a tap, so opening one paints instantly instead of waiting on the history round trip
    // (slowest on mobile data). Only bridge rows: desktop-only chats need a bionicOpen first.
    val visibleBridgeIds by remember { derivedStateOf {
        if (tab != 0) emptyList() else listState.layoutInfo.visibleItemsInfo
            .mapNotNull { rows.getOrNull(it.index) as? ChatRow.Bridge }
            .map { it.s.id }
    } }
    LaunchedEffect(visibleBridgeIds, conn) {
        if (conn != ConnState.Connected) return@LaunchedEffect
        visibleBridgeIds.forEach { client.prefetch(it) }
    }
    val filterOptions = remember(allRows, harnessNames, bionicCatalog) {
        val projects = bionicCatalog?.projects.orEmpty()
        val projectLabel: (String) -> String = { bionicProjectLabel(it, projects) }
        ChatFilterOptions(
            models = allRows.map { it.rowModel() }.filter { it.isNotBlank() }.distinct().sorted(),
            harnesses = allRows.map { it.rowHarness() }.distinct().sortedBy { harnessNames[it] ?: it }.map { it to (harnessNames[it] ?: it) },
            projects = allRows.map { it.rowProjectId() }.filter { it.isNotBlank() }.distinct().sortedBy { projectLabel(it) }.map { it to projectLabel(it) },
            states = allRows.map { it.rowStateKey() }.distinct()
                .sortedWith(compareBy({ STATE_ORDER.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }, { it })),
        )
    }

    ModalNavigationDrawer(
        drawerState = filterDrawerState,
        drawerContent = {
            if (drawerOpenedOnce) {
                ChatFilterPanel(
                    filter = chatFilter,
                    onFilterChange = { chatFilter = it },
                    options = filterOptions,
                    shown = rows.size,
                    total = allRows.size,
                    onDone = { scope.launch { filterDrawerState.close() } },
                )
            }
        },
        // Material3 1.3 has no right-side anchor; the drawer slides in from the left.
        gesturesEnabled = true,
        modifier = Modifier.fillMaxSize(),
    ) {
    Scaffold(
        containerColor = Black,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
            TopAppBar(
                // Selection mode eases the top bar from browsing (name + connection, filter and
                // refresh) to selecting (count + delete). Swapping between the two modes is one
                // after another, never both at once: the old title/icons leave completely, then
                // the new ones arrive (Kyle, 2026-12-30: the cross-fade left "1 selected" and
                // the server name ghosted over each other when the last check came off). Count
                // changes inside a selection still just cross-fade while the digits slide.
                navigationIcon = {
                    val sel = selecting
                    IconButton(onClick = { if (sel) exitSelecting() else hub.disconnect() }) {
                        AnimatedContent(
                            targetState = sel,
                            transitionSpec = { fadeIn(tween(140, delayMillis = 80)) togetherWith fadeOut(tween(80)) },
                            label = "nav icon",
                        ) { s ->
                            Icon(if (s) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack, if (s) "Cancel selection" else "Disconnect")
                        }
                    }
                },
                title = {
                    Column {
                        AnimatedContent(
                            targetState = selecting to selectedRows.size,
                            transitionSpec = {
                                if (initialState.first != targetState.first) {
                                    (fadeIn(tween(160, delayMillis = 90)) + slideInVertically(tween(160, delayMillis = 90)) { it / 8 }) togetherWith
                                        (fadeOut(tween(90)) + slideOutVertically(tween(90)) { -it / 8 })
                                } else {
                                    (fadeIn(tween(140)) + slideInVertically(tween(140)) { it / 4 }) togetherWith
                                        (fadeOut(tween(90)) + slideOutVertically(tween(90)) { -it / 4 })
                                }
                            },
                            label = "top bar title",
                        ) { (sel, count) ->
                            Text(if (sel) "$count selected" else client.server.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // Expand/shrink with the fade: a bare fade puts the second line straight
                        // into the Column, so the title (vertically centred in the bar) hopped
                        // half a line the moment the mode changed (the other half of the end
                        // jolt). Animating height makes the title glide instead.
                        AnimatedVisibility(
                            visible = !selecting,
                            enter = fadeIn(tween(160, delayMillis = 90)) +
                                expandVertically(tween(160, delayMillis = 90), expandFrom = Alignment.Top),
                            exit = fadeOut(tween(90)) +
                                shrinkVertically(tween(90), shrinkTowards = Alignment.Top),
                        ) {
                            ConnLine(conn, hello?.version)
                        }
                    }
                },
                actions = {
                    AnimatedContent(
                        targetState = selecting,
                        transitionSpec = {
                            (fadeIn(tween(150, delayMillis = 80)) + scaleIn(tween(150, delayMillis = 80), initialScale = 0.85f)) togetherWith
                                (fadeOut(tween(80)) + scaleOut(tween(80), targetScale = 0.85f))
                        },
                        label = "top bar actions",
                    ) { sel ->
                        if (sel) {
                            IconButton(onClick = { if (selectedRows.isNotEmpty()) deleteConfirm = true }) {
                                Icon(Icons.Filled.Delete, "Delete selected chats", tint = Red)
                            }
                        } else {
                            Row {
                                if (tab == 0) {
                                    val active = chatFilter.activeCount
                                    IconButton(onClick = { drawerOpenedOnce = true; scope.launch { filterDrawerState.open() } }) {
                                        BadgedBox(badge = { if (active > 0) Badge { Text(active.toString()) } }) {
                                            Icon(Icons.Filled.Tune, "Filter chats")
                                        }
                                    }
                                }
                                IconButton(onClick = { refreshChats(forceNames = true) }) { Icon(Icons.Filled.Refresh, "Refresh") }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
            // Same thin red bar as the Projects tab, while a chat tapped in the overview is prepared.
            if (openingBar) OpeningProgressBar()
            }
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
            // Every chat on the phone and on the PC in one flat list. Desktop-only Bionic
            // chats (never opened through the bridge) join in; tapping one attaches it and opens it.
            // The drawer filters/sorts the merged list above.
    // One home-list card, top-level or nested under its parent. [modifier] is the card's own
    // modifier: top-level rows use fillMaxWidth + bottom gap, nested side chats use weight
    // inside the guide-rail Row.
    @Composable
    fun ChatCard(row: ChatRow, modifier: Modifier) {
        // Hold-to-select motion (1.6.211): the card dips slightly once a hold is truly recognized
        // (never on a plain tap), its fill eases to a red-tinted surface while it is checked, and
        // every row's checkbox slides in (fade + horizontal expand) when multi-select opens, so
        // titles glide right instead of the list jumping sideways. All short and small; nothing
        // bounces.
        val checked = selecting && selectedRows.any { it.key == row.key }
        // What the box shows while the selection UI slides away: its last look from when selection
        // was still open (kept in sync while selecting, frozen on the way out).
        val boxChecked = remember { mutableStateOf(checked) }
        SideEffect { if (selecting) boxChecked.value = checked }
        var pressed by remember { mutableStateOf(false) }
        val pressScale by animateFloatAsState(
            targetValue = if (pressed) 0.975f else 1f,
            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            label = "row press",
        )
        val cardColor by animateColorAsState(
            targetValue = if (checked) lerp(Surface, Red, 0.16f) else Surface,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "row selected",
        )
        val onTap = {
            if (selecting) toggleRow(row) else openChat(row)
        }
        // Tap opens the chat (or toggles selection while selecting); holding starts
        // multi-select with this chat checked. Rename and delete live in the menu.
        val rowModifier = modifier
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .holdGesture(
                scrollState = listState,
                onTap = onTap,
                onHoldStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); startSelecting(row) },
                onHoldEnd = {},
                onPress = { pressed = it },
            )
        // The checkbox every row shows while selecting (same row for bridge and desktop chats).
        // On the way out (last row unchecked, X or Back) the box keeps its last checked look, so
        // the checkmark fades and slides away together with the red tint instead of flipping to
        // an empty square that lingers on a still-tinted card (Kyle, 2026-12-30).
        val checkbox: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = selecting,
                enter = fadeIn(tween(160)) + expandHorizontally(tween(200)),
                exit = fadeOut(tween(140)) + shrinkHorizontally(tween(160)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Fixed 32dp slot: the title row's own height (the 3-dot IconButton, 32dp).
                    // Material's Checkbox enforces a 48dp minimum touch target, which made every
                    // card 16dp taller only while the box was laid out; shrinkHorizontally only
                    // animates width, so the moment the exit finished the box node was removed
                    // and every card dropped 16dp in a single frame (the deselect jolt, Kyle
                    // 2026-12-31). The row itself is the tap/hold target, so the box does not
                    // need the extra touch padding. With the slot pinned to 32dp the card height
                    // never changes: only the box slides sideways and fades.
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                            Checkbox(
                                checked = if (selecting) checked else boxChecked.value,
                                onCheckedChange = { toggleRow(row) },
                                modifier = Modifier.size(24.dp),
                                colors = CheckboxDefaults.colors(checkedColor = Red, uncheckedColor = Gray, checkmarkColor = OffWhite),
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
        when (row) {
            is ChatRow.Bridge -> {
                val s = row.s
                Card(rowModifier, colors = CardDefaults.cardColors(containerColor = cardColor)) {
    Column(Modifier.padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            checkbox()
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
            // One format for bridge and desktop rows: harness · model · project (or folder).
            row.rowSubtitle(
                harnessNames = harnessNames,
                projects = bionicCatalog?.projects.orEmpty(),
            ),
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
        if (s.summary.isNotBlank()) {
            // The AI one-liner about what the chat is about, in place of the old
            // fragment of the last message (Kyle: the fragment was scuffed).
            Spacer(Modifier.height(8.dp))
            Text(
                s.summary,
                Modifier.fillMaxWidth(),
                fontSize = 12.sp, color = OffWhite.copy(alpha = 0.7f),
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
            is ChatRow.Desktop -> Card(rowModifier, colors = CardDefaults.cardColors(containerColor = cardColor)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        checkbox()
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

            Column(Modifier.fillMaxSize().padding(pad)) {
                TabRow(selectedTabIndex = tab, containerColor = Black, contentColor = OffWhite) {
                    Tab(selected = tab == 0, onClick = { hub.homeTab.value = 0 }, text = { Text("Chats") })
                    Tab(selected = tab == 1, onClick = { hub.homeTab.value = 1 }, enabled = bionic, text = { Text("Projects") })
                }
                if (tab == 1 && bionic) {
                    BionicScreen(hub, client, embedded = true)
                } else if (rows.isEmpty() && chatFilter.isActive) {
                    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                        Text("No chats match these filters", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = { chatFilter = ChatFilter() }) { Text("Clear filters") }
                    }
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
                    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { refreshChats() }, modifier = Modifier.fillMaxSize()) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                        items(display, key = { it.row.key }) { entry ->
                            val row = entry.row
                            if (entry.isSide) {
                                // Guide rail + the same card, indented under its parent. The rail
                                // is drawn behind the whole row (card + padding) on a Box whose
                                // height IS the row's height, so the vertical runs continuously
                                // from the parent card through every child. (A fillMaxHeight Box
                                // inside a Row in a LazyColumn item collapses to zero height.)
                                Box(
                                    Modifier.fillMaxWidth().drawBehind {
                                        val cx = 14.dp.toPx()
                                        val cy = size.height / 2
                                        drawLine(Gray.copy(alpha = 0.55f), Offset(cx, 0f), Offset(cx, if (entry.lastChild) cy else size.height), strokeWidth = 2.dp.toPx())
                                        drawLine(Gray.copy(alpha = 0.55f), Offset(cx, cy), Offset(28.dp.toPx(), cy), strokeWidth = 2.dp.toPx())
                                    }.padding(top = 8.dp, bottom = 8.dp),
                                ) {
                                    ChatCard(row, Modifier.fillMaxWidth().padding(start = 28.dp))
                                }
                            } else {
                                // No bottom gap when children follow: the first child's rail
                                // starts at its row's top, directly under this card.
                                ChatCard(row, if (entry.hasKids) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(bottom = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    } // end ModalNavigationDrawer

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

    // Delete means delete, everywhere (Kyle, 2026-12-27: "i dont understand why deleting on mobile doesnt
    // also just delete on desktop"). A Bionic chat's row force-purges the chat in Bionic itself behind this
    // confirm; any other session is stopped and its transcript removed. The automatic empty-chat dispose
    // cleanup keeps its content guard (the 12/26 wipe); explicit deletes behind a confirm do not need one.
    // The bridge then sends the new list, so the row goes away on its own.
    deleteTarget?.let { s ->
        val isBionic = s.harness == "bionic"
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Surface,
            title = { Text(if (isBionic) "Delete chat?" else "Delete session?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (isBionic) "Stops the live session and deletes the chat here and in Bionic on your PC. It's gone from both. Files the agent changed stay as they are."
                        else "Stops the process if it is running and removes the transcript from the bridge. Files the agent changed stay as they are.",
                    )
                    Text(s.title, color = Gray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        runCatchingCancellable { if (isBionic) client.delete(s.id, dropBionic = true, force = true) else client.delete(s.id) }
                            .onSuccess { say("Deleted") }
                            .onFailure { say(it.message ?: "Could not delete the session") }
                    }
                }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }

    // Multi-select delete: one red/black confirm for the whole selection, then every row goes away here
    // AND in Bionic (bridge rows force-purge their Bionic chat, desktop-only rows delete in Bionic), same
    // rule as the per-row Delete. The bridge pushes the new list, so the rows leave on their own.
    if (deleteConfirm) {
        val rows = selectedRows.toList()
        AlertDialog(
            onDismissRequest = { deleteConfirm = false },
            containerColor = Surface,
            title = { Text("Delete ${rows.size} chat${if (rows.size == 1) "" else "s"}?") },
            text = {
                Text(
                    // Plain sentences (Kyle, 2026-12-27: jargon read as "what the fuck does this even
                    // mean", then "why doesn't deleting on mobile delete on desktop", then "you dont need
                    // to say what cancel does. people arent tht fucking dumb mate"): delete means gone
                    // from the phone list AND from Bionic on the PC; the Cancel button speaks for itself.
                    "Delete stops the live sessions and removes these chats here and in Bionic on your " +
                        "PC. Gone from both.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirm = false
                    scope.launch {
                        var done = 0
                        var firstError: String? = null
                        for (row in rows) {
                            runCatchingCancellable {
                                when (row) {
                                    is ChatRow.Bridge -> client.delete(row.s.id, dropBionic = true, force = true)
                                    is ChatRow.Desktop -> client.bionicDeleteChat(row.project.id, row.chat.id, force = true)
                                }
                            }.onSuccess { done++ }.onFailure { if (firstError == null) firstError = it.message }
                        }
                        exitSelecting()
                        say(
                            if (done == rows.size) "Deleted $done chat${if (done == 1) "" else "s"}"
                            else "Deleted $done of ${rows.size}" + (firstError?.let { ": $it" } ?: "")
                        )
                    }
                }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { deleteConfirm = false }) { Text("Cancel") } },
        )
    }
}

} // end SessionsScreen

/** One rendered home-list entry: a top-level row, or a side chat nested under its parent. */
private data class ChatDisplayEntry(val row: ChatRow, val isSide: Boolean, val lastChild: Boolean, val hasKids: Boolean)

/** One row of the home list: a bridge session, or a Bionic chat that never ran through the bridge. */
sealed interface ChatRow {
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

// ---------------------------------------------------------------- hold-to-select

private const val HOLD_TIMEOUT_MS = 420L
private const val HOLD_SLOP_PX = 24f

/**
 * Tap fires onTap once the finger lifts quickly. Holding about 400 ms without moving fires
 * onHoldStart once and keeps firing onHoldEnd when the finger lifts, so the caller can open
 * multi-select from the row the finger landed on. Scrolling or dragging cancels both, including
 * the LIST scrolling under a stationary finger: a pause mid-scroll delivers no pointer events at
 * all to the row, and the old timer read that silence as a hold (Kyle, 2026-12-27: scrolling and
 * pausing a second opened multi-select), so the list's scroll state is watched for the whole
 * pending window and any scroll cancels the gesture, tap included (a small nudge scroll ending
 * in a lift is not a tap).
 * An event an inner clickable consumed (the 3-dot menu) is never a row tap: the child owns that
 * gesture. Events after the hold starts are consumed so an inner clickable cannot fire either.
 * onPress(true) fires only once the hold is recognized (right before onHoldStart), never on a
 * plain tap: a quick tap used to dip the card before the chat opened (Kyle, 2026-12-30).
 * onPress(false) fires when the gesture ends; the callback runs on every exit path through
 * finally. The callbacks live in rememberUpdatedState and pointerInput is keyed on Unit, so a
 * recomposition mid-gesture (pressed flips when the hold starts, selecting opens the checkboxes)
 * never restarts the pointer loop and drops the hold.
 */
@Composable
private fun Modifier.holdGesture(
    scrollState: LazyListState?,
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onPress: (Boolean) -> Unit = {},
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val holdStart by rememberUpdatedState(onHoldStart)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    val press by rememberUpdatedState(onPress)
    val scroll by rememberUpdatedState(scrollState)
    return pointerInput(Unit) {
        // PointerInputScope is not a CoroutineScope, so the scroll watcher's launch/delay need one:
        // coroutineScope around the gesture loop, cancelled with the modifier like everything else.
        coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = down.position
            try {
                var result = 0 // 0 pending, 1 quick lift (tap), 2 moved or taken over (cancel)
                var scrolled = false
                val watcher = scroll?.let { state ->
                    launch {
                        while (true) {
                            if (state.isScrollInProgress) { scrolled = true; break }
                            delay(16)
                        }
                    }
                }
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
                watcher?.cancel()
                if (scrolled) return@awaitEachGesture
                if (result == 1) { tap(); return@awaitEachGesture }
                if (result != 0) return@awaitEachGesture
                // Only a real hold presses the card down; a quick tap must not nudge it.
                press(true)
                holdStart()
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull() ?: continue
                    ev.changes.forEach { it.consume() }
                    if (ev.type == PointerEventType.Release || (ch.position - start).getDistance() > HOLD_SLOP_PX * 3) break
                }
                holdEnd()
            } finally {
                press(false)
            }
        }
        }
    }
}

