package dev.kyleporter.harnessremote.net

import org.json.JSONArray
import org.json.JSONObject

open class BridgeException(message: String) : Exception(message)

/** The request may not have reached the bridge: no connection, the connection dropped, or no reply in time. */
class ConnectionLost(message: String) : BridgeException(message)

/** A message typed while the phone couldn't reach the bridge. It goes out, in order, once the connection is back. */
data class Outgoing(
    val cid: String,
    val sessionId: String,
    val text: String,
    val photos: List<Photo>,
    val interrupt: Boolean,
    val files: List<FileAttachment> = emptyList(),
    /** SKILL.md paths of the Bionic skills picked in the composer (sent as resource parts). */
    val skills: List<String> = emptyList(),
)

data class Server(
    val id: String,
    val name: String,
    val baseUrl: String,
    val token: String,
) {
    fun wsUrl(): String = baseUrl.replaceFirst(Regex("^http"), "ws").trimEnd('/') + "/ws"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("baseUrl", baseUrl).put("token", token)

    companion object {
        fun fromJson(o: JSONObject) = Server(o.str("id"), o.str("name"), o.str("baseUrl"), o.str("token"))

        fun normalizeAddress(input: String): String {
            var s = input.trim().trimEnd('/')
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
            val hostPart = s.substringAfter("://")
            val hasPort = if (hostPart.startsWith("[")) hostPart.contains("]:") else hostPart.contains(":")
            if (!hasPort) s = "$s:8787"
            return s
        }
    }
}

data class HarnessInfo(
    val id: String,
    val name: String,
    val description: String,
    val mode: String,
    val models: List<String>?,
    val requiresModel: Boolean,
    val effort: Boolean,
    val images: String,
    val available: Boolean,
    val reason: String?,
    val command: String,
    /** Effort levels the target accepts; null means the app's own [EFFORT_LEVELS]. */
    val effortLevels: List<String>? = null,
)

data class Hello(
    val host: String,
    val version: String,
    val platform: String,
    val roots: List<String>,
    val harnesses: List<HarnessInfo>,
    val now: Long,
    /** Largest file the bridge accepts on a send (hello.files.maxBytes); 0 = this bridge can't take files. */
    val fileMaxBytes: Long = 0,
)

data class SessionSummary(
    val id: String,
    val title: String,
    val harness: String,
    val cwd: String,
    val model: String,
    val provider: String,
    val thinking: String,
    val permissions: String,
    val review: Boolean,
    val reviewModel: String,
    val createdAt: Long,
    val updatedAt: Long,
    val turns: Int,
    val state: String,
    val runningSince: Long,
    val seq: Long,
    val preview: String,
    /** One-line AI summary of what the chat is about ("" until the bridge generates one). */
    val summary: String = "",
    val reply: String = "",
    /** The turn's last error (e.g. a 402 from the upstream), or "" when it ended normally. */
    val lastError: String = "",
    val ask: String = "",
    /** Other bridge sessions on the same Bionic chat, left out of the list (the bridge shows one per chat). */
    val aliases: List<String> = emptyList(),
    /** When this session mirrors a Bionic chat: the chat's project and id ("" for plain sessions). */
    val bionicProject: String = "",
    val bionicSession: String = "",
    /** Bionic chats only: whether the bridge's transcript already holds the chat's history (the
     *  driver's replay finished). false = still replaying, true = done, null = the bridge did not
     *  report it (older bridge or plain session), so callers must not wait on it. */
    val bionicReplayed: Boolean? = null,
) {
    val busy get() = state == "running" || state == "waiting"
}

/** Markdown and terminal markup removed, for places that show plain text such as notifications. */
fun plainText(text: String): String = text
    .replace(Regex("\u001B\\[[0-?]*[ -/]*[@-~]"), "")
    .replace(Regex("```[a-zA-Z0-9]*\\n?"), "")
    .replace(Regex("(\\*\\*|~~|`)"), "")
    .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
    .replace(Regex("(?m)^\\s*[-*+]\\s+"), "• ")
    .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
    .replace(Regex("\\n{3,}"), "\n\n")
    .trim()

