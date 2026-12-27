package dev.kyleporter.harnessremote.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import dev.kyleporter.harnessremote.net.Activity
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import dev.kyleporter.harnessremote.net.paidLabel
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.draw.rotate
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import dev.kyleporter.harnessremote.net.Photo
import dev.kyleporter.harnessremote.net.FileAttachment
import dev.kyleporter.harnessremote.net.humanSize
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.kyleporter.harnessremote.Hub
import dev.kyleporter.harnessremote.Route
import dev.kyleporter.harnessremote.net.BridgeClient
import dev.kyleporter.harnessremote.net.BridgeEvent
import dev.kyleporter.harnessremote.net.ConnState
import dev.kyleporter.harnessremote.net.SessionSummary
import dev.kyleporter.harnessremote.net.Outgoing
import dev.kyleporter.harnessremote.net.baseName
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private sealed interface Item {
    val key: String
    data class User(
        override val key: String,
        val text: String,
        val steer: Boolean,
        val queued: Boolean,
        val thumbs: List<String>,
        val interrupt: Boolean = false,
        val files: List<String> = emptyList(),
        val fileSizes: List<Long> = emptyList(),
        /** Bridge names of the full photos behind [thumbs] (same order), for the zoom viewer. */
        val photos: List<String> = emptyList(),
        /** Bridge sequence of this user event; a revert truncates the chat at it. */
        val seq: Long = 0,
        /** Bionic entry id for an exact revert target (empty when unknown; the driver then matches text). */
        val entryId: String = "",
        /** When the bridge recorded this message (epoch ms); 0 = unknown, hide the stamp. */
        val ts: Long = 0,
    ) : Item
    data class Review(override val key: String, val verdict: String, val text: String) : Item
    data class Output(override val key: String, val text: String, val err: Boolean) : Item
    data class Note(override val key: String, val text: String, val bad: Boolean) : Item
    data class Assistant(override val key: String, val text: String, val ts: Long = 0) : Item
    data class Thinking(override val key: String, val text: String, val startTs: Long, val endTs: Long?, val done: Boolean = endTs != null) : Item
    data class Tool(
        override val key: String,
        val toolId: String,
        val nested: Boolean,
        val name: String,
        val summary: String,
        val result: String?,
        val isError: Boolean,
        val durationMs: Long,
        val preparing: Boolean = false,
        val review: Item.Review? = null,
    ) : Item
    data class Ask(
        override val key: String,
        val askId: String,
        val method: String,
        val title: String,
        val message: String,
        val options: List<String>,
        val placeholder: String,
        val answer: String?,
    ) : Item
}

private val ansi = Regex("\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)|\u001B[@-Z\\\\-_]|[\u0000-\u0007\u000B\u000C\u000E-\u001F]")

fun cleanTerminal(raw: String): String {
    val noAnsi = raw.replace(ansi, "")
    return noAnsi.split('\n').joinToString("\n") { line ->
        val seg = line.split('\r').lastOrNull { it.isNotEmpty() } ?: ""
        if ('\b' !in seg) seg else buildString { seg.forEach { c -> if (c == '\b') { if (isNotEmpty()) setLength(length - 1) } else append(c) } }
    }
}

// Message timestamps under each message: "14:32" for today, full "2026年12月26日 14:32" for other days.
// Japanese order, year first, and the 年月日 literals are part of the pattern: the device locale must
// not turn the month into a bare "12月" with the year trailing (Kyle, 12/26).
private val tsToday = java.text.SimpleDateFormat("HH:mm", java.util.Locale.JAPAN)
private val tsOther = java.text.SimpleDateFormat("yyyy年M月d日 HH:mm", java.util.Locale.JAPAN)
private fun fmtTs(ts: Long): String {
    if (ts <= 0) return ""
    val now = java.util.Calendar.getInstance()
    val then = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val sameDay = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
        now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
    return (if (sameDay) tsToday else tsOther).format(java.util.Date(ts))
}

private const val MAX_BLOCK = 6000

// Incremental builder: events arrive append-only (BridgeClient appends each bridge push), so the stable
// item list, the open text buffer and the tool/ask index maps persist across builds and only the NEW
// events are folded in each time. A full rebuild happens only when the incoming list is not a plain
// extension of the previous one (resubscribe/resync) or the interactive mode changed. This is what
// keeps fast streaming from re-copying the whole chat's text on every 80 ms batch.
private class ItemBuilder(val interactive: Boolean) {
    val out = ArrayList<Item>()
    val buf = StringBuilder()
    var bufKey = ""
    var bufKind = ""
    var bufTs = 0L
    var part = 0
    val tools = HashMap<String, Int>()
    val asks = HashMap<String, Int>()
    var bufStart = 0
    fun flush(nextTs: Long? = null) {
        if (buf.isEmpty()) return
        when (bufKind) {
            "text" -> buf.toString().trim().takeIf { it.isNotEmpty() }?.let { out += splitThinkTags(bufKey, it, bufTs) }
            "think" -> buf.toString().trim().takeIf { it.isNotEmpty() }?.let { out += Item.Thinking(bufKey, it, bufTs, nextTs) }
            else -> {
                val text = cleanTerminal(buf.toString()).trimEnd('\n')
                if (text.isNotBlank()) out += Item.Output(bufKey, text, bufKind == "err")
            }
        }
        buf.setLength(0)
    }
    fun runFrom(events: List<BridgeEvent>, from: Int) {
        for (idx in from until events.size) {
            val e = events[idx]
        if (buf.isNotEmpty() && e.kind != bufKind && bufKind == "think") flush(e.ts)
        when (e.kind) {
            "out", "err", "text", "think" -> {
                if (buf.isNotEmpty() && e.kind != bufKind) flush()
                if (buf.isEmpty()) { bufKey = "${e.kind}${e.seq}"; bufKind = e.kind; bufTs = e.ts; bufStart = idx }
                buf.append(e.text)
                if ((bufKind == "out" || bufKind == "err") && buf.length > MAX_BLOCK) {
                    val cut = buf.lastIndexOf("\n").takeIf { it > MAX_BLOCK / 2 } ?: buf.length
                    val rest = buf.substring(cut)
                    buf.setLength(cut)
                    flush()
                    buf.append(rest.trimStart('\n'))
                    bufKey = "$bufKind${e.seq}.${++part}"
                    // Everything up to and including event idx is now consumed (stable item + rest in buf).
                    bufStart = idx + 1
                }
            }
            "user" -> { flush(); out += Item.User("u${e.seq}", e.text, e.steer, e.queued, e.thumbs, e.interrupt, e.files, e.fileSizes, e.photos, e.seq, e.entryId, e.ts) }
            "tool" -> {
                flush()
                val i = tools[e.toolId]
                val t = i?.let { out[it] as? Item.Tool }
                if (i != null && t != null) {
                    out[i] = t.copy(summary = e.text.ifBlank { t.summary }, preparing = e.preparing)
                } else {
                    tools[e.toolId] = out.size
                    out += Item.Tool("t${e.seq}", e.toolId, e.parent.isNotEmpty(), e.tool, e.text, null, false, 0, e.preparing)
                }
            }
            "toolres" -> {
                flush()
                val i = tools[e.toolId]
                val t = i?.let { out[it] as? Item.Tool }
                if (i != null && t != null) out[i] = t.copy(result = e.text, isError = e.isError, durationMs = e.durationMs)
                else out += Item.Tool("t${e.seq}", e.toolId, e.parent.isNotEmpty(), e.tool, "", e.text, e.isError, e.durationMs)
            }
            "ask" -> {
                flush()
                asks[e.askId] = out.size
                out += Item.Ask("a${e.seq}", e.askId, e.method, e.text, e.message, e.options, e.placeholder, null)
            }
            "review" -> {
                flush()
                val r = Item.Review("r${e.seq}", e.verdict, e.text)
                val i = out.indexOfLast { it is Item.Tool }
                val t = if (i >= 0) out[i] as Item.Tool else null
                if (t != null && t.review == null) out[i] = t.copy(review = r) else out += r
            }
            "answer" -> {
                val i = asks[e.askId]
                val a = i?.let { out[it] as? Item.Ask }
                if (i != null && a != null) out[i] = a.copy(answer = e.text)
            }
            "exit" -> {
                flush()
                when {
                    e.text.startsWith("Stopped") -> out += Item.Note("n${e.seq}", "Interrupted", false)
                    e.code == -1 -> out += Item.Note("n${e.seq}", e.text, true)
                    e.code != null && e.code != 0 -> out += Item.Note("n${e.seq}", "Session ended (code ${e.code})", false)
                    interactive -> out += Item.Note("n${e.seq}", "Session ended", false)
                }
            }
            else -> { flush(); out += Item.Note("n${e.seq}", e.text, false) }
        }
        }
    }
    // The live view of the open buffer: same items the final flush() would publish, computed fresh
    // each build so streaming text shows without the buffer being consumed.
    fun partialItems(): List<Item> {
        if (buf.isEmpty()) return emptyList()
        return when (bufKind) {
            "text" -> buf.toString().trim().takeIf { it.isNotEmpty() }?.let { splitThinkTags(bufKey, it, bufTs) } ?: emptyList()
            "think" -> buf.toString().trim().takeIf { it.isNotEmpty() }?.let { listOf(Item.Thinking(bufKey, it, bufTs, null)) } ?: emptyList()
            else -> {
                val text = cleanTerminal(buf.toString()).trimEnd('\n')
                if (text.isBlank()) emptyList() else listOf(Item.Output(bufKey, text, bufKind == "err"))
            }
        }
    }
}

private class ItemsCache {
    var prev: List<BridgeEvent>? = null
    var size = 0
    var builder: ItemBuilder? = null
    fun build(events: List<BridgeEvent>, interactive: Boolean): List<Item> {
        val p = prev
        val b = builder
        if (p != null && b != null && b.interactive == interactive && events.size >= size &&
            (size == 0 || p[size - 1] == events[size - 1])) {
            b.runFrom(events, size)
        } else {
            val nb = ItemBuilder(interactive)
            nb.runFrom(events, 0)
            builder = nb
        }
        prev = events
        size = events.size
        return builder!!.out + builder!!.partialItems()
    }
}

// Full rebuild from scratch: same output the incremental builder produces, used for verification.
private fun buildItems(events: List<BridgeEvent>, interactive: Boolean): List<Item> {
    val b = ItemBuilder(interactive)
    b.runFrom(events, 0)
    return b.out + b.partialItems()
}

private val thinkOpen = Regex("<(think|thinking|reasoning)>", RegexOption.IGNORE_CASE)
private val thinkClose = Regex("</(think|thinking|reasoning)>", RegexOption.IGNORE_CASE)

// Models whose server does not separate reasoning send it inline as <think>…</think>. Often the chat
// template already opened the tag, so only </think> shows up and everything before it is reasoning.
private fun splitThinkTags(key: String, text: String, ts: Long): List<Item> {
    val firstOpen = thinkOpen.find(text)
    val firstClose = thinkClose.find(text)
    if (firstOpen == null && firstClose == null) return listOf(Item.Assistant(key, text, ts))
    val out = ArrayList<Item>()
    var rest = text
    var n = 0
    if (firstClose != null && (firstOpen == null || firstClose.range.first < firstOpen.range.first)) {
        rest.substring(0, firstClose.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Thinking("$key.k${n++}", it, ts, null, done = true) }
        rest = rest.substring(firstClose.range.last + 1)
    }
    while (rest.isNotEmpty()) {
        val open = thinkOpen.find(rest)
        if (open == null) {
            rest.trim().takeIf { it.isNotEmpty() }?.let { out += Item.Assistant("$key.a${n++}", it, ts) }
            break
        }
        rest.substring(0, open.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Assistant("$key.a${n++}", it, ts) }
        rest = rest.substring(open.range.last + 1)
        val close = thinkClose.find(rest)
        if (close == null) {
            out += Item.Thinking("$key.k${n++}", rest.trim(), ts, null, done = false)
            break
        }
        rest.substring(0, close.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Thinking("$key.k${n++}", it, ts, null, done = true) }
        rest = rest.substring(close.range.last + 1)
    }
    return out
}

private fun toolLabel(name: String) = name.replaceFirstChar { it.uppercase() }

// Parsed transcripts of recently opened chats, so reopening one paints instantly instead of a black
// flash while the history re-parses. Main-thread only (composition reads, a LaunchedEffect writes);
// LRU-capped so a long day of chats cannot grow the map without bound. A seed is stale by at most
// one history batch, which replaces it the moment it lands.
private object SessionTranscriptCache {
    private val map = object : LinkedHashMap<String, List<Item>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Item>>): Boolean = size > 24
    }
    fun get(id: String): List<Item>? = map[id]
    fun put(id: String, items: List<Item>) { map[id] = items }
    fun clear() { map.clear() }
}

