package dev.kyleporter.harnessremote.net

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Phone-side copy of the bridge's FILE_DOWNLOAD_MAX; keep in step. */
const val DOWNLOAD_MAX_BYTES = 10L * 1024 * 1024 * 1024

/** One file in a session's folder (WS "files"), for the Artifacts panel. [over]: above the bridge's download cap. */
data class FileEntry(val name: String, val path: String, val rel: String, val size: Long, val mtime: Long, val over: Boolean)

/** A session's folder on the computer ([root]; a Bionic chat: its project workspace) and its files, newest first. */
data class SessionFiles(val root: String, val files: List<FileEntry>)

sealed interface ConnState {
    data object Connecting : ConnState
    data object Connected : ConnState
    data class Retrying(val seconds: Int, val reason: String) : ConnState
    data class Failed(val reason: String) : ConnState
    data object Closed : ConnState
}

/** [context] (the application) is used to read picked files for chunked uploads. [http] is shared with [DownloadManager]. */
class BridgeClient(val server: Server, internal val http: OkHttpClient, private val context: Context? = null) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val rid = AtomicInteger()
    private val eventFlows = HashMap<String, MutableStateFlow<List<BridgeEvent>>>()
    private val progressFlows = HashMap<String, MutableStateFlow<Map<String, String>>>()
    private val activityFlows = HashMap<String, MutableStateFlow<Activity?>>()
    private val subscribed = LinkedHashSet<String>()
    private val synced = HashSet<String>()
    private var socket: WebSocket? = null
    private var wanted = false
    private var attempt = 0
    private var retryJob: Job? = null
    private var checking: Job? = null
    private val flushLock = Mutex()
    private val messageLock = Mutex()
    private val awaiting = HashSet<String>()
    private val outboxFailures = HashMap<String, String>()
    // Bionic catalog and per-chat status come back from the bridge through a driver node one-shot
    // (seconds). Remember the last of each so the settings dialog and the chat-open pre-warm can
    // paint instantly and refresh behind the seed.
    @Volatile private var bionicListCache: JSONObject? = null
    private val chatStatusCache = ConcurrentHashMap<String, JSONObject>()
    private val contextUsageCache = ConcurrentHashMap<String, ContextUsage>()
    private val forkableCache = ConcurrentHashMap<String, List<String>>()

    val conn = MutableStateFlow<ConnState>(ConnState.Closed)
    val hello = MutableStateFlow<Hello?>(null)
    val sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val outbox = MutableStateFlow<List<Outgoing>>(emptyList())
    /** Messages the bridge refused from the outbox (session id to reason). A list, not one slot: two
     *  failures in a row used to overwrite the first one before the chat could show it. */
    val outboxErrors = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    /** Outgoing message id to upload progress (0..1) while its big files stream to the bridge. */
    val uploadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())

    var onSessions: ((old: List<SessionSummary>, new: List<SessionSummary>) -> Unit)? = null

    @Volatile var clockOffset = 0L
        private set

    fun connect() {
        wanted = true
        retryJob?.cancel()
        open()
    }

    fun close() {
        wanted = false
        retryJob?.cancel()
        socket?.close(1000, null)
        socket = null
        conn.value = ConnState.Closed
        failPending("Disconnected")
        scope.cancel()
    }

    fun reconnectNow() {
        if (!wanted || conn.value == ConnState.Connected || conn.value == ConnState.Connecting) return
        retryJob?.cancel()
        open()
    }

    /**
     * Called when the app comes back to the foreground or the phone's network changes (Wi-Fi, mobile data,
     * Tailscale switching on or off). A socket can look connected after the network under it went away,
     * so a connected client pings the bridge and starts over if the ping goes unanswered.
     */
    fun wake() {
        if (!wanted) return
        when (conn.value) {
            ConnState.Connected -> {
                if (checking?.isActive == true) return
                checking = scope.launch {
                    val alive = runCatching { request("ping", timeoutMs = 4_000) }.isSuccess
                    if (!alive && conn.value == ConnState.Connected) reopen("The bridge stopped answering")
                }
            }
            is ConnState.Retrying -> { retryJob?.cancel(); open() }
            else -> {}
        }
    }

    private fun reopen(reason: String) {
        socket?.cancel()
        socket = null
        failPending(reason)
        attempt = 0
        retryJob?.cancel()
        open()
    }

    private fun open() {
        conn.value = ConnState.Connecting
        val req = Request.Builder()
            .url(server.wsUrl())
            .header("Authorization", "Bearer ${server.token}")
            .build()
        socket = http.newWebSocket(req, Listener())
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket !== socket) return@launch
                attempt = 0
                conn.value = ConnState.Connected
                for (id in subscribed.toList()) launch { runCatching { subscribe(id) } }
                launch { flushOutbox() }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch {
                if (webSocket !== socket) return@launch
                try {
                    // A subscribe reply can be several MB of JSON. Parse it off Main, then hand
                    // it back on Main in arrival order; messageLock keeps hello / sessions /
                    // event ordering while the parse runs and lets the UI keep drawing.
                    messageLock.withLock {
                        if (webSocket !== socket) return@withLock
                        val o = withContext(Dispatchers.Default) { JSONObject(text) }
                        if (webSocket !== socket) return@withLock
                        handle(o)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One malformed message must not vanish without a trace (it used to be a bare runCatching);
                    // the parser inside handle is tolerant per entry, this catches what is left.
                    android.util.Log.w("BridgeClient", "Dropped a bridge message: ${e.message}", e)
                }
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            scope.launch { if (webSocket === socket) dropped("Connection closed") }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            scope.launch {
                if (webSocket !== socket) return@launch
                if (response?.code == 401) {
                    wanted = false
                    socket = null
                    failPending("Unauthorized")
                    conn.value = ConnState.Failed("The bridge rejected this phone's token. Pair again.")
                } else {
                    dropped(t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    private fun dropped(reason: String) {
        socket = null
        failPending(reason)
        if (!wanted) {
            conn.value = ConnState.Closed
            return
        }
        val wait = minOf(30, 1 shl minOf(attempt, 5))
        attempt++
        conn.value = ConnState.Retrying(wait, reason)
        retryJob = scope.launch {
            delay(wait * 1000L)
            if (wanted) open()
        }
    }

    private fun failPending(reason: String) {
        val all = pending.values.toList()
        pending.clear()
        all.forEach { it.completeExceptionally(ConnectionLost(reason)) }
    }

    private fun handle(o: JSONObject) {
        when (o.str("t")) {
            "hello" -> {
                val h = parseHello(o)
                if (h.now > 0) clockOffset = System.currentTimeMillis() - h.now
                hello.value = h
                setSessions(parseSessions(o.optJSONArray("sessions")))
            }
            "sessions" -> setSessions(parseSessions(o.optJSONArray("sessions")))
            "activity" -> activityFlows.getOrPut(o.str("id")) { MutableStateFlow(null) }.value = parseActivity(o.optJSONObject("activity"))
            "progress" -> {
                val flow = progressFlows.getOrPut(o.str("id")) { MutableStateFlow(emptyMap()) }
                flow.value = flow.value + (o.str("toolId") to o.str("text"))
            }
            "event" -> {
                val id = o.str("id")
                val ev = parseEvent(o.getJSONObject("ev"))
                // A user event for a message this phone just sent arrives before the send ack, so drop
                // its dimmed "sending..." bubble now: otherwise the confirmed bubble and the unsent
                // one paint stacked for a frame, then one vanishes (the send flicker). flushOutbox's
                // removal after the ack then finds nothing and is a no-op.
                val alreadyHave = eventFlows[id]?.value?.any { it.seq == ev.seq } == true
                if (ev.kind == "user" && !alreadyHave) {
                    val byCid = ev.cid.isNotEmpty() && outbox.value.any { it.cid == ev.cid && it.sessionId == id }
                    if (byCid) {
                        outbox.value = outbox.value.filterNot { it.cid == ev.cid && it.sessionId == id }
                    } else if (ev.cid.isNotEmpty()) {
                        // The bridge confirmed this message but no outbox entry carries its cid any more (or never
                        // did): drop the oldest outbox twin of this chat with the same text, so a dimmed
                        // duplicate cannot linger under the confirmed bubble while the reply already streams
                        // (Kyle 20:06: a second dimmed bubble stayed for seconds and the new reply's first
                        // thought showed up between the two). An event with a KNOWN cid only ever removes its
                        // own entry, so two identical sends in a row stay untouched.
                        val want = ev.text.trim()
                        if (want.isNotEmpty()) {
                            val i = outbox.value.indexOfFirst { it.sessionId == id && it.text.trim() == want }
                            if (i >= 0) outbox.value = outbox.value.filterIndexed { j, _ -> j != i }
                        }
                    }
                }
                if (ev.kind == "toolres") progressFlows[id]?.let { it.value = it.value - ev.toolId }
                val flow = eventFlows[id] ?: return
                val cur = flow.value
                if (cur.any { it.seq == ev.seq }) return // duplicate push (re-subscribe / re-replay): already have it
                // Insert in seq order instead of only appending: a driver catch-up replay can finish
                // after a newer live event (a send made mid-replay) was already appended, and the old
                // `ev.seq > cur.last().seq` guard dropped the replayed event for good. Nothing ever
                // re-subscribed, so the chat then sat behind forever (Cheap Test Call, 1.6.201 report).
                val idx = cur.indexOfFirst { it.seq > ev.seq }.let { if (it < 0) cur.size else it }
                flow.value = cur.subList(0, idx) + ev + cur.subList(idx, cur.size)
                if (idx < cur.size) {
                    // A hole below the tail: the missing seqs may never arrive live. Pull them from
                    // the server (subscribe merges as a union, so anything already here is kept)
                    // from the event just before the hole.
                    val pred = if (idx == 0) 0L else cur[idx - 1].seq
                    scope.launch { runCatching { subscribe(id, afterOverride = pred) } }
                }
            }
            "truncated" -> {
                // A revert (swirl): the bridge dropped this message and everything after it. Filter the
                // local list down so ItemsCache sees a size change and rebuilds the chat from the short list.
                val id = o.str("id")
                val fromSeq = o.optLong("fromSeq")
                val flow = eventFlows[id] ?: return
                flow.value = flow.value.filter { it.seq < fromSeq }
            }
            "event_removed" -> {
                // The bridge dropped one queued user event (taken back into the editor, or force-sent):
                // filter the local list so the row disappears without a resubscribe.
                val id = o.str("id")
                val seq = o.optLong("seq")
                val flow = eventFlows[id] ?: return
                flow.value = flow.value.filter { it.seq != seq }
            }
            "event_update" -> {
                // An event changed in place on the bridge (entryId pinned, a queued message delivered):
                // replace the copy with the same seq so the phone stops showing the stale state.
                val id = o.str("id")
                val ev = o.optJSONObject("ev")?.let(::parseEvent) ?: return
                val flow = eventFlows[id] ?: return
                val cur = flow.value
                val i = cur.indexOfFirst { it.seq == ev.seq }
                if (i < 0) return
                flow.value = cur.toMutableList().also { it[i] = ev }
            }
        }
        if (o.has("rid") && !o.isNull("rid")) pending.remove(o.optInt("rid"))?.complete(o)
    }

    private fun setSessions(list: List<SessionSummary>) {
        val old = sessions.value
        // Newest first: the bridge's list order is not guaranteed, and the newest chat belongs on top.
        sessions.value = list.sortedByDescending { it.updatedAt }
        onSessions?.invoke(old, sessions.value)
    }

    suspend fun request(type: String, timeoutMs: Long = 20_000, build: JSONObject.() -> Unit = {}): JSONObject {
        val id = rid.incrementAndGet()
        val msg = JSONObject().put("t", type).put("rid", id).apply(build)
        val d = CompletableDeferred<JSONObject>()
        pending[id] = d
        val text = msg.toString()
        // OkHttp closes the whole socket when one message would push its send queue past 16 MiB, and the
        // outbox would then retry it forever. Refuse it here instead, as an error the user sees.
        if (text.length > MAX_SEND_BYTES / 3 && text.toByteArray().size > MAX_SEND_BYTES) {
            throw BridgeException("Too large to send in one message (${humanSize(MAX_SEND_BYTES)} max). Remove some attachments.")
        }
        val ws = socket
        if (ws == null || conn.value != ConnState.Connected || !ws.send(text)) {
            pending.remove(id)
            throw ConnectionLost("Not connected to the bridge")
        }
        val r = try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            throw ConnectionLost("The bridge did not answer")
        } finally {
            pending.remove(id)
        }
        if (r.str("t") == "error") throw BridgeException(r.str("error"))
        return r
    }

    fun events(id: String): StateFlow<List<BridgeEvent>> = eventFlows.getOrPut(id) { MutableStateFlow(emptyList()) }

    fun progress(id: String): StateFlow<Map<String, String>> = progressFlows.getOrPut(id) { MutableStateFlow(emptyMap()) }

    fun activity(id: String): StateFlow<Activity?> = activityFlows.getOrPut(id) { MutableStateFlow(null) }

    fun isSynced(id: String): Boolean = id in synced

    private val prefetching = HashSet<String>()

    /** Fetches a chat's history in the background (no-op while it is already synced or in flight),
     *  so opening a row from the list paints from the event flow instead of waiting on history. */
    fun prefetch(id: String) {
        if (id in synced || !prefetching.add(id)) return
        scope.launch {
            try { subscribe(id) } catch (_: Exception) { /* the row's own subscribe retries on open */ }
            finally { prefetching.remove(id) }
        }
    }

    private val subscribeJobs = HashMap<String, Deferred<Unit>>()

    /** [afterOverride] pulls history from an explicit seq (gap repair after an out-of-order live
     *  event); by default a synced chat asks only for what is newer than its tail. Concurrent
     *  callers (open retry loop, reconnect, prefetch) join one in-flight request instead of
     *  racing their own `after` snapshots against each other. */
    suspend fun subscribe(id: String, afterOverride: Long? = null) {
        val running = subscribeJobs[id]
        if (running != null && running.isActive) {
            running.await()
            // Joining an in-flight subscribe is fine for a normal refresh, but a gap
            // repair (explicit after) can be older than the snapshot that request took;
            // returning here would leave the hole. Fall through and run our own request.
            if (afterOverride == null) return
        }
        val job = scope.async<Unit> {
            subscribed.add(id)
            val flow = eventFlows.getOrPut(id) { MutableStateFlow(emptyList()) }
            val after = afterOverride ?: if (id in synced) flow.value.lastOrNull()?.seq ?: 0L else 0L
            val r = request("subscribe") { put("id", id); put("after", after) }
            // A 4000-event history is a couple of MB of JSON; decoding it on Main froze the
            // opening chat for hundreds of ms. Parse off Main, then merge on Main against the
            // latest flow value so a live event that landed during the parse is never lost.
            val (incoming, incomingActivity) = withContext(Dispatchers.Default) {
                parseEvents(r.optJSONArray("events")).distinctBy { it.seq }.sortedBy { it.seq } to
                    parseActivity(r.optJSONObject("activity"))
            }
            activityFlows.getOrPut(id) { MutableStateFlow(null) }.value = incomingActivity
            // Incoming (server) copy wins for duplicate seqs: it carries later in-place mutations
            // (e.g. a user_entry entryId pin) that a live copy received before them did not.
            flow.value = mergeEvents(incoming, flow.value)
            synced.add(id)
        }
        subscribeJobs[id] = job
        try { job.await() } finally { if (subscribeJobs[id] === job) subscribeJobs.remove(id) }
    }

    suspend fun models(): ModelCatalog = parseModels(request("models"))

    /** Bionic skills installed on the computer; the composer autocomplete offers them as /skill-name. */
    /** Bionic's built-in slash commands for one chat (live from Bionic's module diagnostics);
     *  the composer autocomplete offers them alongside the skills. */
    suspend fun bionicBuiltins(project: String, session: String): List<BuiltinCommand> {
        if (project.isBlank() || session.isBlank()) return emptyList()
        val o = request("bionic-builtins") { put("project", project); put("session", session) }
        val arr = o.optJSONArray("builtins") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val b = arr.optJSONObject(i) ?: return@mapNotNull null
            val keyword = b.optString("keyword")
            if (keyword.isBlank()) null else BuiltinCommand(keyword, b.optString("label"), b.optString("description"), b.optString("moduleIdentifier"), b.optString("resolvedSlashCommandId"))
        }
    }

    /** Submit a Bionic built-in slash command (/compact, /code-review) the way the desktop does:
     *  as a module slash command, not as chat text. */
    suspend fun bionicSlashCommand(id: String, resolvedSlashCommandId: String, keyword: String) {
        request("bionic-slash-command") { put("id", id); put("resolvedSlashCommandId", resolvedSlashCommandId); put("keyword", keyword) }
    }

    /** Archive a Bionic chat (keeps its history; removes it from the active lists). */
    suspend fun bionicArchive(id: String) {
        request("bionic-archive") { put("id", id) }
    }

    suspend fun skills(project: String = "", session: String = ""): List<SkillInfo> {
        // For a Bionic chat pass its project/session: the bridge then returns the skills Bionic itself
        // lists for that session, each with its SKILL.md path (Bionic's resourceId).
        val o = request("skills") {
            if (project.isNotBlank() && session.isNotBlank()) { put("project", project); put("session", session) }
        }
        val arr = o.optJSONArray("skills") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = s.optString("name")
            if (name.isBlank()) null else SkillInfo(name, s.optString("description"), s.optString("path"))
        }
    }

    suspend fun startLmStudio(): ModelCatalog = parseModels(request("lms-start"))

    suspend fun listDir(path: String?): DirListing = parseListing(request("ls") { if (path != null) put("path", path) })

    suspend fun create(harness: String, cwd: String, model: String, provider: String, title: String, askPermission: Boolean = true, review: Boolean = true): SessionSummary {
        val r = request("create") {
            put("harness", harness); put("cwd", cwd); put("model", model); put("provider", provider); put("title", title)
            put("permissions", if (askPermission) "ask" else "auto")
            put("review", review)
        }
        val s = parseSession(r.getJSONObject("session"))
        subscribed.add(s.id)
        eventFlows.getOrPut(s.id) { MutableStateFlow(emptyList()) }
        return s
    }

    /** All Bionic projects and their chats. The bridge asks Bionic each time, so allow it a while. */
    suspend fun bionicList(): JSONObject = request("bionic-list", timeoutMs = 45_000).also { bionicListCache = it }

    /** The last bionic-list result, any age, for instant seeds (the caller refreshes behind it). */
    fun cachedBionicList(): JSONObject? = bionicListCache

    /** Opens an existing Bionic chat as a bridge session: its history arrives as events, then it follows live.
     *  [model] and [effort] (when the caller has them from the catalog) seed the session header at once. */
    suspend fun bionicOpen(project: String, session: String, title: String, model: String = "", effort: String = ""): SessionSummary =
        adopt(request("bionic-open") {
            put("project", project); put("session", session); put("title", title)
            if (model.isNotBlank()) put("model", model)
            if (effort.isNotBlank()) put("effort", effort)
        })

    /** Starts a new chat in a Bionic project. */
    /** New chat in a Bionic project. Model/effort are optional; both can also be changed in place later. */
    suspend fun bionicCreate(project: String, model: String = "", effort: String = "", title: String = ""): SessionSummary =
        adopt(request("bionic-create", timeoutMs = 60_000) {
            put("project", project)
            if (model.isNotBlank()) put("model", model)
            if (effort.isNotBlank()) put("effort", effort)
            if (title.isNotBlank()) put("title", title)
        })

    suspend fun bionicNewProject(name: String, folder: String): JSONObject =
        request("bionic-new-project", timeoutMs = 45_000) { put("name", name); put("folder", folder) }

    /** Takes a queued message back out of the driver's queue; the caller puts its text in the editor. */
    suspend fun bionicQueueRemove(id: String, seq: Long) {
        request("bionic-queue-remove") { put("id", id); put("seq", seq) }
    }

    /** Sends a queued message now: the driver interrupts the running turn and delivers it as its own. */
    suspend fun bionicQueueForce(id: String, seq: Long) {
        request("bionic-queue-force") { put("id", id); put("seq", seq) }
    }

    private fun adopt(r: JSONObject): SessionSummary {
        val s = parseSession(r.getJSONObject("session"))
        subscribed.add(s.id)
        eventFlows.getOrPut(s.id) { MutableStateFlow(emptyList()) }
        return s
    }

    /**
     * Sends a message, or keeps it in the outbox when the bridge can't be reached right now. Throws only when
     * the bridge refused the message. Each message carries an id so a retry after a dropped reply is not run twice.
     */
    suspend fun send(id: String, text: String, photos: List<Photo> = emptyList(), interrupt: Boolean = false, files: List<FileAttachment> = emptyList(), skills: List<String> = emptyList(), cid: String = UUID.randomUUID().toString()) {
        val msg = Outgoing(cid, id, text, photos, interrupt, files, skills)
        outbox.value = outbox.value + msg
        awaiting += msg.cid
        // Run on the client's scope: leaving the chat while a big file uploads must not cancel the upload.
        try { scope.async { flushOutbox() }.await() } finally { awaiting -= msg.cid }
        outboxFailures.remove(msg.cid)?.let { throw BridgeException(it) }
    }

    /**
     * The swirl on a user bubble: reverts the chat to just before that message. [seq] is the bridge's
     * position of the message (what it truncates on); [entryId] and [text] let the driver find the same
     * message in Bionic and roll its transcript back too. The composer is filled by the caller, not here.
     */
    suspend fun revertMessage(id: String, seq: Long, entryId: String, text: String) {
        request("revert-message", timeoutMs = 45_000) {
            put("id", id); put("seq", seq); put("entryId", entryId); put("text", text)
        }
    }

    /**
     * Streams one picked file to the bridge in 1 MiB chunks (POST /upload) for session [session]; a send then
     * refers to it by the returned id. Never holds more than one chunk in memory.
     */
    suspend fun uploadFile(
        context: Context, uri: Uri, name: String, mime: String, size: Long, session: String,
        onProgress: (Long) -> Unit = {}, keepGoing: () -> Boolean = { true },
    ): UploadedFile = uploadChunked(http, server, context.contentResolver, uri, name, mime, size, session, onProgress, keepGoing)

    /**
     * Uploads the big files of [msg] that are not on the bridge yet and returns the message with their upload ids.
     * The outbox entry is updated after each file, so a resend after a dropped connection does not upload again
     * (unless the upload is old enough that the bridge may have dropped it, see UPLOAD_REUSE_MS).
     */
    private suspend fun uploadPending(msg: Outgoing): Outgoing {
        val now = System.currentTimeMillis()
        val fresh = { f: FileAttachment -> f.uploadId != null && now - f.uploadedAt in 0 until UPLOAD_REUSE_MS }
        val big = msg.files.filter { it.uri != null && !fresh(it) }
        if (big.isEmpty()) return msg
        val ctx = context ?: throw BridgeException("This build can't upload big files")
        val total = msg.files.filter { it.uri != null }.sumOf { it.size.coerceAtLeast(0) }.coerceAtLeast(1)
        var done = msg.files.filter { it.uri != null && fresh(it) }.sumOf { it.size.coerceAtLeast(0) }
        var current = msg
        val stillWanted = { outbox.value.any { it.cid == msg.cid } }
        uploadProgress.update { it + (msg.cid to (done.toFloat() / total)) }
        for (f in big) {
            val base = done
            val up = try {
                uploadFile(ctx, Uri.parse(f.uri ?: continue), f.name, f.mimeType, f.size, msg.sessionId, onProgress = { sent ->
                    uploadProgress.update { it + (msg.cid to ((base + sent).toFloat() / total).coerceIn(0f, 1f)) }
                }, keepGoing = stillWanted)
            } catch (e: UploadNetworkError) {
                // The upload's connection failed. If the bridge stopped answering altogether (the socket can look
                // connected for a while after the network changed), start over and keep the message queued;
                // otherwise the bridge is there and this is a real failure.
                val alive = conn.value == ConnState.Connected && runCatching { request("ping", timeoutMs = 4_000) }.isSuccess
                if (!alive) {
                    if (conn.value == ConnState.Connected) reopen("The bridge stopped answering")
                    throw ConnectionLost(e.message ?: "Connection lost")
                }
                throw e
            }
            done += f.size.coerceAtLeast(0)
            val stamp = System.currentTimeMillis()
            current = current.copy(files = current.files.map { if (it === f) it.copy(uploadId = up.id, uploadedAt = stamp) else it })
            val updated = current
            outbox.value = outbox.value.map { if (it.cid == msg.cid) updated else it }
        }
        return current
    }

    /** Drops a queued message; one whose files are uploading stops before its next chunk and is not sent. */
    fun cancelOutgoing(cid: String) {
        val gone = outbox.value.filter { it.cid == cid }
        outbox.value = outbox.value.filterNot { it.cid == cid }
        gone.forEach { releaseFiles(it) }
    }

    /** Gives back the read access taken on big files when they were picked (see loadFile). */
    private fun releaseFiles(msg: Outgoing) {
        val resolver = context?.contentResolver ?: return
        for (f in msg.files) {
            val u = f.uri ?: continue
            runCatching { resolver.releasePersistableUriPermission(Uri.parse(u), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    private suspend fun flushOutbox() = flushLock.withLock {
        while (true) {
            var next = outbox.value.firstOrNull() ?: return@withLock
            if (conn.value != ConnState.Connected) return@withLock
            try {
                // Files over INLINE_FILE_BYTES go to the bridge first, in chunks; the send names them by upload id.
                next = uploadPending(next)
                val ready = next
                // Cancelled while its files were uploading: drop it without sending.
                if (outbox.value.none { it.cid == ready.cid }) throw UploadCancelled("Message cancelled")
                request("send") {
                    put("id", ready.sessionId); put("text", ready.text); put("cid", ready.cid)
                    if (ready.interrupt) put("interrupt", true)
                    if (ready.photos.isNotEmpty()) {
                        put("images", JSONArray(ready.photos.map { JSONObject().put("data", it.data).put("mimeType", it.mimeType) }))
                        put("thumbs", JSONArray(ready.photos.map { it.thumb }))
                    }
                    if (ready.files.isNotEmpty()) {
                        put("files", JSONArray(ready.files.map {
                            val o = JSONObject().put("name", it.name).put("mimeType", it.mimeType)
                            if (it.uploadId != null) o.put("uploadId", it.uploadId) else o.put("data", it.data)
                        }))
                    }
                    if (ready.skills.isNotEmpty()) put("skills", JSONArray(ready.skills))
                }
            } catch (e: ConnectionLost) {
                val cid = next.cid
                uploadProgress.update { it - cid }
                return@withLock
            } catch (e: CancellationException) {
                val cid = next.cid
                uploadProgress.update { it - cid }
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: "The bridge refused the message"
                if (next.cid in awaiting) outboxFailures[next.cid] = reason
                else outboxErrors.update { it + (next.sessionId to "Not sent: \"${next.text.take(40)}\": $reason") }
            }
            val sentCid = next.cid
            uploadProgress.update { it - sentCid }
            // The entry may already be gone: a user event carrying the cid removes it before the ack.
            // Either way the send is settled (sent or refused), so give back the file permissions.
            outbox.value = outbox.value.filterNot { it.cid == sentCid }
            releaseFiles(next)
        }
    }

    suspend fun setModel(id: String, model: String, provider: String) {
        request("set-model") { put("id", id); put("model", model); put("provider", provider) }
    }

    suspend fun setReview(id: String, enabled: Boolean, model: String? = null, provider: String? = null) {
        request("set-review") {
            put("id", id); put("enabled", enabled)
            if (model != null) { put("model", model); put("provider", provider ?: "") }
        }
    }

    suspend fun setEffort(id: String, level: String) { request("set-effort") { put("id", id); put("level", level) } }

    suspend fun stdin(id: String, data: String) { request("stdin") { put("id", id); put("data", data) } }

    suspend fun answer(id: String, askId: String, value: String? = null, confirmed: Boolean? = null, cancelled: Boolean = false, freeForm: String? = null) {
        request("answer") {
            put("id", id); put("askId", askId)
            if (value != null) put("value", value)
            if (confirmed != null) put("confirmed", confirmed)
            if (cancelled) put("cancelled", true)
            if (freeForm != null) put("freeForm", freeForm)
        }
    }

    suspend fun stop(id: String) { request("stop") { put("id", id) } }

    suspend fun restart(id: String) { request("restart") { put("id", id) } }

    suspend fun rename(id: String, title: String) { request("rename") { put("id", id); put("title", title) } }

    suspend fun delete(id: String, dropBionic: Boolean = false, force: Boolean = false) {
        request("delete") { put("id", id); if (dropBionic) put("dropBionic", true); if (force) put("force", true) }
        subscribed.remove(id)
        eventFlows.remove(id)
        synced.remove(id)
    }

    // ---------------------------------------------------------------- Bionic chats
    // The *Chat variants act from the Bionic hub, where a chat is just a project + chat id and is
    // not a bridge session yet. The bridge resolves it in Bionic and acts there.

    suspend fun bionicRename(id: String, name: String) {
        request("bionic-rename", timeoutMs = 45_000) { put("id", id); put("name", name) }
    }

    /** Per-chat approval method (Bionic shell mode): off | manualReview | autoReview | allowAll. */
    suspend fun bionicSetShellMode(id: String, mode: String) {
        request("bionic-set-shell-mode", timeoutMs = 45_000) { put("id", id); put("mode", mode) }
    }

    /** The chat's current approval method and effort as Bionic reports them ("" = unknown or default). */
    suspend fun bionicChatStatus(id: String): JSONObject =
        request("bionic-get-chat-status", timeoutMs = 45_000) { put("id", id) }.also { chatStatusCache[id] = it }

    /** The last chat-status probe for this chat, any age, for instant seeds. */
    fun cachedChatStatus(id: String): JSONObject? = chatStatusCache[id]

    /** Bionic's live token estimate for this chat plus the model's context window (max 0 = unknown). */
    suspend fun bionicContextUsage(id: String): ContextUsage =
        parseContextUsage(request("bionic-context-usage", timeoutMs = 45_000) { put("id", id) }).also { contextUsageCache[id] = it }

    /** The last context-usage read for this chat, any age, for an instant seed on reopen. */
    fun cachedContextUsage(id: String): ContextUsage? = contextUsageCache[id]

    /** Text prefixes of this chat's assistant replies that Bionic has a fork point for (only these
     *  show the fork icon). */
    suspend fun bionicForkable(id: String): List<String> =
        request("bionic-forkable", timeoutMs = 45_000) { put("id", id) }.let { o ->
            val a = o.optJSONArray("prefixes")
            val list = (0 until (a?.length() ?: 0)).mapNotNull { a?.optString(it)?.ifBlank { null } }
            forkableCache[id] = list
            list
        }

    /** The last forkable-replies read for this chat, any age, for an instant seed on reopen. */
    fun cachedForkable(id: String): List<String>? = forkableCache[id]

    suspend fun bionicRenameChat(project: String, session: String, name: String) {
        request("bionic-rename", timeoutMs = 45_000) { put("project", project); put("session", session); put("name", name) }
    }

    /** Open-session callers name the destination `project` (legacy); hub callers name it `toProject`. */
    suspend fun bionicMove(id: String, toProject: String) {
        request("bionic-move", timeoutMs = 45_000) { put("id", id); put("project", toProject) }
    }

    suspend fun bionicMoveChat(project: String, session: String, toProject: String) {
        request("bionic-move", timeoutMs = 45_000) { put("project", project); put("session", session); put("toProject", toProject) }
    }

    /** Deletes the project in Bionic together with every chat in it; the bridge also closes any bridge session that was on them. */
    suspend fun bionicDeleteProject(project: String) {
        val r = request("bionic-delete-project", timeoutMs = 60_000) { put("project", project) }
        val removed = r.optJSONArray("removed") ?: return
        for (i in 0 until removed.length()) {
            val id = removed.optString(i)
            subscribed.remove(id)
            eventFlows.remove(id)
            synced.remove(id)
        }
    }

    /**
     * Deletes the chat in Bionic; the bridge also closes any bridge session that was open on it.
     * force = true is the phone's explicit Delete chat: the bridge purges the chat even when it still
     * has entries. Without it the bridge keeps a chat that carries content (the 2026-12-26 wipe came
     * from a dispose-time delete of a chat whose replay had not landed yet).
     */
    suspend fun bionicDeleteChat(project: String, session: String, force: Boolean = false) {
        val r = request("bionic-delete-chat", timeoutMs = 45_000) { put("project", project); put("session", session); if (force) put("force", true) }
        val removed = r.optJSONArray("removed") ?: return
        for (i in 0 until removed.length()) {
            val id = removed.optString(i)
            subscribed.remove(id)
            eventFlows.remove(id)
            synced.remove(id)
        }
    }

    /** Forks a Bionic chat at a message into a new chat and opens it on the bridge, like Bionic's fork. */
    suspend fun bionicForkChat(project: String, session: String, entry: String, text: String): SessionSummary =
        adopt(request("bionic-fork-chat", timeoutMs = 60_000) { put("project", project); put("session", session); put("entryId", entry); put("text", text) })

    suspend fun bionicSideChat(id: String, entry: String = ""): SessionSummary =
        adopt(request("bionic-side-chat", timeoutMs = 45_000) { put("id", id); if (entry.isNotBlank()) put("entry", entry) })

    suspend fun bionicSideChatIn(project: String, session: String): SessionSummary =
        adopt(request("bionic-side-chat", timeoutMs = 45_000) { put("project", project); put("session", session) })

    /** Sets this chat's MODEL in place (no new chat): bridge -> driver -> Bionic setSessionModel(modelSpecifier). */
    suspend fun bionicSetModel(id: String, model: String) {
        request("bionic-set-model", timeoutMs = 45_000) { put("id", id); put("model", model) }
    }

    /** Sets this chat's effort IN PLACE (no new chat): bridge -> driver -> Bionic setSessionModel(reasoningLevel). */
    suspend fun bionicSetEffort(id: String, level: String) {
        request("bionic-set-effort", timeoutMs = 45_000) { put("id", id); put("level", level) }
    }

    /** Streams one file from the computer to the app cache. The bridge checks the token and confines the path to its roots. */
    suspend fun downloadFile(path: String, dest: java.io.File): java.io.File = withContext(Dispatchers.IO) {
        val url = server.baseUrl.trimEnd('/') + "/file?path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${server.token}").build()
        // A stalled download used to hang the viewer on "Loading…"/"Saving…" forever (shared http has no read timeout).
        http.withReadTimeout(FILE_STALL_TIMEOUT_S).newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(res.body?.string().orEmpty()).str("error") }.getOrNull()
                throw BridgeException(msg ?: "The bridge refused the download (HTTP ${res.code})")
            }
            val body = res.body ?: throw BridgeException("The bridge sent no data")
            dest.parentFile?.mkdirs()
            body.byteStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
            dest
        }
    }

    /** The files in session [id]'s folder on the computer (all of them, newest first). */
    suspend fun sessionFiles(id: String): SessionFiles {
        val r = request("files", timeoutMs = 30_000) { put("id", id) }
        val a = r.optJSONArray("files")
        val files = (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }.map {
            FileEntry(it.str("name"), it.str("path"), it.str("rel"), it.optLong("size"), it.optLong("mtime"), it.optBoolean("over"))
        }
        return SessionFiles(r.str("root"), files)
    }

    /** A text file from the computer over GET /file, as UTF-8. Past [maxBytes] it is cut off, with a note at the end. */
    suspend fun fetchText(path: String, maxBytes: Int = 2_000_000): String = withContext(Dispatchers.IO) {
        val url = server.baseUrl.trimEnd('/') + "/file?path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${server.token}").build()
        // Same stall guard as downloads: a silent socket fails the read instead of hanging forever.
        http.withReadTimeout(FILE_STALL_TIMEOUT_S).newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(res.body?.string().orEmpty()).str("error") }.getOrNull()?.ifBlank { null }
                throw BridgeException(msg ?: "The bridge refused the file (HTTP ${res.code})")
            }
            val body = res.body ?: throw BridgeException("The bridge sent no data")
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var cut = false
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    val room = maxBytes - buf.size()
                    if (n > room) { buf.write(chunk, 0, room); cut = true; break }
                    buf.write(chunk, 0, n)
                }
            }
            val text = String(buf.toByteArray(), Charsets.UTF_8)
            if (cut) text + "\n\n\u2026 (cut off: only the first ${humanSize(maxBytes.toLong())} are shown; save the file to read all of it)" else text
        }
    }

    /** The bridge/http URL to fetch [url] from, or null when the URL kind is not served. */
    private fun imageFetchUrl(url: String, sessionId: String): String? {
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        return when {
            url.startsWith("bionic-attached://", ignoreCase = true) -> {
                val id = url.removePrefix("bionic-attached://").substringBefore('?').substringBeforeLast('.')
                if (id.isBlank() || !id.matches(Regex("[A-Za-z0-9_-]+"))) null
                else server.baseUrl.trimEnd('/') + "/attached?session=" + enc(sessionId) + "&id=" + enc(id)
            }
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> url
            url.startsWith("file://", ignoreCase = true) || Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(url) ->
                // session lets the bridge serve files the agent viewed with view_images (outside
                // the usual /file scope) for this chat only.
                server.baseUrl.trimEnd('/') + "/file?path=" + enc(url.removePrefix("file://")) + "&session=" + enc(sessionId)
            else -> null
        }
    }

    private fun imageCacheDest(url: String, sessionId: String, cacheDir: java.io.File, fetchUrl: String): java.io.File {
        val safe = { s: String -> s.replace(Regex("[^A-Za-z0-9._-]"), "_") }
        // Prefer the extension on the URL itself: the /attached fetch URL has none, so a video
        // would otherwise be cached as .jpg and a player would not recognize it.
        val urlExt = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        val ext = when {
            urlExt in KNOWN_EXTS -> urlExt
            fetchUrl.substringAfterLast('.', "").substringBefore('?').lowercase() in KNOWN_EXTS ->
                fetchUrl.substringAfterLast('.', "").substringBefore('?').lowercase()
            else -> "jpg"
        }
        // Videos get their own cache name ("-kf"): the bridge serves keyframe-dense re-encodes
        // so the phone can seek without decoding from t=0, and phones still holding the original
        // bytes under the old name must not keep serving them.
        val kf = if (isVideoUrl(url)) "-kf" else ""
        return java.io.File(
            java.io.File(cacheDir, "images"),
            safe(server.id) + "-" + safe(sessionId) + "-" + java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) } + kf + "." + ext,
        )
    }

    /** The on-disk cache file [loadImageFile] uses for [url], or null when the URL kind is not served. Pure path math: no IO, so a chat row can probe it during composition. */
    fun cachedImageFile(url: String, sessionId: String, cacheDir: java.io.File): java.io.File? =
        imageFetchUrl(url, sessionId)?.let { imageCacheDest(url, sessionId, cacheDir, it) }

    /**
     * A picture the model put in the chat, fetched into [cacheDir]/images and reused on later visits: a
     * `bionic-attached://<id>.<ext>` over GET /attached, an http(s) URL as-is, or a local file path over
     * GET /file. Null when the URL is not one of those or the fetch fails. The file is the full picture;
     * callers decode it downsampled for the chat row and full-size only in the zoom viewer.
     *
     * [stallTimeoutS] is how long one socket read may wait for bytes before the fetch fails. The shared
     * client has no read timeout (it carries the WebSocket), so without it a bridge that stops sending
     * would hang the caller forever instead of letting it report the failure and offer a retry.
     */
    suspend fun loadImageFile(url: String, sessionId: String, cacheDir: java.io.File, stallTimeoutS: Long = IMAGE_STALL_TIMEOUT_S): java.io.File? = withContext(Dispatchers.IO) {
        // (Also used for videos: same fetch-and-cache, the caller plays the file.)
        val fetchUrl = imageFetchUrl(url, sessionId) ?: return@withContext null
        val dest = imageCacheDest(url, sessionId, cacheDir, fetchUrl)
        val dir = dest.parentFile.apply { mkdirs() }
        if (dest.isFile && dest.length() > 0) {
            dest.setLastModified(System.currentTimeMillis())
            return@withContext dest
        }
        val req = Request.Builder().url(fetchUrl).header("Authorization", "Bearer ${server.token}").build()
        http.withReadTimeout(stallTimeoutS).newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@withContext null
            val body = res.body ?: return@withContext null
            val part = java.io.File(dir, dest.name + ".part")
            try {
                body.byteStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(dest)) return@withContext null
                // Drop the pre-"-kf" twin (the original single-keyframe bytes) so the cache
                // doesn't keep a stale copy of every video around.
                if (dest.name.contains("-kf.")) runCatching { java.io.File(dir, dest.name.replace("-kf.", ".")).delete() }
            } finally { part.delete() }
            dest
        }
    }

    /**
     * The full-resolution photo sent with a chat message ([name] from the user event's "photos"), fetched over
     * GET /photo into [cacheDir]/photos. A sent photo never changes, so a cached copy is reused; only the newest
     * [PHOTO_CACHE_FILES] are kept.
     */
    suspend fun downloadPhoto(session: String, name: String, cacheDir: java.io.File): java.io.File = withContext(Dispatchers.IO) {
        val safe = { s: String -> s.replace(Regex("[^A-Za-z0-9._-]"), "_") }
        val dir = java.io.File(cacheDir, "photos").apply { mkdirs() }
        val dest = java.io.File(dir, "${safe(server.id)}-${safe(session)}-${safe(name)}")
        if (dest.isFile && dest.length() > 0) {
            dest.setLastModified(System.currentTimeMillis())
            return@withContext dest
        }
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        val url = server.baseUrl.trimEnd('/') + "/photo?session=" + enc(session) + "&name=" + enc(name)
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${server.token}").build()
        // A stalled photo download now fails (the viewer shows its error note) instead of hanging on
        // "Loading full photo…" forever.
        http.withReadTimeout(PHOTO_STALL_TIMEOUT_S).newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(res.body?.string().orEmpty()).str("error") }.getOrNull()
                throw BridgeException(msg ?: "The bridge could not send the photo (HTTP ${res.code})")
            }
            val body = res.body ?: throw BridgeException("The bridge sent no data")
            // Written to a temp name first, so a cut-off download is never mistaken for a cached photo.
            val part = java.io.File(dir, dest.name + ".part")
            try {
                body.byteStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(dest)) throw BridgeException("Could not save the photo")
            } finally {
                part.delete()
            }
        }
        dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.sortedByDescending { it.lastModified() }
            ?.drop(PHOTO_CACHE_FILES)?.forEach { it.delete() }
        dest
    }

    /** A copy of the shared client that fails a call when no bytes arrive for [seconds] (0 keeps waiting
     *  forever). The connection pool and dispatcher stay shared with [http]. */
    private fun OkHttpClient.withReadTimeout(seconds: Long): OkHttpClient =
        if (seconds <= 0) this else newBuilder().readTimeout(seconds, java.util.concurrent.TimeUnit.SECONDS).build()

    companion object {
        /** A general image or video fetch fails when the bridge sends nothing for this long. */
        const val IMAGE_STALL_TIMEOUT_S = 60L

        /** A full-photo download for the zoom viewer fails when the bridge sends nothing for this long. */
        const val PHOTO_STALL_TIMEOUT_S = 30L

        /** A file text fetch or download fails when the bridge sends nothing for this long. */
        const val FILE_STALL_TIMEOUT_S = 30L

        /** Full photos kept in the app cache for zooming in the chat (each at most a few MB). */
        const val PHOTO_CACHE_FILES = 24

        /** Largest message the phone sends over the WebSocket: under OkHttp's fixed 16 MiB send-queue limit. */
        const val MAX_SEND_BYTES = 15L * 1024 * 1024

        val VIDEO_EXTS = setOf("mp4", "mov", "webm", "mkv")

        /** True when [url] names a playable video (by extension, ignoring any ?w=&h= query). */
        fun isVideoUrl(url: String): Boolean =
            url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase() in VIDEO_EXTS
        val KNOWN_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "mp4", "mov", "webm", "mkv")

        suspend fun pair(http: OkHttpClient, baseUrl: String, code: String, device: String): Pair<String, String> =
            withContext(Dispatchers.IO) {
                val body = JSONObject().put("code", code).put("device", device).toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(baseUrl.trimEnd('/') + "/pair").post(body).build()
                http.newCall(req).execute().use { res ->
                    val text = res.body?.string().orEmpty()
                    val o = runCatching { JSONObject(text) }.getOrNull()
                    if (!res.isSuccessful || o == null) {
                        throw BridgeException(o?.str("error")?.ifBlank { null } ?: "Pairing failed (HTTP ${res.code})")
                    }
                    o.str("token") to o.str("host")
                }
            }

        suspend fun health(http: OkHttpClient, baseUrl: String): String = withContext(Dispatchers.IO) {
            val req = Request.Builder().url(baseUrl.trimEnd('/') + "/health").build()
            http.newCall(req).execute().use { res ->
                val o = runCatching { JSONObject(res.body?.string().orEmpty()) }.getOrNull()
                if (!res.isSuccessful || o?.str("name") != "harness-bridge") {
                    throw BridgeException("No Harness Bridge answered at $baseUrl")
                }
                o.str("host")
            }
        }
    }
}
