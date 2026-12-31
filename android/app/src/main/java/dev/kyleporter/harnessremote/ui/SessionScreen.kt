package dev.kyleporter.harnessremote.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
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
import androidx.compose.runtime.MutableState
import kotlinx.coroutines.flow.MutableStateFlow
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import android.view.ViewTreeObserver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import dev.kyleporter.harnessremote.net.BuiltinCommand
import dev.kyleporter.harnessremote.net.EditedFile
import dev.kyleporter.harnessremote.net.EditedHunk
import dev.kyleporter.harnessremote.net.EditedLine
import dev.kyleporter.harnessremote.net.SkillInfo
import dev.kyleporter.harnessremote.net.Outgoing
import dev.kyleporter.harnessremote.net.baseName
import dev.kyleporter.harnessremote.net.contextUsageShort
import dev.kyleporter.harnessremote.net.isForkableReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal sealed interface Item {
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
        /** Send id of a message sent from this phone (empty for PC-typed/steered entries);
         *  ties the confirmed bubble to the unsent bubble it replaces, for the send animation. */
        val cid: String = "",
    ) : Item
    /** A side chat branched off this chat: tappable card, like the desktop's Side Chat entry. */
    data class EditedFiles(override val key: String, val files: List<EditedFile>, val summary: Boolean = false) : Item
    data class SideChat(override val key: String, val sideChatId: String, val title: String) : Item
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
        val argsJson: String = "", // tool args as JSON, for the shell Request tab
        val suppressed: Boolean = false, // an Edited files card replaces this tool block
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
        /** Per-option free-form hint (empty = that option answers immediately), for select asks. */
        val optionFreeForm: List<String> = emptyList(),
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

// On resume after the reveal was frozen (scrolled up reading, 1.6.136) a backlog larger than
// this snaps in whole instead of trickling for seconds; smaller gaps reveal normally.
private const val REVEAL_SNAP_CHARS = 240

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
    // Index in `out` of the tool item most recently finished by a toolres. The bridge emits an
    // `edited` event immediately after its toolres, so this identifies the edit to suppress even
    // when parallel tool calls were created in one batch and their updates land in place.
    var lastToolres: Int? = null
    // Index in `out` of this turn's single Edited files card. Every `edited` event in a
    // turn merges into it (like Bionic's one aggregated card), regardless of interleaved
    // assistant text or tool blocks; a user message starts a new turn.
    var turnCardIdx: Int? = null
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
            "user" -> { flush(); turnCardIdx = null; out += Item.User("u${e.seq}", e.text, e.steer, e.queued, e.thumbs, e.interrupt, e.files, e.fileSizes, e.photos, e.seq, e.entryId, e.ts, e.cid) }
            "tool" -> {
                flush()
                val i = tools[e.toolId]
                val t = i?.let { out[it] as? Item.Tool }
                if (i != null && t != null) {
                    out[i] = t.copy(summary = e.text.ifBlank { t.summary }, argsJson = e.args.ifBlank { t.argsJson }, preparing = e.preparing)
                } else {
                    tools[e.toolId] = out.size
                    out += Item.Tool("t${e.seq}", e.toolId, e.parent.isNotEmpty(), e.tool, e.text, null, false, 0, e.args)
                }
            }
            "toolres" -> {
                flush()
                val i = tools[e.toolId]
                val t = i?.let { out[it] as? Item.Tool }
                if (i != null && t != null) {
                    out[i] = t.copy(result = e.text, isError = e.isError, durationMs = e.durationMs)
                    lastToolres = i
                } else {
                    tools[e.toolId] = out.size
                    out += Item.Tool("t${e.seq}", e.toolId, e.parent.isNotEmpty(), e.tool, "", e.text, e.isError, e.durationMs)
                    lastToolres = out.lastIndex
                }
            }
            "edited" -> {
                flush()
                if (e.editedFiles.isNotEmpty()) {
                    // The Edited files card replaces the edit tool block: suppress the tool that
                    // just finished (the one whose toolres arrived last), not whatever happens to
                    // be the last item — parallel calls update in place, so the last item is
                    // often a different tool and a last-item scan silently suppresses nothing.
                    val li = lastToolres
                    if (li != null && li in out.indices) {
                        val it = out[li]
                        if (it is Item.Tool && toolKey(it.name) in EDIT_TOOL_KEYS && !it.suppressed) out[li] = it.copy(suppressed = true)
                    }
                    lastToolres = null
                    // All edits in this turn share one card (one expandable row per file),
                    // however much assistant text or tool output sits between them.
                    val cardIdx = turnCardIdx?.takeIf { it in out.indices && out[it] is Item.EditedFiles }
                    if (cardIdx != null) {
                        val card = out[cardIdx] as Item.EditedFiles
                        out[cardIdx] = card.copy(files = mergeEditedFiles(card.files, e.editedFiles))
                    } else {
                        out += Item.EditedFiles("ef${e.seq}", e.editedFiles)
                        turnCardIdx = out.lastIndex
                    }
                }
            }
            "turnsummary" -> {
                // Bridge-computed start-of-turn -> end-of-turn diff per file (agent_settled).
                // The turn already has one aggregated Edited files card from its per-edit
                // `edited` events; the summary supersedes that card in place (same key, so
                // open rows stay open) instead of stacking a second Edited files card. Only
                // files the summary does not cover (whole-file replace_file adds, failed
                // reconstructions) are kept from the per-edit card.
                flush()
                if (e.editedFiles.isNotEmpty()) {
                    val cardIdx = turnCardIdx?.takeIf { it in out.indices && out[it] is Item.EditedFiles }
                    if (cardIdx != null) {
                        val card = out[cardIdx] as Item.EditedFiles
                        val covered = e.editedFiles.map { it.path }.toSet()
                        out[cardIdx] = card.copy(files = e.editedFiles + card.files.filter { it.path !in covered }, summary = true)
                    } else {
                        out += Item.EditedFiles("ts${e.seq}", e.editedFiles, summary = true)
                    }
                }
                // The agent settled: edits after this belong to a new turn, never to this card.
                turnCardIdx = null
            }
            "ask" -> {
                flush()
                asks[e.askId] = out.size
                out += Item.Ask("a${e.seq}", e.askId, e.method, e.text, e.message, e.options, e.placeholder, null, e.optionFreeForm)
            }
            "sidechat" -> {
                flush()
                val card = Item.SideChat("sc${e.seq}", e.sideChat, e.text)
                // Events arrive in seq order, but a driver restart re-emits every forkPoint in the
                // history (the sweep): such a card's ts is old, and appending it would park it at the
                // bottom. Place it under the turn it branched from instead: after the last user or
                // assistant item at or before the card's time, then past that turn's trailing
                // tool/thinking rows. Only while no tool or ask is mid-resolution: inserting in the
                // middle would invalidate the indices those maps point at.
                if (e.ts > 0 && tools.isEmpty() && asks.isEmpty()) {
                    var at = -1
                    for (i in out.size - 1 downTo 0) {
                        val its = when (val it = out[i]) { is Item.User -> it.ts; is Item.Assistant -> it.ts; else -> 0L }
                        if (its > 0 && its <= e.ts) { at = i + 1; break }
                    }
                    if (at > 0) {
                        while (at < out.size && (out[at] is Item.Tool || out[at] is Item.Thinking || out[at] is Item.SideChat)) at++
                        out.add(at, card)
                        // Inserting mid-list shifts every stored index at or after `at`.
                        turnCardIdx?.let { if (at <= it) turnCardIdx = it + 1 }
                    } else out += card
                } else out += card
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
        // Full prefix equality, not just the last prefix element: a subscribe merge can change
        // an earlier element in place (server copy wins for a duplicate seq), and the single
        // check would then fold only the tail into a stale prefix. n is capped at 4000, so the
        // compare is cheaper than the rebuild it guards.
        if (p != null && b != null && b.interactive == interactive && events.size >= size &&
            (size == 0 || events.subList(0, size) == p)) {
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
internal fun buildItems(events: List<BridgeEvent>, interactive: Boolean): List<Item> {
    val b = ItemBuilder(interactive)
    b.runFrom(events, 0)
    return b.out + b.partialItems()
}

private val thinkOpen = Regex("<(think|thinking|reasoning)>", RegexOption.IGNORE_CASE)
private val thinkClose = Regex("</(think|thinking|reasoning)>", RegexOption.IGNORE_CASE)

// Models whose server does not separate reasoning send it inline as <think>…</think>. Often the chat
// template already opened the tag, so only </think> shows up and everything before it is reasoning.
// Assistant and thinking parts number independently and the tag-free case is the assistant's
// part 0 ("$key.a0"): when the closing tag finally arrives mid-stream, the assistant item keeps
// its key, so its composable state (the revealed text) is not thrown away and re-revealed from
// empty. With one shared counter the first part was "$key" before the tag and "$key.a1"
// after it, which re-keyed the reply and made it re-type itself (1.6.134 fix).
internal fun splitThinkTags(key: String, text: String, ts: Long): List<Item> {
    val firstOpen = thinkOpen.find(text)
    val firstClose = thinkClose.find(text)
    if (firstOpen == null && firstClose == null) return listOf(Item.Assistant("$key.a0", text, ts))
    val out = ArrayList<Item>()
    var rest = text
    var na = 0
    var nk = 0
    if (firstClose != null && (firstOpen == null || firstClose.range.first < firstOpen.range.first)) {
        rest.substring(0, firstClose.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Thinking("$key.k${nk++}", it, ts, null, done = true) }
        rest = rest.substring(firstClose.range.last + 1)
    }
    while (rest.isNotEmpty()) {
        val open = thinkOpen.find(rest)
        if (open == null) {
            rest.trim().takeIf { it.isNotEmpty() }?.let { out += Item.Assistant("$key.a${na++}", it, ts) }
            break
        }
        rest.substring(0, open.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Assistant("$key.a${na++}", it, ts) }
        rest = rest.substring(open.range.last + 1)
        val close = thinkClose.find(rest)
        if (close == null) {
            out += Item.Thinking("$key.k${nk++}", rest.trim(), ts, null, done = false)
            break
        }
        rest.substring(0, close.range.first).trim().takeIf { it.isNotEmpty() }?.let { out += Item.Thinking("$key.k${nk++}", it, ts, null, done = true) }
        rest = rest.substring(close.range.last + 1)
    }
    return out
}

// Fancy human labels for tool rows (Kyle: never show the native function name). Past tense for
// finished calls, present-tense noun phrase for the "Running …" status pill. Unknown names are
// humanized (snake_case -> Title Case) so a new harness tool still reads cleanly.
internal fun toolKey(name: String) = name.lowercase().replace('-', '_').replace(' ', '_')
internal fun toolHumanized(name: String) =
    toolKey(name).split('_').filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }.ifBlank { "Tool" }
internal fun toolFancyLabel(name: String): String = when (toolKey(name)) {
    "run_shell", "shell_command", "bash", "run_bash", "shell" -> "Ran Shell Command"
    "run_python", "python" -> "Ran Python"
    "read_file_lines", "read_file_chars", "read_file", "read", "cat" -> "Read a File"
    "edit_file_tool", "replace_file", "edit", "multiedit", "multi_edit" -> "Edited a File"
    "write_file", "write" -> "Wrote a File"
    "search_file_line", "find_files", "grep", "glob", "search", "find" -> "Searched"
    "list_dir", "ls", "list" -> "Listed a Folder"
    "copy" -> "Copied a File"
    "delete", "rm", "remove" -> "Deleted a File"
    "move" -> "Moved a File"
    "create_folder", "mkdir" -> "Created a Folder"
    "call_mcp_tool" -> "Called an MCP Tool"
    "get_mcp_info", "get_mcp_tools_info" -> "Looked Up an MCP Tool"
    "bionic_tool" -> "Used a Bionic Tool"
    "attach_file" -> "Attached a File"
    "open_url_in_app_browser", "web_fetch", "webfetch" -> "Opened a Page"
    "open_file_in_side_editor" -> "Opened a File"
    "spawn_subagent", "task" -> "Started a Subagent"
    "get_scratchpad_folder" -> "Got a Scratchpad Folder"
    "request_readonly_access", "request_read_write_access" -> "Asked for File Access"
    "get_current_datetime", "datetime" -> "Checked the Time"
    "http_request" -> "Made an HTTP Request"
    "web_search", "websearch" -> "Searched the Web"
    "todowrite", "todo_write" -> "Updated the Plan"
    "skill" -> "Used a Skill"
    "notebookedit", "notebook_edit" -> "Edited a Notebook"
    "view_images", "viewimages", "view_image" -> "Viewed Images"
    "tool" -> "Ran a Tool"
    else -> toolHumanized(name)
}
internal fun toolRunningLabel(name: String): String = when (toolKey(name)) {
    "run_shell", "shell_command", "bash", "run_bash", "shell" -> "Shell Command"
    "run_python", "python" -> "Python"
    "read_file_lines", "read_file_chars", "read_file", "read", "cat" -> "Reading a File"
    "edit_file_tool", "replace_file", "edit", "multiedit", "multi_edit" -> "Editing a File"
    "write_file", "write" -> "Writing a File"
    "search_file_line", "find_files", "grep", "glob", "search", "find" -> "Searching"
    "list_dir", "ls", "list" -> "Listing a Folder"
    "copy" -> "Copying a File"
    "delete", "rm", "remove" -> "Deleting a File"
    "move" -> "Moving a File"
    "create_folder", "mkdir" -> "Creating a Folder"
    "call_mcp_tool" -> "MCP Tool"
    "get_mcp_info", "get_mcp_tools_info" -> "MCP Lookup"
    "bionic_tool" -> "Bionic Tool"
    "attach_file" -> "Attaching a File"
    "open_url_in_app_browser", "web_fetch", "webfetch" -> "Opening a Page"
    "open_file_in_side_editor" -> "Opening a File"
    "spawn_subagent", "task" -> "Subagent"
    "get_scratchpad_folder" -> "Scratchpad"
    "request_readonly_access", "request_read_write_access" -> "File Access"
    "get_current_datetime", "datetime" -> "Time"
    "http_request" -> "HTTP Request"
    "web_search", "websearch" -> "Web Search"
    "todowrite", "todo_write" -> "Plan"
    "skill" -> "Skill"
    "notebookedit", "notebook_edit" -> "Notebook"
    "view_images", "viewimages", "view_image" -> "Viewed Image"
    "tool" -> "Tool"
    else -> toolHumanized(name)
}
// view_images results are lifted as Viewed Image chips; the tool row itself is noise. Hidden
// only when it succeeded — a failed view still shows (as "Viewed Images") so the error isn't lost.
internal fun isHiddenViewImages(item: Item.Tool): Boolean =
    !item.isError && toolKey(item.name) in setOf("view_images", "viewimages", "view_image")

private val EDIT_TOOL_KEYS = setOf("edit_file_tool", "replace_file")

/** Merge a fresh Edited files batch into an existing card (same path: sum counts, append hunks). */
internal fun mergeEditedFiles(base: List<EditedFile>, more: List<EditedFile>): List<EditedFile> {
    val out = base.toMutableList()
    for (f in more) {
        val i = out.indexOfFirst { it.path == f.path }
        if (i >= 0) out[i] = out[i].copy(additions = out[i].additions + f.additions, deletions = out[i].deletions + f.deletions, hunks = out[i].hunks + f.hunks)
        else out += f
    }
    return out
}

// Switching computers (local <-> Tailscale) must not paint from the previous connection's
// transcript: the seeds are keyed by session id only, so a seed written on one entry would show
// on the other until (and unless) a subscribe lands. The new connection replays full history
// on subscribe, so dropping the seeds is free and guarantees the chat paints from the bridge.
internal fun clearTranscriptSeeds(context: Context) {
    runCatchingCancellable { java.io.File(context.filesDir, "transcripts").listFiles { f -> f.name.endsWith(".json") }?.forEach { it.delete() } }
}

// Cold-open disk seed (1.6.64): the first chat Kyle opens after a process restart has no events
// in memory yet, so the last parsed item list of every chat is written to filesDir as compact
// JSON and painted on the first frame; the live events replace it the moment they land. Only
// ever a seed: the file holds the newest items (see TranscriptCache.dumpSeed) and thumbs are
// not stored (the photo re-fetch runs off the events). It is never painted over events this
// process already holds: those are always newer than a seed a running chat leaves behind.
private fun transcriptFile(context: Context, id: String): java.io.File {
    val safe = id.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
    return java.io.File(context.filesDir, "transcripts/$safe.json")
}

/** The chat screen shows its loading indicator until the first history build (or an empty
 *  subscribe) finished and the cold-open seed check resolved. Live content always wins. */
internal fun chatStillLoading(shownCount: Int, historySettled: Boolean, seedChecked: Boolean): Boolean =
    shownCount == 0 && !(historySettled && seedChecked)

@Composable
private fun ChatLoadingOverlay(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(120)),
        modifier = modifier,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(modifier = Modifier.size(26.dp), color = Red, strokeWidth = 2.5.dp)
            Spacer(Modifier.height(10.dp))
            Text("Loading chat…", color = Gray, fontSize = 13.sp)
        }
    }
}