data class BridgeEvent(
    val seq: Long,
    val ts: Long,
    val kind: String,
    val text: String,
    val code: Int?,
    val tool: String = "",
    val toolId: String = "",
    val isError: Boolean = false,
    val durationMs: Long = 0,
    val askId: String = "",
    val method: String = "",
    val message: String = "",
    val options: List<String> = emptyList(),
    /** Per-option free-form hint (empty = that option answers immediately); only for select asks. */
    val optionFreeForm: List<String> = emptyList(),
    val placeholder: String = "",
    val steer: Boolean = false,
    val queued: Boolean = false,
    val preparing: Boolean = false,
    val verdict: String = "",
    val interrupt: Boolean = false,
    val thumbs: List<String> = emptyList(),
    val parent: String = "",
    /** Names of the files attached to a user message, and their sizes in bytes (same order). */
    val files: List<String> = emptyList(),
    val fileSizes: List<Long> = emptyList(),
    /** Bridge names of the full photos sent with a user message, same order as [thumbs] (fetched over GET /photo). */
    val photos: List<String> = emptyList(),
    /** Bionic entry id of a user message, so a revert can target it exactly (empty when unknown). */
    val entryId: String = "",
    /** Send id of a user message sent from this phone (empty for other sources / old bridges). */
    val cid: String = "",
    /** Bridge session id of a side chat branched off this chat (only for kind "sidechat"). */
    val sideChat: String = "",
    /** Tool call arguments as JSON (kind "tool" only), for the Request tab. */
    val args: String = "",
    /** Files changed by an edit tool call (only for kind "edited"); the bridge rebuilds the diff. */
    val editedFiles: List<EditedFile> = emptyList(),
)

/** One diff line: "ctx" (unchanged), "del" (removed) or "add" (new). `hl` holds char
 *  ranges [start, end) of the tokens that differ within a partially edited line, for the
 *  brighter intra-line highlight on top of the row tint. */
data class EditedLine(val type: String, val text: String, val hl: List<Pair<Int, Int>> = emptyList())
/** A contiguous changed region; 0 start = the new text could not be located in the file. */
data class EditedHunk(val oldStart: Int, val newStart: Int, val truncated: Boolean, val lines: List<EditedLine>)
data class EditedFile(val path: String, val additions: Int, val deletions: Int, val hunks: List<EditedHunk>)

data class ModelInfo(val provider: String, val name: String, val params: String, val vision: Boolean = false)

/** A Bionic skill (SKILL.md), as the bridge lists it. [path] is Bionic's own resourceId for the
 *  skill, sent back on a send as a resource part so Bionic loads that exact skill. */
data class SkillInfo(val name: String, val description: String, val path: String = "")

/** A Bionic built-in slash command for a chat (e.g. /compact, /code-review), as the bridge
 *  reads it live from that chat's module diagnostics. */
data class BuiltinCommand(val keyword: String, val label: String, val description: String, val moduleIdentifier: String = "", val resolvedSlashCommandId: String = "")

data class Photo(val data: String, val mimeType: String, val thumb: String)

/**
 * A file of any type attached to a message: original name, MIME type and its [size] in bytes.
 * Small files (up to INLINE_FILE_BYTES) carry their bytes as base64 [data]. Bigger ones carry only the content
 * [uri] they were picked from ([data] is empty); they are streamed to the bridge over POST /upload right before
 * the message goes out, and [uploadId] is set once the bridge has stored them ([uploadedAt], phone clock).
 */
data class FileAttachment(
    val name: String,
    val mimeType: String,
    val data: String,
    val size: Long,
    val uri: String? = null,
    val uploadId: String? = null,
    val uploadedAt: Long = 0,
)

/** "512 B", "1.5 KB", "12 MB". */
fun humanSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return (if (v < 10) String.format(java.util.Locale.US, "%.1f", v) else Math.round(v).toString()) + " " + units[i]
}

val EFFORT_LEVELS = listOf("off", "minimal", "low", "medium", "high")

data class Activity(val phase: String, val label: String, val chars: Long, val since: Long)

fun parseActivity(o: JSONObject?): Activity? =
    o?.let { Activity(it.str("phase"), it.str("label"), it.optLong("chars"), it.optLong("since")) }

data class ModelCatalog(val models: List<ModelInfo>, val errors: Map<String, String>, val lms: Boolean)

fun providerLabel(provider: String): String = when (provider) {
    "lmstudio" -> "LM Studio"
    "ollama" -> "Ollama"
    "basalt" -> "Basalt"
    "nanogpt" -> "NanoGPT"
    "kimi" -> "Kimi"
    "openrouter" -> "OpenRouter"
    "opencode-go" -> "OpenCode Go"
    else -> provider
}