// Switching computers (local <-> Tailscale) must not paint from the previous connection's
// transcript: the seeds are keyed by session id only, so a seed written on one entry would show
// on the other until (and unless) a subscribe lands. The new connection replays full history
// on subscribe, so dropping the seeds is free and guarantees the chat paints from the bridge.
internal fun clearTranscriptSeeds(context: Context) {
    SessionTranscriptCache.clear()
    runCatching { java.io.File(context.filesDir, "transcripts").listFiles { f -> f.name.endsWith(".json") }?.forEach { it.delete() } }
}

// Cold-open disk seed (1.6.64): the in-memory LRU above dies with the process, so the first chat
// Kyle opens after a restart still had nothing to paint until the history batch parsed. The last
// parsed item list of every chat is also written to filesDir as compact JSON; a cold open seeds
// from it and the fresh history batch replaces it the moment it lands. Stale by at most one
// process, and only ever a seed: thumbs are not stored (the photo re-fetch runs off the events).
private fun transcriptFile(context: Context, id: String): java.io.File {
    val safe = id.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
    return java.io.File(context.filesDir, "transcripts/$safe.json")
}

private fun loadTranscriptSync(file: java.io.File): List<Item>? = runCatching {
    if (!file.exists()) return null
    val raw = file.readText()
    if (raw.isEmpty()) return null
    TranscriptCache.parse(raw)
}.getOrNull()

private fun saveTranscript(file: java.io.File, items: List<Item>) {
    val json = TranscriptCache.dump(items) ?: return
    if (json.length > 4_000_000) return
    runCatching {
        val dir = file.parentFile ?: return
        dir.mkdirs()
        val tmp = java.io.File(dir, file.name + ".tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(file)) { file.writeText(json); tmp.delete() }
        // Keep the dir bounded: one file per chat ever opened, oldest first out.
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.lastModified() } ?: return
        if (files.size > 40) files.take(files.size - 40).forEach { it.delete() }
    }
}

// Hand-written compact encoding of the item list (org.json array of per-kind objects). The sealed
// interface has nine shapes; a reflective serializer would cost more than the screen it saves.
// Every Item key is seq-based, so a seed and the fresh build produce the same keys and the swap is
// a cheap diff. An unknown kind code or a malformed record yields null and the seed is skipped.
private object TranscriptCache {
    private const val MAX_ITEMS = 8000

    fun dump(items: List<Item>): String? {
        if (items.isEmpty() || items.size > MAX_ITEMS) return null
        val arr = JSONArray()
        for (it in items) {
            val o = JSONObject()
            when (it) {
                is Item.User -> {
                    o.put("c", "u"); o.put("key", it.key); o.put("text", it.text)
                    o.put("steer", it.steer); o.put("queued", it.queued); o.put("intr", it.interrupt)
                    o.put("files", JSONArray(it.files)); o.put("sizes", JSONArray(it.fileSizes.map { v -> v as Any }))
                    o.put("photos", JSONArray(it.photos))
                    o.put("seq", it.seq); o.put("entry", it.entryId); o.put("ts", it.ts)
                }
                is Item.Assistant -> { o.put("c", "a"); o.put("key", it.key); o.put("text", it.text); o.put("ts", it.ts) }
                is Item.Thinking -> {
                    o.put("c", "k"); o.put("key", it.key); o.put("text", it.text)
                    o.put("st", it.startTs); o.put("en", it.endTs ?: JSONObject.NULL); o.put("done", it.done)
                }
                is Item.Tool -> {
                    o.put("c", "t"); o.put("key", it.key); o.put("tid", it.toolId); o.put("nest", it.nested)
                    o.put("name", it.name); o.put("sum", it.summary); o.put("res", it.result ?: JSONObject.NULL)
                    o.put("err", it.isError); o.put("dur", it.durationMs); o.put("prep", it.preparing)
                    it.review?.let { r ->
                        o.put("rev", JSONObject().put("rkey", r.key).put("verdict", r.verdict).put("text", r.text))
                    }
                }
                is Item.Ask -> {
                    o.put("c", "q"); o.put("key", it.key); o.put("aid", it.askId); o.put("method", it.method)
                    o.put("title", it.title); o.put("msg", it.message); o.put("opts", JSONArray(it.options))
                    o.put("ph", it.placeholder); o.put("ans", it.answer ?: JSONObject.NULL)
                }
                is Item.Review -> { o.put("c", "r"); o.put("key", it.key); o.put("verdict", it.verdict); o.put("text", it.text) }
                is Item.Note -> { o.put("c", "n"); o.put("key", it.key); o.put("text", it.text); o.put("bad", it.bad) }
                is Item.Output -> { o.put("c", "o"); o.put("key", it.key); o.put("text", it.text); o.put("err", it.err) }
            }
            arr.put(o)
        }
        return arr.toString()
    }