private fun loadTranscriptSync(file: java.io.File): List<Item>? = runCatchingCancellable {
    if (!file.exists()) return null
    val raw = file.readText()
    if (raw.isEmpty()) return null
    TranscriptCache.parse(raw)
}.getOrNull()

// One writer thread for all seed files. A streaming turn rebuilds 10+ times a second and every
// build submits the same chat; concurrent writeText calls on the shared .tmp could truncate each
// other, and an older snapshot could win the rename. Submissions coalesce per file (the newest
// snapshot replaces any pending one) and the worker keeps draining while newer ones arrive.
private object TranscriptSaver {
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Pair<java.io.File, List<Item>>>()
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "transcript-seed").apply { isDaemon = true }
    }

    fun submit(file: java.io.File, items: List<Item>) {
        val key = file.path
        // Non-null means a worker run is queued or draining for this key; it will pick up this
        // snapshot on its next pass. Null queues a run.
        if (pending.put(key, file to items) != null) return
        worker.execute {
            while (true) {
                val next = pending.remove(key) ?: break
                runCatchingCancellable { writeSeed(next.first, next.second) }
            }
        }
    }

    private fun writeSeed(file: java.io.File, items: List<Item>) {
        val json = TranscriptCache.dumpSeed(items) ?: return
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
internal object TranscriptCache {
    // A seed is only the instant first frame at the bottom of a chat, so the file keeps the NEWEST
    // items inside this budget instead of the whole list. The old dump skipped any save over 4 MB
    // (or 8000 items), which froze the seed at the last snapshot under the cap once a long chat
    // crossed it: every later open first painted that old bottom and then jumped to the live one
    // (Kyle's 2026-12-30 recording, frames 2 / 91 / 177 / 352). Trimming keeps the file small
    // enough to parse on the main thread at a cold open and always current.
    const val SEED_MAX_CHARS = 1_200_000
    const val SEED_MAX_ITEMS = 400

    /** JSON array of the newest items that fit the budgets (oldest first). Always keeps the newest item. */
    fun dumpSeed(items: List<Item>, maxChars: Int = SEED_MAX_CHARS, maxItems: Int = SEED_MAX_ITEMS): String? {
        if (items.isEmpty()) return null
        val picked = ArrayList<String>()
        var chars = 2
        for (i in items.indices.reversed()) {
            val s = itemJson(items[i]).toString()
            if (picked.isNotEmpty() && chars + s.length + 1 > maxChars) break
            picked.add(s)
            chars += s.length + 1
            if (picked.size >= maxItems) break
        }
        picked.reverse()
        return picked.joinToString(separator = ",", prefix = "[", postfix = "]")
    }

    private fun itemJson(it: Item): JSONObject {
        val o = JSONObject()
        when (it) {
            is Item.User -> {
                o.put("c", "u"); o.put("key", it.key); o.put("text", it.text)
                o.put("steer", it.steer); o.put("queued", it.queued); o.put("intr", it.interrupt)
                o.put("files", JSONArray(it.files)); o.put("sizes", JSONArray(it.fileSizes.map { v -> v as Any }))
                o.put("photos", JSONArray(it.photos))
                o.put("seq", it.seq); o.put("entry", it.entryId); o.put("ts", it.ts)
                if (it.cid.isNotEmpty()) o.put("cid", it.cid)
            }
            is Item.Assistant -> { o.put("c", "a"); o.put("key", it.key); o.put("text", it.text); o.put("ts", it.ts) }
            is Item.Thinking -> {
                o.put("c", "k"); o.put("key", it.key); o.put("text", it.text)
                o.put("st", it.startTs); o.put("en", it.endTs ?: JSONObject.NULL); o.put("done", it.done)
            }
            is Item.Tool -> {
                o.put("c", "t"); o.put("key", it.key); o.put("tid", it.toolId); o.put("nest", it.nested)
                o.put("name", it.name); o.put("sum", it.summary); o.put("res", it.result ?: JSONObject.NULL)
                o.put("err", it.isError); o.put("dur", it.durationMs); o.put("prep", it.preparing); o.put("args", it.argsJson); o.put("sup", it.suppressed)
                it.review?.let { r ->
                    o.put("rev", JSONObject().put("rkey", r.key).put("verdict", r.verdict).put("text", r.text))
                }
            }
            is Item.Ask -> {
                o.put("c", "q"); o.put("key", it.key); o.put("aid", it.askId); o.put("method", it.method)
                o.put("title", it.title); o.put("msg", it.message); o.put("opts", JSONArray(it.options))
                o.put("ph", it.placeholder); o.put("ans", it.answer ?: JSONObject.NULL)
                if (it.optionFreeForm.isNotEmpty()) o.put("ff", JSONArray(it.optionFreeForm))
            }
            is Item.SideChat -> { o.put("c", "s"); o.put("key", it.key); o.put("id", it.sideChatId); o.put("text", it.title) }
            is Item.EditedFiles -> {
                o.put("c", "ef"); o.put("key", it.key); o.put("summary", it.summary)
                val fa = JSONArray()
                for (f in it.files) {
                    val fo = JSONObject().put("path", f.path).put("add", f.additions).put("del", f.deletions)
                    val ha = JSONArray()
                    for (h in f.hunks) {
                        val la = JSONArray()
                        for (l in h.lines) la.put(JSONObject().put("t", l.type).put("text", l.text).apply { if (l.hl.isNotEmpty()) put("hl", JSONArray(l.hl.map { JSONArray().put(it.first).put(it.second) })) })
                        ha.put(JSONObject().put("os", h.oldStart).put("ns", h.newStart).put("tr", h.truncated).put("lines", la))
                    }
                    fo.put("hunks", ha); fa.put(fo)
                }
                o.put("files", fa)
            }
            is Item.Review -> { o.put("c", "r"); o.put("key", it.key); o.put("verdict", it.verdict); o.put("text", it.text) }
            is Item.Note -> { o.put("c", "n"); o.put("key", it.key); o.put("text", it.text); o.put("bad", it.bad) }
            is Item.Output -> { o.put("c", "o"); o.put("key", it.key); o.put("text", it.text); o.put("err", it.err) }
        }
        return o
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
                    entryId = o.optString("entry"), ts = o.optLong("ts"), cid = o.optString("cid"),
                )
                "a" -> Item.Assistant(key, text, o.optLong("ts"))
                "k" -> Item.Thinking(key, text, o.optLong("st"), if (o.isNull("en")) null else o.optLong("en"), o.optBoolean("done"))
                "t" -> Item.Tool(
                    key = key, toolId = o.optString("tid"), nested = o.optBoolean("nest"), name = o.optString("name"),
                    summary = o.optString("sum"), result = if (o.isNull("res")) null else o.optString("res"),
                    isError = o.optBoolean("err"), durationMs = o.optLong("dur"), argsJson = o.optString("args"), suppressed = o.optBoolean("sup"), preparing = o.optBoolean("prep"),
                    review = o.optJSONObject("rev")?.let { r -> Item.Review(r.optString("rkey"), r.optString("verdict"), r.optString("text")) },
                )
                "q" -> Item.Ask(
                    key = key, askId = o.optString("aid"), method = o.optString("method"), title = o.optString("title"),
                    message = o.optString("msg"), options = stringList(o, "opts"), placeholder = o.optString("ph"),
                    answer = if (o.isNull("ans")) null else o.optString("ans"), optionFreeForm = stringList(o, "ff"),
                )
                "s" -> Item.SideChat(key, o.optString("id"), text)
                "ef" -> Item.EditedFiles(key, (0 until (o.optJSONArray("files")?.length() ?: 0)).map { fi ->
                    val fo = o.optJSONArray("files").getJSONObject(fi)
                    EditedFile(
                        path = fo.optString("path"), additions = fo.optInt("add"), deletions = fo.optInt("del"),
                        hunks = (0 until (fo.optJSONArray("hunks")?.length() ?: 0)).map { hi ->
                            val ho = fo.optJSONArray("hunks").getJSONObject(hi)
                            EditedHunk(
                                oldStart = ho.optInt("os"), newStart = ho.optInt("ns"), truncated = ho.optBoolean("tr"),
                                lines = (0 until (ho.optJSONArray("lines")?.length() ?: 0)).map { li ->
                                    val lo = ho.optJSONArray("lines").getJSONObject(li)
                                    EditedLine(lo.optString("t"), lo.optString("text"), lo.optJSONArray("hl")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { p -> p.optInt(0) to p.optInt(1) } } } ?: emptyList())
                                },
                            )
                        },
                    )
                }, o.optBoolean("summary"))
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
    val outboxErrors by client.outboxErrors.collectAsState()
    val uploadProgress by client.uploadProgress.collectAsState()
    val bionicCatalog by hub.bionicCatalog.collectAsState()
    val sent = remember { mutableStateMapOf<String, String>() }
    // Messages sent from this phone whose confirmed bubble has not settled yet (cid -> true).
    // The cid is registered BEFORE the send goes out (sendFresh), so the confirmed bubble's very
    // first frame already reads it and starts in the pending (unsent) look; the bubble removes it
    // when its settle animation ends, so scrolling away and back never replays the animation.
    val freshSends = remember(id) { mutableStateMapOf<String, Boolean>() }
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
    // Every history build runs off the main thread (below): the bridge caps history at 4000
    // events, which is still hundreds of ms of JSON/folding work on a phone and used to block
    // the open frame entirely. The LaunchedEffect rebuild takes a per-chat lock: a cancelled
    // effect can still be inside the non-suspending build on a pool thread when the next batch
    // launches its own, and two concurrent folds of one ItemsCache would double items.
    val itemsCache = remember(id) { ItemsCache() }
    val buildLock = remember(id) { Mutex() }
    val diskFile = remember(id) { transcriptFile(context, id) }
    // Disk seed: only for a chat whose events this process does not hold yet (cold open after
    // a process restart). It was last written while the chat was on screen, so it can lag by
    // minutes for a chat that kept running; the moment events exist (in memory from an earlier
    // visit, or the subscribe batch) the build below replaces it.
    // Never paint the seed over events we already hold: doing so was the old-message flash on
    // every re-open of a running chat (Kyle's 22:37 recording: seed bottom for one frame, live
    // bottom the next). Reading/parsing the seed also runs off Main so a cold open paints
    // immediately instead of blocking on up to 1.2 MB of JSON.
    var shown by remember(id) { mutableStateOf<List<Item>>(emptyList()) }
    val shownNow by rememberUpdatedState(shown)
    var seedChecked by remember(id) { mutableStateOf(false) }
    // True once the first history build (or an empty subscribe) has finished. Keeps the
    // loading indicator up through subscribe + build and lets a genuinely empty chat settle.
    var historySettled by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (events.isEmpty()) {
            val seed = withContext(Dispatchers.IO) { loadTranscriptSync(diskFile) }
            if (seed != null && shown.isEmpty() && client.events(id).value.isEmpty()) shown = seed
        }
        seedChecked = true
    }
    // Save the newest items when leaving the chat so the next cold open can seed from disk.
    DisposableEffect(id) {
        onDispose {
            ReadAloud.stop()
            val snapshot = shownNow
            if (snapshot.isNotEmpty()) TranscriptSaver.submit(diskFile, snapshot)
        }
    }
    LaunchedEffect(events, interactive, id) {
        if (events.isEmpty()) return@LaunchedEffect
        // Fast path: a single appended user event (a send) folds synchronously on the main
        // thread, so the confirmed bubble lands in the same frame turn as the outbox entry
        // dropping. The async build below used to lag that removal by a Dispatchers.Default
        // round-trip, leaving 2 frames with NO bubble (content jumps up, then back down) —
        // the send flicker in Kyle's recording. One event's incremental build is microseconds.
        if (buildLock.tryLock()) {
            val prevEvents = itemsCache.prev
            if (prevEvents != null && events.size == prevEvents.size + 1 &&
                events.subList(0, prevEvents.size) == prevEvents && events.last().kind == "user"
            ) {
                val full = itemsCache.build(events, interactive)
                buildLock.unlock()
                if (full.isNotEmpty()) {
                    shown = full
                    TranscriptSaver.submit(diskFile, full)
                }
                historySettled = true
                return@LaunchedEffect
            }
            buildLock.unlock()
        }
        val full = buildLock.withLock { withContext(Dispatchers.Default) { itemsCache.build(events, interactive) } }
        if (full.isNotEmpty()) {
            shown = full
            // Keep the disk seed at the newest build (not only on settle/dispose): a cold open
            // then paints the latest items at the bottom instead of a stale screen.
            TranscriptSaver.submit(diskFile, full)
        }
        historySettled = true
    }
    // Refresh the disk seed when a turn settles, not only on dispose: a cold open then seeds at
    // the newest message instead of wherever the last dispose left off (1.6.99).
    LaunchedEffect(session?.busy, id) {
        if (session?.busy != true) {
            val snap = shownNow
            if (snap.isNotEmpty()) TranscriptSaver.submit(diskFile, snap)
        }
    }
    val items = shown
    val loadingHistory = chatStillLoading(shown.size, historySettled, seedChecked)
    // Never flash a spinner for a fast open; if loading outlasts a couple of frames, fade it in.
    var showLoading by remember(id) { mutableStateOf(false) }
    LaunchedEffect(loadingHistory) {
        if (loadingHistory) {
            delay(120)
            showLoading = true
        } else {
            showLoading = false
        }
    }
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
    // Reversed chat list (1.6.134): the LazyColumn below runs reverseLayout, so list index 0 is
    // the BOTTOM (the status-line slot) and position (0, 0) IS the latest message. The state
    // starts there, so the very first layout lands on the latest message with no jump, and
    // because the list's start anchor is the bottom edge, the streaming reply and every new
    // item grow UPWARD by construction: no scroll request per frame, no one-frame dip on wraps.
    // The old forward list had to pin on every reveal write, and the pre-write pin was only
    // consumed by the NEXT layout pass, so each line wrap drew one unpinned frame (proven from
    // Kyle's 120 fps recording, 1.6.133).
    val listState = remember(id) {
        androidx.compose.foundation.lazy.LazyListState(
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
                        runCatchingCancellable {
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
    var showSlashHelp by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) } // the rename dialog, opened by tapping the title
    var forkTarget by remember { mutableStateOf<Item.Assistant?>(null) } // the fork icon opens this dialog first; the fork runs only on confirm
    var revertTarget by remember { mutableStateOf<Item.User?>(null) } // the undo arrow opens this dialog first; the rewind runs only on confirm
    val snackbar = remember { SnackbarHostState() }
    // The chat's real approval method + effort. Bionic reports them through a driver probe (a node
    // one-shot, seconds), so the dialog seeds from the last probe's cache and refreshes behind it;
    // the pre-warm below usually has the probe done before Kyle ever taps the settings row.
    var bionicApprovalNow by remember(id) { mutableStateOf(client.cachedChatStatus(id)?.optString("shellMode").orEmpty()) }
    var bionicEffortNow by remember(id) { mutableStateOf(client.cachedChatStatus(id)?.optString("effort").orEmpty()) }
    var bionicModelNow by remember(id) { mutableStateOf(client.cachedChatStatus(id)?.optString("model").orEmpty()) }
    fun applyChatStatus(o: org.json.JSONObject) {
        bionicApprovalNow = o.optString("shellMode")
        bionicEffortNow = o.optString("effort")
        bionicModelNow = o.optString("model")
    }
    LaunchedEffect(showSettings, id) {
        if (showSettings && harness?.id == "bionic") {
            client.cachedChatStatus(id)?.let { applyChatStatus(it) }
            runCatchingCancellable { client.bionicChatStatus(id) }.onSuccess { applyChatStatus(it) }
        }
    }
    // Pre-warm: opening a Bionic chat fires the status probe right away, so the header fills in the
    // real model/effort on a cold open (a restored session may carry neither) and the first settings
    // tap finds the cache filled instead of waiting on the one-shot.
    LaunchedEffect(id, harness?.id) {
        if (harness?.id == "bionic") runCatchingCancellable { client.bionicChatStatus(id) }.onSuccess { applyChatStatus(it) }
    }
    // A cold open of an existing chat: its bridge session can come back without model/effort (older
    // saved session), so the catalog row for this Bionic chat is the last fallback after the summary
    // and the probe. Keeps the header from ever sitting on just "Bionic" with no effort.
    val catalogChat = remember(bionicCatalog, session?.bionicProject, session?.bionicSession) {
        val p = session?.bionicProject.orEmpty()
        val chatId = session?.bionicSession.orEmpty()
        if (p.isBlank() || chatId.isBlank()) null else bionicCatalog?.sessionsByProject?.get(p)?.firstOrNull { it.id == chatId }
    }
    val shownModel = session?.model?.ifBlank { null } ?: bionicModelNow.ifBlank { null } ?: catalogChat?.model?.ifBlank { null }
    val shownEffort = session?.thinking?.ifBlank { null } ?: bionicEffortNow.ifBlank { null } ?: catalogChat?.effort?.ifBlank { null }
    // Live token usage: Bionic's own context estimate for this chat plus the model's context window.
    // Seeded from the last read so a reopen paints the numbers at once; refreshed on open and whenever
    // a turn starts or ends (state/turns change).
    var contextUsage by remember(id) { mutableStateOf(client.cachedContextUsage(id)) }
    LaunchedEffect(id, harness?.id, session?.state, session?.turns) {
        if (harness?.id != "bionic") return@LaunchedEffect
        runCatchingCancellable { client.bionicContextUsage(id) }.onSuccess { contextUsage = it }
    }
    // Replies that have a fork point in Bionic. The fork icon shows only on these, so an interrupted or
    // still-running reply never offers a fork that cannot work. Refreshed with the usage probe (open +
    // each turn start/end); seeded from the last read so a reopen paints the icons at once.
    var forkablePrefixes by remember(id) { mutableStateOf(client.cachedForkable(id)) }
    LaunchedEffect(id, harness?.id, session?.state, session?.turns) {
        if (harness?.id != "bionic") return@LaunchedEffect
        runCatchingCancellable { client.bionicForkable(id) }.onSuccess { forkablePrefixes = it }
    }
    val forkableSet = remember(forkablePrefixes) { forkablePrefixes?.toSet().orEmpty() }
    // Bionic skills on the computer, for the composer's / autocomplete and red highlight. Skills
    // change only when files change, so one fetch per chat open is enough.
    var skills by remember(id) { mutableStateOf<List<SkillInfo>>(emptyList()) }
    var builtins by remember(id) { mutableStateOf<List<BuiltinCommand>>(emptyList()) }
    LaunchedEffect(id, harness?.id, session?.bionicSession) {
        if (harness?.id == "bionic") {
            // Bionic lists its own skills for this chat; project + session let the bridge return
            // exactly that list, each skill with the SKILL.md path sent as a resource part.
            val s = sessions.find { it.id == id } ?: sessions.find { id in it.aliases } ?: session
            val project = s?.bionicProject.orEmpty()
            val chat = s?.bionicSession.orEmpty()
            runCatchingCancellable { skills = client.skills(project, chat) }
            runCatchingCancellable { builtins = client.bionicBuiltins(project, chat) }
        }
    }
    // An error shows as a snackbar until dismissed or replaced; the next action clears it (act sets error = null).
    LaunchedEffect(error) {
        val e = error ?: return@LaunchedEffect
        snackbar.showSnackbar(e, withDismissAction = true, duration = SnackbarDuration.Long)
        if (error == e) error = null
    }
    // Read-aloud failures (engine failed to initialize / refused to speak) used to be silent.
    val readAloudError by ReadAloud.error.collectAsState()
    LaunchedEffect(readAloudError) {
        val e = readAloudError ?: return@LaunchedEffect
        snackbar.showSnackbar(e, withDismissAction = true, duration = SnackbarDuration.Long)
        ReadAloud.error.value = null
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
                runCatchingCancellable { loadPhoto(context, uri) }.onSuccess { photos += it }.onFailure { error = "Could not read a photo: ${it.message}" }
            }
        }
    }
    // Files of any type, each up to the smaller of the phone's and the bridge's per-file cap. Files over 1 MiB
    // stream to the bridge in chunks when the message goes out (see loadFile and net/FileUpload.kt).
    val files = pending.files
    val fileLimit = hello?.fileMaxBytes?.takeIf { it > 0 }?.let { minOf(it, PHONE_MAX_FILE_BYTES) } ?: PHONE_MAX_FILE_BYTES
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifeScope.launch {
            runCatchingCancellable { loadFile(context, uri, fileLimit) }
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
        var waitMs = 1000L
        var reported = false
        while (true) {
            try {
                client.subscribe(id)
                if (client.events(id).value.isEmpty()) historySettled = true
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.message == "No such session") { hub.route.value = Route.Sessions; break }
                // Show the failure once and back off (1 s, 2 s, 4 s ... 15 s) instead of hammering the
                // bridge every second and re-raising the same snackbar ten times in a row.
                if (!reported) { error = e.message ?: "Could not open the chat"; reported = true }
                delay(waitMs)
                waitMs = (waitMs * 2).coerceAtMost(15_000)
                if (conn != ConnState.Connected) break
            }
        }
    }
    LaunchedEffect(id, input) {
        delay(300)
        hub.saveDraft(id, input)
    }
    // Show one refused outbox message at a time for this chat; each is removed once shown, so two
    // failures in a row are both delivered instead of the second hiding the first.
    LaunchedEffect(outboxErrors) {
        val mine = outboxErrors.firstOrNull { it.first == id } ?: return@LaunchedEffect
        error = mine.second
        client.outboxErrors.value = outboxErrors - mine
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
    // Bottom of the REVERSED list (see the LazyColumn below): index 0 is the status-line slot
    // at the list's start (the bottom edge), so scrollToItem(0, 0) IS the true bottom. Exact
    // and height-estimate free, unlike the old scrollToItem(last, Int.MAX_VALUE) pin loops.
    val scrollToBottom: suspend () -> Unit = {
        programmaticScroll.value = true
        try { listState.scrollToItem(0, 0) } finally { programmaticScroll.value = false }
    }
    val followConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!programmaticScroll.value && source == NestedScrollSource.UserInput) {
                    // available.y is the raw finger delta: > 0 is a downward drag, which in the
                    // reversed list pulls older messages into view (and still scrolls down/into
                    // history in the forward lists used by the other screens); < 0 drags toward
                    // the newest end.
                    // Only a drag that can actually scroll into history clears following: in a
                    // chat shorter than the screen nothing moves, and clearing follow there
                    // stranded the jump button (canScrollBackward stays false, so the re-arm
                    // flow never re-fires) and would freeze the live reveal (1.6.136). In the
                    // reversed list canScrollForward means "more history above" (higher index).
                    if (available.y > 0f) { if (listState.canScrollForward) follow = false }
                    // Near-bottom re-arm (1.6.121): dragging toward the bottom while the bottom
                    // slot (index 0) is still on screen re-arms following; the follow-keyed pin
                    // below settles the last lines.
                    else if (available.y < 0f) {
                        val info = listState.layoutInfo
                        if (info.visibleItemsInfo.any { it.index == 0 }) follow = true
                    }
                }
                return Offset.Zero
            }
        }
    }
    // Reversed list: at the bottom canScrollBackward is false (index 0 is the list's start).
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollBackward }.collect { if (!it) follow = true }
    }
    // Open on the latest message. The reversed state is born at (0, 0) = the bottom, so the
    // first layout already shows the latest message; this exact pin also covers a state that
    // was created while the list was briefly empty.
    LaunchedEffect(id, items) {
        if (initialJump || items.isEmpty()) return@LaunchedEffect
        initialJump = true
        follow = true
        scrollToBottom()
    }
    // While following, the reversed list stays on its start anchor (index 0, the bottom slot) by
    // itself: new items and the growing reply are laid out ABOVE it with no scroll request, so
    // there is no pin left to run one layout late (that lag was the dip in Kyle's 1.6.133
    // recording: every line wrap drew one unpinned frame). This pin only catches the cases where
    // the anchor is not the bottom: following re-armed mid-history (jump button, dragging back
    // near the bottom), or content landing after a suppressPin pause (block expand/collapse).
    // It is a no-op when already at (0, 0).
    LaunchedEffect(items, follow, unsent) {
        if (!follow || items.isEmpty() || System.currentTimeMillis() < suppressPin.value) return@LaunchedEffect
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) scrollToBottom()
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            error = null
            try {
                block()
            } catch (e: CancellationException) {
                // The composable left composition (or the screen recomposed away): cancellation is not an
                // error. Catching it here turned "the coroutine scope left the composition" into a snackbar.
                throw e
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    // One send path for the composer (Send, the mid-task ⚡ send, and a bare harness slash
    // command). The cid is minted and registered as fresh BEFORE the request goes out, so the
    // confirmed user bubble can start its very first frame in the pending look and settle into
    // the sent look (the pending -> sent animation); on failure the cid is dropped and any
    // onFail restore runs. The unsent bubble is drawn the moment the outbox entry lands.
    fun sendFresh(
        text: String,
        sending: List<Photo> = emptyList(),
        sendingFiles: List<FileAttachment> = emptyList(),
        interrupt: Boolean = false,
        onFail: () -> Unit = {},
    ) {
        val paths = if (harness?.id == "bionic") skillPathsIn(text, skills) else emptyList()
        val cid = java.util.UUID.randomUUID().toString()
        freshSends[cid] = true
        act {
            try {
                client.send(id, text, sending, interrupt = interrupt, files = sendingFiles, skills = paths, cid = cid)
            } catch (e: CancellationException) {
                freshSends.remove(cid)
                throw e
            } catch (e: Exception) {
                freshSends.remove(cid)
                onFail()
                throw e
            }
        }
    }

    // Tapping a slash command. App commands run at once through the bridge calls that already
    // exist. Harness commands with no argument go out immediately, so they show in the chat as
    // a sent message and the run starts; ones that take an argument expand into the composer
    // (in place of the /token, mid-message included) and wait for the argument. Either way only
    // the /token is touched: text already typed before it stays.
    val onSlashPick: (SlashCommand, Int) -> Unit = { cmd, tokenStart ->
        val prefix = input.substring(0, tokenStart)
        // Bionic built-ins submit as module slash commands, not chat text (a plain "/compact"
        // message makes the model improvise instead of compacting).
        if (cmd.resolvedSlashCommandId.isNotBlank()) {
            // Only the /token is consumed; text typed before it stays in the composer.
            setInput(prefix)
            act { client.bionicSlashCommand(id, cmd.resolvedSlashCommandId, cmd.name) }
        } else if (cmd.insert.isNotBlank()) {
            setInput(prefix + cmd.insert, cursorToEnd = true)
            composerFocus.requestFocus()
        } else if (cmd.action == null) {
            if (cmd.takesArgs) {
                setInput(prefix + cmd.insertText(), cursorToEnd = true)
                composerFocus.requestFocus()
            } else {
                val text = prefix + cmd.insertText()
                setInput("")
                // Like the Send button: while busy (and not interactive) interrupt the current run
                // so the message goes now instead of queueing.
                sendFresh(text, interrupt = session?.busy == true && !interactive)
            }
        } else {
        setInput(prefix)
        when (cmd.action) {
            SlashAction.STOP -> if (session?.busy == true) act { client.stop(id) } else scope.launch { snackbar.showSnackbar("Nothing is running") }
            SlashAction.NEW -> hub.route.value = Route.NewSession
            SlashAction.MODEL, SlashAction.EFFORT -> showSettings = true
            SlashAction.FORK -> {
                val s = sessions.find { it.id == id }
                val project = s?.bionicProject.orEmpty()
                val chat = s?.bionicSession.orEmpty()
                if (project.isBlank() || chat.isBlank()) error = "This chat is not attached to Bionic yet"
                else act { hub.route.value = Route.Session(client.bionicForkChat(project, chat, "", "").id) }
            }
            SlashAction.SIDE -> act { hub.openChildSession(id, client.bionicSideChat(id).id) }
            SlashAction.RENAME -> renaming = true
            SlashAction.DELETE -> confirmDelete = true
            SlashAction.HELP -> showSlashHelp = true
            SlashAction.STATUS -> scope.launch {
                snackbar.showSnackbar(
                    listOfNotNull(session?.model?.ifBlank { null }, session?.thinking?.ifBlank { null }?.let { "effort $it" }, "state ${session?.state ?: "idle"}").joinToString(" · ").ifBlank { "No session info yet" }
                )
            }
            SlashAction.CLEAR -> { /* draft already cleared above */ }
            SlashAction.ARCHIVE -> {
                val s = sessions.find { it.id == id }
                val project = s?.bionicProject.orEmpty()
                val chat = s?.bionicSession.orEmpty()
                act {
                    client.bionicArchive(id)
                    hub.dropArchivedChatFromCatalog(project, chat)
                    hub.route.value = Route.Sessions
                }
            }
        }
        }
    }

    // The undo arrow on a user bubble: its text goes back to the composer and the chat reverts to just before
    // it. The bridge truncates its transcript and tells the phone (the list filters down and rebuilds);
    // the driver rolls Bionic's own copy back in parallel, queued ahead of any resend that follows.
    fun revertUserMessage(user: Item.User) {
        setInput(user.text, cursorToEnd = true)
        // No follow = true here: forcing it yanked the view to the bottom (a wall of the
        // last reply) before the truncation landed, then jumped again as it shrank.
        // Stay where the user was; if they were already following, the batch pin tracks.
        scope.launch {
            delay(60)
            runCatchingCancellable { composerFocus.requestFocus() }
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
                runCatchingCancellable { client.downloadFile(path, dest) }.onSuccess { zoomVideo = it }.onFailure { error = it.message }
            }
            return
        }
        // Anything else (an APK, a picture, a PDF…) downloads to the app cache and opens with its app:
        // an APK goes straight to the installer, no save to Downloads first.
        scope.launch {
            val name = baseName(path)
            val dest = java.io.File(context.cacheDir, "links/${name.hashCode()}-$name")
            runCatchingCancellable { client.downloadFile(path, dest) }.onSuccess { f ->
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
        is Item.Tool -> if (last.result == null) "Running ${toolRunningLabel(last.name)}" else null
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
                    IconButton(onClick = { hub.goBackFromSession() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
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
                                val info = listOfNotNull(
                                    shownModel ?: harness?.name,
                                    shownEffort?.let { "effort $it" },
                                    if (session?.review == true) "reviewer" else null,
                                ).joinToString(" · ") + if (harness?.models != null || harness?.id == "bionic") "  ▾" else ""
                                val usage = contextUsage
                                Text(
                                    // Token usage first so it is never the part that gets ellipsized; amber
                                    // from 75% of the window and red from 90%, full breakdown in the settings dialog.
                                    if (usage != null && usage.used > 0) buildAnnotatedString {
                                        val frac = usage.fraction
                                        val uColor = when { frac >= 0.9f -> Red; frac >= 0.75f -> Amber; else -> Gray }
                                        withStyle(SpanStyle(color = uColor)) { append(contextUsageShort(usage)) }
                                        append(" · $info")
                                    } else AnnotatedString(info),
                                    color = Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable(enabled = harness?.models != null || harness?.effort == true || harness?.id == "bionic") { showSettings = true },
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
            Box(Modifier.weight(1f).fillMaxWidth()) {
            // REVERSED (1.6.134): index 0 is the BOTTOM of the chat and higher indices stack
            // upward. The list's start anchor is the bottom edge, so while the view sits at
            // (0, 0) the streaming reply and every new item grow UPWARD with no scroll request
            // and no pin: a line wrap can no longer draw one unpinned frame (the dip in Kyle's
            // 1.6.133 recording came from the pre-write pin only being consumed by the NEXT
            // layout pass). While the user has scrolled up, the anchor is a history item, so
            // growth below the viewport does not move the view either.
            LazyColumn(
                Modifier.fillMaxSize().nestedScroll(followConnection),
                state = listState,
                reverseLayout = true,
                // contentPadding is still screen-relative: with reverseLayout the 8 dp top
                // padding lands at the top of the oldest history (afterContentPadding) and
                // the bottom edge stays flush, as before.
                contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 12.dp),
                // Alignment.Bottom only matters while the chat is shorter than the viewport:
                // in a reversed list that is what keeps a short chat on the bottom edge (above
                // the composer) instead of the top. Without it the first reply that grows past
                // the viewport height would switch from top-aligned to bottom-anchored in one
                // frame and the whole chat would jump down the screen.
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
            ) {
                // Index 0 = the status-line slot at the bottom. ALWAYS present, even when idle
                // (zero height): because index 0's key never changes, the scroll anchor stays
                // on this slot, so the Writing line appearing or disappearing, a new bubble, or
                // a flush extending the reply can never re-map the position by key off the
                // bottom. It scrolls with the chat (Kyle's spec): scrolling up takes it off
                // screen instead of pinning it above the composer. The bottom padding is one
                // line of slack (1.6.99) that keeps the line clear of the composer edge.
                item(key = "working") {
                    if (showWorking) WorkingLine(
                        modifier = Modifier.padding(bottom = streamSlack),
                        waiting = session?.state == "waiting",
                        waitingOnCard = pendingAsk != null,
                        live = liveActivity,
                        fallback = activity,
                        turnStartLocal = (session?.runningSince ?: 0L) + client.clockOffset,
                        clockOffset = client.clockOffset,
                    )
                }
                // Newest first above the status slot: unsent bubbles (newest send nearest the
                // bottom), then the transcript reversed.
                items(unsent.asReversed(), key = { "o" + it.cid }) { msg ->
                    UnsentBubble(msg, connected = conn == ConnState.Connected, upload = uploadProgress[msg.cid]) {
                        client.cancelOutgoing(msg.cid)
                        freshSends.remove(msg.cid)
                        if (input.isBlank()) setInput(msg.text, cursorToEnd = true)
                    }
                }
                items(items.asReversed(), key = { it.key }) { item ->
                    ItemView(
                        listState = listState,
                        item = item,
                        answerable = pendingAsk === item,
                        progress = (item as? Item.Tool)?.let { progress[it.toolId] },
                        thinkingLive = busy && item === items.lastOrNull(),
                        assistantLive = busy && item === items.lastOrNull(),
                        // Scrolled up reading: live blocks freeze so the anchor's growth does
                        // not push the text being read up the screen (1.6.136).
                        following = follow,
                        onHeightChange = { suppressPin.value = System.currentTimeMillis() + 700 },
                        onThinkingExpand = { open -> if (open) { follow = false; suppressPin.value = System.currentTimeMillis() + 800 } },
                        // Tap-to-expand on a thinking/tool/ask/stderr block: the reversed list grows a
                        // taller block UPWARD off the tapped heading. Scroll by the heading's own
                        // displacement so it stays under the finger and the body opens downward
                        // (1.6.137). dispatchRawDelta bypasses nested scroll, so `follow` is cleared
                        // here; reaching the bottom again re-arms it through canScrollBackward.
                        onBlockShift = { delta ->
                            // BlockAnchor dispatches the correction itself (positive =
                            // content down), drained in the pre-draw listener and flushed
                            // with sendApplyNotifications so the re-placement lands before
                            // this frame is drawn (1.6.159).
                            val consumed = listState.dispatchRawDelta(delta)
                            if (consumed != 0f) follow = false
                            consumed
                        },
                        sentAnswer = (item as? Item.Ask)?.let { sent[it.askId] },
                        // A fresh phone send starts its bubble at the pending look and settles
                        // into the sent look; onSendSettled clears the cid once that finishes.
                        freshSend = item is Item.User && item.cid.isNotEmpty() && freshSends.containsKey(item.cid),
                        onSendSettled = { (item as? Item.User)?.let { freshSends.remove(it.cid) } },
                        onPhoto = { items, start -> zoomPhoto = ZoomTarget(items, start) },
                        onLink = { openLink(it) },
                        imageClient = client,
                        imageSessionId = id,
                        imageCacheDir = context.cacheDir,
                        onOpenVideo = { _, file -> zoomVideo = file },
                        onSaveMedia = { f, b, n -> mediaSave = MediaSave(f, b, n) },
                        onRevert = { user -> revertTarget = user },
                        onCopyMessage = { t -> clipboard.setText(AnnotatedString(t)) },
                        forkable = if (item is Item.Assistant) remember(item.text, forkableSet) { isForkableReply(item.text, forkableSet) } else false,
                        onForkReply = { forkTarget = it },
                        onQueueEdit = { u ->
                            setInput(u.text, cursorToEnd = true)
                            act { client.bionicQueueRemove(id, u.seq) }
                        },
                        onQueueForce = { u -> act { client.bionicQueueForce(id, u.seq) } },
                        onOpenSideChat = { hub.openChildSession(id, it) },
                        // Suspend so a Viewed Image chip can keep its spinner up until the viewer
                        // really opens: false (fetch or decode failed) turns the chip into a retry row.
                        onOpenImage = { url, file ->
                            if (file != null && file.extension.equals("gif", ignoreCase = true)) {
                                zoomGif = file // the photo viewer would show a frozen first frame; animate it
                                true
                            } else if (file != null) {
                                val thumb = withContext(Dispatchers.IO) { thumbBase64Of(file) }
                                if (thumb != null) zoomImage = ZoomImage(thumb, file)
                                thumb != null
                            } else if (url.startsWith("data:image/", ignoreCase = true)) {
                                zoomImage = ZoomImage(url.substringAfter(',', ""), null)
                                true
                            } else false
                        },
                    )
                }
            }
            // Heavy chats build off Main so the list is empty for a moment on open; fade in a
            // clear centered indicator only when that takes long enough to notice.
            ChatLoadingOverlay(showLoading, Modifier.align(Alignment.Center))
            // Errors and results float over the bottom of the chat as a Material snackbar, instead of a
            // row that pushes the message box around.
            // While the side panel is open its own host shows them, above its scrim.
            if (!sidePanel) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp))
            if (!follow) {
                SmallFloatingActionButton(
                    // One exact pin: the reversed list's bottom is (0, 0), and the follow-keyed
                    // pin also fires on follow = true; scrollToItem here moves immediately.
                    onClick = { follow = true; scope.launch { if (items.isNotEmpty()) scrollToBottom() } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    containerColor = SurfaceHigh,
                    contentColor = OffWhite,
                ) { Icon(Icons.Filled.KeyboardArrowDown, "Jump to latest") }
            }
            // Slash-command autocomplete floats over the bottom of the message list instead of
            // sitting in the layout flow: in flow it took the weighted Box's height and collapsed
            // the chat (and squeezed the composer to a strip once the keyboard was up).
            val token = slashToken(input, composerSel.selection.end)
            if (token != null) {
                val matches = filterSlashCommands(slashCommandsFor(harness?.id, skills, builtins), token.query)
                if (matches.isNotEmpty()) {
                    SlashCommandMenu(matches, { cmd -> onSlashPick(cmd, token.start) }, Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
                }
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
                ApprovalPanel(ask) { label, value, confirmed, cancelled, freeForm ->
                    sent[ask.askId] = label
                    follow = true
                    act {
                        try { client.answer(id, ask.askId, value, confirmed, cancelled, freeForm) } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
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

            // Recomputed only when the skills / built-ins change: a fresh VisualTransformation
            // on every keystroke recomposition re-ran the highlight pass over the whole draft.
            val composerSlashHighlight = remember(harness?.id, skills, builtins) {
                if (harness?.id == "bionic" && (skills.isNotEmpty() || builtins.isNotEmpty())) {
                    skillVisualTransformation(skills.map { it.name } + builtins.map { it.keyword })
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                }
            }
            // A Bionic built-in typed in full ("/compact") submits as the module slash command
            // on Send, exactly as picking it from the menu does, instead of going out as chat
            // text the model would only improvise on.
            val typedBuiltin: (String) -> BuiltinCommand? = { text ->
                if (harness?.id == "bionic" && photos.isEmpty() && files.isEmpty()) {
                    val typed = text.trim()
                    builtins.firstOrNull { it.resolvedSlashCommandId.isNotBlank() && typed == "/${it.keyword}" }
                } else null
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
                            runCatchingCancellable { pickFile.launch(arrayOf("*/*")) }.onFailure { error = "No app on this phone can pick files" }
                        }
                    },
                    enabled = files.size < MAX_ATTACHED_FILES,
                ) { Icon(AttachFileIcon, "Attach a file", tint = Gray) }
                OutlinedTextField(
                    value = composerSel,
                    onValueChange = { composerSel = it; input = it.text },
                    // A complete /skill-name in the draft highlights red+bold: it is a real
                    // Bionic skill that will load on send, not plain text.
                    visualTransformation = composerSlashHighlight,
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
                            val builtin = typedBuiltin(text)
                            if (builtin != null) {
                                setInput("")
                                follow = true
                                act { client.bionicSlashCommand(id, builtin.resolvedSlashCommandId, builtin.keyword) }
                            } else {
                                val sending = photos.toList()
                                val sendingFiles = files.toList()
                                setInput("")
                                photos.clear()
                                files.clear()
                                // Sending re-arms following: scroll back to the latest message
                                // (replaces the 1.6.125 stay-put behavior). The unsent-keyed pin
                                // re-pins as soon as the outbox entry lands; a second scroll launch
                                // here raced it and double-pinned on send.
                                follow = true
                                sendFresh(text, sending, sendingFiles, interrupt = true) { setInput(text, cursorToEnd = true); photos.addAll(sending); files.addAll(sendingFiles) }
                            }
                        },
                    ) { Text("⚡", fontSize = 20.sp) }
                }
                IconButton(
                    enabled = canSend,
                    onClick = {
                        val text = input
                        val builtin = typedBuiltin(text)
                        if (builtin != null) {
                            setInput("")
                            follow = true
                            act { client.bionicSlashCommand(id, builtin.resolvedSlashCommandId, builtin.keyword) }
                        } else {
                            val sending = photos.toList()
                            val sendingFiles = files.toList()
                            setInput("")
                            photos.clear()
                            files.clear()
                            // Sending re-arms following: scroll back to the latest message. The
                            // unsent-keyed pin re-pins as soon as the outbox entry lands.
                            follow = true
                            sendFresh(text, sending, sendingFiles) { setInput(text, cursorToEnd = true); photos.addAll(sending); files.addAll(sendingFiles) }
                        }
                    },
                ) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = if (canSend) Red else Gray) }
            }
        }
    }

    if (showSlashHelp) {
        SlashHelpDialog(slashCommandsFor(harness?.id, skills, builtins)) { showSlashHelp = false }
    }

    if (showSettings && session != null && harness != null) {
        val isBionic = harness.id == "bionic"
        SessionSettingsDialog(
            client = client,
            harnessModels = harness.models.orEmpty(),
            showEffort = harness.effort && !isBionic,
            currentModel = if (isBionic) shownModel.orEmpty() else session.model,
            currentProvider = session.provider,
            currentEffort = session.thinking,
            busy = busy,
            bionic = isBionic,
            cwd = session.cwd,
            effortLevels = harness.effortLevels,
            bionicEffortLevels = if (isBionic) harness.effortLevels else null,
            // Suspending writes: the dialog shows a failure inside itself (a snackbar would render behind it).
            onBionicDownload = { path ->
                val file = client.downloadFile(path, java.io.File(context.cacheDir, "downloads/${baseName(path)}"))
                shareDownloaded(context, file)
            },
            onDismiss = { showSettings = false },
            onModel = if (isBionic) {
                { model, _ -> client.bionicSetModel(id, model); bionicModelNow = model }
            } else {
                { model, provider -> client.setModel(id, model, provider) }
            },
            onEffort = { level -> client.setEffort(id, level) },
            // Suspending writes: the dialog reverts its highlight and shows the error inside itself on failure.
            onApprovalMode = if (isBionic) { mode ->
                client.bionicSetShellMode(id, mode)
                bionicApprovalNow = mode
            } else null,
            onBionicEffort = if (isBionic) { level ->
                client.bionicSetEffort(id, level)
                bionicEffortNow = level
                hub.rememberEffort(shownModel ?: session?.model.orEmpty(), level)
            } else null,
            bionicApprovalMode = if (isBionic) bionicApprovalNow else "",
            bionicCurrentEffort = if (isBionic) shownEffort.orEmpty() else "",
            contextUsage = if (isBionic) contextUsage else null,
            showReviewer = harness.mode == "rpc" && !isBionic,
            reviewOn = session.review,
            reviewModel = session.reviewModel,
            onReview = { enabled, model, provider -> client.setReview(id, enabled, model, provider) },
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
                val ok = runCatchingCancellable { writeMediaSave(context, save, uri) }.isSuccess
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
            val ok = runCatchingCancellable { saveToDownloads(context, save.name, f, mimeForName(save.name)) }.isSuccess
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
    // Undo-arrow confirmation: the rewind deletes everything after the message, so a stray tap
    // must not fire it. Confirm runs the same revertUserMessage as before.
    revertTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { revertTarget = null },
            containerColor = Surface,
            title = { Text("Resend this message?") },
            text = { Text("The chat rewinds to just before this message and its text goes back into the box to edit and send again. Everything after it is removed.") },
            confirmButton = { TextButton(onClick = { revertTarget = null; revertUserMessage(target) }) { Text("Resend", color = Red) } },
            dismissButton = { TextButton(onClick = { revertTarget = null }) { Text("Cancel") } },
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
    // The yellow status line only appears if the message is still unsent after 2s.
    // Instant sends made it flash for a frame or two, and there's no time to cancel anyway.
    var showStatus by remember(msg.cid) { mutableStateOf(false) }
    LaunchedEffect(msg.cid) { delay(2000); showStatus = true }
    // Send feedback: the pending bubble eases up from the composer (fade + a 10 dp rise) the
    // moment Send is tapped, so the tap answers immediately. The confirmed bubble later takes
    // over from this same dim look (see ItemView's settle animation).
    val appear = remember(msg.cid) { Animatable(0f) }
    LaunchedEffect(msg.cid) { appear.animateTo(1f, tween(150, easing = FastOutSlowInEasing)) }
    Column(
        Modifier.fillMaxWidth().graphicsLayer {
            alpha = appear.value
            translationY = (1f - appear.value) * 10.dp.toPx()
        },
        horizontalAlignment = Alignment.End,
    ) {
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
        AnimatedVisibility(visible = showStatus, enter = fadeIn(tween(200))) {
            Text(
                // Cancel is available the whole time a message is in flight (Kyle, 14:54): the label
                // is tappable in every state and always says so, so "sending…" is not a dead end.
                if (upload != null) "uploading ${(upload * 100).toInt()}% \u00b7 tap to cancel" else if (connected) "sending… \u00b7 tap to cancel" else "not sent yet · goes out when the connection is back · tap to cancel",
                color = Amber, fontSize = 10.sp,
                modifier = Modifier.clickable(onClick = onCancel),
            )
        }
    }
}

/** Read-aloud for assistant messages via the system TTS engine. One shared engine; pressing
 *  play on another message stops the current one. Text is stripped of markdown and split into
 *  utterances under the ~4k char device limit. */
object ReadAloud {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: Pair<String, String>? = null // (key, cleaned text) waiting for init
    private var total = 0
    private var enginePackage: String? = null
    private var appContext: Context? = null // kept so applyVoice can read the saved voice from onInit
    val speaking = MutableStateFlow<String?>(null)
    val engineLabel = MutableStateFlow("") // engine package, or "system default" — shown in the voice picker
    val voicesReady = MutableStateFlow(false)
    /** Set when the TTS engine fails to initialize or to speak; the chat shows it as a snackbar and
     *  clears it. Used to fail silently (the icon just never spoke and nothing said why). */
    val error = MutableStateFlow<String?>(null)

    fun toggle(context: Context, key: String, rawText: String) {
        if (speaking.value == key) { stop(); return }
        val text = cleanForSpeech(rawText)
        if (text.isBlank()) return
        if (tts == null) {
            pending = key to text
            initEngine(context)
            return
        }
        if (!ready) { pending = key to text; return }
        speak(key, text)
    }

    /** Create the engine (Phonon if installed, else the system default) without speaking. */
    fun ensureInit(context: Context) {
        if (tts == null) initEngine(context)
    }

    private fun initEngine(context: Context) {
        val app = context.applicationContext
        appContext = app
        // Prefer Phonon (either build: package or label contains "phonon"); fall back to
        // whatever engine the system picked. The old default-engine run spoke Japanese:
        // no language was ever set, so the device default voice won.
        val engine = phononEngine(app)
        enginePackage = engine
        engineLabel.value = engine ?: "system default"
        tts = if (engine != null) TextToSpeech(app, { status -> onInit(status) }, engine)
              else TextToSpeech(app) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            tts = null; pending = null; ready = false
            error.value = "Read aloud could not start: the text-to-speech engine failed to initialize."
            return
        }
        val engine = tts ?: return
        applyVoice(engine)
        ready = true
        voicesReady.value = true
        pending?.let { (k, t) -> speak(k, t) }
        pending = null
    }

    /** The user's saved voice (long-press the speaker icon) wins. Otherwise keep the engine's
     *  current voice when it is already English — that is the voice Phonon has configured.
     *  setLanguage() would swap it for the engine's built-in en-US default
     *  (setLanguage -> getDefaultVoiceForLocale -> setVoice), which read as a generic voice.
     *  Only force a language when the current voice is not English. */
    private fun applyVoice(engine: TextToSpeech) {
        val saved = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY_VOICE, null)
        val chosen = saved?.let { name -> engine.voices.firstOrNull { it.name == name } }
        if (chosen != null) {
            engine.setVoice(chosen)
        } else {
            val current = runCatchingCancellable { engine.voice }.getOrNull()
            if (current == null || current.locale.language != "en") {
                var r = engine.setLanguage(java.util.Locale.US)
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    r = engine.setLanguage(java.util.Locale.ENGLISH)
                }
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.voices.firstOrNull { it.locale.language == "en" }?.let { engine.setVoice(it) }
                }
            }
        }
        android.util.Log.i("HarnessRemote", "ReadAloud engine=${enginePackage ?: "system default"} voice=${runCatchingCancellable { engine.voice?.name }.getOrNull()} locale=${runCatchingCancellable { engine.voice?.locale }.getOrNull()} saved=$saved")
    }

    fun englishVoices(): List<Voice> =
        runCatchingCancellable { tts?.voices?.filter { it.locale.language == "en" }?.sortedBy { it.name } }.getOrNull().orEmpty()

    /** Pick (or clear, with null) the persisted English voice; applies immediately.
     *  Returns false when the engine refuses the voice (not downloaded / unsupported) so
     *  the picker can say so instead of dismissing and sounding identical. Only a
     *  successful pick is persisted — a failed pick must not poison future inits. */
    fun selectVoice(context: Context, name: String?): Boolean {
        val engine = tts ?: return false
        if (name == null) {
            val r = engine.setLanguage(java.util.Locale.US) // back to the engine's English default
            val ok = r != TextToSpeech.ERROR && r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            android.util.Log.i("HarnessRemote", "ReadAloud pick default setLanguage=$r voice=${runCatchingCancellable { engine.voice?.name }.getOrNull()}")
            if (!ok) return false
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_VOICE).apply()
            return true
        }
        val voice = engine.voices.firstOrNull { it.name == name } ?: run {
            android.util.Log.w("HarnessRemote", "ReadAloud pick: voice not in engine.voices: $name")
            return false
        }
        val r = engine.setVoice(voice)
        val now = runCatchingCancellable { engine.voice?.name }.getOrNull()
        android.util.Log.i("HarnessRemote", "ReadAloud pick $name setVoice=$r now=$now locale=${runCatchingCancellable { engine.voice?.locale }.getOrNull()}")
        // Some engines report SUCCESS but keep the old voice; only a pick that actually
        // changed the active voice counts (this is what made every pick sound identical).
        if (r != TextToSpeech.SUCCESS || now != name) return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_VOICE, name).apply()
        return true
    }

    fun savedVoiceName(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_VOICE, null)

    private const val PREFS = "harness_remote"
    private const val KEY_VOICE = "readAloudVoice"

    private fun phononEngine(context: Context): String? =
        runCatchingCancellable { context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0) }
            .getOrDefault(emptyList())
            .firstOrNull { info ->
                // Per-entry: one bad label lookup must not discard every engine.
                runCatchingCancellable {
                    info.serviceInfo.packageName.contains("phonon", ignoreCase = true) ||
                        info.loadLabel(context.packageManager)?.toString().orEmpty().contains("phonon", ignoreCase = true)
                }.getOrDefault(false)
            }?.serviceInfo?.packageName

    /** Hear a voice without saving it: speaks a sample with it, then restores the previous voice. */
    fun audition(context: Context, name: String) {
        val engine = tts ?: run { ensureInit(context); return }
        val voice = engine.voices.firstOrNull { it.name == name } ?: return
        val previous = runCatchingCancellable { engine.voice?.name }.getOrNull()
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            android.util.Log.w("HarnessRemote", "ReadAloud audition $name: setVoice failed")
            return
        }
        speak("audition", "This is a sample of the voice you picked. Hello, and welcome.") {
            if (previous != null) engine.voices.firstOrNull { it.name == previous }?.let { engine.setVoice(it) }
            else engine.setLanguage(java.util.Locale.US)
        }
    }

    private fun speak(key: String, text: String, onDone: (() -> Unit)? = null) {
        val engine = tts ?: return
        engine.stop()
        val chunks = chunkText(text)
        total = chunks.size
        speaking.value = key
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == "ra-$key-${total - 1}") { speaking.value = null; onDone?.invoke() }
            }
            override fun onError(utteranceId: String?) {
                speaking.value = null
                error.value = "Read aloud failed: the text-to-speech engine could not speak this message."
            }
        })
        var failed = false
        chunks.forEachIndexed { i, chunk ->
            val queued = engine.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "ra-$key-$i")
            if (queued == TextToSpeech.ERROR && !failed) {
                failed = true
                speaking.value = null
                error.value = "Read aloud failed: the text-to-speech engine refused to speak this message."
            }
        }
    }

    fun stop() {
        tts?.stop()
        speaking.value = null
        pending = null
    }

    fun cleanForSpeech(raw: String): String = raw
        .lines().filterNot { it.trimStart().startsWith("![") } // image embeds
        .joinToString("\n")
        .replace(Regex("```[\\s\\S]*?```"), " code block ")
        .replace(Regex("\\[[^\\]]*\\]\\([^)]*\\)"), "") // links
        .replace(Regex("[#>*`~]"), "")
        .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
        .replace(Regex("`([^`]+)`"), "$1")
        .trim()

    fun chunkText(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (part in parts) {
            if (sb.isNotEmpty() && sb.length + part.length + 1 > 3000) { out += sb.toString(); sb.setLength(0) }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(part)
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out.ifEmpty { listOf(text) }
    }
}