data class DirFile(val name: String, val size: Long)

data class DirListing(val path: String, val parent: String?, val dirs: List<String>, val git: Boolean, val drives: List<String> = emptyList(), val files: List<DirFile> = emptyList())

fun baseName(path: String): String =
    path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { path }

fun childPath(dir: String, name: String): String {
    val sep = if ('\\' in dir && '/' !in dir) "\\" else "/"
    return dir.trimEnd('/', '\\') + sep + name
}

/**
 * What to list for folder suggestions while a path is typed: the folder to look in and the start of the name.
 * "C:\\Prog" → ("C:\\", "Prog"); a bare name like "Docu" looks in the folder that is open.
 */
fun completionTarget(typed: String, current: String?): Pair<String, String>? {
    val t = typed.trim().trim('"')
    if (t.isEmpty()) return null
    if (Regex("^[A-Za-z]:$").matches(t)) return "$t\\" to ""
    val cut = t.lastIndexOfAny(charArrayOf('/', '\\'))
    if (cut < 0) return (current ?: return null) to t
    val dir = t.substring(0, cut + 1)
    val absolute = Regex("^([A-Za-z]:|[/\\\\~])").containsMatchIn(dir)
    return (if (absolute || current == null) dir else childPath(current, dir.trimEnd('/', '\\'))) to t.substring(cut + 1)
}

/** Folder names matching what was typed: exact first, then names that start with it, then names that contain it. */
fun rankFolders(dirs: List<String>, prefix: String): List<String> {
    val p = prefix.lowercase()
    if (p.isEmpty()) return dirs
    val exact = dirs.filter { it.lowercase() == p }
    val starts = dirs.filter { it.lowercase().startsWith(p) && it.lowercase() != p }
    val contains = dirs.filter { p in it.lowercase() && !it.lowercase().startsWith(p) }
    return exact + starts + contains
}

fun isFilesystemRoot(path: String): Boolean = path == "/" || Regex("^[A-Za-z]:[\\\\/]?$").matches(path)

fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "")

fun JSONObject.strOrNull(key: String): String? = if (isNull(key)) null else optString(key)

// Tolerant per-entry parsing: one malformed record (a null entry, a missing field, a wrong type) is
// skipped and logged instead of dropping the whole message (sessions, hello, a chat's history). A bad
// event in a subscribe reply used to make the chat open retry forever.
private inline fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    // List(n) { i -> ... } instead of (0 until n).map { ... }: the parenthesized infix receiver
    // crashes AGP's NonNullableMutableLiveDataDetector (IncompatibleClassChangeError in lint).
    return List(length()) { i ->
        val o = optJSONObject(i) ?: return@List null
        try { f(o) } catch (e: Exception) {
            System.err.println("Protocol: skipped a malformed entry: ${e.message}")
            null
        }
    }.filterNotNull()
}

private fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    return List(length()) { i -> if (opt(i) is String) optString(i) else null }.filterNotNull()
}

fun parseHarness(o: JSONObject) = HarnessInfo(
    id = o.str("id"),
    name = o.str("name"),
    description = o.str("description"),
    mode = o.str("mode"),
    models = when (val m = o.opt("models")) {
        is JSONArray -> m.strings().ifEmpty { null }
        is String -> listOf(m)
        else -> null
    },
    requiresModel = o.optBoolean("requiresModel"),
    effort = o.optBoolean("effort"),
    images = o.str("images"),
    available = o.optBoolean("available"),
    reason = o.strOrNull("reason"),
    command = o.str("command"),
    effortLevels = o.optJSONArray("effortLevels").strings().ifEmpty { null },
)

fun parseHello(o: JSONObject) = Hello(
    host = o.str("host"),
    version = o.str("version"),
    platform = o.str("platform"),
    roots = o.optJSONArray("roots").strings(),
    harnesses = o.optJSONArray("harnesses").mapObjects(::parseHarness),
    now = o.optLong("now"),
    fileMaxBytes = o.optJSONObject("files")?.optLong("maxBytes") ?: 0L,
)

