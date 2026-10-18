package dev.kyleporter.harnessremote.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

sealed interface ConnState {
    data object Connecting : ConnState
    data object Connected : ConnState
    data class Retrying(val seconds: Int, val reason: String) : ConnState
    data class Failed(val reason: String) : ConnState
    data object Closed : ConnState
}

class BridgeClient(val server: Server, private val http: OkHttpClient) {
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
    private val awaiting = HashSet<String>()
    private val outboxFailures = HashMap<String, String>()

    val conn = MutableStateFlow<ConnState>(ConnState.Closed)
    val hello = MutableStateFlow<Hello?>(null)
    val sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val outbox = MutableStateFlow<List<Outgoing>>(emptyList())
    /** Set when a message from the outbox was refused by the bridge after a reconnect: session id to reason. */
    val outboxError = MutableStateFlow<Pair<String, String>?>(null)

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
                runCatching { handle(JSONObject(text)) }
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
                if (ev.kind == "toolres") progressFlows[id]?.let { it.value = it.value - ev.toolId }
                val flow = eventFlows[id] ?: return
                val cur = flow.value
                if (cur.isEmpty() || ev.seq > cur.last().seq) flow.value = cur + ev
            }
        }
        if (o.has("rid") && !o.isNull("rid")) pending.remove(o.optInt("rid"))?.complete(o)
    }

    private fun setSessions(list: List<SessionSummary>) {
        val old = sessions.value
        sessions.value = list
        onSessions?.invoke(old, list)
    }

    suspend fun request(type: String, timeoutMs: Long = 20_000, build: JSONObject.() -> Unit = {}): JSONObject {
        val id = rid.incrementAndGet()
        val msg = JSONObject().put("t", type).put("rid", id).apply(build)
        val d = CompletableDeferred<JSONObject>()
        pending[id] = d
        val ws = socket
        if (ws == null || conn.value != ConnState.Connected || !ws.send(msg.toString())) {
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

    suspend fun subscribe(id: String) {
        subscribed.add(id)
        val flow = eventFlows.getOrPut(id) { MutableStateFlow(emptyList()) }
        val after = if (id in synced) flow.value.lastOrNull()?.seq ?: 0L else 0L
        val r = request("subscribe") { put("id", id); put("after", after) }
        val incoming = parseEvents(r.optJSONArray("events"))
        activityFlows.getOrPut(id) { MutableStateFlow(null) }.value = parseActivity(r.optJSONObject("activity"))
        flow.value = (flow.value + incoming).distinctBy { it.seq }.sortedBy { it.seq }
        synced.add(id)
    }

    suspend fun models(): ModelCatalog = parseModels(request("models"))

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
    suspend fun bionicList(): JSONObject = request("bionic-list", timeoutMs = 45_000)

    /** Opens an existing Bionic chat as a bridge session: its history arrives as events, then it follows live. */
    suspend fun bionicOpen(project: String, session: String, title: String): SessionSummary =
        adopt(request("bionic-open") { put("project", project); put("session", session); put("title", title) })

    /** Starts a new chat in a Bionic project. */
    suspend fun bionicCreate(project: String): SessionSummary = adopt(request("bionic-create") { put("project", project) })

    suspend fun bionicNewProject(name: String, folder: String): JSONObject =
        request("bionic-new-project", timeoutMs = 45_000) { put("name", name); put("folder", folder) }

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
    suspend fun send(id: String, text: String, photos: List<Photo> = emptyList(), interrupt: Boolean = false) {
        val msg = Outgoing(UUID.randomUUID().toString(), id, text, photos, interrupt)
        outbox.value = outbox.value + msg
        awaiting += msg.cid
        try { flushOutbox() } finally { awaiting -= msg.cid }
        outboxFailures.remove(msg.cid)?.let { throw BridgeException(it) }
    }

    fun cancelOutgoing(cid: String) {
        outbox.value = outbox.value.filterNot { it.cid == cid }
    }

    private suspend fun flushOutbox() = flushLock.withLock {
        while (true) {
            val next = outbox.value.firstOrNull() ?: return@withLock
            if (conn.value != ConnState.Connected) return@withLock
            try {
                request("send") {
                    put("id", next.sessionId); put("text", next.text); put("cid", next.cid)
                    if (next.interrupt) put("interrupt", true)
                    if (next.photos.isNotEmpty()) {
                        put("images", JSONArray(next.photos.map { JSONObject().put("data", it.data).put("mimeType", it.mimeType) }))
                        put("thumbs", JSONArray(next.photos.map { it.thumb }))
                    }
                }
            } catch (e: ConnectionLost) {
                return@withLock
            } catch (e: BridgeException) {
                if (next.cid in awaiting) outboxFailures[next.cid] = e.message ?: "The bridge refused the message"
                else outboxError.value = next.sessionId to "Not sent: \"${next.text.take(40)}\": ${e.message}"
            }
            outbox.value = outbox.value.filterNot { it.cid == next.cid }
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

    suspend fun answer(id: String, askId: String, value: String? = null, confirmed: Boolean? = null, cancelled: Boolean = false) {
        request("answer") {
            put("id", id); put("askId", askId)
            if (value != null) put("value", value)
            if (confirmed != null) put("confirmed", confirmed)
            if (cancelled) put("cancelled", true)
        }
    }

    suspend fun stop(id: String) { request("stop") { put("id", id) } }

    suspend fun restart(id: String) { request("restart") { put("id", id) } }

    suspend fun rename(id: String, title: String) { request("rename") { put("id", id); put("title", title) } }

    suspend fun delete(id: String) {
        request("delete") { put("id", id) }
        subscribed.remove(id)
        eventFlows.remove(id)
        synced.remove(id)
    }

    companion object {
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