    fun parse(raw: String): List<Item>? {
        val arr = JSONArray(raw)
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val key = o.getString("key")
            val text = o.optString("text")
            out += when (o.getString("c")) {
                "u" -> Item.User(
                    key = key, text = text, steer = o.optBoolean("steer"), queued = o.optBoolean("queued"),
                    thumbs = emptyList(), interrupt = o.optBoolean("intr"), files = stringList(o, "files"),
                    fileSizes = longList(o, "sizes"), photos = stringList(o, "photos"), seq = o.optLong("seq"),
                    entryId = o.optString("entry"), ts = o.optLong("ts"),
                )
                "a" -> Item.Assistant(key, text, o.optLong("ts"))
                "k" -> Item.Thinking(key, text, o.optLong("st"), if (o.isNull("en")) null else o.optLong("en"), o.optBoolean("done"))
                "t" -> Item.Tool(
                    key = key, toolId = o.optString("tid"), nested = o.optBoolean("nest"), name = o.optString("name"),
                    summary = o.optString("sum"), result = if (o.isNull("res")) null else o.optString("res"),
                    isError = o.optBoolean("err"), durationMs = o.optLong("dur"), preparing = o.optBoolean("prep"),
                    review = o.optJSONObject("rev")?.let { r -> Item.Review(r.optString("rkey"), r.optString("verdict"), r.optString("text")) },
                )
                "q" -> Item.Ask(
                    key = key, askId = o.optString("aid"), method = o.optString("method"), title = o.optString("title"),
                    message = o.optString("msg"), options = stringList(o, "opts"), placeholder = o.optString("ph"),
                    answer = if (o.isNull("ans")) null else o.optString("ans"),
                )
                "r" -> Item.Review(key, o.optString("verdict"), text)
                "n" -> Item.Note(key, text, o.optBoolean("bad"))
                "o" -> Item.Output(key, text, o.optBoolean("err"))
                else -> return null
            }
        }
        return out
    }

    private fun stringList(o: JSONObject, name: String): List<String> {
        val a = o.optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }
    }

    private fun longList(o: JSONObject, name: String): List<Long> {
        val a = o.optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).map { a.optLong(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SessionScreen(hub: Hub, client: BridgeClient, id: String) {
    val sessions by client.sessions.collectAsState()
    val hello by client.hello.collectAsState()
    val conn by client.conn.collectAsState()
    val events by client.events(id).collectAsState()
    val progress by client.progress(id).collectAsState()
    val liveActivity by client.activity(id).collectAsState()
    val outbox by client.outbox.collectAsState()
    val unsent = outbox.filter { it.sessionId == id }
    val outboxError by client.outboxError.collectAsState()
    val uploadProgress by client.uploadProgress.collectAsState()
    val sent = remember { mutableStateMapOf<String, String>() }
    // A second bridge session on a Bionic chat is left out of the list (one entry per chat); while it is open
    // here, follow the listed one on the same chat (same title and state).
    val session = sessions.find { it.id == id } ?: sessions.find { id in it.aliases }
    // A sessions broadcast that momentarily omits this chat would null `session`, blanking the
    // red Working line and flipping busy (and with it the live windows) for a frame. Hold the
    // last seen entry for the Working/busy checks; actions still use the live `session`.
    var lastSession by remember(id) { mutableStateOf<SessionSummary?>(null) }
    if (session != null) lastSession = session
    val effectiveSession = session ?: lastSession
    val harness = hello?.harnesses?.find { it.id == session?.harness }
    val interactive = harness?.mode == "interactive"
    val structured = harness?.mode == "rpc"
    val context = LocalContext.current
    // First paint is a full build from events (below): the bridge caps history at 4000 events,
    // so it is cheap enough for the main thread, and painting a 250-event tail first only made
    // the full build prepend older items above and shift the scroll position (1.6.106). The
    // LaunchedEffect rebuild runs off the main thread and takes a per-chat lock: a cancelled
    // effect can still be inside the non-suspending build on a pool thread when the next batch
    // launches its own, and two concurrent folds of one ItemsCache would double items.
    val itemsCache = remember(id) { ItemsCache() }
    val buildLock = remember(id) { Mutex() }
    val diskFile = remember(id) { transcriptFile(context, id) }
    // Paint the disk seed instantly: it is a seq-prefix of history (built from events,
    // which only append), so the subscribe build that lands behind it extends the list
    // below the fold instead of swapping content, and the born-at-bottom state starts on
    // the seed's last item. Without it every open waited a second on subscribe + build
    // (Kyle, 1.6.120). The sync build below still covers a cold open with no seed file.
    var shown by remember(id) { mutableStateOf(loadTranscriptSync(diskFile) ?: emptyList()) }
    val shownNow by rememberUpdatedState(shown)
    // Save the parsed list when leaving the chat so the next cold open can seed from disk.
    DisposableEffect(id) {
        onDispose {
            val snapshot = shownNow
            if (snapshot.isNotEmpty()) hub.appScope.launch(Dispatchers.IO) { saveTranscript(diskFile, snapshot) }
        }
    }
    var firstPaintDone by remember(id) { mutableStateOf(false) }
    if (!firstPaintDone && shown.isEmpty() && events.isNotEmpty()) {
        firstPaintDone = true
        // First paint builds the WHOLE event list, not a tail window. A tail build painted
        // the newest 250 events, the initial jump went to its bottom, and then the full
        // build prepended ~3750 older items above: the pixel scroll position stayed put,
        // so an old message was on screen until the follow pin corrected it a second
        // later (Kyle's open-chat report). The bridge caps history at 4000 events, so the
        // full build is cheap enough for the main thread, and first paint then already has
        // the true last item. The LaunchedEffect below rebuilds the same list off-thread.
        shown = buildItems(events, interactive)
    }
    LaunchedEffect(events, interactive, id) {
        if (events.isEmpty()) return@LaunchedEffect
        val full = buildLock.withLock { withContext(Dispatchers.Default) { itemsCache.build(events, interactive) } }
        if (full.isEmpty()) return@LaunchedEffect
        shown = full
        SessionTranscriptCache.put(id, full)
        // Write the disk seed on every build, not only on settle/dispose: the seed is what the
        // next open paints before history lands, and a seed one turn behind shows the old
        // messages first and then swaps to the new ones (Kyle's 18:30 recording, frames 50-54).
        hub.appScope.launch(Dispatchers.IO) { saveTranscript(diskFile, full) }
    }
    // Refresh the disk seed when a turn settles, not only on dispose: a cold open then seeds at
    // the newest message instead of wherever the last dispose left off (1.6.99).
    LaunchedEffect(session?.busy, id) {
        if (session?.busy != true) {
            val snap = shownNow
            if (snap.isNotEmpty()) hub.appScope.launch(Dispatchers.IO) { saveTranscript(diskFile, snap) }
        }
    }
    val items = shown
    val showWorking = effectiveSession != null && (effectiveSession.state == "waiting" || (!interactive && effectiveSession.state == "running"))
    val scope = rememberCoroutineScope()
    // Activity-result callbacks (photo/file pickers, save location) and the permission gate can
    // fire after this chat has left composition; launching on the rememberCoroutineScope then
    // throws "The coroutine scope left the composition", which surfaced as an error snackbar.
    // lifecycleScope outlives composition (it dies with the Activity), so late results are
    // handled instead of erroring.
    val lifeScope = LocalLifecycleOwner.current.lifecycleScope
    // A fresh scroll state per chat: reusing one carried the previous chat's scroll position into this
    // one, so an opened chat flashed old history before the follow pin walked it down to the bottom.
    // Prefetch a few items ahead of the viewport so their first layout (markdown parse,
    // text line-breaking, image fetch) is paid before they arrive; without it a fast
    // fling hitches on every long item it meets.
    // Born at the bottom: once the first items exist, the state starts on the last item with a
    // bottom-align offset, so the FIRST layout already shows the latest message. A scrollToItem
    // issued after the first layout clamps against estimated heights for the unmeasured items
    // above the viewport and lands mid-chat ("Found it-", ~73% down a 4000-item list), then
    // walks down as items measure. Recreating the state on the empty -> non-empty transition is
    // the only way to set the initial position before layout; items stays non-empty after that.
    val listState = remember(id, items.isNotEmpty()) {
        androidx.compose.foundation.lazy.LazyListState(
            firstVisibleItemIndex = if (items.isEmpty()) 0 else items.lastIndex,
            firstVisibleItemScrollOffset = if (items.isEmpty()) 0 else Int.MAX_VALUE,
            prefetchStrategy = androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 6)
        )
    }
    var initialJump by remember(id) { mutableStateOf(false) }
    var input by remember(id) { mutableStateOf(hub.draft(id)) }
    // The composer's value+selection bound together so a programmatic fill (revert, queue edit,
    // cancelled send) can put the cursor at the END of the text; an unbound value lands it at the
    // start (Kyle, 18:16).
    var composerSel by remember(id) { mutableStateOf(TextFieldValue(hub.draft(id))) }
    fun setInput(t: String, cursorToEnd: Boolean = false) {
        input = t
        composerSel = if (cursorToEnd) TextFieldValue(t, selection = TextRange(t.length)) else TextFieldValue(t)
    }
    val composerFocus = remember { FocusRequester() } // the undo arrow drops a message's text here and focuses it
    val clipboard = LocalClipboardManager.current
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var manualDelete by remember(id) { mutableStateOf(false) } // the side panel's Delete chat ran: onDispose must not delete it a second time
    // Empty-chat cleanup: a chat Kyle leaves without sending anything and without a draft is deleted
    // on the way out. A Bionic chat is deleted in Bionic itself too, so an aborted chat never litters
    // the desktop chat list; other harnesses just drop their bridge session. The route guard keeps a
    // rotation or re-composition from counting as "left".
    // Grace + re-check (2026-12-26 fix): the replay can still be in flight when Kyle backs out, and the
    // old code read the events once at dispose, so a chat whose replay had not landed yet looked empty
    // and got deleted (that is how the "Harness Remote App Image Display Update" chat was wiped). Now
    // the delete waits 1.5 s, re-checks the route and the events, and goes out without the force flag:
    // the bridge keeps a Bionic chat that still carries entries no matter what the snapshot says.
    DisposableEffect(id) {
        onDispose {
            val route = hub.route.value
            val stillHere = route is Route.Session && route.id == id
            val s = sessions.find { it.id == id }
            if (!stillHere && !manualDelete && input.isBlank() && events.none { it.kind == "user" }) {
                val project = s?.bionicProject.orEmpty()
                val chat = s?.bionicSession.orEmpty()
                hub.appScope.launch {
                    delay(1500)
                    val r2 = hub.route.value
                    val backAgain = r2 is Route.Session && r2.id == id
                    val userNow = events.any { it.kind == "user" }
                    if (!backAgain && !userNow) {
                        runCatching {
                            // dropBionic lets the bridge resolve the chat id from its own record: a create-in
                            // session learns its id from the driver's mapping file, so this snapshot can be a
                            // second stale at dispose time and the Bionic chat would otherwise be orphaned.
                            // No force flag: the bridge keeps the chat when it still has entries.
                            if (project.isNotBlank() && chat.isNotBlank()) client.bionicDeleteChat(project, chat)
                            else client.delete(id, dropBionic = true)
                        }
                    }
                }
            }
        }
    }
    var sidePanel by remember { mutableStateOf(false) } // the chat options panel: artifacts and Delete chat
    var viewFile by remember { mutableStateOf<String?>(null) } // a text file from the computer open in the viewer
    var zoomPhoto by remember { mutableStateOf<ZoomTarget?>(null) } // the photo open full screen
    var zoomImage by remember { mutableStateOf<ZoomImage?>(null) } // a picture the model put in the chat, open full screen
    var zoomVideo by remember { mutableStateOf<java.io.File?>(null) } // a video open full screen
    var zoomGif by remember { mutableStateOf<java.io.File?>(null) } // a GIF open full screen, still animating
    var mediaSave by remember { mutableStateOf<MediaSave?>(null) } // the long-press save menu on a chat media
    var pendingSave by remember { mutableStateOf<MediaSave?>(null) } // the save waiting on the system's location picker
    var showSettings by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) } // the rename dialog, opened by tapping the title
    var forkTarget by remember { mutableStateOf<Item.Assistant?>(null) } // the fork icon opens this dialog first; the fork runs only on confirm
    val snackbar = remember { SnackbarHostState() }
    // The chat's real approval method + effort. Bionic reports them through a driver probe (a node
    // one-shot, seconds), so the dialog seeds from the last probe's cache and refreshes behind it;
    // the pre-warm below usually has the probe done before Kyle ever taps the settings row.
    var bionicApprovalNow by remember(id) { mutableStateOf(client.cachedChatStatus(id)?.optString("shellMode").orEmpty()) }
    var bionicEffortNow by remember(id) { mutableStateOf(client.cachedChatStatus(id)?.optString("effort").orEmpty()) }
    LaunchedEffect(showSettings, id) {
        if (showSettings && harness?.id == "bionic") {
            client.cachedChatStatus(id)?.let { o ->
                bionicApprovalNow = o.optString("shellMode")
                bionicEffortNow = o.optString("effort")
            }
            runCatching { client.bionicChatStatus(id) }.onSuccess { o ->
                bionicApprovalNow = o.optString("shellMode")
                bionicEffortNow = o.optString("effort")
            }
        }
    }
    // Pre-warm: opening a Bionic chat fires the status probe right away, so the first settings tap
    // finds the cache filled instead of waiting on the one-shot.
    LaunchedEffect(id, harness?.id) {
        if (harness?.id == "bionic") runCatching { client.bionicChatStatus(id) }
    }
    // An error shows as a snackbar until dismissed or replaced; the next action clears it (act sets error = null).
    LaunchedEffect(error) {
        val e = error ?: return@LaunchedEffect
        snackbar.showSnackbar(e, withDismissAction = true, duration = SnackbarDuration.Long)
        if (error == e) error = null
    }
    // Photos and files picked but not sent live in the hub, per session (like the draft text), so backing out
    // of the chat and coming back keeps them.
    val pending = remember(id) { hub.pendingAttachments(id) }
    val photos = pending.photos
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { uris ->
        lifeScope.launch {
            val room = (MAX_PHOTOS - photos.size).coerceAtLeast(0)
            if (uris.size > room) error = "Up to $MAX_PHOTOS photos per message: added the first $room"
            for (uri in uris.take(room)) {
                runCatching { loadPhoto(context, uri) }.onSuccess { photos += it }.onFailure { error = "Could not read a photo: ${it.message}" }
            }
        }
    }
    // Files of any type, each up to the smaller of the phone's and the bridge's per-file cap. Files over 1 MiB
    // stream to the bridge in chunks when the message goes out (see loadFile and net/FileUpload.kt).
    val files = pending.files
    val fileLimit = hello?.fileMaxBytes?.takeIf { it > 0 }?.let { minOf(it, PHONE_MAX_FILE_BYTES) } ?: PHONE_MAX_FILE_BYTES
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifeScope.launch {
            runCatching { loadFile(context, uri, fileLimit) }
                .onSuccess { files += it }
                .onFailure {
                    error = when {
                        it is FileTooBig ->
                            "${it.name} is ${if (it.size > 0) humanSize(it.size) else "too big"}: files up to ${humanSize(fileLimit)} can be sent from the phone"
                        else -> "Could not read that file: ${it.message}"
                    }
                }
        }
    }

    // Subscribe and keep retrying until the history lands: the one-shot version left the chat
    // painting from the transcript seed forever if the first subscribe raced a dropped socket
    // or a busy bridge, which read exactly like the other computer's chats not syncing.
    LaunchedEffect(id, conn) {
        if (conn != ConnState.Connected) return@LaunchedEffect
        while (true) {
            try { client.subscribe(id); break }
            catch (e: Exception) {
                if (e.message == "No such session") { hub.route.value = Route.Sessions; break }
                error = e.message
                delay(1000)
                if (conn != ConnState.Connected) break
            }
        }
    }
    LaunchedEffect(id, input) {
        delay(300)
        hub.saveDraft(id, input)
    }
    LaunchedEffect(outboxError) {
        outboxError?.takeIf { it.first == id }?.let { error = it.second; client.outboxError.value = null }
    }

    // Follow mode keeps the newest output in view. Only the user dragging back through history turns it
    // off; reaching the bottom, the jump button, sending or reverting turns it back on. Focusing the
    // composer or opening the keyboard no longer re-arms it: typing while scrolled up keeps the view
    // where Kyle put it (Kyle, 2026-12-26).
    // Plain remember, not Saveable: reopening a chat must always start following the
    // latest message. Restoring follow=false from a previous visit scrolled-up made the
    // entry re-pin loop break at once and left the chat mid-history (Kyle, 1.6.120).
    var follow by remember(id) { mutableStateOf(true) }
    // Expanding or collapsing a thinking/tool block changes the list height without new content
    // arriving; the follow pin must not chase that or the whole chat shifts for a moment. This
    // timestamp pauses every pin loop while the change settles.
    val suppressPin = remember { mutableStateOf(0L) }
    // scrollBy dispatches nested scroll as UserInput even when called programmatically, so
    // without this guard the first delta pin flipped follow off and every later pin was
    // dropped (1.6.111). Set around every programmatic scroll below; nested dispatch
    // happens inside the suspending call, so the flag covers it.
    val programmaticScroll = remember { mutableStateOf(false) }
    // Scroll to the true bottom of the LIST, not items.lastIndex: the Writing-line item sits
    // below the last chat item, so pinning to items.lastIndex aligns that item's bottom with
    // the viewport bottom and pushes the Writing line off-screen (1.6.116). The count below
    // covers every list item, including unsent bubbles and the status line.
    val scrollToBottom: suspend () -> Unit = {
        // Deterministic last index from the item lists, not layoutInfo (stale at tap time):
        // a short pin left canScrollForward true, so follow/innerAuto never re-armed and the
        // jump never kept up for the rest of the stream (1.6.119).
        val last = items.size + unsent.size + (if (showWorking) 1 else 0) - 1
        if (last >= 0) {
            programmaticScroll.value = true
            try { listState.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll.value = false }
        }
    }
    val followConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!programmaticScroll.value && source == NestedScrollSource.UserInput) {
                    if (available.y > 0f) follow = false
                    // Near-bottom re-arm (1.6.121): exact-bottom re-arm left follow off
                    // forever when the user stopped a line short. The true last item being
                    // on screen means caught up; the batch/first-measure pins settle it.
                    else if (available.y < 0f) {
                        val info = listState.layoutInfo
                        if (info.visibleItemsInfo.any { it.index == info.totalItemsCount - 1 }) follow = true
                    }
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { if (!it) follow = true }
    }
    // General pin for growth that is not the streaming reveal (new items, tool results, notes):
    // fires when a fresh batch lands, after composition, so the scroll rides the layout that
    // measures the new content. The streaming reveal pins itself from inside its own loop (see
    // ItemView), because separate loops always ran one layout behind the growth: the timestamp
    // row under the growing reply crept down frame by frame, and the last text line cut into it.
    // NOTE: a layoutInfo-driven pin tried in 1.6.79 froze the app: scrollBy from a layoutInfo
    // collector re-measures the list on every emission and spins. Do not reintroduce it.
    // Open on the latest message. The first scroll clamps against estimated heights for the
    // unmeasured items above the viewport, so it can land mid-chat and only the follow pin
    // corrects it a second later. Re-pin a bounded number of times while layout measures more
    // items; scrollToItem at the true max is a no-op, so extra pins are harmless. Not a
    // layoutInfo collector (1.6.79 froze). Reads shownNow, not the captured items: the full
    // build prepending older items changes lastIndex, and the loop must track it.
    LaunchedEffect(id, items) {
        if (initialJump || items.isEmpty()) return@LaunchedEffect
        initialJump = true
        follow = true
        // Two steps: top-aligning the last item first forces it to be measured and laid out,
        // then bottom-aligning it only needs local backfill (one viewport of preceding items),
        // instead of a single bottom-align that clamps against estimated heights for every
        // unmeasured item above. The re-pin loop covers any residual estimate error.
        listState.scrollToItem(items.lastIndex, scrollOffset = 0)
        scrollToBottom()
        // Re-pin until the list actually reports no forward scroll: 6x120ms left big chats
        // short of the bottom (Kyle, 1.6.120). The pin reads shownNow, not the captured
        // items, and scrollToItem at the true max is a no-op, so extra pins are harmless.
        for (n in 1..12) {
            delay(100)
            val now = shownNow
            if (now.isEmpty() || !listState.canScrollForward) break
            val last = now.size + unsent.size + (if (showWorking) 1 else 0) - 1
            if (last >= 0) {
                programmaticScroll.value = true
                try { listState.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll.value = false }
            }
        }
    }
    LaunchedEffect(items, follow) {
        // While the last item is a streaming assistant/thinking block, its reveal loop owns
        // the pin: this batch pin racing it on stale cached heights was the dip (1.6.109).
        val last = items.lastOrNull()
        if (session?.busy == true && (last is Item.Assistant || last is Item.Thinking)) return@LaunchedEffect
        // No canScrollForward gate: it reads the previous layout, so a pin that just landed at the
        // bottom leaves it stale-false and the next batch skips pinning entirely. scrollBy at the
        // max is a no-op, so the gate only ever cost a pin.
        if (follow && items.isNotEmpty() && System.currentTimeMillis() >= suppressPin.value) {
            // scrollToItem, not scrollBy: scrollBy requests clamp to the previous layout's
            // max and leave the row dipping below the fold for a frame (see pinToBottom).
            scrollToBottom()
        }
    }
    // The reveal loop in ItemView asks this before pinning on each advance, so it always reads
    // the current follow/suppressPin state instead of the values captured when it launched.
    val pinOnReveal by rememberUpdatedState { follow && System.currentTimeMillis() >= suppressPin.value }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            error = null
            try { block() } catch (e: Exception) { error = e.message }
        }
    }

    // The undo arrow on a user bubble: its text goes back to the composer and the chat reverts to just before
    // it. The bridge truncates its transcript and tells the phone (the list filters down and rebuilds);
    // the driver rolls Bionic's own copy back in parallel, queued ahead of any resend that follows.
    fun revertUserMessage(user: Item.User) {
        setInput(user.text, cursorToEnd = true)
        follow = true
        scope.launch {
            delay(60)
            runCatching { composerFocus.requestFocus() }
            // Re-focus can reset the selection to the start; put the cursor back at the end.
            if (input == user.text) composerSel = TextFieldValue(user.text, selection = TextRange(user.text.length))
        }
        // No confirmation snackbar: Kyle found it annoying. The text landing in the focused
        // composer is the feedback.
        act { client.revertMessage(id, user.seq, user.entryId, user.text) }
    }

    // The fork icon under a reply (gated by ForkConfirmDialog): Bionic forks the chat at that message into a new chat (the driver
    // resolves the entry by id or by matching the reply's opening text), and the bridge opens the
    // fresh chat on the phone, exactly like Bionic desktop's fork.
    val onFork: (Item.Assistant) -> Unit = { item ->
        act {
            val s = sessions.find { it.id == id }
            val project = s?.bionicProject.orEmpty()
            val chat = s?.bionicSession.orEmpty()
            if (project.isBlank() || chat.isBlank()) error = "This chat is not attached to Bionic yet"
            else {
                val r = client.bionicForkChat(project, chat, "", item.text.take(120))
                hub.route.value = Route.Session(r.id)
            }
        }
    }

    // Links in replies: web links open in the browser, links to text files on the computer in the in-app viewer.
    fun openLink(url: String) {
        val u = url.trim()
        if (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) {
            if (!openInBrowser(context, u)) error = "No app on this phone can open that link"
            return
        }
        val path = localPathOf(u, session?.cwd) ?: return
        if (fileExtension(path) in VIEWABLE_TEXT_EXTS) { viewFile = path; return }
        if (fileExtension(path) in BridgeClient.VIDEO_EXTS) { // a video linked in chat: play it in-app, not a system app
            scope.launch {
                val name = baseName(path)
                val dest = java.io.File(context.cacheDir, "links/${name.hashCode()}-$name")
                runCatching { client.downloadFile(path, dest) }.onSuccess { zoomVideo = it }.onFailure { error = it.message }
            }
            return
        }
        // Anything else (an APK, a picture, a PDF…) downloads to the app cache and opens with its app:
        // an APK goes straight to the installer, no save to Downloads first.
        scope.launch {
            val name = baseName(path)
            val dest = java.io.File(context.cacheDir, "links/${name.hashCode()}-$name")
            runCatching { client.downloadFile(path, dest) }.onSuccess { f ->
                try {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                    context.startActivity(
                        if (fileExtension(path) == "apk") installApkIntent(uri)
                        else android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mimeForName(name))
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                } catch (e: android.content.ActivityNotFoundException) {
                    error = noAppMessage(name)
                }
            }.onFailure { error = it.message }
        }
    }

    val activity = when (val last = items.lastOrNull()) {
        is Item.Tool -> if (last.result == null) "Running ${toolLabel(last.name)}" else null
        is Item.Thinking -> "Thinking"
        is Item.Assistant -> "Writing"
        else -> null
    }
    val busy = effectiveSession?.busy == true
    // One text line of slack, applied to the status line's own bottom padding while a reply is
    // streaming (1.6.99): it absorbs the pin's one-pass lag so nothing clips, and because it
    // lives inside the last item the list's bottom margin stays exactly what it always was.
    val streamSlack = if (busy) with(LocalDensity.current) { (21f * LocalConfiguration.current.fontScale + 2f).toDp() } else 0.dp
    // Only the LAST ask in the transcript can be pending. Searching for any unanswered Ask
    // resurrects ancient ones (e.g. a prompt answered on the PC before a restart, whose answer
    // event never landed) as a panel for a question nobody is asking anymore.
    // An idle session cannot legitimately be waiting on a question either.
    val lastAsk = items.lastOrNull { it is Item.Ask } as? Item.Ask
    val pendingAsk = if (session?.state == "idle" || lastAsk == null || lastAsk.answer != null || sent[lastAsk.askId] != null) null else lastAsk

    Scaffold(
        containerColor = Black,
        // No bottom inset here: the message row pads for the nav bar and imePadding covers the keyboard.
        // Adding it here too left a gap between the message box and the keyboard.
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { hub.route.value = Route.Sessions }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = {
                    Column(Modifier.padding(bottom = 8.dp)) { // room below the Idle/Running chip before the messages start
                        // Tapping the title renames the chat, once it is loaded and the bridge is reachable.
                        val canRename = session != null && conn == ConnState.Connected
                        Row(
                            Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = canRename, onClickLabel = "Rename chat") { renaming = true },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(session?.title ?: "Session", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp, modifier = Modifier.weight(1f, fill = false))
                            if (canRename) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Filled.Edit, null, tint = Gray, modifier = Modifier.size(14.dp))
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (conn != ConnState.Connected) Box(Modifier.clickable { client.wake() }) { ConnLine(conn) }
                            else {
                                StateChip(session?.state ?: "idle")
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    // A paid harness (vibe) always says which Claude is being billed: "Claude opus · effort high · spends credits".
                                    (paidLabel(harness, session?.model.orEmpty(), session?.thinking.orEmpty())?.let { listOf(it) } ?: listOfNotNull(
                                        session?.model?.ifBlank { null } ?: harness?.defaultModel?.ifBlank { null } ?: harness?.name,
                                        session?.thinking?.ifBlank { null }?.let { "effort $it" },
                                        if (session?.review == true) "reviewer" else null,
                                    )).joinToString(" · ") + if (harness?.models != null || harness?.apiModels != null || harness?.id == "bionic") "  ▾" else "",
                                    color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable(enabled = harness?.models != null || harness?.apiModels != null || harness?.effort == true || harness?.id == "bionic") { showSettings = true },
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (session?.busy == true) {
                        IconButton(onClick = { act { client.stop(id) } }) { Icon(Icons.Filled.Stop, "Stop", tint = Red) }
                    }
                    if (interactive && session?.state == "exited") {
                        IconButton(onClick = { act { client.restart(id) } }) { Icon(Icons.Filled.Refresh, "Restart") }
                    }
                    IconButton(onClick = { sidePanel = true }) { Icon(Icons.Filled.Menu, "Chat options", tint = Gray) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Black),
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            var viewportHeightPx by remember(id) { mutableStateOf(0) }
            Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewportHeightPx = it.height }) {
            LazyColumn(
                Modifier.fillMaxSize().nestedScroll(followConnection),
                state = listState,
                // Bottom slack (1.6.95): every pin scrolls to the list's global max, which
                // puts the last item flush against the viewport bottom. The pin always lands
                // one layout pass behind a wrap (requestScrollToItem is consumed at the start
                // of the next measure, after the item already grew), so without slack the whole
                // block drew one line low for a frame and the "Writing..." line was sliced by
                // the composer edge. The slack itself lives in the status line's own bottom
                // padding (streamSlack below) so the list's bottom margin stays flush.
                contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // History has not landed yet: a loading row, not stale seed content.
                if (shown.isEmpty() && events.isEmpty()) {
                    item { Text("Loading…", Modifier.fillMaxWidth().padding(vertical = 24.dp), color = Gray, fontSize = 13.sp, textAlign = TextAlign.Center) }
                }
                items(items.mapIndexed { i, it -> i to it }, key = { it.second.key }) { (index, item) ->
                    ItemView(
                        item,
                        index = index,
                        answerable = pendingAsk === item,
                        progress = (item as? Item.Tool)?.let { progress[it.toolId] },
                        thinkingLive = busy && item === items.lastOrNull(),
                        assistantLive = busy && item === items.lastOrNull(),
                        onHeightChange = { suppressPin.value = System.currentTimeMillis() + 700 },
                        onThinkingExpand = { open -> if (open) { follow = false; suppressPin.value = System.currentTimeMillis() + 800 } },
                        sentAnswer = (item as? Item.Ask)?.let { sent[it.askId] },
                        onPhoto = { items, start -> zoomPhoto = ZoomTarget(items, start) },
                        onLink = { openLink(it) },
                        imageClient = client,
                        imageSessionId = id,
                        imageCacheDir = context.cacheDir,
                        onOpenVideo = { _, file -> zoomVideo = file },
                        onSaveMedia = { f, b, n -> mediaSave = MediaSave(f, b, n) },
                        onRevert = { user -> revertUserMessage(user) },
                        onCopyMessage = { t -> clipboard.setText(AnnotatedString(t)) },
                        onForkReply = { forkTarget = it },
                        onQueueEdit = { u ->
                            setInput(u.text, cursorToEnd = true)
                            act { client.bionicQueueRemove(id, u.seq) }
                        },
                        onQueueForce = { u -> act { client.bionicQueueForce(id, u.seq) } },
                        listState = listState,
                        pinOnReveal = pinOnReveal,
                        programmaticScroll = programmaticScroll,
                        viewportHeightPx = viewportHeightPx,
                        onOpenImage = { url, file ->
                            if (file != null && file.extension.equals("gif", ignoreCase = true)) {
                                zoomGif = file // the photo viewer would show a frozen first frame; animate it
                            } else if (file != null) {
                                scope.launch {
                                    val thumb = withContext(Dispatchers.IO) { thumbBase64Of(file) }
                                    if (thumb != null) zoomImage = ZoomImage(thumb, file)
                                }
                            } else if (url.startsWith("data:image/", ignoreCase = true)) {
                                zoomImage = ZoomImage(url.substringAfter(',', ""), null)
                            }
                        },
                    )
                }
                items(unsent, key = { "o" + it.cid }) { msg ->
                    UnsentBubble(msg, connected = conn == ConnState.Connected, upload = uploadProgress[msg.cid]) {
                        client.cancelOutgoing(msg.cid)
                        if (input.isBlank()) setInput(msg.text, cursorToEnd = true)
                    }
                }
                // The status line scrolls with the chat (Kyle's spec): it is an ordinary list
                // item, so scrolling up takes it off screen instead of pinning it above the composer.
                if (showWorking) {
                    item(key = "working") {
                        WorkingLine(
                            modifier = Modifier.padding(bottom = streamSlack),
                            waiting = session?.state == "waiting",
                            waitingOnCard = pendingAsk != null,
                            live = liveActivity,
                            fallback = activity,
                            turnStartLocal = (session?.runningSince ?: 0L) + client.clockOffset,
                            clockOffset = client.clockOffset,
                            apiHarness = harness?.apiModels != null,
                        )
                    }
                }
            }
            // Errors and results float over the bottom of the chat as a Material snackbar, instead of a
            // row that pushes the message box around.
            // While the side panel is open its own host shows them, above its scrim.
            if (!sidePanel) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp))
            if (!follow) {
                SmallFloatingActionButton(
                    // Scroll explicitly: the batch pin skips live streaming items (the delta
                    // drain owns following then), so setting follow alone would not move.
                    onClick = { follow = true; scope.launch { if (items.isNotEmpty()) { scrollToBottom(); for (n in 1..6) { delay(100); if (follow) scrollToBottom() } } } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    containerColor = SurfaceHigh,
                    contentColor = OffWhite,
                ) { Icon(Icons.Filled.KeyboardArrowDown, "Jump to latest") }
            }
            }
            if (!structured && (session?.state == "waiting" || (interactive && session?.busy == true))) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val keys = buildList {
                        add("y" to "y\n")
                        add("n" to "n\n")
                        add("Enter" to "\n")
                        if (interactive) {
                            add("Esc" to "\u001B")
                            add("Tab" to "\t")
                            add("↑" to "\u001B[A")
                            add("↓" to "\u001B[B")
                            add("Ctrl-C" to "\u0003")
                            add("Ctrl-D" to "\u0004")
                        }
                    }
                    keys.forEach { (label, data) ->
                        AssistChip(
                            onClick = { act { client.stdin(id, if (interactive) data.replace("\n", "\r") else data) } },
                            label = { Text(label, fontFamily = Mono, fontSize = 12.sp) },
                            colors = AssistChipDefaults.assistChipColors(containerColor = Surface, labelColor = OffWhite),
                        )
                    }
                }
            }

            pendingAsk?.let { ask ->
                ApprovalPanel(ask) { label, value, confirmed, cancelled ->
                    sent[ask.askId] = label
                    follow = true
                    act {
                        try { client.answer(id, ask.askId, value, confirmed, cancelled) } catch (e: Exception) {
                            // A dead ask must stay marked as sent, or the panel comes straight back.
                            if (e.message?.contains("no longer waiting") != true) sent.remove(ask.askId)
                            throw e
                        }
                    }
                }
            }

            if (photos.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().background(Surface).horizontalScroll(rememberScrollState()).padding(start = 8.dp, top = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    photos.forEachIndexed { i, photo ->
                        Box {
                            val bmp = remember(photo.thumb) { decodeThumb(photo.thumb) }
                            if (bmp != null) Image(bmp, "Preview photo", Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).clickable { zoomPhoto = ZoomTarget(listOf(ZoomItem(photo.data, null)), 0) }, contentScale = ContentScale.Crop)
                            Text(
                                "✕", color = OffWhite, fontSize = 11.sp,
                                modifier = Modifier.align(Alignment.TopEnd).background(Black.copy(alpha = 0.7f), CircleShape)
                                    .clickable { photos.removeAt(i) }.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }

            if (files.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().background(Surface).horizontalScroll(rememberScrollState()).padding(start = 8.dp, top = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    files.forEachIndexed { i, f -> FileChip(f.name, f.size, onRemove = { files.removeAt(i) }) }
                }
            }

            Row(
                Modifier.fillMaxWidth().background(Surface).navigationBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                IconButton(
                    onClick = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = photos.size < MAX_PHOTOS,
                ) { Icon(PhotoIcon, "Attach photos", tint = Gray) }
                IconButton(
                    onClick = {
                        if (hello?.fileMaxBytes == 0L) {
                            error = "This bridge can't receive files yet. Update harness-bridge.mjs on the computer and restart it."
                        } else {
                            runCatching { pickFile.launch(arrayOf("*/*")) }.onFailure { error = "No app on this phone can pick files" }
                        }
                    },
                    enabled = files.size < MAX_ATTACHED_FILES,
                ) { Icon(AttachFileIcon, "Attach a file", tint = Gray) }
                OutlinedTextField(
                    value = composerSel,
                    onValueChange = { composerSel = it; input = it.text },
                    modifier = Modifier.weight(1f).focusRequester(composerFocus),
                    placeholder = {
                        Text(
                            when {
                                conn != ConnState.Connected -> "Offline · sends when the connection is back"
                                structured && session?.busy == true -> "Message: read after this step · ⚡ sends now"
                                session?.state == "waiting" -> "Answer the prompt…"
                                session?.busy == true && !interactive -> "Queue a message for after this turn"
                                else -> "Message ${harness?.name ?: "the harness"}"
                            },
                            color = Gray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    maxLines = 12,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Red, unfocusedBorderColor = SurfaceHigh),
                )
                val canSend = (input.isNotBlank() || photos.isNotEmpty() || files.isNotEmpty()) && conn !is ConnState.Failed
                if (busy && !interactive && canSend && conn == ConnState.Connected) {
                    IconButton(
                        onClick = {
                            val text = input
                            val sending = photos.toList()
                            val sendingFiles = files.toList()
                            setInput("")
                            photos.clear()
                            files.clear()
                            follow = true
                            act {
                                try { client.send(id, text, sending, interrupt = true, files = sendingFiles) } catch (e: Exception) { setInput(text, cursorToEnd = true); photos.addAll(sending); files.addAll(sendingFiles); throw e }
                            }
                        },
                    ) { Text("⚡", fontSize = 20.sp) }
                }
                IconButton(
                    enabled = canSend,
                    onClick = {
                        val text = input
                        val sending = photos.toList()
                        val sendingFiles = files.toList()
                        setInput("")
                        photos.clear()
                        files.clear()
                        follow = true
                        act {
                            try { client.send(id, text, sending, files = sendingFiles) } catch (e: Exception) { setInput(text, cursorToEnd = true); photos.addAll(sending); files.addAll(sendingFiles); throw e }
                        }
                    },
                ) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = if (canSend) Red else Gray) }
            }
        }
    }

    if (showSettings && session != null && harness != null) {
        val isBionic = harness.id == "bionic"
        SessionSettingsDialog(
            client = client,
            harnessModels = harness.models.orEmpty(),
            apiModels = harness.apiModels,
            defaultModel = harness.defaultModel,
            showEffort = harness.effort && !isBionic,
            currentModel = session.model,
            currentProvider = session.provider,
            currentEffort = session.thinking,
            busy = busy,
            bionic = isBionic,
            cwd = session.cwd,
            defaultEffort = harness.defaultEffort,
            effortLevels = harness.effortLevels,
            bionicEffortLevels = if (isBionic) harness.effortLevels else null,
            onBionicDownload = { path ->
                act {
                    val file = client.downloadFile(path, java.io.File(context.cacheDir, "downloads/${baseName(path)}"))
                    shareDownloaded(context, file)
                }
            },
            onDismiss = { showSettings = false },
            onModel = if (isBionic) {
                model, _ -> act { client.bionicSetModel(id, model); snackbar.showSnackbar("Model switched to $model") }
            } else {
                model, provider -> act { client.setModel(id, model, provider) }
            },
            onEffort = { level -> act { client.setEffort(id, level) } },
            onApprovalMode = if (isBionic) { mode -> act { client.bionicSetShellMode(id, mode); snackbar.showSnackbar("Approval method updated") } } else null,
            onBionicEffort = if (isBionic) { level -> act { client.bionicSetEffort(id, level); snackbar.showSnackbar("Effort updated"); hub.rememberEffort(session?.model.orEmpty(), level) } } else null,
            bionicApprovalMode = if (isBionic) bionicApprovalNow else "",
            bionicCurrentEffort = if (isBionic) bionicEffortNow else "",
            showReviewer = harness.mode == "rpc" && !isBionic,
            reviewOn = session.review,
            reviewModel = session.reviewModel,
            onReview = { enabled, model, provider -> act { client.setReview(id, enabled, model, provider) } },
        )
    }

    ChatSidePanel(
        visible = sidePanel,
        client = client,
        sessionId = id,
        createdAt = session?.createdAt ?: 0L,
        snackbar = snackbar,
        onClose = { sidePanel = false },
        onDelete = { sidePanel = false; confirmDelete = true },
    )

    // Deterministic back handling for the fullscreen overlays: back closes the topmost one instead
    // of navigating away from the chat. Registered after MainActivity's nav BackHandler, so it wins.
    BackHandler(
        enabled = viewFile != null || zoomVideo != null || zoomGif != null || zoomImage != null || zoomPhoto != null
    ) {
        when {
            viewFile != null -> viewFile = null
            zoomVideo != null -> zoomVideo = null
            zoomGif != null -> zoomGif = null
            zoomImage != null -> zoomImage = null
            zoomPhoto != null -> zoomPhoto = null
        }
    }

    // Long-press on a chat media: save it to the Downloads folder, or hand it to the system's
    // pick-a-location dialog so Kyle chooses the folder (and the name) before anything is written.
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val save = pendingSave
        pendingSave = null
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && save != null && uri != null) {
            lifeScope.launch {
                val ok = runCatching { writeMediaSave(context, save, uri) }.isSuccess
                snackbar.showSnackbar(if (ok) "Saved ${save.name}" else "Could not save ${save.name}", withDismissAction = true)
            }
        }
    }
    val storageGate = rememberStorageGate { lifeScope.launch { snackbar.showSnackbar("Storage permission denied", withDismissAction = true) } }
    fun saveToDownloadsNow(save: MediaSave) = storageGate {
        // Runs from the permission-result callback, which can land after this chat is left;
        // launching on the composition scope there is what threw "The coroutine scope left
        // the composition". lifecycleScope outlives composition.
        lifeScope.launch {
            val f = resolveMediaSaveFile(context, save)
            val ok = runCatching { saveToDownloads(context, save.name, f, mimeForName(save.name)) }.isSuccess
            snackbar.showSnackbar(if (ok) "Saved ${save.name} to Downloads" else "Could not save ${save.name}", withDismissAction = true)
        }
    }
    fun pickLocationNow(save: MediaSave) {
        pendingSave = save
        saveLauncher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeForName(save.name)
            putExtra(Intent.EXTRA_TITLE, save.name)
        })
    }

    mediaSave?.let { s ->
        MediaSaveDialog(
            save = s,
            onDownloads = { saveToDownloadsNow(s); mediaSave = null },
            onPickLocation = { pickLocationNow(s); mediaSave = null },
            onDismiss = { mediaSave = null },
        )
    }

    viewFile?.let { p -> FileViewerDialog(client, p) { viewFile = null } }

    zoomImage?.let { z ->
        ZoomableImageDialog(base64 = z.base64, loadFull = z.file?.let { f -> suspend { f } }, onDismiss = { zoomImage = null })
    }

    zoomVideo?.let { f -> VideoFullscreenDialog(f) { zoomVideo = null } }

    zoomGif?.let { f -> GifViewerDialog(f) { zoomGif = null } }

    zoomPhoto?.let { z ->
        // A sent photo opens on its thumb and swaps to the full-resolution file from the bridge once it is here.
        // Several photos in one message open as a swipeable pager starting at the tapped one; unsent ones are single.
        val loader: suspend (ZoomItem) -> java.io.File = { item -> client.downloadPhoto(id, item.photo!!, context.cacheDir) }
        PhotoPagerDialog(z.items, z.start, onDismiss = { zoomPhoto = null }, fullLoader = if (z.items.all { it.photo != null }) loader else null)
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Surface,
            title = { Text("Delete session?") },
            text = {
                Text(
                    if (harness?.id == "bionic") "Close this chat from the phone? The chat itself stays in Bionic on your PC."
                    else "Stops the process if it is running and removes the transcript from the bridge. Files the agent changed stay as they are.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    manualDelete = true
                    act {
                        client.delete(id)
                        hub.route.value = Route.Sessions
                    }
                }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    // A Bionic chat is renamed in Bionic itself (the bridge then updates every copy of it); any other
    // session only on the bridge. Failures stay inline in the dialog so the name can be fixed and retried.
    if (renaming && session != null) {
        val isBionic = harness?.id == "bionic"
        RenameChatDialog(
            current = session.title,
            failText = if (isBionic) "Bionic could not rename the chat" else "Could not rename the chat",
            onRename = { name -> if (isBionic) client.bionicRename(id, name) else client.rename(id, name) },
            onDone = { name ->
                renaming = false
                scope.launch { snackbar.showSnackbar("Renamed to \u201c$name\u201d") }
            },
            onDismiss = { renaming = false },
        )
    }

    // Fork confirmation (Kyle): a stray tap on the fork icon opens this dialog, the branch itself only
    // runs on confirm, red/black house style like the delete dialogs.
    forkTarget?.let { target ->
        ForkConfirmDialog(
            onConfirm = { forkTarget = null; onFork(target) },
            onDismiss = { forkTarget = null },
        )
    }
}

/** Confirm before branching a reply into a new chat: same red/black house style as the delete dialogs.
 *  One line of what-forks-and-what-stays only; Kyle did not want the reply preview under it (1.6.65). */
@Composable
private fun ForkConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        title = { Text("Fork this reply?") },
        text = { Text("A new chat branches off here, carrying everything up to this reply. This chat stays as it is.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Fork", color = Red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * A photo open in the zoom viewer: [base64] shows first (the full photo for one not sent yet, the 200 px thumb
 * for a sent one), and [photo] is the bridge name of the sent photo's full-resolution file, fetched on open.
 */
private data class ZoomTarget(val items: List<ZoomItem>, val start: Int = 0)

/** A picture the model put in the chat, open full screen: [base64] shows first (a small preview, or the full `data:` picture) and [file] loads the full bytes from the app cache when present. */
private data class ZoomImage(val base64: String, val file: java.io.File?)

/** Opens a downloaded file with the app of the user's choice (the FileProvider grants read access). */
private fun shareDownloaded(context: android.content.Context, file: java.io.File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = context.contentResolver.getType(uri) ?: "*/*"
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
        setDataAndType(uri, type)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        android.content.Intent.createChooser(intent, "Open ${file.name}").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Composable
private fun UnsentBubble(msg: Outgoing, connected: Boolean, upload: Float? = null, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (msg.files.isNotEmpty()) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                msg.files.forEach { FileChip(it.name, it.size) }
            }
        }
        val label = msg.text.ifBlank { if (msg.photos.isNotEmpty() || msg.files.isEmpty()) "${msg.photos.size} photo(s)" else "" }
        if (label.isNotEmpty()) Text(
            label,
            Modifier.widthIn(max = 320.dp).background(Red.copy(alpha = 0.08f), RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            color = OffWhite.copy(alpha = 0.6f), fontSize = 15.sp,
        )
        Text(
            // Cancel is available the whole time a message is in flight (Kyle, 14:54): the label
            // is tappable in every state and always says so, so "sending…" is not a dead end.
            if (upload != null) "uploading ${(upload * 100).toInt()}% \u00b7 tap to cancel" else if (connected) "sending… \u00b7 tap to cancel" else "not sent yet · goes out when the connection is back · tap to cancel",
            color = Amber, fontSize = 10.sp,
            modifier = Modifier.clickable(onClick = onCancel),
        )
    }
}

@Composable
private fun ItemView(item: Item, answerable: Boolean, progress: String?, thinkingLive: Boolean, assistantLive: Boolean = false, sentAnswer: String?, onPhoto: (items: List<ZoomItem>, start: Int) -> Unit = { _, _ -> }, onLink: ((String) -> Unit)? = null, onHeightChange: () -> Unit = {}, imageClient: BridgeClient? = null, imageSessionId: String = "", imageCacheDir: java.io.File? = null, onOpenImage: (url: String, file: java.io.File?) -> Unit = { _, _ -> }, onOpenVideo: (url: String, file: java.io.File) -> Unit = { _, _ -> }, onSaveMedia: (file: java.io.File?, bytes: ByteArray?, name: String) -> Unit = { _, _, _ -> }, onRevert: (Item.User) -> Unit = {}, onCopyMessage: (String) -> Unit = {}, onForkReply: (Item.Assistant) -> Unit = {}, onThinkingExpand: (Boolean) -> Unit = {}, onQueueEdit: (Item.User) -> Unit = {}, onQueueForce: (Item.User) -> Unit = {}, listState: LazyListState? = null, pinOnReveal: () -> Boolean = { false }, programmaticScroll: MutableState<Boolean>? = null, viewportHeightPx: Int = 0, index: Int = 0) {
    when (item) {
        is Item.User -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            if (item.thumbs.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    item.thumbs.forEachIndexed { i, t ->
                        val bmp = remember(t) { decodeThumb(t) }
                        if (bmp != null) Image(bmp, "View photo", Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).clickable { onPhoto(item.thumbs.mapIndexed { j, th -> ZoomItem(th, item.photos.getOrNull(j)) }, i) }, contentScale = ContentScale.Crop)
                    }
                }
            }
            if (item.files.isNotEmpty()) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    item.files.forEachIndexed { i, name -> FileChip(name, item.fileSizes.getOrNull(i)) }
                }
            }
            // The undo arrow reverts the chat to just before this message and puts its text back in
            // the composer (like Bionic desktop). It sits UNDER the bubble, right-aligned, so the
            // message never reads as unsent; a photo-only send just gets the arrow alone below the
            // photos. The Material Undo glyph flipped vertically (scaleY = -1): the hook dips
            // below instead of arcing over the top, head still pointing left (Kyle's spec).
            if (item.text.isNotBlank()) SelectionContainer {
                Text(
                    item.text,
                    Modifier.widthIn(max = 320.dp).background(Red.copy(alpha = 0.18f), RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    color = OffWhite, fontSize = 15.sp,
                )
            }
            // Arrow first, timestamp at the far end of the row (Kyle's spec): the row hugs the
            // bubble's right edge, so the stamp lands flush with it.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = { onRevert(item) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Undo, "Revert to this message", tint = Gray, modifier = Modifier.size(15.dp).scale(1f, -1f))
                }
                // A queued message (sent while the chat ran, waiting for the settle) gets two more
                // controls: take it back into the editor, or force it now instead of waiting.
                if (item.queued) {
                    IconButton(onClick = { onQueueEdit(item) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.Edit, "Take back into the editor", tint = Gray, modifier = Modifier.size(15.dp))
                    }
                    IconButton(onClick = { onQueueForce(item) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.Bolt, "Send this now, interrupting the turn", tint = Amber, modifier = Modifier.size(15.dp))
                    }
                }
                val stamp = fmtTs(item.ts)
                if (stamp.isNotEmpty()) Text(stamp, color = Gray, fontSize = 10.sp)
            }
            if (item.steer) Text("sent mid-task · read after the current step", color = Gray, fontSize = 10.sp)
            if (item.queued) Text("queued · runs when the current turn finishes", color = Gray, fontSize = 10.sp)
            if (item.interrupt) Text("interrupted the agent to send this now", color = Amber, fontSize = 10.sp)
        }
        is Item.Assistant -> {
            // While this reply is still streaming, reveal it steadily instead of in bridge
            // batches: batches arrive in bursts (a gap, then a chunk), and every chunk re-laid
            // out the message under the follow pin, which read as erratic jumping and ghosting.
            // A delay-based throttle made it worse: accumulated text lands in one bigger step.
            // So a frame loop advances the shown text toward the real text by a slice of the
            // remaining gap each frame, so the message grows at a steady rate whatever the
            // batching does. MarkdownText renders completed blocks as markdown while live and
            // only the trailing partial block as plain text, and the full text snaps through
            // the moment the turn settles. Copy and fork always use the real item.text,
            // never this view.
            var shown by remember(item.key) { mutableStateOf(item.text) }
            val liveNow by rememberUpdatedState(assistantLive)
            val textNow by rememberUpdatedState(item.text)
            // Fixed-height window while growing: the outer list must NEVER move during
            // streaming. Every outer scroll (absolute pin, delta pin) applies one layout
            // after the growth, so the action row moves for a frame every frame — that is
            // the jitter, and no slack hides movement, only clipping. Instead the text
            // lives in a capped, internally scrolling window; the action row stays at the
            // window bottom forever, and the outer list only re-measures once, when the
            // item expands to full height at settle (the outer delta drain below anchors
            // that one transition). The reveal loop only writes text.
            val windowed = (assistantLive || shown != textNow) && viewportHeightPx > 0
            // Capped at 520dp: filling the whole viewport left a huge dead gap before
            // text came in (1.6.119-121). Text flows top-down from the first line.
            val windowMax = with(LocalDensity.current) { (viewportHeightPx.toDp() - 64.dp).coerceAtLeast(120.dp).coerceAtMost(520.dp) }
            val scope = rememberCoroutineScope()
            var lastHeight by remember(item.key) { mutableStateOf(0) }
            val pendingDelta = remember(item.key) { mutableStateOf(0) }
            LaunchedEffect(item.key) {
                snapshotFlow { pendingDelta.value }.collect { d ->
                    if (d != 0) {
                        pendingDelta.value = 0
                        // Absolute pin to the true list bottom, not scrollBy(d): scrollBy
                        // clamps against the previous layout's max, so the window<->full
                        // settle transition landed one layout low and the action row dipped.
                        if (pinOnReveal()) {
                            val last = listState?.layoutInfo?.totalItemsCount?.minus(1) ?: -1
                            if (last >= 0) {
                                programmaticScroll?.value = true
                                try { listState?.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll?.value = false }
                            }
                        }
                    }
                }
            }
            val innerScroll = remember(item.key) { ScrollState(0) }
            var innerAuto by remember(item.key) { mutableStateOf(true) }
            // Absolute bottom pin, not a delta drain (1.6.116): the delta version zeroed the
            // accumulated growth before scrolling and scrollBy clamped against the previous
            // layout's max, so deltas were lost forever and the window fell behind the text
            // (the last line clipped under the action row, then snapped). maxValue is read
            // at apply time, after the layout that grew the content, so nothing can be lost
            // and repeated pins are no-ops. Fires on every layout that changes maxValue,
            // including a keyboard-driven window resize (onSizeChanged would miss that).
            LaunchedEffect(item.key) {
                snapshotFlow { innerScroll.maxValue }.collect {
                    if (innerAuto) {
                        programmaticScroll?.value = true
                        try { innerScroll.scrollTo(innerScroll.maxValue) } finally { programmaticScroll?.value = false }
                    }
                }
            }
            // Re-arm must snap NOW: snapshotFlow{maxValue} only emits on change, so a
            // re-armed window waited for the next batch (or never, if the stream paused)
            // before catching up (1.6.119).
            LaunchedEffect(innerAuto) {
                if (innerAuto) {
                    programmaticScroll?.value = true
                    try { innerScroll.scrollTo(innerScroll.maxValue) } finally { programmaticScroll?.value = false }
                }
            }
            // Re-arm: innerAuto was set false on the first user touch and never set back, so
            // the window froze for the rest of the stream after any scroll-up inside it.
            // Back at the inner bottom, or back at the outer bottom (FAB / follow resumed),
            // following resumes.
            LaunchedEffect(item.key) {
                snapshotFlow { innerScroll.canScrollForward }.collect { if (!it) innerAuto = true }
            }
            LaunchedEffect(item.key) {
                // Near-bottom too: last item on screen re-arms even a few px short (1.6.121).
                snapshotFlow {
                    val st = listState ?: return@snapshotFlow false
                    !st.canScrollForward || st.layoutInfo.visibleItemsInfo.any { it.index == st.layoutInfo.totalItemsCount - 1 }
                }.collect { if (it) innerAuto = true }
            }
            val innerDensity = LocalDensity.current
            val innerBottomThresholdPx = with(innerDensity) { 48.dp.toPx() }
            val innerConnection = remember(innerDensity) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (programmaticScroll?.value != true && source == NestedScrollSource.UserInput) {
                            if (available.y > 0f) innerAuto = false
                            // Near-bottom re-arm (1.6.121): exact-bottom re-arm left the
                            // window frozen when the user stopped a line short.
                            else if (available.y < 0f && innerScroll.maxValue - innerScroll.value <= innerBottomThresholdPx) innerAuto = true
                        }
                        return Offset.Zero
                    }
                }
            }
            LaunchedEffect(item.key) {
                while (true) {
                    withFrameNanos { }
                    // Caught up but still live: keep waiting for the next batch. Exiting
                    // here froze the reply at whatever the first batch revealed (1.6.109).
                    if (shown == textNow) { if (!liveNow) break else continue }
                    if (!textNow.startsWith(shown)) {
                        shown = textNow
                        continue
                    }
                    val gap = textNow.length - shown.length
                    // Cap at ~one line per frame (40 chars < a full line at any width): a
                    // bigger step grows the item by several lines in one frame.
                    val step = (gap / 6).coerceIn(3, 40)
                    shown = textNow.substring(0, (shown.length + step).coerceAtMost(textNow.length))
                }
            }
            Row(Modifier.fillMaxWidth().onSizeChanged { size ->
                // First measure of a NEW windowed item mid-chat: the batch pin skips live
                // items and the inner pin only scrolls inside the window, so without this
                // the new block (and the Writing line) sits below the fold until the FAB.
                // Targets the true list bottom, not this item (1.6.117).
                if (lastHeight == 0 && windowed && pinOnReveal()) {
                    scope.launch {
                        val last = listState?.layoutInfo?.totalItemsCount?.minus(1) ?: -1
                        if (last >= 0) {
                            programmaticScroll?.value = true
                            try { listState?.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll?.value = false }
                        }
                    }
                }
                // Only the window<->full transition changes the outer height while live;
                // anchor it by signed delta so the action row does not jump at settle.
                if (lastHeight != 0 && size.height != lastHeight) {
                    pendingDelta.value += size.height - lastHeight
                }
                lastHeight = size.height
            }) {
            Dot(OffWhite, Modifier.padding(top = 8.dp))
            Column {
                if (windowed) {
                    // Fixed height from the first measure, not heightIn(max): while content
                    // is shorter than the cap the box grew with every reveal step and the
                    // outer list moved for the first second or two of every stream (1.6.119).
                    // Top-anchored: text comes in from the top, first line first. The
                    // 1.6.121 BottomStart variant made new lines push old ones up.
                    Box(Modifier.height(windowMax)) {
                        // The maxValue pin above handles first measure and every growth.
                        Column(Modifier.fillMaxWidth().verticalScroll(innerScroll).nestedScroll(innerConnection)) {
                            SelectionContainer { MarkdownText(shown, onLink = onLink, imageClient = imageClient, imageSessionId = imageSessionId, imageCacheDir = imageCacheDir, onOpenImage = onOpenImage, onOpenVideo = onOpenVideo, onSaveMedia = onSaveMedia, live = true) }
                        }
                    }
                } else {
                    SelectionContainer { MarkdownText(shown, onLink = onLink, imageClient = imageClient, imageSessionId = imageSessionId, imageCacheDir = imageCacheDir, onOpenImage = onOpenImage, onOpenVideo = onOpenVideo, onSaveMedia = onSaveMedia, live = false) }
                }
                // Action row under the reply (Kyle's spec): the timestamp sits at the far left of the
                // row, then copy the whole message, then fork it into a new chat. Top padding keeps
                // the last revealed line from sitting flush against the row while streaming.
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    val stamp = fmtTs(item.ts)
                    if (stamp.isNotEmpty()) Text(stamp, color = Gray, fontSize = 10.sp, modifier = Modifier.padding(end = 2.dp))
                    IconButton(onClick = { onCopyMessage(item.text) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.ContentCopy, "Copy message", tint = Gray, modifier = Modifier.size(15.dp))
                    }
                    IconButton(onClick = { onForkReply(item) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.CallSplit, "Fork into a new chat", tint = Gray, modifier = Modifier.size(15.dp))
                    }
                }
            }
            }
        }
        is Item.Thinking -> ThinkingBlock(item, live = !item.done && thinkingLive, onHeightChange = onHeightChange, onExpandedChange = onThinkingExpand, listState = listState, index = index, pinOnReveal = pinOnReveal, programmaticScroll = programmaticScroll, viewportHeightPx = viewportHeightPx)
        is Item.Tool -> ToolBlock(item, progress, onHeightChange = onHeightChange)
        is Item.Ask -> AskSummary(item, answerable, sentAnswer)
        is Item.Review -> ReviewLine(item)
        is Item.Output -> if (item.err) WarningBlock(item) else SelectionContainer {
            Text(
                item.text,
                Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(8.dp)).padding(10.dp),
                fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp, color = OffWhite,
            )
        }
        is Item.Note -> Text(
            item.text,
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            color = if (item.bad) Red else Gray, fontSize = 11.sp, textAlign = TextAlign.Center,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun ReviewLine(item: Item.Review) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, top = 2.dp, bottom = 2.dp)) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = when (item.verdict) { "concern" -> Red; "ok" -> Green; else -> Gray }, fontWeight = FontWeight.Medium)) {
                        append(when (item.verdict) { "concern" -> "Reviewer ⚠ "; "ok" -> "Reviewer ✓ "; else -> "Reviewer – " })
                    }
                    withStyle(SpanStyle(color = if (item.verdict == "concern") OffWhite else Gray)) { append(item.text) }
                },
                fontSize = 12.sp, lineHeight = 16.sp,
            )
        }
}