@Composable
private fun ItemView(listState: androidx.compose.foundation.lazy.LazyListState? = null, item: Item, answerable: Boolean, progress: String?, thinkingLive: Boolean, assistantLive: Boolean = false, sentAnswer: String?, onPhoto: (items: List<ZoomItem>, start: Int) -> Unit = { _, _ -> }, onLink: ((String) -> Unit)? = null, onHeightChange: () -> Unit = {}, imageClient: BridgeClient? = null, imageSessionId: String = "", imageCacheDir: java.io.File? = null, onOpenImage: suspend (url: String, file: java.io.File?) -> Boolean = { _, _ -> false }, onOpenVideo: (url: String, file: java.io.File) -> Unit = { _, _ -> }, onSaveMedia: (file: java.io.File?, bytes: ByteArray?, name: String) -> Unit = { _, _, _ -> }, onRevert: (Item.User) -> Unit = {}, onCopyMessage: (String) -> Unit = {}, forkable: Boolean = false, onForkReply: (Item.Assistant) -> Unit = {}, onThinkingExpand: (Boolean) -> Unit = {}, onQueueEdit: (Item.User) -> Unit = {}, onQueueForce: (Item.User) -> Unit = {}, onOpenSideChat: (String) -> Unit = {}, following: Boolean = true, onBlockShift: (Float) -> Float = { 0f }, freshSend: Boolean = false, onSendSettled: () -> Unit = {}) {
    when (item) {
        is Item.User -> {
            // Pending -> sent (phone sends): the unsent bubble is drawn dim (red fill at 0.08,
            // label at 0.6 alpha); when the bridge confirms, this bubble replaces it in the same
            // frame. Starting at that exact pending look and easing into the sent look (fill at
            // 0.18, full-strength label, a 3% settle from the bottom-right corner) makes the
            // handoff read as the message locking in instead of a hard swap. `settle` is keyed
            // on the item and freshSend turns false once done, so scrolling away and back never
            // replays it. The scale reads settle.value inside graphicsLayer, so the transform
            // does not recompose the text every frame (only the two colors follow the tween).
            val settle = remember(item.key) { Animatable(if (freshSend) 0f else 1f) }
            LaunchedEffect(item.key) {
                if (freshSend) {
                    try {
                        settle.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
                    } finally {
                        // Also clear when the row scrolls away mid-animation, so returning
                        // to it never replays the pending -> sent settle.
                        onSendSettled()
                    }
                }
            }
            val t = settle.value
            val bubbleBg = if (t >= 1f) Red.copy(alpha = 0.18f) else Red.copy(alpha = 0.08f + 0.10f * t)
            val bubbleFg = if (t >= 1f) OffWhite else OffWhite.copy(alpha = 0.6f + 0.4f * t)
            Column(
                Modifier.fillMaxWidth().graphicsLayer {
                    if (settle.value < 1f) {
                        val s = 0.97f + 0.03f * settle.value
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(1f, 1f)
                    }
                },
                horizontalAlignment = Alignment.End,
            ) {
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
                    Modifier.widthIn(max = 320.dp).background(bubbleBg, RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    color = bubbleFg, fontSize = 15.sp,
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
        }
        is Item.Assistant -> {
            // Hugging height, no window, no inner scroll, no spacer, and NO pin (1.6.134):
            // the chat list is reversed, so this item sits above the bottom anchor and its
            // growth extends upward by construction. While FOLLOWING that is the smooth
            // stream: the reveal loop only paces the text (the first chunk drains from
            // empty instead of snapping in, 1.6.133) and never asks the list to scroll.
            // Step cap 40 (~1 line): the 1.6.131 cap of 28 fell behind the model's output
            // whenever frames dipped under 60 fps and text trickled. Copy and fork use the
            // real text.
            // While the user has scrolled up to read (1.6.136) the reveal FREEZES: in the
            // reversed list every visible item above the bottom anchor is pushed up by any
            // growth of the items below it, so a reply that kept growing under the reader
            // made the text they were reading slide up the screen ("it keeps flowing").
            // With `shown` held, nothing moves until following re-arms; a backlog then
            // snaps in instead of trickling for seconds. rememberSaveable keeps the
            // revealed text when a long scroll-up disposes the item.
            var shown by rememberSaveable(item.key) { mutableStateOf(if (assistantLive) "" else item.text) }
            val liveNow by rememberUpdatedState(assistantLive)
            val textNow by rememberUpdatedState(item.text)
            val followNow by rememberUpdatedState(following)
            LaunchedEffect(item.key, assistantLive) {
                while (true) {
                    withFrameNanos { }
                    if (shown == textNow) { if (!liveNow) break else continue }
                    if (!followNow) continue
                    val gap = textNow.length - shown.length
                    shown = if (gap > REVEAL_SNAP_CHARS || !textNow.startsWith(shown)) textNow
                        else textNow.substring(0, (shown.length + gap / 6).coerceIn(shown.length + 3, shown.length + 40).coerceAtMost(textNow.length))
                }
            }
            // A message of only image embeds (lifted view_images chips) has no leading dot:
            // the eye rows are self-evident, and the dot read as a stray bullet. A same-width
            // spacer keeps the chips aligned with ordinary message text.
            val onlyEmbeds = shown.lines().filter { it.isNotBlank() }.let { it.isNotEmpty() && it.all { l -> l.trimStart().startsWith("![") } }
            Row(Modifier.fillMaxWidth()) {
                if (onlyEmbeds) Box(Modifier.width(18.dp)) else Dot(OffWhite, Modifier.padding(top = 8.dp))
                Column {
                    SelectionContainer { MarkdownText(shown, onLink = onLink, imageClient = imageClient, imageSessionId = imageSessionId, imageCacheDir = imageCacheDir, onOpenImage = onOpenImage, onOpenVideo = onOpenVideo, onSaveMedia = onSaveMedia, live = assistantLive || shown != textNow) }
                    val readCtx = LocalContext.current
                    val isReading by ReadAloud.speaking.collectAsState()
                    var showVoices by remember { mutableStateOf(false) }
                    val voicesReady by ReadAloud.voicesReady.collectAsState()
                    val engineLabel by ReadAloud.engineLabel.collectAsState()
                    val savedVoice = remember(showVoices, voicesReady) { ReadAloud.savedVoiceName(readCtx) }
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        val stamp = fmtTs(item.ts)
                        if (stamp.isNotEmpty()) Text(stamp, color = Gray, fontSize = 10.sp, modifier = Modifier.padding(end = 2.dp))
                        val readingThis = isReading == item.key
                        IconButton(onClick = { onCopyMessage(item.text) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Filled.ContentCopy, "Copy message", tint = Gray, modifier = Modifier.size(15.dp))
                        }
                        // Only replies Bionic actually has a fork point for get the fork icon; an
                        // interrupted or still-running reply stays clean instead of offering a fork
                        // that cannot work.
                        if (forkable) {
                            IconButton(onClick = { onForkReply(item) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Filled.CallSplit, "Fork into a new chat", tint = Gray, modifier = Modifier.size(15.dp))
                            }
                        }
                        // Long-press picks the voice explicitly (setVoice) — the engine's
                        // initial voice and setLanguage() both land on its built-in default,
                        // so only an explicit pick guarantees the installed voice is used.
                        Box(
                            Modifier.size(30.dp).combinedClickable(
                                onClick = { ReadAloud.toggle(readCtx, item.key, item.text) },
                                onLongClick = { ReadAloud.ensureInit(readCtx); showVoices = true },
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.VolumeUp,
                                if (readingThis) "Stop reading" else "Read aloud",
                                tint = if (readingThis) Red else Gray, modifier = Modifier.size(15.dp),
                            )
                        }
                    if (showVoices) {
                        // Custom Dialog + LazyColumn: AlertDialog's text slot does not give
                        // verticalScroll a bounded height, so a 68-voice list looked
                        // unscrollable. LazyColumn with an explicit height always scrolls.
                        var query by remember { mutableStateOf("") }
                        var pickError by remember { mutableStateOf<String?>(null) }
                        val allVoices = ReadAloud.englishVoices()
                        val voices = if (query.isBlank()) allVoices else allVoices.filter {
                            it.name.contains(query, ignoreCase = true) || it.locale.toLanguageTag().contains(query, ignoreCase = true)
                        }
                        Dialog(onDismissRequest = { showVoices = false }) {
                            Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(24.dp), color = Surface) {
                                Column(Modifier.padding(20.dp)) {
                                    Text("Read-aloud voice", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        if (voicesReady) "${engineLabel.ifBlank { "system default" }} · ${allVoices.size} English voice(s)" else "Loading voices…",
                                        color = Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                                    )
                                    OutlinedTextField(
                                        value = query, onValueChange = { query = it },
                                        placeholder = { Text("Filter voices…", fontSize = 14.sp) },
                                        singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                    )
                                    if (pickError != null) Text(pickError!!, color = Red, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                                    Row(
                                        Modifier.fillMaxWidth().clickable {
                                            pickError = if (ReadAloud.selectVoice(readCtx, null)) null else "Engine default is not available on this engine."
                                            if (pickError == null) showVoices = false
                                        }.padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(if (savedVoice == null) "●" else "○", fontSize = 14.sp)
                                        Spacer(Modifier.width(10.dp))
                                        Text("Engine default", fontSize = 15.sp)
                                    }
                                    LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
                                        items(voices) { v ->
                                            Row(
                                                Modifier.fillMaxWidth().clickable {
                                                    pickError = if (ReadAloud.selectVoice(readCtx, v.name)) null else "Engine accepted but did not switch to this voice. Try the ▶ sample to hear what it actually plays."
                                                    if (pickError == null) showVoices = false
                                                }.padding(vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(if (savedVoice == v.name) "●" else "○", fontSize = 14.sp)
                                                Spacer(Modifier.width(10.dp))
                                                // Audition: hear this voice without saving it. Restores the previous voice after.
                                                Text("▶", fontSize = 14.sp, modifier = Modifier.clickable { ReadAloud.audition(readCtx, v.name) }.padding(horizontal = 4.dp, vertical = 2.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(v.name, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                    Text(v.locale.toLanguageTag(), color = Gray, fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                    TextButton(onClick = { showVoices = false }, modifier = Modifier.align(Alignment.End)) { Text("Done") }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
        is Item.EditedFiles -> EditedFilesBlock(item, listState = listState, onHeightChange = onHeightChange, onBlockShift = onBlockShift)
        is Item.Thinking -> ThinkingBlock(item, live = !item.done && thinkingLive, onHeightChange = onHeightChange, onExpandedChange = onThinkingExpand, following = following, onBlockShift = onBlockShift, listState = listState)
        is Item.Tool -> if (!isHiddenViewImages(item) && !item.suppressed) ToolBlock(item, progress, onHeightChange = onHeightChange, following = following, onBlockShift = onBlockShift)
        is Item.Ask -> AskSummary(item, answerable, sentAnswer, onBlockShift = onBlockShift)
        // Compact single-line chip: the old two-line card took ~48dp per side chat and three of
        // them crowded out the transcript. One row: small icon, "Side Chat" tag, title, chevron.
        is Item.SideChat -> Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp)
                .background(Surface, RoundedCornerShape(8.dp))
                .clickable { onOpenSideChat(item.sideChatId) }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.ChatBubble, "Side chat", tint = Gray, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(7.dp))
            Text("Side Chat", color = Gray, fontSize = 11.sp)
            Spacer(Modifier.width(6.dp))
            Text(item.title, color = OffWhite, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Open side chat", tint = Gray, modifier = Modifier.size(16.dp).padding(start = 4.dp))
        }
        is Item.Review -> ReviewLine(item)
        is Item.Output -> {
            // Terminal output streams in place (interactive harnesses): hold its text while
            // the user is scrolled up reading, same as the chat reply (1.6.136).
            val outText = holdWhileReading(item.key, following, item.text)
            if (item.err) WarningBlock(item.copy(text = outText), onBlockShift = onBlockShift) else SelectionContainer {
                Text(
                    outText,
                    Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(8.dp)).padding(10.dp),
                    fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp, color = OffWhite,
                )
            }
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


/** The last live snapshot of a block, held while the user is scrolled up reading (1.6.136):
 *  in the reversed chat list the growth of the bottom-most visible item pushes every item
 *  above it up the screen. While [following] is true the fresh [live] value is shown and
 *  remembered (after apply); while it is false the remembered one is shown, so the block
 *  keeps its height until following re-arms (or the jump button is tapped). */
@Composable
private fun <T> holdWhileReading(key: Any?, following: Boolean, live: T): T {
    val held = remember(key) { mutableStateOf(live) }
    if (following) SideEffect { held.value = live }
    return if (following) live else held.value
}

/** Keeps a tap-to-expand block's heading under the finger (1.6.137, height-delta 1.6.149).
 *
 *  The chat list is reversed (1.6.134): the list's layout anchor is its bottom edge, so a block that
 *  grows taller grows UPWARD: its bottom edge stays put, its top line (the heading that was tapped)
 *  shoots up the screen and the body opens above the finger (Kyle: "it shoots to the top and opens",
 *  for thinking blocks and tool/shell blocks alike). [arm] is called in the tap handler right before
 *  the expanded state flips; while armed, every placement reports the height change (dh) and the
 *  list scrolls by +dh (dispatchRawDelta on a reversed list moves content DOWN for a positive
 *  delta), so the heading lands back under the finger and the body opens downward from it.
 *  Collapse reverses the same way.
 *
 *  Height, not top position: in a reversed list the bottom edge is fixed, so a height change of dh
 *  moves the top by exactly -dh. Tracking positionInRoot().y ping-ponged (1.6.141): the
 *  compensation scroll itself re-fired placed() with a reverse dy, scrolling the block back.
 *  Shifts are accumulated in onGloballyPositioned and drained from a pre-draw listener
 *  (1.6.155): onGloballyPositioned fires at the end of the layout pass that APPLIED the new
 *  height, and the pre-draw callback runs after that, just before the frame is drawn. Draining
 *  from a LaunchedEffect (1.6.149) ran a frame late — one frame of uncompensated growth, the
 *  wobble Kyle saw; draining inside onGloballyPositioned itself (1.6.153) re-entered Compose's
 *  layout while the positioned dispatcher was walking the tree (NPE on a removed child).
 *  Draining in pre-draw is only half of it: the LazyList scroll fast path does not move the
 *  items itself, it invalidates its placement-scope snapshot state and the re-placement is
 *  requested by a snapshot APPLY OBSERVER, which normally fires at the start of the NEXT frame
 *  (global snapshot manager) — measured at 120 Hz: per-frame deviation == that frame's growth.
 *  So drain() also flushes Snapshot.sendApplyNotifications() right after the scroll; the
 *  relayout is then already pending when AndroidComposeView.dispatchDraw() runs
 *  measureAndLayout() later in the SAME traversal, and root.draw() paints the compensated
 *  frame. rememberBlockAnchor keeps a real View layout pass per frame while armed so the new
 *  height is laid out (and placed() sees it) BEFORE pre-draw, not inside dispatchDraw after it.
 *  The 800 ms window (rememberBlockAnchor) covers a toggle that changes nothing, so a later
 *  live growth of the block can never be mistaken for the toggle's own height change.
 *  1.6.220: the correction is the block's own top position against the tap (not a height delta):
 *  collapsing a block that was LazyList's own anchor (an expanded thought taller than the screen)
 *  left LazyList re-anchoring on older rows with a stale offset and the block was never placed again,
 *  so a height-delta correction could not fire at all and the chat stayed shot up the history. */
private class BlockAnchor {
    // Top of the block in root coordinates as of its last placement.
    private var top = Float.NaN
    // Top the block had when it was armed (the tap): every correction pulls the block back to it.
    private var baseTop = 0f
    // Content shift not applied yet (main thread only, not snapshot state): positive moves the content down.
    private var pending = 0f
    // Applies a raw scroll delta; returns how many px the list consumed.
    var onShift: (Float) -> Float = { 0f }
    var armed by mutableStateOf(false)
    var armTick by mutableIntStateOf(0)

    fun arm() {
        pending = 0f
        // A rapid second tap (toggle on-off-on) arrives while the previous correction is still in
        // flight: keep the ORIGINAL baseline then, or the new baseline is a half-corrected position
        // and the correction chases it (the row above the block flashed below it for a frame or two).
        if (!armed || baseTop.isNaN()) baseTop = top
        armed = true
        armTick++
    }

    // Position, not height delta (1.6.220): when the tapped block is itself the list's anchor item (an
    // expanded thought taller than the screen, its bottom edge below the viewport) collapsing it leaves
    // LazyList holding a stale scroll offset bigger than the collapsed height; it re-anchors onto older
    // rows and the block is not even composed any more, so a height-change callback never fired and the
    // chat stayed teleported up the history. Comparing the block's own top with where the finger tapped
    // it corrects whatever the layout did, in one shot, and settles (disarms) as soon as it is back.
    fun placed(y: Float) {
        top = y
        if (!armed || baseTop.isNaN()) return
        val dy = y - baseTop
        if (dy > -0.5f && dy < 0.5f) { pending = 0f; armed = false; return } // back under the finger
        pending = -dy
    }

    /** Applies (and clears) the accumulated height change. Called from the pre-draw listener,
     *  which is outside Compose's positioned-dispatch iteration, so the raw scroll's remeasure
     *  cannot mutate the tree under OnPositionedDispatcher.dispatchHierarchy. */
    fun drain() {
        val d = pending
        if (d != 0f) {
            pending = 0f
            val consumed = onShift(d)
            if (consumed == 0f) { armed = false; return } // the list cannot move that way: stop trying
            // The LazyList scroll fast path only invalidates its placement-scope snapshot
            // state; the relayout that re-places the items is requested by a snapshot
            // apply observer, which normally runs on the NEXT frame (global snapshot
            // manager). Flush the apply notifications here, inside pre-draw, so the
            // relayout is pending when AndroidComposeView.dispatchDraw() calls
            // measureAndLayout() a moment later — the re-placement then happens before
            // root.draw() of THIS frame.
            Snapshot.sendApplyNotifications()
        }
    }
}

@Composable
private fun rememberBlockAnchor(onShift: (Float) -> Float): BlockAnchor {
    val latest = rememberUpdatedState(onShift)
    val anchor = remember { BlockAnchor() }
    SideEffect { anchor.onShift = { delta -> latest.value(delta) } }
    LaunchedEffect(anchor.armTick) {
        if (anchor.armed) {
            delay(800)
            anchor.armed = false
        }
    }
    val view = LocalView.current
    val observer = view.viewTreeObserver
    DisposableEffect(observer) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            anchor.drain()
            true
        }
        observer.addOnPreDrawListener(listener)
        onDispose { observer.removeOnPreDrawListener(listener) }
    }
    // Keep the toggle's frames on a real measure/layout traversal while armed. When Compose only
    // calls View.invalidate(), the grown block is laid out inside AndroidComposeView.dispatchDraw
    // — AFTER the pre-draw drain — so the compensation lands one frame late (measured 1.6.155 at
    // 120 Hz: header offset == that frame's growth, every frame). Asking for a layout pass from
    // the frame clock (runs before the traversal) puts measure/layout (-> positioned -> placed)
    // before pre-draw, so drain() compensates in the same frame the growth is first drawn.
    LaunchedEffect(anchor.armed, anchor.armTick) {
        if (!anchor.armed) return@LaunchedEffect
        while (anchor.armed) {
            withFrameNanos { view.requestLayout() }
        }
    }
    return anchor
}

private fun Modifier.blockAnchor(anchor: BlockAnchor): Modifier =
    onGloballyPositioned { anchor.placed(it.positionInRoot().y) }

@Composable
private fun ThinkingBlock(item: Item.Thinking, live: Boolean, onHeightChange: () -> Unit = {}, onExpandedChange: (Boolean) -> Unit = {}, following: Boolean = true, onBlockShift: (Float) -> Float = { 0f }, listState: LazyListState? = null) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val anchor = rememberBlockAnchor(onBlockShift)
    // The two-line preview stays after the thought finishes (Kyle, 1.6.118: same disappearance
    // complaint as the assistant text). Timing it out shrank the list mid-turn and made the
    // thinking text vanish as the answer came in; a permanent preview costs two fixed lines.
    val seconds = item.endTs?.let { ((it - item.startTs) / 1000).coerceAtLeast(1) }
    // One revealed view for both the expanded body and the collapsed preview. The reveal
    // loop only paces the text (no pin: the reversed list grows upward from the bottom
    // anchor, 1.6.134). The body hugs its content. A live block starts shown EMPTY
    // (1.6.133) so the first chunk reveals instead of snapping in.
    var shown by rememberSaveable(item.key) { mutableStateOf(if (live) "" else item.text) }
    val liveNow by rememberUpdatedState(live)
    val textNow by rememberUpdatedState(item.text)
    val followNow by rememberUpdatedState(following)
    LaunchedEffect(item.key, live) {
        while (true) {
            withFrameNanos { }
            if (shown == textNow) { if (!liveNow) break else continue }
            if (!followNow) continue // frozen while scrolled up to read (1.6.136)
            val gap = textNow.length - shown.length
            shown = if (gap > REVEAL_SNAP_CHARS || !textNow.startsWith(shown)) textNow
                else textNow.substring(0, (shown.length + gap / 6).coerceIn(shown.length + 3, shown.length + 40).coerceAtMost(textNow.length))
        }
    }
    val turn by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    // Opening a block pauses following (the caller clears follow on expand): while Kyle reads a
    // thinking block the stream must not yank the list to the latest thought under his finger.
    // No animateContentSize: its size animation held the old (expanded) height after a collapse, so the
    // list kept the big blank gap under the collapsed block until the next scroll re-measured the row.
    // BlockAnchor now corrects by position: the block's top is pulled back to where the finger tapped it
    // (1.6.220), in the same frame, so the heading stays put and everything below closes up at once.
    Column(Modifier.fillMaxWidth().blockAnchor(anchor).clickable {
        if (expanded && listState != null) {
            // Collapsing the block while it IS the list's anchor item (an expanded thought taller than the
            // screen: its bottom edge below the viewport, so LazyList anchors on it with a scroll offset
            // bigger than the collapsed height) made LazyList re-anchor onto older rows by that offset in
            // one frame and dispose this block, so the anchor correction never ran and the chat shot up the
            // history. Re-anchor on the block's bottom edge first: the collapse then lands it at the
            // viewport bottom and BlockAnchor scrolls it back under the finger in the same frame.
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.key }
            if (info != null && info.index == listState.firstVisibleItemIndex && listState.firstVisibleItemScrollOffset > 0) {
                listState.requestScrollToItem(info.index, 0)
            }
        }
        anchor.arm(); expanded = !expanded; onHeightChange(); onExpandedChange(expanded)
    }.padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
                if (live) Spinner(Gray, 12.dp) else Text("\u273b", color = Gray, fontSize = 12.sp)
            }
            Text(
                when {
                    live -> "Thinking\u2026"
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
            SelectionContainer {
                Text(shown, Modifier.padding(start = 18.dp, top = 2.dp), color = Gray, fontSize = 13.sp, fontStyle = FontStyle.Italic, lineHeight = 18.sp)
            }
        } else if (shown.isNotBlank()) {
            // The START of the thought, capped at two lines. No minLines: a one-line thought
            // must take exactly the same height collapsed as expanded (forcing two lines
            // left a blank line under short thoughts, Kyle 2026-12-28). It used to be the
            // last two hard lines (takeLast(2)) of the raw text: a thought written as one
            // long paragraph then showed its tail, cut mid-sentence ("the middle half of
            // the thought", Kyle, 2026-12-28).
            Text(
                shown.trimStart(),
                Modifier.padding(start = 18.dp, top = 2.dp),
                color = Gray.copy(alpha = 0.8f), fontSize = 13.sp, fontStyle = FontStyle.Italic, lineHeight = 18.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val TOOL_PREVIEW_LINES = 3
private const val TOOL_PREVIEW_CHARS = 500
private const val LIVE_LINES = 8

/** Live snapshot of a tool block, so it can be frozen while the user reads above (1.6.136). */
private data class ToolLive(
    val progress: String?,
    val summary: String,
    val result: String?,
    val isError: Boolean,
    val preparing: Boolean,
    val review: Item.Review?,
)

@Composable
private fun ToolBlock(item: Item.Tool, progress: String?, onHeightChange: () -> Unit = {}, following: Boolean = true, onBlockShift: (Float) -> Float = { 0f }) {
    // Three states (Kyle): 0 = fancy label only, 1 = the full command/args that ran
    // (the result preview was just "exit 0" — tells nothing), 2 = full args + full
    // output. Tap cycles 0 -> 1 -> 2 -> 0.
    var level by rememberSaveable(item.key) { mutableStateOf(0) }
    val anchor = rememberBlockAnchor(onBlockShift)
    // While running, this block grows from progress ticks (last 8 lines) and a streaming
    // summary without `items` changing. In the reversed chat list (1.6.134) that growth
    // extends upward from the bottom anchor by itself, so no pin is needed at all (the
    // 1.6.131 measure-time pin landed a frame late and is gone). Scrolled up to read, the
    // same growth moved the text the user was reading, so the live snapshot is held while
    // not following (1.6.136).
    val live = holdWhileReading(item.key, following, ToolLive(progress, item.summary, item.result, item.isError, item.preparing, item.review))
    val running = live.result == null
    val dot = when {
        running && live.preparing -> Gray
        running -> Amber
        live.isError -> Red
        else -> Green
    }
    val lines = live.result?.trimEnd()?.lines().orEmpty()
    val fullText = lines.joinToString("\n")
    // Level 1 shows the FULL summary (the command that ran, a path, url, query, ...), not
    // its first line; the full result lives only at level 2.
    // Tool results often arrive as ONE long JSON line, so clip by line count AND by
    // character count at level 1; level 2 shows everything.
    val long = !running && (lines.size > TOOL_PREVIEW_LINES || fullText.length > TOOL_PREVIEW_CHARS)
    // Every tool that carries args opens as Request (the args JSON) / Response (result) tabs,
    // instead of the summary + deep-view levels. Tools with no recorded args (older history)
    // fall back to the level model.
    val isTabTool = item.argsJson.isNotBlank()
    var shellTab by rememberSaveable(item.key) { mutableStateOf(0) } // 0 = Request, 1 = Response
    val turn by animateFloatAsState(if (level == 0) 0f else 90f, label = "chevron")
    // No animateContentSize (1.6.222): with the position-based BlockAnchor the toolrow's growth is
    // compensated frame by frame only while the height is actually animating; the animated first frames
    // carry no usable delta yet, and the settle check disarmed before the growth ran - the tapped row
    // then drifted up above the finger as the block expanded. Like ThinkingBlock since 1.6.214 the row
    // now opens/closes in one frame and the anchor keeps its heading under the tap.
    Column(Modifier.fillMaxWidth().blockAnchor(anchor).padding(start = if (item.nested) 18.dp else 0.dp)) {
        // Header tap toggles the row open (level 1) / closed (level 0). The chevron shows
        // it can expand; it rotates down once open.
        Row(
            Modifier.fillMaxWidth().clickable { anchor.arm(); level = if (level == 0) 1 else 0; onHeightChange() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(dot, Modifier.padding(top = 2.dp))
            // No weight: the chevron sits right next to the label, not on the far right.
            // Yellow (Amber) dot = still running: present tense ("Running Shell Command"),
            // past tense only once the result lands.
            Text(if (running) "Running ${toolRunningLabel(item.name)}" else toolFancyLabel(item.name), color = OffWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, if (level == 0) "Expand" else "Collapse", tint = Gray, modifier = Modifier.size(18.dp).rotate(turn).padding(start = 2.dp))
        }
        // Running rows are header-only ("Running Shell Command" + yellow dot) until tapped:
        // the live progress flashed a wall of text before the user asked for it (1.6.152).
        // Tapping the header opens level 1 (live progress while running, command when done);
        // tapping the grey body toggles the deep view (level 1 <-> 2); it never closes the row.
        if (level >= 1) {
            Column(Modifier.fillMaxWidth().clickable(enabled = !running && !isTabTool && level >= 1) { anchor.arm(); level = if (level == 2) 1 else 2; onHeightChange() }) {
                if (isTabTool) {
                    live.review?.let { ReviewLine(it) }
                    ShellRequestResponse(
                        argsJson = item.argsJson, running = running, isError = live.isError,
                        progress = live.progress, response = fullText, tab = shellTab,
                        onTab = { anchor.arm(); shellTab = it; onHeightChange() },
                    )
                } else {
                if (level == 1 && live.summary.isNotBlank()) {
                    Row(Modifier.padding(start = 18.dp)) {
                        Text("⎿  ", color = Gray, fontFamily = Mono, fontSize = 12.sp)
                        SelectionContainer {
                            Text(live.summary, color = Gray, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                }
                if (level >= 1) live.review?.let { ReviewLine(it) }
                if (level == 2 && live.summary.isNotBlank()) {
                    Row(Modifier.padding(start = 18.dp)) {
                        Text("⎿  ", color = Gray, fontFamily = Mono, fontSize = 12.sp)
                        SelectionContainer {
                            Text(live.summary, color = Gray, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                }
                // Finished at level 1 with a command to show: the command IS the preview;
                // the output waits for level 2 (unless there is no command, then preview it).
                if (running || level >= 2 || live.summary.isBlank()) Row(Modifier.padding(start = 18.dp)) {
                    Text("⎿  ", color = Gray, fontFamily = Mono, fontSize = 12.sp)
                    val body = when {
                        running && live.preparing && live.progress.isNullOrBlank() -> "The model is writing this call…"
                        running && !live.progress.isNullOrBlank() -> {
                            val tail = cleanTerminal(live.progress).trimEnd().lines()
                            (if (tail.size > LIVE_LINES) listOf("… ${tail.size - LIVE_LINES} earlier lines") else emptyList<String>())
                                .plus(tail.takeLast(LIVE_LINES)).joinToString("\n")
                        }
                        running -> "Running… no output yet"
                        lines.isEmpty() || lines.all { it.isBlank() } -> if (live.isError) "Failed" else "(no output)"
                        level >= 2 || !long -> fullText
                        lines.size > TOOL_PREVIEW_LINES -> lines.take(TOOL_PREVIEW_LINES).joinToString("\n") + "\n… +${lines.size - TOOL_PREVIEW_LINES} lines (tap to expand)"
                        else -> fullText.take(TOOL_PREVIEW_CHARS) + "\n… (${fullText.length - TOOL_PREVIEW_CHARS} more characters, tap to expand)"
                    }
                    SelectionContainer {
                        Text(
                            body,
                            color = if (live.isError) Red.copy(alpha = 0.9f) else Gray,
                            fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp,
                        )
                    }
                }
                }
            }
        }
    }
}

private fun prettyJson(raw: String): String = runCatchingCancellable { org.json.JSONObject(raw).toString(2) }.getOrDefault(raw)

internal fun highlightJson(pretty: String): AnnotatedString = buildAnnotatedString {
    val keyRe = Regex("^(\\s*)\"((?:\\\\.|[^\"])*)\"(\\s*:\\s*)(.*)$")
    fun valueColor(v: String): Color = when {
        v.startsWith("\"") -> DiffString
        v == "true" || v == "false" -> DiffNumber
        v == "null" -> DiffConstant
        v == "{" || v == "[" || v == "}" || v == "]" -> DiffPunct
        v.firstOrNull()?.let { it.isDigit() || it == '-' } == true -> DiffNumber
        else -> DiffPlain
    }
    pretty.lineSequence().forEachIndexed { i, line ->
        if (i > 0) append("\n")
        val m = keyRe.matchEntire(line)
        if (m != null) {
            withStyle(SpanStyle(color = DiffPlain)) { append(m.groupValues[1]) }
            withStyle(SpanStyle(color = DiffVariable)) { append("\"" + m.groupValues[2] + "\"") }
            withStyle(SpanStyle(color = DiffPunct)) { append(m.groupValues[3]) }
            val v = m.groupValues[4]
            val comma = v.endsWith(",")
            val core = if (comma) v.dropLast(1) else v
            withStyle(SpanStyle(color = valueColor(core))) { append(core) }
            if (comma) withStyle(SpanStyle(color = DiffPunct)) { append(",") }
        } else {
            val lead = line.takeWhile { it.isWhitespace() }
            val body = line.substring(lead.length)
            val trimmed = body.trimEnd()
            val hasComma = trimmed.endsWith(",")
            val token = if (hasComma) trimmed.dropLast(1) else trimmed
            withStyle(SpanStyle(color = DiffPlain)) { append(lead) }
            when {
                token.startsWith("\"") -> withStyle(SpanStyle(color = DiffString)) { append(token) }
                token == "{" || token == "[" || token == "}" || token == "]" -> withStyle(SpanStyle(color = DiffPunct)) { append(token) }
                token == "true" || token == "false" -> withStyle(SpanStyle(color = DiffNumber)) { append(token) }
                token == "null" -> withStyle(SpanStyle(color = DiffConstant)) { append(token) }
                token.firstOrNull()?.let { it.isDigit() || it == '-' } == true -> withStyle(SpanStyle(color = DiffNumber)) { append(token) }
                else -> withStyle(SpanStyle(color = DiffPlain)) { append(token) }
            }
            if (hasComma) withStyle(SpanStyle(color = DiffPunct)) { append(",") }
        }
    }
}

@Composable
private fun ShellRequestResponse(argsJson: String, running: Boolean, isError: Boolean, progress: String?, response: String, tab: Int, onTab: (Int) -> Unit) {
    Column(Modifier.padding(start = 18.dp, top = 2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Request", "Response").forEachIndexed { i, label ->
                Box(
                    Modifier.clip(RoundedCornerShape(14.dp)).background(if (tab == i) SurfaceHigh else Color.Transparent)
                        .clickable { onTab(i) }.padding(horizontal = 14.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, color = if (tab == i) OffWhite else Gray, fontSize = 13.sp, fontWeight = if (tab == i) FontWeight.Medium else FontWeight.Normal) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (tab == 0) {
            SelectionContainer { Text(highlightJson(prettyJson(argsJson)), fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp) }
        } else {
            val body = when {
                running && !progress.isNullOrBlank() -> {
                    val tail = cleanTerminal(progress).trimEnd().lines()
                    (if (tail.size > LIVE_LINES) listOf("\u2026 ${tail.size - LIVE_LINES} earlier lines") else emptyList<String>()).plus(tail.takeLast(LIVE_LINES)).joinToString("\n")
                }
                running -> "Running\u2026 no output yet"
                response.isBlank() -> if (isError) "Failed" else "(no output)"
                else -> response
            }
            SelectionContainer { Text(body, color = if (isError) Red.copy(alpha = 0.9f) else Gray, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp) }
        }
    }
}

// Insert zero-width spaces after path separators so the expanded full path wraps only
// at segment boundaries, never mid-segment ("proj" / "ects").
internal fun breakAtSeparators(path: String): String {
    val sb = StringBuilder(path.length + 8)
    for (c in path) {
        sb.append(c)
        if (c == '\\' || c == '/') sb.append('\u200B')
    }
    return sb.toString()
}

// Shortened one-liner for an edited-file row: keep the root (C:\Users\Kyle) and the
// parent folder + filename, collapse the middle segments to \u2026. Tapping the path
// reveals the full directory instead.
internal fun middleTruncate(path: String): String {
    val sep = if ('\\' in path) '\\' else '/'
    val parts = path.split(sep)
    if (parts.size <= 5) return path
    return (parts.take(3) + "\u2026" + parts.takeLast(2)).joinToString(sep.toString())
}

/** "Edited files" card: one row per changed file (+adds / -dels); tapping a row expands the
 *  diff with line numbers and green/red row tinting, like the desktop's edit summary. */
@Composable
private fun EditedFilesBlock(item: Item.EditedFiles, listState: androidx.compose.foundation.lazy.LazyListState? = null, onHeightChange: () -> Unit = {}, onBlockShift: (Float) -> Float = { 0f }) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), color = Surface, shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Edited files", color = OffWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 2.dp))
            // Each row owns its anchor on its own animating Column (like ToolBlock): a
            // card-level anchor on the Surface did not track the row's collapse, so closing
            // a diff scrolled the screen away from the row instead of holding it in place.
            item.files.forEach { EditedFileRow(item.key + it.path, it, listState, onHeightChange, onBlockShift) }
        }
    }
}

// Bionic's "Pierre Dark" syntax palette (from its bundled renderer theme), used for diff
// code and the Request-tab args JSON so the phone reads like the desktop editor.
internal val DiffKeyword = Color(0xFFFF678D)
internal val DiffOperator = Color(0xFF08C0EF)
internal val DiffFunction = Color(0xFF9D6AFB)
internal val DiffType = Color(0xFFD568EA)
internal val DiffVariable = Color(0xFFFFA359)
internal val DiffBuiltin = Color(0xFFFFAB16)
internal val DiffString = Color(0xFF5ECC71)
internal val DiffNumber = Color(0xFF68CDF2)
internal val DiffConstant = Color(0xFFFFD452)
internal val DiffComment = Color(0xFF737373)
internal val DiffPunct = Color(0xFF636363)
internal val DiffPlain = Color(0xFFFAFAFA)
internal val DiffEditorBg = Color(0xFF0A0A0A)
internal val DiffAddRow = Color(0xFF182D22)
internal val DiffDelRow = Color(0xFF381917)
internal val DiffAddMark = Color(0xFF07C480)
internal val DiffDelMark = Color(0xFFFF2E3F)
internal val DiffContextNo = Color(0xFF9D9D9D)

private val diffKeywords = setOf(
    "const", "let", "var", "function", "return", "if", "else", "for", "while", "do", "switch", "case", "default",
    "break", "continue", "import", "export", "from", "class", "extends", "new", "delete", "typeof", "instanceof",
    "try", "catch", "finally", "throw", "async", "await", "yield", "static", "get", "set",
    "val", "fun", "object", "when", "data", "sealed", "interface", "package", "private", "public", "protected",
    "internal", "override", "suspend", "type", "enum", "namespace", "declare", "readonly", "abstract", "void",
    "def", "fn", "func", "struct", "impl", "use", "mod", "pub", "mut", "match", "loop", "where", "trait",
    "elif", "lambda", "pass", "with", "assert", "raise", "except", "global", "nonlocal", "echo", "fi", "then", "done",
)
// Words colored as operators (Pierre keyword.operator) rather than keywords.
private val diffOperatorWords = setOf("in", "of", "is", "as", "not", "and", "or")
// Identifiers that follow these are declarations of a function / a type.
private val diffFnDeclWords = setOf("fun", "function", "def", "fn", "func")
private val diffTypeDeclWords = setOf("class", "interface", "enum", "type", "extends", "implements", "new", "object", "struct", "trait", "namespace", "record")

internal const val DIFF_TOK_SPACE = 0
internal const val DIFF_TOK_COMMENT = 1
internal const val DIFF_TOK_STRING = 2
internal const val DIFF_TOK_NUMBER = 3
internal const val DIFF_TOK_IDENT = 4
internal const val DIFF_TOK_OPERATOR = 5
internal const val DIFF_TOK_PUNCT = 6

internal class DiffToken(val start: Int, val end: Int, val kind: Int)

/** Tokenizes one diff line with just enough state to color it like Bionic's editor:
 *  strings (escapes honored), numbers, identifiers, operator runs, and block comments that
 *  may open on one line and close on another ([startsInBlock] carries the state in; the
 *  returned flag carries it out). */
internal fun tokenizeDiffLine(text: String, startsInBlock: Boolean): Pair<ArrayList<DiffToken>, Boolean> {
    val toks = ArrayList<DiffToken>()
    val n = text.length
    var i = 0
    var inBlock = startsInBlock
    while (i < n) {
        if (inBlock) {
            val close = text.indexOf("*/", i)
            if (close < 0) { toks += DiffToken(i, n, DIFF_TOK_COMMENT); i = n } else { toks += DiffToken(i, close + 2, DIFF_TOK_COMMENT); i = close + 2; inBlock = false }
            continue
        }
        val c = text[i]
        when {
            c == '/' && i + 1 < n && text[i + 1] == '/' -> { toks += DiffToken(i, n, DIFF_TOK_COMMENT); i = n }
            c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                val close = text.indexOf("*/", i + 2)
                if (close < 0) { toks += DiffToken(i, n, DIFF_TOK_COMMENT); i = n; inBlock = true } else { toks += DiffToken(i, close + 2, DIFF_TOK_COMMENT); i = close + 2 }
            }
            c == '"' || c == '\'' || c == '`' -> {
                var j: Int
                if (c == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"') {
                    val close = text.indexOf("\"\"\"", i + 3)
                    j = if (close < 0) n else close + 3
                } else {
                    j = i + 1
                    while (j < n) {
                        val ch = text[j]
                        if (ch == '\\' && j + 1 < n) { j += 2; continue }
                        if (ch == c) { j++; break }
                        j++
                    }
                    if (j > n) j = n
                }
                toks += DiffToken(i, j, DIFF_TOK_STRING)
                i = j
            }
            c.isWhitespace() -> { var j = i + 1; while (j < n && text[j].isWhitespace()) j++; toks += DiffToken(i, j, DIFF_TOK_SPACE); i = j }
            c.isDigit() || (c == '.' && i + 1 < n && text[i + 1].isDigit()) -> {
                var j = i
                if (c == '0' && i + 1 < n && (text[i + 1] == 'x' || text[i + 1] == 'X')) {
                    j = i + 2
                    while (j < n && (text[j].isDigit() || text[j].lowercaseChar() in 'a'..'f' || text[j] == '_')) j++
                } else {
                    while (j < n && (text[j].isDigit() || text[j] == '_')) j++
                    if (j + 1 < n && text[j] == '.' && text[j + 1].isDigit()) { j++; while (j < n && text[j].isDigit()) j++ }
                    if (j < n && (text[j] == 'e' || text[j] == 'E')) {
                        var k = j + 1
                        if (k < n && (text[k] == '+' || text[k] == '-')) k++
                        if (k < n && text[k].isDigit()) { j = k + 1; while (j < n && text[j].isDigit()) j++ }
                    }
                    while (j < n && (text[j] == 'L' || text[j] == 'l' || text[j] == 'f' || text[j] == 'F' || text[j] == 'u' || text[j] == 'U')) j++
                }
                if (j == i) j = i + 1
                toks += DiffToken(i, j, DIFF_TOK_NUMBER); i = j
            }
            c.isLetter() || c == '_' || c == '$' -> {
                var j = i + 1
                while (j < n && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '$')) j++
                toks += DiffToken(i, j, DIFF_TOK_IDENT); i = j
            }
            c in "=<>!+-*/%&|^~" -> { var j = i + 1; while (j < n && text[j] in "=<>!+-*/%&|^~") j++; toks += DiffToken(i, j, DIFF_TOK_OPERATOR); i = j }
            else -> { toks += DiffToken(i, i + 1, DIFF_TOK_PUNCT); i++ }
        }
    }
    return toks to inBlock
}

/** Diff line in Bionic's Pierre Dark palette (keywords pink-red, operator words and
 *  operators cyan, calls purple, types magenta, variables orange, strings green, numbers
 *  cyan, constants yellow, comments gray, punctuation dark gray), with the changed-word
 *  ranges drawn as a brighter background and merged across whitespace. Returns the
 *  annotated line and the block-comment state at end of line. */
internal fun diffLineAnnotated(line: EditedLine, startsInBlock: Boolean = false): Pair<AnnotatedString, Boolean> {
    val text = line.text
    val (toks, endsInBlock) = tokenizeDiffLine(text, startsInBlock)
    val hlBg = when (line.type) {
        "add" -> DiffAddMark.copy(alpha = 0.24f)
        "del" -> DiffDelMark.copy(alpha = 0.24f)
        else -> Color.Transparent
    }
    // Clip ranges to the line (stale ranges cannot crash) and merge ranges separated
    // only by whitespace, so adjacent changed words highlight as one continuous span.
    val mergedHl = mutableListOf<Pair<Int, Int>>()
    for ((rawS, rawE) in line.hl.sortedBy { it.first }) {
        val hs = rawS.coerceIn(0, text.length)
        val he = rawE.coerceIn(0, text.length)
        if (he <= hs) continue
        val last = mergedHl.lastOrNull()
        if (last != null && (hs <= last.second || text.substring(last.second, hs).isBlank())) {
            mergedHl[mergedHl.lastIndex] = last.first to maxOf(last.second, he)
        } else mergedHl += hs to he
    }
    fun significant(from: Int, step: Int): String? {
        var j = from + step
        while (j in toks.indices) {
            val k = toks[j].kind
            if (k != DIFF_TOK_SPACE && k != DIFF_TOK_COMMENT) return text.substring(toks[j].start, toks[j].end)
            j += step
        }
        return null
    }
    fun tokenColor(i: Int): Color {
        val t = toks[i]
        val s = text.substring(t.start, t.end)
        return when (t.kind) {
            DIFF_TOK_SPACE -> DiffPlain
            DIFF_TOK_COMMENT -> DiffComment
            DIFF_TOK_STRING -> DiffString
            DIFF_TOK_NUMBER -> DiffNumber
            DIFF_TOK_OPERATOR -> DiffOperator
            DIFF_TOK_IDENT -> {
                val prev = significant(i, -1)
                val next = significant(i, 1)
                when {
                    s == "true" || s == "false" || s == "True" || s == "False" -> DiffNumber
                    s == "null" || s == "undefined" || s == "none" || s == "nil" || s == "None" -> DiffConstant
                    s == "this" || s == "self" || s == "super" -> DiffBuiltin
                    s in diffOperatorWords -> DiffOperator
                    s in diffKeywords -> DiffKeyword
                    prev != null && prev in diffFnDeclWords -> DiffFunction
                    prev != null && prev in diffTypeDeclWords -> DiffType
                    next == "(" -> DiffFunction
                    prev == "." -> DiffVariable
                    s[0].isUpperCase() -> DiffType
                    else -> DiffVariable
                }
            }
            else -> DiffPunct
        }
    }
    val annotated = buildAnnotatedString {
        for (i in toks.indices) {
            val t = toks[i]
            val color = tokenColor(i)
            var cur = t.start
            for ((hs, he) in mergedHl) {
                if (he <= cur || hs >= t.end) continue
                val a = maxOf(cur, hs)
                val b = minOf(t.end, he)
                if (cur < a) withStyle(SpanStyle(color = color)) { append(text.substring(cur, a)) }
                withStyle(SpanStyle(color = color, background = hlBg)) { append(text.substring(a, b)) }
                cur = b
            }
            if (cur < t.end) withStyle(SpanStyle(color = color)) { append(text.substring(cur, t.end)) }
        }
    }
    return annotated to endsInBlock
}

@Composable
private fun EditedFileRow(key: String, file: EditedFile, listState: androidx.compose.foundation.lazy.LazyListState? = null, onHeightChange: () -> Unit = {}, onBlockShift: (Float) -> Float = { 0f }) {
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var pathExpanded by rememberSaveable(key) { mutableStateOf(false) }
    val anchor = rememberBlockAnchor(onBlockShift)
    val scope = rememberCoroutineScope()
    var colHeight by remember(key) { mutableIntStateOf(0) }
    val turn by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    // Collapsing at the bottom anchor cannot be compensated: the anchor's negative shift
    // (scroll toward the list start) is clamped at offset 0, so the header drifts down by
    // the whole diff height, off-screen. Pre-scroll away from the anchor by the row's
    // current height first, then collapse: the anchor's shift has room and the header
    // ends where it started. Expanding needs no pre-scroll (its shift goes the other way).
    fun collapseDiff() {
        anchor.arm(); onHeightChange()
        val ls = listState
        if (ls != null && expanded && ls.firstVisibleItemIndex == 0 && colHeight > 0) {
            scope.launch { ls.dispatchRawDelta(colHeight.toFloat()); expanded = false }
        } else expanded = !expanded
    }
    Column(Modifier.fillMaxWidth().blockAnchor(anchor).onGloballyPositioned { colHeight = it.size.height }) {
        Row(
            Modifier.fillMaxWidth().clickable { collapseDiff() }.padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, if (expanded) "Collapse diff" else "Show diff", tint = Gray, modifier = Modifier.size(16.dp).rotate(turn))
            // Shortened one-liner by default; tapping the path itself reveals the full
            // directory (the child clickable consumes the tap, so the diff stays closed).
            // Tapping the chevron / counts toggles the diff as before.
            Text(
                if (pathExpanded) breakAtSeparators(file.path) else middleTruncate(file.path),
                color = OffWhite, fontSize = 12.sp, fontFamily = Mono,
                maxLines = if (pathExpanded) 6 else 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable {
                    anchor.arm(); onHeightChange()
                    val ls = listState
                    if (ls != null && pathExpanded && ls.firstVisibleItemIndex == 0 && colHeight > 0) {
                        scope.launch { ls.dispatchRawDelta(colHeight.toFloat()); pathExpanded = false }
                    } else pathExpanded = !pathExpanded
                },
            )
            Text("+${file.additions}", color = Green, fontSize = 12.sp, fontFamily = Mono)
            Text("-${file.deletions}", color = Red, fontSize = 12.sp, fontFamily = Mono)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().background(DiffEditorBg, RoundedCornerShape(8.dp)).padding(vertical = 6.dp)) {
                // Next line number after the previous hunk, per file; the gap before the
                // next hunk is the skipped (unchanged) range, shown as a Bionic-style bar.
                var prevEndOld = -1
                var prevEndNew = -1
                file.hunks.forEach { hunk ->
                    // oldStart/newStart mark the first CHANGED line, but the hunk leads with
                    // context lines. Start the counters before those so every gutter number is
                    // the line's real number in its file (ctx lines advance both counters).
                    val beforeCount = hunk.lines.takeWhile { it.type == "ctx" || it.type == "eq" }.count()
                    val firstNew = (hunk.newStart - beforeCount).coerceAtLeast(1)
                    val firstOld = (hunk.oldStart - beforeCount).coerceAtLeast(1)
                    if (prevEndOld >= 0 && hunk.newStart > 0 && hunk.oldStart > 0) {
                        val skipped = minOf(firstOld - prevEndOld, firstNew - prevEndNew)
                        if (skipped > 0) {
                            Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp), color = Gray.copy(alpha = 0.25f), shape = RoundedCornerShape(6.dp)) {
                                Text("$skipped unmodified line${if (skipped == 1) "" else "s"}", color = OffWhite.copy(alpha = 0.75f), fontSize = 11.sp, fontFamily = Mono, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        }
                    }
                    var newNo = firstNew
                    var oldNo = firstOld
                    // A hunk opens with up to 3 context lines, so its first line can sit inside
                    // a block comment whose opening is above the hunk: KDoc continuation lines
                    // (" * ..."), a bare "*" and a closing comment marker seed the state; every
                    // line below then carries the state forward.
                    var inBlock = hunk.lines.firstOrNull()?.text?.trimStart()?.let { t -> t.startsWith("* ") || t == "*" || t.startsWith("*/") } == true
                    hunk.lines.forEach { line ->
                        // Unlocated hunk (both starts 0): blank gutter, not a fake 1, 2, 3.
                        val num = if (hunk.newStart == 0 && hunk.oldStart == 0) 0 else when (line.type) {
                            "add" -> newNo.also { newNo++ }
                            "del" -> oldNo.also { oldNo++ }
                            else -> newNo.also { newNo++; oldNo++ }
                        }
                        val (annotated, endsInBlock) = diffLineAnnotated(line, inBlock)
                        inBlock = endsInBlock
                        Row(
                            Modifier.fillMaxWidth().background(when (line.type) {
                                "add" -> DiffAddRow
                                "del" -> DiffDelRow
                                else -> Color.Transparent
                            }),
                            // Top, not center: a wrapped code line keeps its number on the first
                            // visual row instead of floating beside the middle of the wrap.
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                if (num > 0) num.toString() else "",
                                color = when (line.type) {
                                    "add" -> DiffAddMark
                                    "del" -> DiffDelMark
                                    else -> DiffContextNo
                                },
                                fontFamily = Mono, fontSize = 11.sp, lineHeight = 16.sp, textAlign = TextAlign.End,
                                modifier = Modifier.width(42.dp).padding(end = 8.dp),
                            )
                            SelectionContainer {
                                Text(annotated, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    if (hunk.truncated) Text("\u2026 diff truncated", color = Gray, fontFamily = Mono, fontSize = 11.sp, modifier = Modifier.padding(start = 42.dp, top = 2.dp))
                    // Unlocated hunks number from a fake 1: never let the next hunk subtract from it.
                    if (hunk.newStart == 0 && hunk.oldStart == 0) { prevEndOld = -1; prevEndNew = -1 } else { prevEndOld = oldNo; prevEndNew = newNo }
                }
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
private fun AskSummary(item: Item.Ask, answerable: Boolean, sentAnswer: String?, onBlockShift: (Float) -> Float = { 0f }) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val anchor = rememberBlockAnchor(onBlockShift)
    val turn by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    val answer = item.answer ?: sentAnswer
    val heading = askHeading(item)
    val detail = askDetail(item)
    val pending = answer == null && answerable
    val declined = answer != null && (answer.startsWith("No") || answer == "Cancelled" || answer.startsWith("Deny") || answer.startsWith("Block"))
    val summary = detail.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.endsWith(":") } ?: heading
    Column(Modifier.fillMaxWidth().blockAnchor(anchor).clickable { anchor.arm(); expanded = !expanded }.padding(vertical = 2.dp)) {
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
    onReply: (label: String, value: String?, confirmed: Boolean?, cancelled: Boolean, freeForm: String?) -> Unit,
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
    // A select option that takes free-form text (e.g. /code-review's branchVsBase base ref): tapping it
    // opens a text field with the option's hint instead of answering right away; -1 = the option list.
    var selectedOption by rememberSaveable(item.key + "opt") { mutableStateOf(-1) }
    var freeFormText by rememberSaveable(item.key + "ff") { mutableStateOf("") }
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
            "select" -> {
                val sel = selectedOption
                val chosen = item.options.getOrNull(sel)
                if (chosen != null) {
                    val hint = item.optionFreeForm.getOrNull(sel).orEmpty()
                    OutlinedTextField(
                        value = freeFormText, onValueChange = { freeFormText = it }, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(hint.ifBlank { "Type a value (leave empty for the default)" }, color = Gray, fontSize = 12.sp) },
                        maxLines = 3,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = SurfaceHigh),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val ff = freeFormText.trim()
                                onReply(if (ff.isEmpty()) chosen else "$chosen: $ff", chosen, null, false, freeFormText)
                            },
                            enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                        ) { Text("Send") }
                        OutlinedButton(
                            onClick = { selectedOption = -1; freeFormText = "" },
                            enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f),
                        ) { Text("Back") }
                    }
                } else item.options.forEachIndexed { i, option ->
                    val negative = option.equals("No", true) || option.startsWith("No,") || option.equals("Deny", true) || option.equals("Block", true)
                    val takesFF = item.optionFreeForm.getOrNull(i).orEmpty().isNotBlank()
                    OutlinedButton(
                        onClick = {
                            if (takesFF) { selectedOption = i; freeFormText = "" }
                            else onReply(option, option, null, false, null)
                        },
                        enabled = armed,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        colors = buttonColors,
                        border = BorderStroke(1.dp, if (negative || !armed) SurfaceHigh else accent.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text((if (takesFF) "${i + 1}. $option  ›" else "${i + 1}. $option"), color = if (!armed) Gray.copy(alpha = 0.5f) else if (negative) Gray else OffWhite, modifier = Modifier.fillMaxWidth(), fontSize = 13.sp)
                    }
                }
            }
            "confirm" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onReply("Yes", null, true, false, null) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))) {
                    Text("Yes")
                }
                OutlinedButton(onClick = { onReply("No", null, false, false, null) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f)) { Text("No") }
            }
            else -> {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                    maxLines = if (item.method == "editor") 8 else 3,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = SurfaceHigh),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onReply(text, text, null, false, null) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))) {
                        Text("Send")
                    }
                    OutlinedButton(onClick = { onReply("Cancelled", null, null, true, null) }, enabled = armed, colors = buttonColors, modifier = Modifier.weight(1f)) { Text("Cancel") }
                }
            }
        }
    }
}

private const val WARNING_PREVIEW_LINES = 2

@Composable
private fun WarningBlock(item: Item.Output, onBlockShift: (Float) -> Float = { 0f }) {
    val lines = item.text.lines()
    val long = lines.size > WARNING_PREVIEW_LINES
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val anchor = rememberBlockAnchor(onBlockShift)
    Row(
        Modifier
            .fillMaxWidth()
            .blockAnchor(anchor)
            .height(IntrinsicSize.Min)
            .background(Surface.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .clickable(enabled = long) { anchor.arm(); expanded = !expanded },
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

internal fun formatElapsed(secs: Long) = if (secs < 60) "${secs}s" else "${secs / 60}m ${(secs % 60).toString().padStart(2, '0')}s"

internal fun formatTokens(chars: Long): String {
    val t = chars / 4
    return if (t >= 1000) "~%.1fk tokens".format(t / 1000.0) else "~$t tokens"
}

@Composable
private fun WorkingLine(waiting: Boolean, waitingOnCard: Boolean, live: Activity?, fallback: String?, turnStartLocal: Long, clockOffset: Long, modifier: Modifier = Modifier) {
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
                "Nothing from the model yet. LM Studio may be loading the model or reading a long prompt; check its window for progress.",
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
