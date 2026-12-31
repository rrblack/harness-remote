package dev.kyleporter.harnessremote

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import dev.kyleporter.harnessremote.net.BionicCatalog
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.parseBionicList
import dev.kyleporter.harnessremote.net.withoutChat
import dev.kyleporter.harnessremote.net.FileAttachment
import dev.kyleporter.harnessremote.net.Photo
import dev.kyleporter.harnessremote.net.Server
import dev.kyleporter.harnessremote.service.ConnectionService
import dev.kyleporter.harnessremote.service.Notifier
import dev.kyleporter.harnessremote.ui.clearTranscriptSeeds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface Route {
    data object Servers : Route
    data object Sessions : Route
    data object NewSession : Route
    data object Bionic : Route
    data class Session(val id: String) : Route
}

class HarnessApp : Application() {
    lateinit var hub: Hub
        private set

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        hub = Hub(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) { started++; hub.foreground = true; hub.client.value?.wake() }
            override fun onActivityStopped(activity: Activity) { started--; hub.foreground = started > 0 }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** Last-resort data collection: an uncaught exception used to vanish into logcat with no phone
     *  attached. Write the trace to a file so the next launch can show it (see MainActivity's
     *  crash dialog) and hand it on to the system handler so the app still dies like usual. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, err ->
            runCatching {
                val sw = java.io.StringWriter()
                err.printStackTrace(java.io.PrintWriter(sw))
                val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
                val when_ = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                java.io.File(filesDir, "last-crash.txt").writeText("HarnessRemote $version · $when_\nThread ${thread.name}\n$sw")
            }
            android.util.Log.e("HarnessRemote", "Uncaught exception", err)
            previous?.uncaughtException(thread, err)
        }
    }
}

val Context.hub: Hub get() = (applicationContext as HarnessApp).hub

/** Photos and files attached in a chat but not sent yet. The lists are Compose state, so the chat redraws on change. */
class PendingAttachments {
    val photos = mutableStateListOf<Photo>()
    val files = mutableStateListOf<FileAttachment>()
}