@Composable
private fun ThinkingBlock(item: Item.Thinking, live: Boolean, onHeightChange: () -> Unit = {}, onExpandedChange: (Boolean) -> Unit = {}, listState: LazyListState? = null, index: Int = 0, pinOnReveal: () -> Boolean = { false }, programmaticScroll: MutableState<Boolean>? = null, viewportHeightPx: Int = 0) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    // The two-line preview stays after the thought finishes (Kyle, 1.6.118: same disappearance
    // complaint as the assistant text). Timing it out shrank the list mid-turn and made the
    // thinking text vanish as the answer came in; a permanent preview costs two fixed lines.
    val seconds = item.endTs?.let { ((it - item.startTs) / 1000).coerceAtLeast(1) }
    // One revealed view of the text for both the expanded body and the collapsed preview: while a
    // block streams, re-laying out its whole (growing) text on every 80 ms batch is the visible
    // up/down jitter of an expanded thinking block. The reveal loop below advances it in calm
    // <= one-line steps and pins at measure time; when the block is done the text snaps through.
    var shown by remember(item.key) { mutableStateOf(item.text) }
    // Frame-loop reveal, same shape as the assistant reply (1.6.95): a time throttle let a batch
    // land as several lines at once with no pin between, so the block's bottom drifted below the
    // fold and snapped back on the next batch (the up/down switch Kyle saw). The loop advances
    // toward the real text by <= one line per frame and pins at measure time on every growth.
    val liveNow by rememberUpdatedState(live)
    val textNow by rememberUpdatedState(item.text)
    // Same shape as the assistant reply: while growing, the expanded body lives in a
    // fixed-height internally scrolling window so the outer list never moves; the loop
    // only writes text.
    val windowed = expanded && (live || shown != item.text) && viewportHeightPx > 0
    // Same 520dp cap as the assistant window (1.6.122).
    val windowMax = with(LocalDensity.current) { (viewportHeightPx.toDp() - 64.dp).coerceAtLeast(120.dp).coerceAtMost(520.dp) }
    val scope = rememberCoroutineScope()
    var lastHeight by remember(item.key) { mutableStateOf(0) }
    val pendingDelta = remember(item.key) { mutableStateOf(0) }
    LaunchedEffect(item.key) {
        snapshotFlow { pendingDelta.value }.collect { d ->
            if (d != 0) {
                pendingDelta.value = 0
                // Absolute pin to the true list bottom (see the assistant branch, 1.6.116).
                if (pinOnReveal()) {
                    val last = listState?.layoutInfo?.totalItemsCount?.minus(1) ?: -1
                    if (last >= 0) {
                        programmaticScroll?.value = true
                        try { listState?.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll?.value = false }
                    }
                }
            }
        }
    }
    val innerScroll = remember(item.key) { ScrollState(0) }
    var innerAuto by remember(item.key) { mutableStateOf(true) }
    // Same absolute maxValue pin and re-arm as the assistant window (1.6.116): the old delta
    // drain had no user-scroll gate, so it yanked the expanded block while Kyle read it.
    LaunchedEffect(item.key) {
        snapshotFlow { innerScroll.maxValue }.collect {
            if (innerAuto) {
                programmaticScroll?.value = true
                try { innerScroll.scrollTo(innerScroll.maxValue) } finally { programmaticScroll?.value = false }
            }
        }
    }
    // Re-arm snap, same reason as the assistant window (1.6.119).
    LaunchedEffect(innerAuto) {
        if (innerAuto) {
            programmaticScroll?.value = true
            try { innerScroll.scrollTo(innerScroll.maxValue) } finally { programmaticScroll?.value = false }
        }
    }
    LaunchedEffect(item.key) {
        snapshotFlow { innerScroll.canScrollForward }.collect { if (!it) innerAuto = true }
    }
    LaunchedEffect(item.key) {
        // Near-bottom too, same as the assistant window (1.6.121).
        snapshotFlow {
            val st = listState ?: return@snapshotFlow false
            !st.canScrollForward || st.layoutInfo.visibleItemsInfo.any { it.index == st.layoutInfo.totalItemsCount - 1 }
        }.collect { if (it) innerAuto = true }
    }
    val innerDensity = LocalDensity.current
    val innerBottomThresholdPx = with(innerDensity) { 48.dp.toPx() }
    val innerConnection = remember(innerDensity) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (programmaticScroll?.value != true && source == NestedScrollSource.UserInput) {
                    if (available.y > 0f) innerAuto = false
                    // Near-bottom re-arm, same as the assistant window (1.6.121).
                    else if (available.y < 0f && innerScroll.maxValue - innerScroll.value <= innerBottomThresholdPx) innerAuto = true
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(item.key) {
        while (true) {
            withFrameNanos { }
            // Caught up but still live: keep waiting for the next batch (1.6.109 froze here).
            if (shown == textNow) { if (!liveNow) break else continue }
            if (!textNow.startsWith(shown)) {
                shown = textNow
                continue
            }
            val gap = textNow.length - shown.length
            val step = (gap / 6).coerceIn(3, 40)
            shown = textNow.substring(0, (shown.length + step).coerceAtMost(textNow.length))
        }
    }
    val turn by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    // Opening a block pauses the follow pin (the caller clears follow on expand): while Kyle reads a
    // thinking block the stream must not yank the list to the latest thought under his finger.
    Column(Modifier.fillMaxWidth().onSizeChanged { size ->
        // First measure of a live block mid-chat: same fold problem as the assistant
        // branch; pin to the true list bottom when following (1.6.117).
        if (lastHeight == 0 && live && pinOnReveal()) {
            scope.launch {
                val last = listState?.layoutInfo?.totalItemsCount?.minus(1) ?: -1
                if (last >= 0) {
                    programmaticScroll?.value = true
                    try { listState?.scrollToItem(last, Int.MAX_VALUE) } finally { programmaticScroll?.value = false }
                }
            }
        }
        if (lastHeight != 0 && size.height != lastHeight) {
            pendingDelta.value += size.height - lastHeight
        }
        lastHeight = size.height
    }.clickable { expanded = !expanded; onHeightChange(); onExpandedChange(expanded) }.padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
                if (live) Spinner(Gray, 12.dp) else Text("✻", color = Gray, fontSize = 12.sp)
            }
            Text(
                when {
                    live -> "Thinking…"
                    seconds != null -> "Thought for ${seconds}s"
                    else -> "Thought"
                },
                color = Gray, fontSize = 13.sp, fontStyle = FontStyle.Italic,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, if (expanded) "Hide thinking" else "Show thinking",
                tint = Gray, modifier = Modifier.padding(start = 2.dp).size(18.dp).rotate(turn),
            )
        }
        if (expanded) {
            if (windowed) {
                // Fixed height, same reason as the assistant window (1.6.119).
                // Top-anchored, same as the assistant window (1.6.122).
                Box(Modifier.height(windowMax)) {
                    // The maxValue pin above handles first measure and every growth.
                    Column(Modifier.fillMaxWidth().verticalScroll(innerScroll).nestedScroll(innerConnection)) {
                        SelectionContainer {
                            Text(shown, Modifier.padding(start = 18.dp, top = 2.dp), color = Gray, fontSize = 13.sp, fontStyle = FontStyle.Italic, lineHeight = 18.sp)
                        }
                    }
                }
            } else {
                SelectionContainer {
                    Text(shown, Modifier.padding(start = 18.dp, top = 2.dp), color = Gray, fontSize = 13.sp, fontStyle = FontStyle.Italic, lineHeight = 18.sp)
                }
            }
        } else if (shown.isNotBlank()) {
            // Fixed 2-line height (minLines) so streaming never changes this block's height. The
            // spinner and the status line carry the live feel; the preview carries the content.
            Text(
                shown.trimEnd().lines().takeLast(2).joinToString("\n"),
                Modifier.padding(start = 18.dp),
                color = Gray.copy(alpha = 0.8f), fontSize = 13.sp, fontStyle = FontStyle.Italic, lineHeight = 18.sp,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val TOOL_PREVIEW_LINES = 3
private const val TOOL_PREVIEW_CHARS = 500
private const val LIVE_LINES = 8

@Composable
private fun ToolBlock(item: Item.Tool, progress: String?, onHeightChange: () -> Unit = {}) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val running = item.result == null
    val dot = when {
        running && item.preparing -> Gray
        running -> Amber
        item.isError -> Red
        else -> Green
    }
    val lines = item.result?.trimEnd()?.lines().orEmpty()
    val fullText = lines.joinToString("\n")
    // Collapsed by default. Tool results often arrive as ONE long JSON line, so clip
    // by line count AND by character count; tap to expand, tap again to collapse.
    val long = !running && (lines.size > TOOL_PREVIEW_LINES || fullText.length > TOOL_PREVIEW_CHARS)
    Column(Modifier.fillMaxWidth().padding(start = if (item.nested) 18.dp else 0.dp).clickable(enabled = long) { expanded = !expanded; onHeightChange() }) {
        Row {
            Dot(dot, Modifier.padding(top = 6.dp))
            Text(
                buildString {
                    append(toolLabel(item.name))
                    if (item.summary.isNotBlank()) append("(").append(item.summary).append(")")
                },
                color = OffWhite, fontFamily = Mono, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            )
        }
        item.review?.let { ReviewLine(it) }
        Row(Modifier.padding(start = 18.dp)) {
            Text("⎿  ", color = Gray, fontFamily = Mono, fontSize = 12.sp)
            val body = when {
                running && item.preparing && progress.isNullOrBlank() -> "The model is writing this call…"
                running && !progress.isNullOrBlank() -> {
                    val live = cleanTerminal(progress).trimEnd().lines()
                    (if (live.size > LIVE_LINES) listOf("… ${live.size - LIVE_LINES} earlier lines") else emptyList<String>())
                        .plus(live.takeLast(LIVE_LINES)).joinToString("\n")
                }
                running -> "Running… no output yet"
                lines.isEmpty() || lines.all { it.isBlank() } -> if (item.isError) "Failed" else "(no output)"
                expanded || !long -> fullText
                lines.size > TOOL_PREVIEW_LINES -> lines.take(TOOL_PREVIEW_LINES).joinToString("\n") + "\n… +${lines.size - TOOL_PREVIEW_LINES} lines (tap to expand)"
                else -> fullText.take(TOOL_PREVIEW_CHARS) + "\n… (${fullText.length - TOOL_PREVIEW_CHARS} more characters, tap to expand)"
            }
            SelectionContainer {
                Text(
                    body,
                    color = if (item.isError) Red.copy(alpha = 0.9f) else Gray,
                    fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp,
                )
            }
        }
    }
}

private fun askHeading(item: Item.Ask) = item.title.lineSequence().firstOrNull().orEmpty()

private fun askDetail(item: Item.Ask) =
    (item.title.lines().drop(1) + listOfNotNull(item.message.ifBlank { null })).joinToString("\n").trim()

// In the transcript a question is one line; the buttons live in the docked ApprovalPanel. Like ToolBlock and
// ThinkingBlock, a tap opens the whole card (full heading, command and reason) and another tap folds it back.
@Composable
private fun AskSummary(item: Item.Ask, answerable: Boolean, sentAnswer: String?) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    val answer = item.answer ?: sentAnswer
    val heading = askHeading(item)
    val detail = askDetail(item)
    val pending = answer == null && answerable
    val declined = answer != null && (answer.startsWith("No") || answer == "Cancelled" || answer.startsWith("Deny") || answer.startsWith("Block"))
    val summary = detail.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.endsWith(":") } ?: heading
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(
                when { pending -> "●"; answer == null -> "–"; declined -> "✗"; else -> "✓" },
                color = when { pending -> if (heading.startsWith("⚠")) Red else Amber; answer == null -> Gray; declined -> Red; else -> Green },
                fontSize = 13.sp, modifier = Modifier.width(18.dp),
            )
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = if (pending) Amber else OffWhite)) {
                        append(
                            when {
                                pending -> "${heading.removePrefix("⚠ ")} · answer below"
                                answer == null -> "Expired"
                                item.answer == null -> "Sending: $answer"
                                declined -> "Declined"
                                else -> answer
                            },
                        )
                    }
                    if (!expanded) withStyle(SpanStyle(color = Gray)) { append("  ·  $summary") }
                },
                fontSize = 12.sp, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, if (expanded) "Hide details" else "Show details",
                tint = Gray, modifier = Modifier.padding(start = 2.dp).size(16.dp).rotate(turn),
            )
        }
        if (expanded) {
            SelectionContainer {
                Text(
                    listOf(heading, detail).filter { it.isNotBlank() }.joinToString("\n\n"),
                    Modifier.padding(start = 18.dp, top = 4.dp).fillMaxWidth().background(Surface, RoundedCornerShape(6.dp)).padding(8.dp),
                    color = OffWhite, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp,
                )
            }
        }
    }
}