fun parseSession(o: JSONObject) = SessionSummary(
    id = o.str("id"),
    title = o.str("title"),
    harness = o.str("harness"),
    cwd = o.str("cwd"),
    model = o.str("model"),
    provider = o.str("provider"),
    thinking = o.str("thinking"),
    permissions = o.str("permissions"),
    review = o.optBoolean("review"),
    reviewModel = o.str("reviewModel"),
    createdAt = o.optLong("createdAt"),
    updatedAt = o.optLong("updatedAt"),
    turns = o.optInt("turns"),
    state = o.str("state"),
    runningSince = o.optLong("runningSince"),
    seq = o.optLong("seq"),
    preview = o.str("preview"),
    summary = o.str("summary"),
    reply = o.str("reply"),
    lastError = o.str("lastError"),
    ask = o.str("ask"),
    aliases = o.optJSONArray("aliases")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).ifBlank { null } } }.orEmpty(),
    bionicProject = o.str("bionicProject"),
    bionicSession = o.str("bionicSession"),
    bionicReplayed = if (o.has("bionicReplayed")) o.optBoolean("bionicReplayed") else null,
)

fun parseSessions(a: JSONArray?) = a.mapObjects(::parseSession)

fun parseEvent(o: JSONObject) = BridgeEvent(
    seq = o.optLong("seq"),
    ts = o.optLong("ts"),
    kind = o.str("kind"),
    text = o.str("text"),
    code = if (o.has("code") && !o.isNull("code")) o.optInt("code") else null,
    tool = o.str("tool"),
    toolId = o.str("toolId"),
    isError = o.optBoolean("isError"),
    durationMs = o.optLong("durationMs"),
    askId = o.str("askId"),
    method = o.str("method"),
    message = o.str("message"),
    options = o.optJSONArray("options").strings(),
    optionFreeForm = o.optJSONArray("optionFreeForm").strings(),
    placeholder = o.str("placeholder"),
    steer = o.optBoolean("steer"),
    queued = o.optBoolean("queued"),
    preparing = o.optBoolean("preparing"),
    verdict = o.str("verdict"),
    interrupt = o.optBoolean("interrupt"),
    thumbs = o.optJSONArray("thumbs").strings(),
    parent = o.str("parent"),
    files = o.optJSONArray("files")?.let { if (it.length() > 0 && it.opt(0) is String) it.strings() else emptyList() } ?: emptyList(),
    // "edited" = one edit call; "turnsummary" = the bridge's start-of-turn -> end-of-turn
    // diff per file, emitted at agent_settled (client-side summing double-counted overlaps).
    editedFiles = if (o.str("kind") == "edited" || o.str("kind") == "turnsummary") o.optJSONArray("files").mapObjects(::parseEditedFile) else emptyList(),
    fileSizes = o.optJSONArray("fileSizes").let { a -> if (a == null) emptyList() else (0 until a.length()).map { a.optLong(it) } },
    photos = o.optJSONArray("photos").strings(),
    entryId = o.str("entryId"),
    cid = o.str("cid"),
    sideChat = o.str("sideChat"),
    args = o.str("args"),
)

fun parseEditedFile(o: JSONObject) = EditedFile(
    path = o.str("path"),
    additions = o.optInt("additions"),
    deletions = o.optInt("deletions"),
    hunks = o.optJSONArray("hunks").mapObjects { h ->
        EditedHunk(
            oldStart = h.optInt("oldStart"),
            newStart = h.optInt("newStart"),
            truncated = h.optBoolean("truncated"),
            lines = h.optJSONArray("lines").mapObjects { l -> EditedLine(l.str("t"), l.str("text"), l.optJSONArray("hl")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { p -> p.optInt(0) to p.optInt(1) } } } ?: emptyList()) },
        )
    },
)

fun parseEvents(a: JSONArray?) = a.mapObjects(::parseEvent)

/** Merge a server history snapshot into the events already held. Both inputs must be sorted
 *  ascending and unique by seq. A duplicate seq keeps the server copy (it carries later in-place
 *  mutations such as a user_entry entryId pin that a live copy received earlier did not). */
internal fun mergeEvents(server: List<BridgeEvent>, local: List<BridgeEvent>): List<BridgeEvent> {
    if (server.isEmpty()) return local
    if (local.isEmpty()) return server
    val out = ArrayList<BridgeEvent>(server.size + local.size)
    var i = 0
    var j = 0
    while (i < server.size && j < local.size) {
        val s = server[i]
        val l = local[j]
        when {
            s.seq < l.seq -> { out += s; i++ }
            l.seq < s.seq -> { out += l; j++ }
            else -> { out += s; i++; j++ }
        }
    }
    while (i < server.size) out += server[i++]
    while (j < local.size) out += local[j++]
    return out
}