class Hub(private val app: Application) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val prefs = app.getSharedPreferences("harness_remote", Context.MODE_PRIVATE)
    private val notifier = Notifier(app)

    val servers = MutableStateFlow(loadServers())
    val client = MutableStateFlow<BridgeClient?>(null)
    val route = MutableStateFlow<Route>(Route.Servers)
    /** Which home tab (0 Chats, 1 Projects) was open, so going back from a chat lands on the tab it came from. */
    val homeTab = MutableStateFlow(0)
    /** The Bionic project/chat catalog, shared by the Chats flat list and the Projects tab so neither refetches on every visit. */
    // Seeded from the last successful bionic-list (see refreshCatalog): the overview paints
    // already nested on first frame instead of flat for the ~seconds the live list takes.
    val bionicCatalog = MutableStateFlow(loadCachedCatalog())

    private fun loadCachedCatalog(): BionicCatalog? = runCatching {
        val raw = prefs.getString("bionicListCache", null)?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val parsed = parseBionicList(JSONObject(raw))
        parsed.copy(projects = parsed.projects.sortedBy { p -> if (p.name == "No Project") 1 else 0 })
    }.getOrNull()
    /** Where each home tab was scrolled to, as (firstVisibleIndex, offset): saved when the list
     *  leaves composition and seeded into the fresh LazyListState on return, so opening a chat
     *  does not reset it to the top (a LaunchedEffect restore paints one frame at the top first).
     *  One slot per tab: the two lists share no rows, so a shared slot restored the wrong index. */
    var overviewScrollChats: Pair<Int, Int>? = null
    var overviewScrollProjects: Pair<Int, Int>? = null
    // Chat id the overview was just left for, captured on dispose (the route is already the
    // Session by then). On return, if that chat is now running it sits pinned at the top, so
    // the saved scroll index points at the wrong rows: the overview goes to the top instead.
    var returnedFromChatId: String? = null

    /** Chats opened from inside another chat (a side chat card, /side): Back returns to the chat
     *  it was opened from instead of the overview. Empty stack = the overview. Cleared whenever
     *  the route lands on the overview or the server list. */
    val sessionBackStack = ArrayDeque<String>()

    /** Open [childId] from inside [parentId] (a side chat), remembering to come back to the parent. */
    fun openChildSession(parentId: String, childId: String) {
        if (parentId != childId) sessionBackStack.addLast(parentId)
        route.value = Route.Session(childId)
    }

    /** Back out of a chat: to the chat it was opened from, or the overview if there is none. */
    fun goBackFromSession() {
        val prev = sessionBackStack.removeLastOrNull()
        route.value = if (prev != null) Route.Session(prev) else Route.Sessions
    }

    private var catalogRefresh: Deferred<BionicCatalog?>? = null

    /** One catalog refresh at a time: a second caller joins the in-flight refresh instead of racing
     *  a second one-shot driver against Bionic's debug port (two concurrent bionic-lists measured
     *  ~20% slower, and a refresh from each tab overlapped after the Chats spinner decoupled).
     *  Applies the result to [bionicCatalog] itself; callers await for their spinner/failure state. */
    fun refreshCatalog(client: BridgeClient, forceNames: Boolean = false): Deferred<BionicCatalog?> {
        val existing = catalogRefresh
        if (existing != null && !existing.isCompleted) return existing
        val job = appScope.async {
            runCatching {
                if (forceNames) client.request("bionic-sync-names", timeoutMs = 45_000) { put("force", true) }
                else client.request("bionic-sync-names", timeoutMs = 45_000)
            }
            val raw = client.bionicList()
            val parsed = parseBionicList(raw)
            val catalog = parsed.copy(projects = parsed.projects.sortedBy { p -> if (p.name == "No Project") 1 else 0 })
            prefs.edit().putString("bionicListCache", raw.toString()).apply()
            bionicCatalog.value = catalog
            catalog
        }
        catalogRefresh = job
        job.invokeOnCompletion { if (catalogRefresh === job) catalogRefresh = null }
        return job
    }

    /** Drops a chat from the cached Bionic catalog the moment it is archived from the phone, so
     *  backing out to the overview never flashes it back before the next bionic-list lands.
     *  Both the live [bionicCatalog] and the on-disk cache (bionicListCache) are trimmed. */
    fun dropArchivedChatFromCatalog(projectId: String, chatId: String) {
        if (projectId.isBlank() || chatId.isBlank()) return
        bionicCatalog.value = bionicCatalog.value?.withoutChat(projectId, chatId)
        runCatching {
            val raw = prefs.getString("bionicListCache", null)?.takeIf { it.isNotBlank() } ?: return@runCatching
            val o = JSONObject(raw)
            val chats = o.optJSONObject("sessionsByProject")?.optJSONArray(projectId) ?: return@runCatching
            val kept = JSONArray()
            for (i in 0 until chats.length()) {
                val c = chats.optJSONObject(i) ?: continue
                if (c.optString("id") != chatId) kept.put(c)
            }
            if (kept.length() == chats.length()) return@runCatching
            o.optJSONObject("sessionsByProject")?.put(projectId, kept)
            prefs.edit().putString("bionicListCache", o.toString()).apply()
        }
    }

    /** The effort level Kyle last picked for a model (New Session chips or a chat's settings), so a
     *  new chat preselects his usual effort instead of Bionic's default. Keyed by model: the effort
     *  levels differ per model. A blank effort clears the memory (he tapped the chip off). */
    fun rememberEffort(model: String, effort: String) {
        if (model.isBlank()) return
        val key = "lastEffort:$model"
        prefs.edit().apply { if (effort.isBlank()) remove(key) else putString(key, effort) }.apply()
    }
    fun lastEffortFor(model: String): String = if (model.isBlank()) "" else prefs.getString("lastEffort:$model", "").orEmpty()

    /** The model last picked on the New session screen, or null when none was picked yet. The next
     *  New session screen preselects it (with its remembered effort) instead of the built-in default. */
    fun savedNewChatModel(): String? =
        if (prefs.contains("lastNewChatModel")) prefs.getString("lastNewChatModel", "").orEmpty().ifBlank { null } else null
    fun rememberNewChatModel(model: String) {
        val m = model.trim()
        if (m.isNotEmpty()) prefs.edit().putString("lastNewChatModel", m).apply()
    }

    @Volatile var foreground = false

    /** App-lifetime scope: outlives a composable leaving composition, so cleanup launched from an
     *  onDispose hook (the empty-chat delete) still runs. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        // Reopen the chat that was on screen if Android closes the app in the background.
        appScope.launch {
            route.drop(1).collect { r ->
                when (r) {
                    is Route.Session -> prefs.edit().putString("lastSession", r.id).apply()
                    Route.Sessions, Route.Servers -> {
                        prefs.edit().remove("lastSession").apply()
                        sessionBackStack.clear()
                    }
                    Route.NewSession, Route.Bionic -> {}
                }
            }
        }
        // Wi-Fi, mobile data or Tailscale coming back: reconnect now instead of waiting out the retry timer.
        val main = Handler(Looper.getMainLooper())
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { main.postDelayed({ client.value?.wake() }, 500) }
            })
        }
    }

    private fun loadServers(): List<Server> = runCatching {
        val a = JSONArray(prefs.getString("servers", "[]"))
        (0 until a.length()).map { Server.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun persist(list: List<Server>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        prefs.edit().putString("servers", a.toString()).apply()
        servers.value = list
    }

    fun saveServer(server: Server) {
        persist(servers.value.filterNot { it.id == server.id } + server)
    }

    fun removeServer(server: Server) {
        if (client.value?.server?.id == server.id) disconnect()
        persist(servers.value.filterNot { it.id == server.id })
    }

    fun connect(server: Server, navigate: Boolean = true) {
        // A different computer entry (local <-> Tailscale) is a new connection to the same bridge:
        // drop the previous connection's transcript seeds so no chat paints stale content.
        if (client.value?.server?.id != server.id) clearTranscriptSeeds(app)
        client.value?.close()
        val c = BridgeClient(server, http, app)
        c.onSessions = { old, new -> notifier.onSessions(server, old, new, foreground) }
        client.value = c
        c.connect()
        prefs.edit().putString("last", server.id).apply()
        ConnectionService.start(app)
        if (navigate) route.value = Route.Sessions
    }

    /** After Android closed the app: connect to the last computer and reopen the chat that was open. */
    fun resume() {
        val session = prefs.getString("lastSession", null)
        if (client.value == null) connect(lastServer() ?: return)
        route.value = if (session != null) Route.Session(session) else Route.Sessions
    }

    fun draft(sessionId: String): String = prefs.getString("draft:${client.value?.server?.id}:$sessionId", "").orEmpty()

    fun saveDraft(sessionId: String, text: String) {
        val key = "draft:${client.value?.server?.id}:$sessionId"
        prefs.edit().apply { if (text.isBlank()) remove(key) else putString(key, text) }.apply()
    }

    // Attachments not sent yet, per server + session like the draft text, so leaving a chat and coming back keeps
    // them. Kept in memory, not in prefs: full-quality photos are megabytes of base64. They survive navigation and
    // the app going to the background, but not Android closing the app.
    private val pending = HashMap<String, PendingAttachments>()

    fun pendingAttachments(sessionId: String): PendingAttachments =
        pending.getOrPut("${client.value?.server?.id}:$sessionId") { PendingAttachments() }

    fun disconnect() {
        client.value?.close()
        client.value = null
        ConnectionService.stop(app)
        route.value = Route.Servers
    }

    fun recentFolders(serverId: String): List<String> = runCatching {
        val a = JSONArray(prefs.getString("recent:$serverId", "[]"))
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    fun rememberFolder(serverId: String, path: String) {
        val list = (listOf(path) + recentFolders(serverId).filterNot { it == path }).take(6)
        prefs.edit().putString("recent:$serverId", JSONArray(list).toString()).apply()
    }

    fun lastServer(): Server? = prefs.getString("last", null)?.let { id -> servers.value.find { it.id == id } }
}