// Docked above the input so scrolling the chat can't land on a button. Buttons stay inactive until
// the panel has been visible for a moment and nothing is scrolling.
@Composable
private fun ApprovalPanel(
    item: Item.Ask,
    onReply: (label: String, value: String?, confirmed: Boolean?, cancelled: Boolean) -> Unit,
) {
    val heading = askHeading(item)
    val detail = askDetail(item)
    val danger = heading.startsWith("⚠")
    val accent = if (danger) Red else Amber
    val detailScroll = rememberScrollState()
    var armed by remember(item.key) { mutableStateOf(false) }
    // Arm once, a moment after the panel appears, so a tap meant for the chat just above can't land on a
    // button by accident. Scrolling must not re-disarm it: while the chat is still updating the list keeps
    // nudging, and buttons that stay greyed out look broken.
    LaunchedEffect(item.key) {
        armed = false
        delay(250) // brief: an ask can be answered on the PC within a second of appearing
        armed = true
    }
    var text by rememberSaveable(item.key + "text") { mutableStateOf(item.placeholder) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Surface)
            .border(BorderStroke(if (danger) 2.dp else 1.dp, accent), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(heading, color = accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (detail.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth().heightIn(max = 150.dp).background(Black, RoundedCornerShape(6.dp))
                    .verticalScroll(detailScroll).padding(8.dp),
            ) {
                Text(detail, color = OffWhite, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
        val buttonColors = ButtonDefaults.outlinedButtonColors(disabledContentColor = Gray.copy(alpha = 0.5f))
        when (item.method) {
            "select" -> item.options.forEachIndexed { i, option ->
                val negative = option.equals("No", true) || option.startsWith("No,") || option.equals("Deny", true) || option.equals("Block", true)
                OutlinedButton(
                    onClick = { onReply(option, option, null, false) },
                    enabled = armed,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                    colors = buttonColors,
                    border = BorderStroke(1.dp, if (negative || !armed) SurfaceHigh else accent.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("${i + 1}. $option", color = if (!armed) Gray.copy(alpha = 0.5f) else if (negative) Gray else OffWhite, modifier = Modifier.fillMaxWidth(), fontSize = 13.sp)
                }
            }
            "confirm" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onReply("Yes", null, true, false) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))) {
                    Text("Yes")
                }
                OutlinedButton(onClick = { onReply("No", null, false, false) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f)) { Text("No") }
            }
            else -> {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                    maxLines = if (item.method == "editor") 8 else 3,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = SurfaceHigh),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onReply(text, text, null, false) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))) {
                        Text("Send")
                    }
                    OutlinedButton(onClick = { onReply("Cancelled", null, null, true) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f)) { Text("Cancel") }
                }
            }
        }
    }
}