fun parseModels(o: JSONObject): ModelCatalog {
    // One list per provider id: lmstudio and ollama always, plus any OpenAI-compatible providers the
    // bridge is configured with (basalt, nanogpt, ...). Order: lmstudio, ollama, then the rest by id.
    val skip = setOf("errors", "lms", "t", "rid")
    val order = listOf("lmstudio", "ollama")
    val keys = o.keys().asSequence().filter { it !in skip && o.optJSONArray(it) != null }
        .sortedWith(compareBy({ order.indexOf(it).let { i -> if (i < 0) order.size else i } }, { it })).toList()
    val models = keys.flatMap { p ->
        o.optJSONArray(p).mapObjects { ModelInfo(p, it.str("name"), it.str("params"), it.optBoolean("vision")) }
    }
    val errs = o.optJSONObject("errors")
    val errors = errs?.keys()?.asSequence()?.associateWith { errs.str(it) }.orEmpty()
    return ModelCatalog(models, errors, o.optBoolean("lms"))
}

fun parseListing(o: JSONObject) = DirListing(
    path = o.str("path"),
    parent = o.strOrNull("parent"),
    dirs = o.optJSONArray("dirs").strings(),
    git = o.optBoolean("git"),
    drives = o.optJSONArray("drives").strings(),
    files = o.optJSONArray("files").mapObjects { DirFile(it.str("name"), it.optLong("size")) },
)

/** A project in the Bionic desktop app, and one of its chats (from bionic-list). */
data class BionicProject(val id: String, val name: String)

/** [effort] is the chat's reasoning level as Bionic reports it; blank means Bionic's default.
 *  [parentSessionId] is set for side chats (the Bionic id of the chat they branched from).
 *  [subSessionType] is "sideChat" for side chats, "generalSubagent" for subagents, "" otherwise. */
data class BionicChat(val id: String, val name: String, val model: String, val updatedAt: Long, val effort: String = "", val running: Boolean = false, val parentSessionId: String = "", val subSessionType: String = "")

/** Live context usage of one Bionic chat: tokens Bionic estimates the conversation uses now, and the
 *  model's context window ([max]; 0 when Bionic does not say, e.g. an indexed model). */
data class ContextUsage(val used: Long, val max: Long, val model: String = "") {
    /** 0..1 of the window used, or -1f when [max] is unknown. */
    val fraction: Float get() = if (max > 0) (used.toFloat() / max).coerceIn(0f, 1f) else -1f
}

fun parseContextUsage(o: JSONObject) = ContextUsage(used = o.optLong("used"), max = o.optLong("max"), model = o.str("model"))

/** 124952 -> "125.0k", 1015808 -> "1.02M", 950 -> "950". */
fun formatTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.2fM", n / 1_000_000.0)
    n >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", n / 1_000.0)
    else -> n.toString()
}

/** "125.0k / 229.4k" with a known window, else just "125.0k". */
fun contextUsageShort(u: ContextUsage): String =
    if (u.max > 0) "${formatTokens(u.used)} / ${formatTokens(u.max)}" else formatTokens(u.used)

/** "125.0k of 229.4k tokens (54%)", or "125.0k tokens used" when the window is unknown. */
fun contextUsageLong(u: ContextUsage): String = when {
    u.max > 0 -> {
        val pct = Math.round(u.used * 100.0 / u.max).toInt()
        "${formatTokens(u.used)} of ${formatTokens(u.max)} tokens ($pct%)"
    }
    else -> "${formatTokens(u.used)} tokens used"
}

/** Whitespace-squashed text used to match a phone reply against Bionic's forkable reply prefixes. */
fun squashReplyText(s: String): String = s.replace(Regex("\\s+"), " ").trim()

/** First 120 chars of the squashed reply: the same prefix the driver's --forkable / --fork use. */
fun forkPrefixOf(text: String): String = squashReplyText(text).take(120)

/** True when [text] is one of the completed replies Bionic has an assistantTurnEnd fork point for.
 *  Only these show the fork icon; an interrupted or still-running reply cannot be forked. */