private const val WARNING_PREVIEW_LINES = 2

@Composable
private fun WarningBlock(item: Item.Output) {
    val lines = item.text.lines()
    val long = lines.size > WARNING_PREVIEW_LINES
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(Surface.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .clickable(enabled = long) { expanded = !expanded },
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(Amber.copy(alpha = 0.6f), RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)))
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                if (long) "stderr · ${lines.size} lines · ${if (expanded) "tap to collapse" else "tap to expand"}" else "stderr",
                color = Amber.copy(alpha = 0.8f), fontSize = 10.sp,
            )
            Text(
                if (expanded || !long) item.text else lines.take(WARNING_PREVIEW_LINES).joinToString("\n") + " …",
                fontFamily = Mono, fontSize = 11.sp, lineHeight = 14.sp, color = Gray,
            )
        }
    }
}

@Composable
private fun Dot(color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Box(modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
    }
}


@Composable
fun Spinner(color: androidx.compose.ui.graphics.Color, size: Dp = 14.dp) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "angle")
    val pulse by transition.animateFloat(0.55f, 1f, infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        rotate(angle) {
            for (i in 0 until 6) {
                val a = Math.PI * i / 3
                val len = r * (if (i % 2 == 0) pulse else 1.55f - pulse)
                drawLine(
                    color, center,
                    center + Offset((cos(a) * len).toFloat(), (sin(a) * len).toFloat()),
                    strokeWidth = r * 0.32f, cap = StrokeCap.Round,
                )
            }
        }
    }
}