fun isForkableReply(text: String, prefixes: Set<String>): Boolean {
    val n = squashReplyText(text)
    if (n.isEmpty() || prefixes.isEmpty()) return false
    if (n.take(120) in prefixes) return true
    // The phone can merge consecutive assistant entries into one item; such an item starts with the
    // forkable reply's text. Only trust a long prefix there, so a short reply cannot make an
    // unrelated reply look forkable.
    return prefixes.any { p -> p.length >= 24 && n.length >= p.length && n.startsWith(p) }
}


/**
 * [effortLevels]: what this Bionic accepts for a new chat (read off its live schema); empty if unknown.
 * [externalModels]: names of Bionic's enabled external API models (e.g. a local Basalt engine); they
 * are not indexed models, so the driver creates their chats with an externalApi model specifier.
 */
data class BionicCatalog(
    val projects: List<BionicProject>,
    val sessionsByProject: Map<String, List<BionicChat>>,
    val effortLevels: List<String> = emptyList(),
    val externalModels: List<String> = emptyList(),
    /** [localModels]: ids LM Studio's server serves right now (llm/vlm), so the phone can offer a
     *  new chat the local models (a GGUF pack, say) instead of only what existing chats bind. */
    val localModels: List<String> = emptyList(),
    /** Per-model reasoning tiers as Bionic's settings define them; the effort chips follow the model. */
    val modelReasoning: Map<String, List<String>> = emptyMap(),
)

/** The selected model's own effort levels, or null when Bionic does not say. */
fun BionicCatalog.levelsFor(model: String): List<String>? = modelReasoning[model]?.ifEmpty { null }

/** Used when neither bionic-list nor hello has said which levels Bionic accepts: levels every Bionic takes. */
val BIONIC_FALLBACK_EFFORTS = listOf("low", "medium", "high")

/** The chips the New session and settings model pickers offer: enabled external models, the local
 *  models LM Studio serves, and in-use bindings that still look like live indexed ids. */
fun BionicCatalog.offeredModels(): List<String> =
    saneModelNames(sessionsByProject.values.flatten().map { it.model }, externalModels + localModels)

/**
 * The same catalog with one chat removed from its project (e.g. right after archiving it from
 * the phone), so the overview never flashes the chat back from a stale catalog while the next
 * bionic-list is still in flight. Returns this instance unchanged when the chat is not there.
 */
fun BionicCatalog.withoutChat(projectId: String, chatId: String): BionicCatalog {
    val chats = sessionsByProject[projectId] ?: return this
    if (chats.none { it.id == chatId }) return this
    return copy(sessionsByProject = sessionsByProject + (projectId to chats.filterNot { it.id == chatId }))
}

/**
 * Model names worth offering as chips: Bionic's enabled external API models, plus in-use names that
 * look like indexed models ("publisher/name"). Drops stale names (external entries renamed or deleted
 * in Bionic, which no chat can run on anymore) and file paths that got stored as a model id.
 */
fun saneModelNames(inUse: List<String>, external: List<String>): List<String> =
    (inUse + external)
        .filter { it.isNotBlank() && (it in external || ('/' in it && !it.endsWith(".gguf"))) }
        .distinct()

fun parseBionicList(o: JSONObject): BionicCatalog {
    val projects = o.optJSONArray("projects").mapObjects { BionicProject(it.str("id"), it.str("name").ifBlank { "Untitled project" }) }
    val byProject = o.optJSONObject("sessionsByProject")
    val chats = projects.associate { p ->
        p.id to byProject?.optJSONArray(p.id).mapObjects {
            BionicChat(it.str("id"), it.str("name").ifBlank { "Untitled chat" }, it.str("model"), it.optLong("updatedAt"), it.str("effort"), it.optBoolean("running"), it.str("parentSessionId"), it.str("subSessionType"))
        }.sortedByDescending { it.updatedAt }
    }
    val reasoning = o.optJSONObject("modelReasoning")?.let { jo ->
        jo.keys().asSequence().mapNotNull { k ->
            jo.optJSONArray(k)?.strings()?.ifEmpty { null }?.let { k to it }
        }?.toMap()
    }.orEmpty()
    return BionicCatalog(projects, chats, o.optJSONArray("effortLevels").strings(), o.optJSONArray("externalModels").strings(), o.optJSONArray("localModels").strings(), reasoning)
}