private fun formatElapsed(secs: Long) = if (secs < 60) "${secs}s" else "${secs / 60}m ${(secs % 60).toString().padStart(2, '0')}s"

private fun formatTokens(chars: Long): String {
    val t = chars / 4
    return if (t >= 1000) "~%.1fk tokens".format(t / 1000.0) else "~$t tokens"
}

@Composable
private fun WorkingLine(waiting: Boolean, waitingOnCard: Boolean, live: Activity?, fallback: String?, turnStartLocal: Long, clockOffset: Long, apiHarness: Boolean = false, modifier: Modifier = Modifier) {
    if (waiting) {
        Text(
            if (waitingOnCard) "● Waiting for your approval below" else "● Waiting for your input",
            color = Amber, fontSize = 13.sp, modifier = modifier.padding(vertical = 4.dp),
        )
        return
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val label = live?.label?.ifBlank { null } ?: fallback ?: "Working"
    val since = if (live != null && live.since > 0) live.since + clockOffset else turnStartLocal
    val secs = if (since > 0) ((now - since) / 1000).coerceAtLeast(0) else -1
    val details = listOfNotNull(
        live?.chars?.takeIf { it > 0 }?.let(::formatTokens),
        secs.takeIf { it >= 0 }?.let(::formatElapsed),
    ).joinToString(" · ")
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) { Spinner(Red, 13.dp) }
            Text(
                buildAnnotatedString {
                    // Steady alpha: the old 0.55 to 1 shimmer made the label ghost in and out
                    // against the black background while generating.
                    withStyle(SpanStyle(color = Red, fontWeight = FontWeight.Medium)) { append("$label…") }
                    if (details.isNotEmpty()) withStyle(SpanStyle(color = Gray)) { append("  ($details)") }
                },
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (live?.phase == "waiting" && secs >= 20) {
            Text(
                // A cloud API harness (vibe) has no LM Studio window to check; it is usually Claude deciding how to answer.
                if (apiHarness) "Nothing from Claude yet. It may be thinking before it answers; its reasoning shows here only when the API streams it."
                else "Nothing from the model yet. LM Studio may be loading the model or reading a long prompt; check its window for progress.",
                color = Gray, fontSize = 11.sp, modifier = Modifier.padding(start = 18.dp, top = 2.dp),
            )
        }
    }
}

/** A long-pressed media in the chat: the cache file it was loaded from, or the raw bytes when there
 *  is no file on disk (data: images), plus the filename the save menu proposes. */
private data class MediaSave(val file: java.io.File?, val bytes: ByteArray?, val name: String)

/** The file to write for a [MediaSave]: its cache file, or the raw bytes parked in the app cache. */
private suspend fun resolveMediaSaveFile(context: Context, save: MediaSave): java.io.File = withContext(Dispatchers.IO) {
    save.file ?: java.io.File(context.cacheDir, "save-${System.currentTimeMillis()}-${save.name}").also { it.writeBytes(save.bytes ?: ByteArray(0)) }
}

/** Writes a [MediaSave] to a location the system picker returned. */
private suspend fun writeMediaSave(context: Context, save: MediaSave, uri: Uri) = withContext(Dispatchers.IO) {
    val input = save.file?.inputStream() ?: save.bytes?.inputStream() ?: throw java.io.IOException("nothing to save")
    input.use { i ->
        context.contentResolver.openOutputStream(uri)?.use { i.copyTo(it, 256 * 1024) }
            ?: throw java.io.IOException("could not open the chosen location")
    }
}

/** The long-press menu on a chat media: straight to the Downloads folder, or the system's
 *  pick-a-location dialog (any folder the Files app can reach, name changeable there). A compact
 *  custom dialog — the M3 AlertDialog's roomy 24dp padding was too bulky for a three-item menu. */
@Composable
private fun MediaSaveDialog(save: MediaSave, onDownloads: () -> Unit, onPickLocation: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(color = SurfaceHigh, shape = RoundedCornerShape(14.dp), shadowElevation = 10.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(save.name, color = OffWhite, fontSize = 13.sp, maxLines = 2)
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = onDownloads, modifier = Modifier.fillMaxWidth().height(36.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text("Save to Downloads", fontSize = 14.sp) }
                TextButton(
                    onClick = onPickLocation, modifier = Modifier.fillMaxWidth().height(36.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text("Pick where to save", fontSize = 14.sp) }
                Spacer(Modifier.height(2.dp))
                TextButton(
                    onClick = onDismiss, modifier = Modifier.fillMaxWidth().height(36.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text("Cancel", color = Gray, fontSize = 14.sp) }
            }
        }
    }
}
