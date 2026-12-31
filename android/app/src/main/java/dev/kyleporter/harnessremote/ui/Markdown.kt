package dev.kyleporter.harnessremote.ui

import android.net.Uri
import android.util.Base64
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.size
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import dev.kyleporter.harnessremote.net.BridgeClient
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface Block {
    data class Paragraph(val text: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class Bullet(val marker: String, val indent: Int, val text: String) : Block
    data class Quote(val text: String) : Block
    data class Code(val text: String) : Block
    data object Rule : Block
    /** A picture in the chat (`![alt](url)`): rendered inline, tap opens the full-screen viewer. */
    data class Image(val alt: String, val url: String) : Block
    /** A video in the chat (`![alt](url.mp4)`): rendered inline with a player, tap expands full-screen. */
    data class Video(val alt: String, val url: String) : Block
    /** A file the agent viewed with view_images, lifted into the transcript by the driver: a compact
     *  "Viewed Image" chip instead of a full-width inline picture (Kyle: the inline render took
     *  over the screen). Tap fetches the file and opens the full-screen viewer. */
    data class ViewedImage(val name: String, val url: String) : Block
    /** GFM pipe table: header cells + body rows (cells are padded to a common width at render time). */
    data class Table(val header: List<String>, val rows: List<List<String>>) : Block
}

// URL may contain spaces: local file paths (C:\…\My Folder\file.mp4) do, even though
// bionic-attached:// URLs never do. The destination may also contain one level of balanced
// parens (a model writes `![cmp1.png (1620×1212)](C:/…/cmp1.png (1620×1212))`): a plain
// non-greedy `.+?` stopped at the first `)` inside the URL, truncating the path so the
// fetch failed and the picture fell back to its markdown source (plus a stray `)` line).
// The paren is optional at end of line: a model message sometimes emits
// ![alt](bionic-attached://id.png?w=… with the closing paren missing (verified in the
// stored transcript), and strict Markdown would drop the picture entirely.
private val imageRe = Regex("!\\[([^\\]]*)\\]\\(((?:[^()]|\\([^()]*\\))*?)(?:\\s+\"[^\"]*\")?(?:\\)|$)")

// A quoted or placeholder picture (an ![alt](...) example in prose, or ![alt](bionic-attached://<id>.png)
// copied out of source comments) is not a picture: left as text instead of a failed-image row that
// reads "alt (could not be shown)".
internal fun looksLikeRealMediaUrl(url: String): Boolean =
    url.isNotBlank() && url != "..." && !url.contains('<') && !url.contains('>') && !url.contains('…') &&
    !looksLikePlaceholderMediaId(url)

// Placeholder attachment ids in prose (bionic-attached://id or //xxx.mp4 quoted in commit messages
// and docs) pass the angle-bracket filter but are not pictures: /attached 404s on them and the chat
// showed a dead "alt (could not be shown)" row. Real ids are hex-ish and at least six chars.
// A model often annotates the dimensions INSIDE the destination: ![r003.jpg (540x1212)](C:/…/r003.jpg (540x1212))
// — the ` (540x1212)` after the extension is not part of the filename, so the fetch 404s on a file
// that does not exist. Strip it when it trails a media extension (a real file named `photo (1920x1080).jpg`
// keeps its name: the suffix there precedes the extension, not follows it).
private val dimensionSuffixRe = Regex("^(.+\\.(?:png|jpe?g|gif|webp|mp4|mov|webm|mkv))\\s*\\(\\d+[\u00D7x]\\d+\\)$", RegexOption.IGNORE_CASE)
internal fun stripDimensionSuffix(url: String): String = dimensionSuffixRe.matchEntire(url)?.groupValues?.get(1) ?: url

// A lifted view_images embed (driver emits `![viewed:name](path)`; history lifted before the
// sentinel existed used the plain `![name](path)`): a local-file embed whose alt is exactly the
// file's basename. Agent-written embeds keep arbitrary alt text and stay inline pictures.
internal fun isViewedLift(alt: String, url: String): Boolean {
    if (!Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(url) && !url.startsWith("file://", ignoreCase = true)) return false
    val base = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('\\')
    return alt.trim().equals(base, ignoreCase = true)
}

private val placeholderMediaIdRe = Regex("^(?:id|ids|xxx|foo|bar|baz|abc|def|example|examples|placeholder|token|uuid|guid|sha|hash|test|tmp|temp|sample|your[-_]?id)$", RegexOption.IGNORE_CASE)

internal fun looksLikePlaceholderMediaId(url: String): Boolean {
    if (!url.startsWith("bionic-attached://")) return false
    val stem = url.substringAfter("bionic-attached://").substringBefore('/').substringBefore('?').substringBefore('.')
    return stem.length < 6 || placeholderMediaIdRe.matches(stem)
}

private val bulletRe = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
private val headingRe = Regex("^(#{1,6})\\s+(.*)$")

/** Splits a GFM table row on unescaped pipes into trimmed cells; edge pipes are structural and \\| is a literal pipe. Null when the line has no unescaped pipe at all. */
internal fun tableCells(line: String): List<String>? {
    val t = line.trim()
    if (!t.contains('|')) return null
    val parts = t.split(Regex("(?<!\\\\)\\|"))
    var from = 0
    var to = parts.size
    if (t.startsWith("|")) from = 1
    if (t.endsWith("|") && !t.endsWith("\\|")) to = parts.size - 1
    if (to <= from) return emptyList()
    return parts.subList(from, to).map { it.trim().replace("\\|", "|") }
}

/** A GFM delimiter row: every cell is dashes with optional alignment colons (:---:, ---, :--). */
internal fun isDelimiterRow(cells: List<String>): Boolean = cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-+:?$")) }

/** True when line i opens a GFM table: a non-empty pipe row immediately followed by a delimiter row. */
private fun startsTable(lines: List<String>, i: Int): Boolean {
    val header = tableCells(lines[i])
    if (header.isNullOrEmpty()) return false
    return i + 1 < lines.size && isDelimiterRow(tableCells(lines[i + 1]).orEmpty())
}

private fun parseBlocks(md: String): List<Block> {
    val out = ArrayList<Block>()
    val para = StringBuilder()
    fun endPara() {
        if (para.isNotBlank()) out += Block.Paragraph(para.toString().trim())
        para.setLength(0)
    }
    val lines = md.replace("\r\n", "\n").lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                endPara()
                // An unterminated fence (the closing marker has not streamed in yet) must not
                // swallow the rest of the message as a dark mono box: that style flip on every
                // batch is the cutting-in glitch. Keep the partial body as ordinary paragraph
                // text until the fence closes, then one clean flip to a Code block.
                var j = i + 1
                while (j < lines.size && !lines[j].trim().startsWith("```")) j++
                if (j >= lines.size) {
                    val body = lines.subList(i + 1, lines.size).joinToString("\n").trim()
                    if (body.isNotEmpty()) para.append(body)
                    i = lines.size // the loop's i++ steps past the end
                } else {
                    val code = StringBuilder()
                    for (k in i + 1 until j) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[k])
                    }
                    out += Block.Code(code.toString())
                    i = j // the loop's i++ steps past the closing fence
                }
            }
            trimmed.isEmpty() -> endPara()
            trimmed.matches(Regex("^([-*_])\\s*(\\1\\s*){2,}$")) -> { endPara(); out += Block.Rule }
            headingRe.matches(trimmed) -> {
                endPara()
                val m = headingRe.find(trimmed)!!
                out += Block.Heading(m.groupValues[1].length, m.groupValues[2])
            }
            bulletRe.matches(line) -> {
                endPara()
                val m = bulletRe.find(line)!!
                val marker = m.groupValues[2].let { if (it.first().isDigit()) it else "•" }
                out += Block.Bullet(marker, m.groupValues[1].length / 2, m.groupValues[3])
            }
            trimmed.startsWith(">") -> {
                // A whole run of consecutive ">" lines is ONE blockquote. Empty ">" lines are paragraph
                // breaks inside it: dropped, not rendered (they used to show as stray vertical bars).
                endPara()
                val sb = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    val t = lines[i].trim().removePrefix(">").trim()
                    if (t.isNotEmpty()) { if (sb.isNotEmpty()) sb.append('\n'); sb.append(t) }
                    i++
                }
                i-- // the loop's i++ steps past the last quote line
                if (sb.isNotEmpty()) out += Block.Quote(sb.toString())
            }
            startsTable(lines, i) -> {
                endPara()
                val header = tableCells(lines[i]).orEmpty()
                var j = i + 1
                val rows = ArrayList<List<String>>()
                while (j < lines.size) {
                    val c = tableCells(lines[j]) ?: break
                    if (isDelimiterRow(c)) { j++; continue } // tolerate stray repeated delimiter rows
                    rows += c
                    j++
                }
                out += Block.Table(header, rows)
                i = j - 1 // the loop's i++ steps past the last table line
            }
            else -> {
                // Pictures split a paragraph: text before an ![alt](url) stays text, the picture becomes its
                // own block, and any text after it starts a fresh paragraph.
                // Image syntax quoted inside an inline code span (`![alt](url)` in prose) is text,
                // not a picture: skip matches that fall between backticks on the line, or the split
                // eats the span's backticks and leaves orphaned code chunks plus a dead image row.
                val codeRanges = Regex("`[^`]+`").findAll(line).map { it.range }.toList()
                val images = imageRe.findAll(line).filter { m ->
                    looksLikeRealMediaUrl(m.groupValues[2]) && codeRanges.none { m.range.first in it && m.range.last in it }
                }.toList()
                if (images.isEmpty()) {
                    if (para.isNotEmpty()) para.append('\n')
                    para.append(line)
                } else {
                    var pos = 0
                    for (m in images) {
                        if (m.range.first > pos) {
                            val seg = line.substring(pos, m.range.first).trim()
                            if (seg.isNotEmpty()) { if (para.isNotEmpty()) para.append('\n'); para.append(seg) }
                        }
                        endPara()
                        val embedUrl = stripDimensionSuffix(m.groupValues[2])
                        val alt = m.groupValues[1]
                        when {
                            alt.startsWith("viewed:") -> out += Block.ViewedImage(alt.removePrefix("viewed:"), embedUrl)
                            isViewedLift(alt, embedUrl) -> out += Block.ViewedImage(alt, embedUrl)
                            BridgeClient.isVideoUrl(embedUrl) -> out += Block.Video(alt, embedUrl)
                            else -> out += Block.Image(alt, embedUrl)
                        }
                        pos = m.range.last + 1
                    }
                    if (pos < line.length) {
                        val seg = line.substring(pos).trim()
                        if (seg.isNotEmpty()) para.append(seg)
                    }
                }
            }
        }
        i++
    }
    endPara()
    return out
}

/** With [onLink], a [text](url) span is tappable and hands its url to [onLink]; without it the link is only styled. */
fun inlineMarkdown(text: String, codeColor: Color = OffWhite, onLink: ((String) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    var i = 0
    fun closing(token: String, from: Int): Int {
        val j = text.indexOf(token, from)
        return if (j > from) j else -1
    }
    while (i < text.length) {
        val rest = text.length - i
        when {
            text[i] == '\\' && rest > 1 && text[i + 1] in "*_`~[]\\" -> { append(text[i + 1]); i += 2 }
            text[i] == '`' -> {
                val end = closing("`", i + 1)
                if (end > 0) {
                    withStyle(SpanStyle(fontFamily = Mono, background = Color(0xFF222222), color = codeColor, fontSize = 0.92.em())) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else { append('`'); i++ }
            }
            text.startsWith("**", i) || text.startsWith("__", i) -> {
                val token = text.substring(i, i + 2)
                val end = closing(token, i + 2)
                if (end > 0) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inlineMarkdown(text.substring(i + 2, end), codeColor, onLink)) }
                    i = end + 2
                } else { append(token); i += 2 }
            }
            text.startsWith("~~", i) -> {
                val end = closing("~~", i + 2)
                if (end > 0) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(inlineMarkdown(text.substring(i + 2, end), codeColor, onLink)) }
                    i = end + 2
                } else { append("~~"); i += 2 }
            }
            (text[i] == '*' || text[i] == '_') && rest > 1 && !text[i + 1].isWhitespace() &&
                (i == 0 || !text[i - 1].isLetterOrDigit()) -> {
                val token = text[i].toString()
                val end = closing(token, i + 1)
                if (end > 0 && !text[end - 1].isWhitespace() && (end + 1 >= text.length || !text[end + 1].isLetterOrDigit())) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inlineMarkdown(text.substring(i + 1, end), codeColor, onLink)) }
                    i = end + 1
                } else { append(text[i]); i++ }
            }
            text[i] == '[' -> {
                val close = text.indexOf("](", i)
                val endUrl = if (close > 0) text.indexOf(')', close) else -1
                if (close > 0 && endUrl > 0 && '\n' !in text.substring(i, endUrl)) {
                    val linkStyle = SpanStyle(color = Red, textDecoration = TextDecoration.Underline)
                    val url = text.substring(close + 2, endUrl).trim()
                    if (onLink != null && url.isNotEmpty()) {
                        withLink(LinkAnnotation.Clickable("url", TextLinkStyles(linkStyle)) { onLink(url) }) { append(text.substring(i + 1, close)) }
                    } else {
                        withStyle(linkStyle) { append(text.substring(i + 1, close)) }
                    }
                    i = endUrl + 1
                } else { append('['); i++ }
            }
            // Bare URLs (https://..., http://..., www....) with no [text](url) wrapper: agents
            // paste these constantly, and without this they were plain text, not tappable.
            text.startsWith("https://", i, ignoreCase = true) || text.startsWith("http://", i, ignoreCase = true) ||
                text.startsWith("www.", i, ignoreCase = true) -> {
                var end = i
                while (end < text.length && !text[end].isWhitespace() &&
                    text[end] !in setOf(')', ']', '}', '<', '>', '"', '\'')) end++
                // Trailing sentence punctuation belongs to the sentence, not the URL.
                while (end > i && text[end - 1] in setOf('.', ',', ';', ':', '!', '?')) end--
                val raw = text.substring(i, end)
                if (raw.length > 4) {
                    val url = if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
                    val linkStyle = SpanStyle(color = Red, textDecoration = TextDecoration.Underline)
                    if (onLink != null) {
                        withLink(LinkAnnotation.Clickable("url", TextLinkStyles(linkStyle)) { onLink(url) }) { append(raw) }
                    } else {
                        withStyle(linkStyle) { append(raw) }
                    }
                    i = end
                } else { append(text[i]); i++ }
            }
            else -> { append(text[i]); i++ }
        }
    }
}

private fun Double.em(): TextUnit = (this * 14).sp

/** [inlineMarkdown] cached by content: building the AnnotatedString is the pricey part of a chat row, and
 * a parent recomposition (streaming batches, progress ticks) must not rebuild every visible row. */
@Composable
private fun InlineMd(
    text: String,
    onLink: ((String) -> Unit)?,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    fontStyle: FontStyle? = null,
    lineHeight: TextUnit? = null,
) {
    val annotated = remember(text, onLink != null) { inlineMarkdown(text, onLink = onLink) }
    Text(annotated, color = color, fontSize = fontSize, modifier = modifier, fontWeight = fontWeight, fontStyle = fontStyle, lineHeight = lineHeight ?: TextUnit.Unspecified)
}

/** Load state of a Viewed Image chip: Idle before a tap, Loading while the file is fetched, Slow
 *  when no answer has come back within [VIEWED_CHIP_SLOW_MS], Failed when the fetch or the open
 *  failed (the row then offers a retry). */
internal enum class ViewedChipState { Idle, Loading, Slow, Failed }

/** What can happen to a Viewed Image chip: a tap, the slow-answer timer, or the fetch finishing. */
internal sealed interface ViewedChipEvent {
    data object Tap : ViewedChipEvent
    data object SlowTick : ViewedChipEvent
    data class Fetched(val opened: Boolean) : ViewedChipEvent
}

/** Next state of a Viewed Image chip. A tap while a fetch is out is ignored so a double tap cannot
 *  start two downloads of the same file; a finished fetch returns to Idle when the viewer opened
 *  and to Failed otherwise so the row can say so and take a retry tap. */
internal fun viewedChipNext(state: ViewedChipState, event: ViewedChipEvent): ViewedChipState = when (event) {
    ViewedChipEvent.Tap -> if (state == ViewedChipState.Loading || state == ViewedChipState.Slow) state else ViewedChipState.Loading
    ViewedChipEvent.SlowTick -> if (state == ViewedChipState.Loading) ViewedChipState.Slow else state
    is ViewedChipEvent.Fetched -> if (event.opened) ViewedChipState.Idle else ViewedChipState.Failed
}

/** A tap that has not produced the image after this long turns the row amber ("Still loading image…"). */
private const val VIEWED_CHIP_SLOW_MS = 5_000L
/** A viewed image fetch fails when the bridge sends nothing at all for this many seconds. */
private const val VIEWED_CHIP_STALL_S = 20L

/**
 * Compact row for a file the agent viewed with view_images: an eye and "Viewed Image" in
 * italic, tap fetches the file over the bridge and opens the full-screen viewer. Nothing is
 * fetched until tapped, so a long run of viewed frames costs one line each. While the file is
 * on its way the row itself says so (red spinner, then amber "Still loading image…" after
 * [VIEWED_CHIP_SLOW_MS]); a failed fetch or an image that cannot be opened turns it into a red
 * "Could not load image, tap to retry" row instead of a tap that silently does nothing.
 */
@Composable
private fun ViewedImageChip(name: String, url: String, client: BridgeClient?, sessionId: String, cacheDir: File?, onOpen: suspend (url: String, file: File?) -> Boolean) {
    val scope = rememberCoroutineScope()
    var state by remember(url) { mutableStateOf(ViewedChipState.Idle) }
    val loading = state == ViewedChipState.Loading || state == ViewedChipState.Slow
    // A fetch that takes a while must not read as a dead tap: flip to Slow once the answer is
    // overdue; the fetch itself (stall timeout) or the open then lands on Idle or Failed.
    LaunchedEffect(state) {
        if (state == ViewedChipState.Loading) {
            delay(VIEWED_CHIP_SLOW_MS)
            state = viewedChipNext(state, ViewedChipEvent.SlowTick)
        }
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !loading) {
            if (client != null && cacheDir != null) {
                val next = viewedChipNext(state, ViewedChipEvent.Tap)
                if (next == state) return@clickable
                state = next
                scope.launch {
                    val f = runCatchingCancellable { client.loadImageFile(url, sessionId, cacheDir, stallTimeoutS = VIEWED_CHIP_STALL_S) }.getOrNull()
                    val opened = f != null && runCatchingCancellable { onOpen(url, f) }.getOrDefault(false)
                    state = viewedChipNext(state, ViewedChipEvent.Fetched(opened))
                }
            }
        }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (state) {
            ViewedChipState.Idle -> Icon(Icons.Filled.Visibility, "Viewed image", tint = Gray, modifier = Modifier.size(15.dp))
            ViewedChipState.Loading -> CircularProgressIndicator(Modifier.size(15.dp), color = OffWhite, strokeWidth = 2.dp)
            ViewedChipState.Slow -> CircularProgressIndicator(Modifier.size(15.dp), color = Amber, strokeWidth = 2.dp)
            ViewedChipState.Failed -> Icon(Icons.Filled.ErrorOutline, "Could not load image", tint = Red, modifier = Modifier.size(15.dp))
        }
        when (state) {
            ViewedChipState.Idle -> Text("Viewed Image", color = OffWhite, fontSize = 13.sp, fontStyle = FontStyle.Italic)
            ViewedChipState.Loading -> Text("Loading image\u2026", color = OffWhite, fontSize = 13.sp, fontStyle = FontStyle.Italic)
            ViewedChipState.Slow -> Text("Still loading image\u2026", color = Amber, fontSize = 13.sp, fontStyle = FontStyle.Italic)
            ViewedChipState.Failed -> Text("Could not load image, tap to retry", color = Red, fontSize = 13.sp)
        }
        if (name.isNotBlank()) Text(name, color = Gray, fontSize = 12.sp)
    }
}

/**
 * A picture in assistant text (`![alt](url)`): fetched once into the app cache (a `bionic-attached://`
 * picture the model attached, an http(s) image, a local file on the computer, or a `data:` image) and shown
 * inline, downsampled. Tapping opens it full-screen via [onOpen]; nothing is downloaded to the phone.
 */
@Composable
private fun MarkdownImage(alt: String, url: String, client: BridgeClient?, sessionId: String, cacheDir: File?, onOpen: suspend (url: String, file: File?) -> Boolean, onSave: (file: File?, bytes: ByteArray?, name: String) -> Unit) {
    var bmp by remember(url) { mutableStateOf(ImageBitmapCache.get(url)) }
    var file by remember(url) { mutableStateOf<File?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    // Raw bytes for the data: urls (no cache file on disk) so a long-press save has something to write.
    var rawBytes by remember(url) { mutableStateOf<ByteArray?>(null) }
    // Reserve the image's space before it arrives so scrolling doesn't shove the chat around when a
    // picture pops in. Aspect sources, best first: ?w=&h= in the URL, then a synchronous header read of
    // an already-fetched cache file (the scroll-up case), then a header read once a fresh fetch lands.
    var aspect by remember(url) { mutableStateOf<Float?>(null) }
    Regex("(?:^|[?&])w=(\\d+)(?:[?&]h=(\\d+))?").find(url)?.let { m ->
        val w = m.groupValues[1].toFloatOrNull(); val h = m.groupValues.getOrNull(2)?.toFloatOrNull()
        if (w != null && h != null && h > 0f) aspect = w / h
    }
    if (client != null && cacheDir != null) {
        val cached = remember(url, client, sessionId, cacheDir) {
            client.cachedImageFile(url, sessionId, cacheDir)?.takeIf { it.isFile && it.length() > 0 }
        }
        if (cached != null) {
            if (aspect == null) aspect = imageAspectFile(cached)
            if (file != cached) file = cached // tap-to-zoom needs it even when the bitmap is cached
        }
    }
    // GIFs animate in chat (a bitmap decode would freeze the first frame). A file that is named
    // .gif but does not really decode as one takes the static picture path instead.
    val isGif = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").equals("gif", true) ||
        url.startsWith("data:image/gif", ignoreCase = true)
    var gifBytes by remember(url) { mutableStateOf<ByteArray?>(null) }
    // A fetch that fails once at chat open (socket still waking, bridge busy) used to leave the raw
    // markdown source until the chat was reopened. Retry twice on its own, then wait for a tap.
    var attempt by remember(url) { mutableStateOf(0) }
    LaunchedEffect(url, attempt) {
        if (bmp != null) return@LaunchedEffect // already decoded (bitmap cache)
        failed = false
        var ok = false
        if (isGif) {
            val bytes = if (url.startsWith("data:image/", ignoreCase = true))
                runCatchingCancellable { Base64.decode(url.substringAfter(',', ""), Base64.DEFAULT) }.getOrNull()
            else if (client != null && cacheDir != null)
                runCatchingCancellable { client.loadImageFile(url, sessionId, cacheDir) }.getOrNull()?.let { f ->
                    file = f
                    withContext(Dispatchers.IO) { runCatchingCancellable { f.readBytes() }.getOrNull() }
                }
            else null
            if (bytes != null) {
                if (aspect == null) aspect = withContext(Dispatchers.IO) { imageAspect(bytes) }
                val animatable = withContext(Dispatchers.Default) {
                    runCatchingCancellable {
                        val m = android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size)
                        m != null && m.width() > 0 && m.height() > 0
                    }.getOrDefault(false)
                }
                if (animatable) { gifBytes = bytes; ok = true }
                else {
                    val decoded = withContext(Dispatchers.IO) { decodeDownsampled(bytes, 1200) }
                    if (decoded != null) { bmp = decoded; ImageBitmapCache.put(url, decoded); ok = true }
                }
            }
        } else if (url.startsWith("data:image/", ignoreCase = true)) {
            val bytes = runCatchingCancellable { Base64.decode(url.substringAfter(',', ""), Base64.DEFAULT) }.getOrNull()
            if (bytes != null && aspect == null) aspect = withContext(Dispatchers.IO) { imageAspect(bytes) }
            rawBytes = bytes
            val decoded = bytes?.let { withContext(Dispatchers.IO) { decodeDownsampled(it, 1200) } }
            if (decoded != null) { bmp = decoded; ImageBitmapCache.put(url, decoded); ok = true }
        } else if (client != null && cacheDir != null) {
            val f = runCatchingCancellable { client.loadImageFile(url, sessionId, cacheDir) }.getOrNull()
            file = f
            if (f != null && aspect == null) aspect = withContext(Dispatchers.IO) { imageAspectFile(f) }
            val decoded = f?.let { withContext(Dispatchers.IO) { decodeDownsampledFile(it, 1200) } }
            if (decoded != null) { bmp = decoded; ImageBitmapCache.put(url, decoded); ok = true }
        }
        failed = !ok
        if (failed && attempt < 2) {
            delay(1500L * (attempt + 1))
            attempt++
        }
    }
    val fade by animateFloatAsState(if (bmp != null) 1f else 0f, tween(200), label = "image fade")
    // One clamped aspect for BOTH states: placeholder and loaded image measure to the exact same height,
    // so the chat never re-lays out when a picture arrives (ContentScale.Fit letterboxes if the header
    // lied). The 600 dp cap applies identically, so an ultra-tall picture can't jump either.
    val ratio = (aspect ?: 1f).coerceIn(0.4f, 2.5f)
    val sized = Modifier.fillMaxWidth().aspectRatio(ratio).heightIn(max = 600.dp)
    val b = bmp
    val gb = gifBytes
    // Tap opens the viewer; long-press offers the save-to-phone menu (SessionScreen owns the menu).
    // Opening is a suspend hand-off (SessionScreen decodes the viewer's preview thumb first).
    val saveName = mediaName(url, if (gb != null) "gif" else "png")
    val openScope = rememberCoroutineScope()
    val open: () -> Unit = { openScope.launch { onOpen(url, file) } }
    if (gb != null) {
        GifImage(gb, alt, sized.clip(RoundedCornerShape(10.dp)).combinedClickable(onClick = open, onLongClick = { onSave(file, gifBytes, saveName) }))
    } else if (b != null) {
        Image(
            b, alt.ifBlank { "Image" },
            sized.clip(RoundedCornerShape(10.dp)).alpha(fade).combinedClickable(onClick = open, onLongClick = { onSave(file, rawBytes, saveName) }),
            contentScale = ContentScale.Fit,
        )
    } else if (failed) {
        // A picture whose bytes never arrive (purged attachment file, dead example id) shows its
        // markdown source as plain text plus a retry row; tapping tries the fetch again.
        Column(Modifier.clickable { failed = false; attempt++ }.padding(vertical = 4.dp)) {
            Text("![${alt}](${url})", color = Gray, fontSize = 13.sp)
            Text("Could not load image, tap to retry", color = Red, fontSize = 12.sp)
        }
    } else {
        Box(sized.clip(RoundedCornerShape(10.dp)).background(SurfaceHigh))
    }
}

/** Animated GIF in chat, drawn frame-by-frame with [android.graphics.Movie]. Only composed once the
 *  bytes are verified to decode (see [MarkdownImage]); frames are capped so a huge GIF cannot OOM
 *  the app (720 px inline, more in the fullscreen viewer), and every draw is guarded. */
@Composable
internal fun GifImage(bytes: ByteArray, alt: String, modifier: Modifier = Modifier, maxEdge: Int = 720) {
    val movie = remember(bytes) { runCatchingCancellable { android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
    var frameTime by remember(bytes) { mutableStateOf(0L) }
    LaunchedEffect(movie) {
        val duration = movie?.duration()?.takeIf { it > 0 } ?: return@LaunchedEffect
        while (true) {
            frameTime = (frameTime + 33) % duration
            kotlinx.coroutines.delay(33)
        }
    }
    if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
        Text((if (alt.isNotBlank()) alt else "GIF") + " (could not be shown)", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
        return
    }
    val scale = minOf(1f, maxEdge.toFloat() / maxOf(movie.width(), movie.height()))
    val fw = (movie.width() * scale).toInt().coerceAtLeast(1)
    val fh = (movie.height() * scale).toInt().coerceAtLeast(1)
    val frameBitmap = remember(movie, fw, fh) { runCatchingCancellable { android.graphics.Bitmap.createBitmap(fw, fh, android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() }
    if (frameBitmap == null) {
        Text((if (alt.isNotBlank()) alt else "GIF") + " (could not be shown)", color = Gray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
        return
    }
    val frame = remember(frameBitmap, frameTime) {
        runCatchingCancellable {
            val c = android.graphics.Canvas(frameBitmap)
            c.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            c.scale(scale, scale)
            movie.setTime(frameTime.toInt())
            movie.draw(c, 0f, 0f)
        }
        frameBitmap.asImageBitmap()
    }
    Image(frame, alt.ifBlank { "GIF" }, modifier, contentScale = ContentScale.Fit)
}

/** Full-screen animated GIF viewer: the GIF plays here at screen size (not a frozen first frame
 *  like the photo viewer would show). Tap anywhere or the close button dismisses. */
@Composable
fun GifViewerDialog(file: File, onDismiss: () -> Unit) {
    var bytes by remember(file) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(file) {
        bytes = withContext(Dispatchers.IO) { runCatchingCancellable { file.readBytes() }.getOrNull() }
    }
    Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            val b = bytes
            if (b != null) GifImage(b, "GIF", Modifier.fillMaxSize(), maxEdge = 1280)
            else CircularProgressIndicator(color = OffWhite)
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(Icons.Filled.Close, "Close", tint = Color.White)
            }
        }
    }
}

/**
 * A video in assistant text (`![alt](url.mp4)`): fetched once into the app cache (same as pictures)
 * and played inline. Tap toggles play/pause; the fullscreen button opens it full-screen. Nothing
 * is downloaded to the phone's storage.
 */
@Composable
private fun MarkdownVideo(alt: String, url: String, client: BridgeClient?, sessionId: String, cacheDir: File?, onOpen: (url: String, file: File) -> Unit, onSave: (file: File, name: String) -> Unit) {
    val cached = if (client != null && cacheDir != null) {
        remember(url, client, sessionId, cacheDir) {
            client.cachedImageFile(url, sessionId, cacheDir)?.takeIf { it.isFile && it.length() > 0 }
        }
    } else null
    // The chat list composes rows ~1.3 screens beyond the viewport (beyondViewportOffset), so the
    // poster decode below lands while the row is still off-screen: scrolling up to a video shows
    // its poster already there instead of a black box. The poster also lives in the shared
    // StripCache, so a row scrolled out and back re-seeds from memory instantly instead of
    // decoding again.
    var file by remember(url) { mutableStateOf(cached) }
    var poster by remember(url, cached) { mutableStateOf(cached?.let { StripCache.poster(it.path) }) }
    var failed by remember(url) { mutableStateOf(false) }
    var attempt by remember(url) { mutableStateOf(0) } // auto-retry counter for a transient fetch failure
    var aspect by remember(url) { mutableStateOf<Float?>(null) }
    Regex("(?:^|[?&])w=(\\d+)(?:[?&]h=(\\d+))?").find(url)?.let { m ->
        val w = m.groupValues[1].toFloatOrNull(); val h = m.groupValues.getOrNull(2)?.toFloatOrNull()
        if (w != null && h != null && h > 0f) aspect = w / h
    }
    if (cached != null) {
        // Read the dimensions right here when the file is already cached (the scroll-up case):
        // the space is reserved at the video's real aspect on the very first frame, so scrolling
        // past it does not shove the chat around a beat later.
        if (aspect == null) aspect = videoAspectFile(cached)
        if (file != cached) file = cached
    }
    LaunchedEffect(url, file, attempt) {
        val f = file ?: run {
            if (client == null || cacheDir == null) { failed = true; return@LaunchedEffect }
            runCatchingCancellable { client.loadImageFile(url, sessionId, cacheDir) }.getOrNull()?.also { file = it }
                ?: run {
                    failed = true
                    if (attempt < 2) { delay(1500L * (attempt + 1)); attempt++ }
                    return@LaunchedEffect
                }
        }
        failed = false
        if (aspect == null) aspect = withContext(Dispatchers.IO) { videoAspectFile(f) }
        if (poster == null) {
            val p = StripCache.poster(f.path) ?: withContext(Dispatchers.IO) { videoPoster(f) }
            if (p != null) { poster = p; StripCache.putPoster(f.path, p) }
        }
        // Warm the scrub-preview strip now, while the row sits in the chat: by the time the
        // fullscreen player opens, its bubble already has frames on the very first touch
        // instead of extracting one under the finger (~1s on a single-keyframe clip).
        StripCache.warm(f.path)
    }
    val sized = Modifier.fillMaxWidth().aspectRatio((aspect ?: 16f / 9f).coerceIn(0.4f, 2.5f)).heightIn(max = 600.dp)
    val f = file
    if (f != null) {
        VideoPlayer(f, sized, poster = poster, onExpand = { onOpen(url, f) }, onLongPress = { onSave(f, mediaName(url, "mp4")) })
    } else if (failed) {
        Text(
            (if (alt.isNotBlank()) alt else "Video") + " (could not be shown) - tap to retry",
            color = Gray, fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 4.dp).clickable { failed = false; attempt++ },
        )
    } else {
        Box(sized.clip(RoundedCornerShape(10.dp)).background(SurfaceHigh))
    }
}

@Composable
private fun VideoPlayer(file: File, modifier: Modifier = Modifier, poster: ImageBitmap?, onExpand: (() -> Unit)? = null, onLongPress: (() -> Unit)? = null) {
    // A poster preview with a play affordance: tapping the video opens the fullscreen player (the
    // requested default), so there is no inline VideoView and no separate expand icon anymore.
    // Long-press opens the save-to-phone menu.
    val posterFade by animateFloatAsState(if (poster != null) 1f else 0f, tween(200), label = "poster fade")
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black)
            .combinedClickable(onClick = { onExpand?.invoke() }, onLongClick = { onLongPress?.invoke() })
    ) {
        if (poster != null) Image(poster, null, Modifier.fillMaxSize().alpha(posterFade), contentScale = ContentScale.Fit)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(56.dp))
        }
    }
}

/** Full-screen video player. TextureView (a SurfaceView lands in the wrong place inside a dialog
 *  window — that was the "picture on the top half, black underneath" bug), sized to the video's own
 *  aspect ratio and centered, with custom controls: play/pause and a scrubber that shows the frame
 *  at the touched second while dragging. Dismissing releases the player. */
@Composable
fun VideoFullscreenDialog(file: File, onDismiss: () -> Unit) {
    var videoAspect by remember(file) { mutableStateOf<Float?>(null) }
    LaunchedEffect(file) {
        videoAspect = withContext(Dispatchers.IO) { videoAspectFile(file) }
    }
    val context = LocalContext.current
    // ExoPlayer (media3), not android's MediaPlayer: MediaPlayer's seekTo is decode-bound and the
    // new frame only reached the surface ~half a second after a seek, so the picture visibly lagged
    // the scrubber. ExoPlayer lands a seek in tens of ms and survives rapid scrub seeks.
    val exo = remember(file) { ExoPlayer.Builder(context).build() }
    var playing by remember(file) { mutableStateOf(false) }
    var duration by remember(file) { mutableStateOf(0L) }
    var pos by remember(file) { mutableStateOf(0L) }
    var scrubbing by remember(file) { mutableStateOf(false) }
    var scrubPos by remember(file) { mutableStateOf(0L) }
    // Last frame any extraction landed: the bubble's last-resort image while the strip is cold.
    var preview by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    // Frames for the scrub bubble, keyed by time. These clips carry a single keyframe at t=0
    // (ffprobe-verified on the ComfyUI outputs), so fetching the frame at time t decodes forward
    // from 0 every time — far too slow to do per finger move. Pre-extract a strip once the
    // duration is known, ascending (early frames are cheap and land first), and the bubble snaps
    // to the nearest one; an on-demand top-up covers spots the strip hasn't reached yet.
    val strip = remember(file) { mutableStateMapOf<Long, ImageBitmap>() }
    // Seed from the shared cache (warmed from the inline chat row) and keep it topped up while
    // the player is open, so a first touch never waits on an extraction.
    LaunchedEffect(file) {
        while (true) {
            StripCache.seed(file.path).forEach { (t, bmp) -> if (!strip.containsKey(t)) strip[t] = bmp }
            kotlinx.coroutines.delay(250)
        }
    }
    LaunchedEffect(file, duration > 0L) {
        // Start warming the instant the player opens — waiting for STATE_READY left the first
        // second of a drag without a preview. Provisional length until the real one lands (the
        // key flip re-runs this); keys already extracted are skipped, so the re-run only extends.
        val dur = if (duration > 0L) duration else 12_000L
        val step = 750L
        val n = (dur / step).toInt().coerceIn(3, 19) + 1
        withContext(Dispatchers.IO) {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(file.path)
                // A single bad frame must not end the strip (that was "the preview works for the
                // first couple of seconds then disappears"): skip it and keep going, and stop at
                // the end of the file rather than at the frame count. runCatchingCancellable so nothing else
                // in here can silently kill the warmer either.
                runCatchingCancellable {
                    var t = 0L
                    var made = 0
                    while (t <= dur && made < n) {
                        if (!strip.containsKey(t)) {
                            val f = runCatchingCancellable { r.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull()
                            if (f != null) {
                                val bmp = filteredDownsample(f.width, f.height, 360) { sample ->
                                    android.graphics.Bitmap.createScaledBitmap(f, (f.width / sample).coerceAtLeast(1), (f.height / sample).coerceAtLeast(1), true)
                                }
                                if (bmp != null) {
                                    withContext(Dispatchers.Main) { strip[t] = bmp }
                                    StripCache.put(file.path, t, bmp)
                                    made++
                                }
                            }
                        }
                        t += step
                    }
                }
            } finally { runCatchingCancellable { r.release() } }
        }
    }
    // The strip frame nearest [posMs], or null when the strip hasn't come close enough to be
    // useful (then the on-demand extraction below is the bubble's source).
    fun stripFrameAt(posMs: Long): ImageBitmap? {
        val near = strip.keys.minByOrNull { abs(it - posMs) } ?: return null
        return if (abs(near - posMs) <= 500L) strip[near] else null
    }
    LaunchedEffect(file) {
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        exo.prepare()
        exo.playWhenReady = true
    }
    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && exo.duration > 0) duration = exo.duration
            }
        }
        exo.addListener(listener)
        onDispose { exo.removeListener(listener); exo.release() }
    }
    // Keep the scrubber in step with playback while it plays.
    LaunchedEffect(exo, playing) {
        while (playing) {
            pos = exo.currentPosition.coerceAtLeast(0L)
            kotlinx.coroutines.delay(250)
        }
    }
    // Frame under the finger. One loop for the whole drag — keyed on scrubbing alone, so finger
    // movement never cancels a pending extraction (the old per-position effect restarted on every
    // tick and its work was thrown away mid-drag, which is how the bubble went blank past the
    // first seconds). While the strip is cold it pulls the frame at ~150ms intervals into
    // `preview`, the bubble's last-resort image, and writes hits into the strip so every spot the
    // finger visits stays cached for later.
    var lastTopUp by remember(file) { mutableStateOf(0L) }
    LaunchedEffect(scrubbing) {
        if (!scrubbing) return@LaunchedEffect
        while (scrubbing) {
            val target = scrubPos
            if (stripFrameAt(target) == null) {
                val wait = 150L - (System.currentTimeMillis() - lastTopUp)
                if (wait > 0) kotlinx.coroutines.delay(wait)
                lastTopUp = System.currentTimeMillis()
                val bmp = withContext(Dispatchers.IO) { videoFrameAt(file, target) }
                if (bmp != null) { preview = bmp; strip[target] = bmp; StripCache.put(file.path, target, bmp) }
            }
            kotlinx.coroutines.delay(60)
        }
    }
    val density = LocalDensity.current
    // Default decorFitsSystemWindows on purpose: opting out made the back gesture land in the wrong
    // window (it took two swipes to dismiss) — the photo viewer, which dismisses on the first
    // swipe, uses the default.
    Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Fit the video inside the screen at its own aspect ratio, centered: letterbox
                // bars on whichever sides are left over, never a top-anchored picture.
                val a = (videoAspect ?: 16f / 9f).coerceIn(0.3f, 3f)
                val maxW = constraints.maxWidth.toFloat()
                val maxH = constraints.maxHeight.toFloat()
                var pw = maxW
                var ph = pw / a
                if (ph > maxH) { ph = maxH; pw = ph * a }
                // Pinch-zoom state: two fingers scale the picture around their centroid and pan it
                // while zoomed; a single finger keeps tapping to play/pause. The scale rides on the
                // TextureView's own view transforms, so the controls column stays put.
                var zoomScale by remember(file) { mutableFloatStateOf(1f) }
                var zoomOffset by remember(file) { mutableStateOf(Offset.Zero) }
                Box(
                    Modifier.align(Alignment.Center)
                        .size((pw / density.density).dp, (ph / density.density).dp)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            // TextureView, not SurfaceView: a SurfaceView lands in the wrong place
                            // inside a dialog window (the old top-half picture, black underneath).
                            val texture = android.view.TextureView(ctx)
                            exo.setVideoTextureView(texture)
                            texture
                        },
                        // The zoom lives on the view itself, not a Compose graphicsLayer: a layer
                        // transform over an AndroidView double-composites (the view hierarchy draws
                        // the picture at its layout spot AND the layer draws a transformed second
                        // copy: the "two images apart" zoom bug). View transforms scale the
                        // TextureView in the view system's own compositor: one copy, right place.
                        update = { tv ->
                            tv.scaleX = zoomScale
                            tv.scaleY = zoomScale
                            tv.translationX = zoomOffset.x
                            tv.translationY = zoomOffset.y
                        },
                    )
                    // Tap the picture to play/pause instantly; a second tap within 400ms at the same
                    // spot undoes that toggle and skips ∓5s instead (left/right half, YouTube-style).
                    // detectTapGestures would wait out the double-tap timeout before firing a single
                    // tap — a ~0.5s pause delay — so the two taps are told apart here directly.
                    Box(Modifier.fillMaxSize().pointerInput(pw, ph, maxW, maxH) {
                        awaitEachGesture {
                            var firstAt = 0L
                            var firstX = 0f
                            var firstY = 0f
                            // How far the zoomed picture may move before its edge leaves the screen.
                            fun clampZoom(o: Offset, s: Float): Offset {
                                val mx = max(0f, pw * s / 2f - maxW / 2f)
                                val my = max(0f, ph * s / 2f - maxH / 2f)
                                return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
                            }
                            fun spanOf(cs: List<androidx.compose.ui.input.pointer.PointerInputChange>): Float {
                                if (cs.size < 2) return 1f
                                val dx = cs[0].position.x - cs[1].position.x
                                val dy = cs[0].position.y - cs[1].position.y
                                return max(1f, kotlin.math.sqrt(dx * dx + dy * dy))
                            }
                            while (true) {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // Wait for the hand to lift FIRST. A second finger joining turns the
                                // rest of this gesture into a pinch: zoom around the centroid plus
                                // pan, consumed, and never read as a tap. The tap/double-tap decision
                                // happens at lift, so a pinch that starts with one finger down can
                                // never toggle playback (the "zooming pauses it" bug); for a quick
                                // tap the lift is the same instant the finger lands and leaves.
                                var secondJoined = false
                                var panned = false
                                var prev = down.position
                                var ev = awaitPointerEvent()
                                while (ev.changes.any { it.pressed }) {
                                    val pressed = ev.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        secondJoined = true
                                        var anchorC = pressed.fold(Offset.Zero) { a, c -> a + c.position } / pressed.size.toFloat()
                                        var anchorSpan = spanOf(pressed)
                                        var s = zoomScale
                                        var t = zoomOffset
                                        var pinching = true
                                        while (pinching) {
                                            ev = awaitPointerEvent()
                                            val p2 = ev.changes.filter { it.pressed }
                                            if (p2.size >= 2) {
                                                val c = p2.fold(Offset.Zero) { a, ch -> a + ch.position } / p2.size.toFloat()
                                                val spanNow = spanOf(p2)
                                                val z = (spanNow / anchorSpan).coerceAtLeast(0.001f)
                                                val ns = (s * z).coerceIn(1f, 6f)
                                                val zf = ns / s
                                                // Pinch math in view space: the view transform scales
                                                // around the picture's own center C, so holding the
                                                // content point under the centroid fixed while the
                                                // centroid moves gives t' = zf*t + (c - anchorC) +
                                                // (zf - 1)*(C - anchorC). Anchoring around the local
                                                // origin instead made the picture slide right as it
                                                // scaled (the "zooms in on the right" bug).
                                                val center = Offset(pw / 2f, ph / 2f)
                                                val dPan = c - anchorC
                                                val dCtr = center - anchorC
                                                val k = zf - 1f
                                                t = clampZoom(
                                                    Offset(
                                                        zf * t.x + dPan.x + k * dCtr.x,
                                                        zf * t.y + dPan.y + k * dCtr.y,
                                                    ),
                                                    ns,
                                                )
                                                s = ns
                                                anchorC = c
                                                anchorSpan = spanNow
                                            }
                                            zoomScale = s
                                            zoomOffset = t
                                            if (!ev.changes.any { it.pressed }) pinching = false
                                            else ev.changes.forEach { ch -> if (ch.pressed) ch.consume() }
                                        }
                                        break
                                    }
                                    // One finger while zoomed in: dragging pans the picture instead of
                                    // counting as a tap.
                                    val p = pressed.firstOrNull()?.position
                                    if (p != null && zoomScale > 1f) {
                                        val d = p - prev
                                        prev = p
                                        if ((p - down.position).getDistance() > 12f) {
                                            panned = true
                                            zoomOffset = clampZoom(zoomOffset + d, zoomScale)
                                        }
                                    }
                                    ev = awaitPointerEvent()
                                }
                                if (secondJoined) { firstAt = 0L; continue }
                                if (panned) { firstAt = 0L; continue }
                                val now = System.currentTimeMillis()
                                if (firstAt != 0L && now - firstAt in 0..400 &&
                                    abs(down.position.x - firstX) < 120f && abs(down.position.y - firstY) < 120f
                                ) {
                                    // Second tap: undo the toggle the first one made, then skip.
                                    exo.playWhenReady = !exo.playWhenReady
                                    // Skip from the UI's own position: right after a seek the player
                                    // may still report the old spot, which made the skip land
                                    // relative to where we came from.
                                    val cur = pos
                                    val delta = if (down.position.x < size.width / 2f) -5_000L else 5_000L
                                    val target = (cur + delta).coerceIn(0L, duration.coerceAtLeast(0L))
                                    exo.seekTo(target)
                                    pos = target
                                    firstAt = 0L
                                } else {
                                    exo.playWhenReady = !exo.playWhenReady
                                    firstAt = now
                                    firstX = down.position.x
                                    firstY = down.position.y
                                }
                            }
                        }
                    })
                }
            }
            // Controls: scrub preview bubble while dragging, then play/pause + time + slider.
            Column(
                Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                val pv = if (scrubbing) stripFrameAt(scrubPos) ?: preview else null
                if (pv != null) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(pv, null, Modifier.height(150.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Fit)
                        Text(fmtMs(scrubPos), color = Color.White, fontSize = 12.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Play/pause drawn on a Canvas in the app red: the old "⏸" text glyph isn't in
                    // Roboto, so it fell back to the emoji font and rendered in whatever color that
                    // font draws (orange on Kyle's phone) no matter what color was requested.
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).clickable { exo.playWhenReady = !exo.playWhenReady },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.size(20.dp)) {
                            val w = size.width
                            val h = size.height
                            if (playing) {
                                val barW = w * 0.3f
                                val r = CornerRadius(barW * 0.35f)
                                drawRoundRect(color = Red, topLeft = Offset.Zero, size = Size(barW, h), cornerRadius = r)
                                drawRoundRect(color = Red, topLeft = Offset(w - barW, 0f), size = Size(barW, h), cornerRadius = r)
                            } else {
                                val path = Path()
                                path.moveTo(w * 0.2f, 0f)
                                path.lineTo(w, h / 2f)
                                path.lineTo(w * 0.2f, h)
                                path.close()
                                drawPath(path, Red)
                            }
                        }
                    }
                    Text(fmtMs(if (scrubbing) scrubPos else pos), color = Color.White, fontSize = 12.sp)
                    // Custom scrubber: the Material slider's tap-to-seek sent playback back to the
                    // start instead of to the tapped point, so the track is drawn and handled
                    // directly — press, drag and tap all map x → time through the same path.
                    Box(
                        Modifier.weight(1f).height(36.dp).pointerInput(duration) {
                            if (duration > 0L) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    fun valueAt(x: Float): Long =
                                        ((x / size.width).coerceIn(0f, 1f) * duration).toLong()
                                    scrubbing = true
                                    scrubPos = valueAt(down.position.x)
                                    // These clips have one keyframe at t=0, so every seek decodes
                                    // forward from the start — a slow drag is one decode storm, and
                                    // the ~1s stall after release was the final seek restarting that
                                    // decode. Throttle live-seeks to ~4/s so each one can actually
                                    // finish, and remember the target so release can skip the seek
                                    // when the player is already decoding to (about) this spot: the
                                    // in-flight decode completes and playback resumes immediately.
                                    var lastLive = 0L
                                    var lastLiveTarget = -1L
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.first()
                                        if (!ch.pressed) break
                                        val v = valueAt(ch.position.x)
                                        if (v != scrubPos) {
                                            scrubPos = v
                                            val now = System.currentTimeMillis()
                                            if (now - lastLive > 250) { lastLive = now; lastLiveTarget = scrubPos; exo.seekTo(scrubPos) }
                                        }
                                        ch.consume()
                                    }
                                    if (lastLiveTarget < 0L || abs(lastLiveTarget - scrubPos) > 300L) exo.seekTo(scrubPos)
                                    pos = scrubPos
                                    scrubbing = false
                                }
                            }
                        }
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val w = size.width.toFloat()
                            val cy = size.height / 2f
                            val frac = ((if (scrubbing) scrubPos else pos).toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
                            val trackH = 3.dp.toPx()
                            val r = CornerRadius(trackH / 2f)
                            val top = Offset(0f, cy - trackH / 2f)
                            drawRoundRect(color = Color.White.copy(alpha = 0.25f), topLeft = top, size = Size(w, trackH), cornerRadius = r)
                            drawRoundRect(color = Red, topLeft = top, size = Size(w * frac, trackH), cornerRadius = r)
                            drawCircle(color = Red, radius = 7.dp.toPx(), center = Offset(w * frac, cy))
                        }
                    }
                    Text(fmtMs(duration), color = Color.White, fontSize = 12.sp)
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(Icons.Filled.Close, "Close", tint = Color.White)
            }
        }
    }
}

/** A sensible filename for a chat media url: its last path segment when it looks like a name,
 *  else a kind-based default. Windows paths use backslashes, so split on both. */
private fun mediaName(url: String, ext: String): String {
    val last = url.substringAfterLast('/').substringAfterLast('\\').substringBefore('?').substringBefore('#')
    return if (last.contains('.') && last.length <= 120) last else "media.$ext"
}

/** m:ss from milliseconds. */
private fun fmtMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/** Scrub-preview frames shared by file path. The inline chat row warms them while it sits in
 *  the transcript; the fullscreen player seeds from the cache at open, so the bubble shows on
 *  the very first touch instead of extracting a frame under the finger. Oldest paths evict
 *  past MAX_FILES; at most MAX_WARMING videos warm at once so scrolling the chat doesn't turn
 *  into a decode storm. */
private object StripCache {
    private const val STRIP_STEP_MS = 750L
    private const val MAX_FILES = 3
    private const val MAX_WARMING = 2
    private val warming = HashSet<String>()
    private val stripScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val order = ArrayDeque<String>()
    private val maps = HashMap<String, HashMap<Long, ImageBitmap>>()
    // Inline-row posters (maxEdge 1200), separate from the 360px scrub strip: the chat row shows
    // the poster full-width, so it keeps its own resolution. Bounded like the strips.
    private const val MAX_POSTERS = 6
    private val posters = HashMap<String, ImageBitmap>()
    private val posterOrder = ArrayDeque<String>()

    /** The cached inline poster for [path], if an earlier visit already decoded one. */
    fun poster(path: String): ImageBitmap? = synchronized(this) { posters[path] }

    fun putPoster(path: String, bmp: ImageBitmap) = synchronized(this) {
        posters[path] = bmp
        if (!posterOrder.contains(path)) posterOrder.addLast(path)
        while (posterOrder.size > MAX_POSTERS) posters.remove(posterOrder.removeFirst())
    }

    private fun mapFor(path: String): HashMap<Long, ImageBitmap> = synchronized(this) {
        maps.getOrPut(path) {
            order.addLast(path)
            while (order.size > MAX_FILES) maps.remove(order.removeFirst())
            HashMap()
        }
    }

    /** A copy of [path]'s warmed frames so far. */
    fun seed(path: String): Map<Long, ImageBitmap> = synchronized(this) { HashMap(mapFor(path)) }

    fun put(path: String, t: Long, bmp: ImageBitmap) = synchronized(this) { mapFor(path)[t] = bmp }

    /** Warm [path]'s frames in the background, skipping anything already cached. */
    fun warm(path: String) {
        synchronized(this) { if (warming.size >= MAX_WARMING || warming.contains(path)) return }
        warming.add(path)
        stripScope.launch {
            try {
                val dur = runCatchingCancellable {
                    val r0 = android.media.MediaMetadataRetriever()
                    try { r0.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L }
                    finally { runCatchingCancellable { r0.release() } }
                }.getOrNull() ?: 0L
                val bound = if (dur > 0L) dur else 12_000L
                val have = synchronized(this@StripCache) { HashMap(mapFor(path)) }
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(path)
                    var t = 0L
                    while (t <= bound) {
                        if (!have.containsKey(t)) {
                            val f = runCatchingCancellable { r.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull()
                            if (f != null) {
                                val bmp = filteredDownsample(f.width, f.height, 360) { sample ->
                                    android.graphics.Bitmap.createScaledBitmap(f, (f.width / sample).coerceAtLeast(1), (f.height / sample).coerceAtLeast(1), true)
                                }
                                if (bmp != null) { have[t] = bmp; put(path, t, bmp) }
                            }
                        }
                        t += STRIP_STEP_MS
                    }
                } finally { runCatchingCancellable { r.release() } }
            } finally { synchronized(this@StripCache) { warming.remove(path) } }
        }
    }
}

/** The frame at [timeMs] of [file], downsampled for a scrub-preview bubble. Call off the main thread.
 *  OPTION_CLOSEST, not OPTION_CLOSEST_SYNC: the generated clips have a single keyframe at t=0, so
 *  a sync snap returned frame 0 no matter where the finger was (the "bubble only shows one image"
 *  bug); CLOSEST decodes forward to the exact frame. */
private fun videoFrameAt(file: File, timeMs: Long, maxEdge: Int = 360): ImageBitmap? = runCatchingCancellable {
    val r = android.media.MediaMetadataRetriever()
    try {
        r.setDataSource(file.path)
        val f = r.getFrameAtTime(timeMs * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
            ?: return@runCatchingCancellable null
        filteredDownsample(f.width, f.height, maxEdge) { sample ->
            android.graphics.Bitmap.createScaledBitmap(f, (f.width / sample).coerceAtLeast(1), (f.height / sample).coerceAtLeast(1), true)
        }
    } finally { runCatchingCancellable { r.release() } }
}.getOrNull()

@Composable
fun MarkdownText(
    text: String,
    color: Color = OffWhite,
    fontSize: TextUnit = 15.sp,
    onLink: ((String) -> Unit)? = null,
    imageClient: BridgeClient? = null,
    imageSessionId: String = "",
    imageCacheDir: File? = null,
    onOpenImage: suspend (url: String, file: File?) -> Boolean = { _, _ -> false },
    onOpenVideo: (url: String, file: File) -> Unit = { _, _ -> },
    onSaveMedia: (file: File?, bytes: ByteArray?, name: String) -> Unit = { _, _, _ -> },
    live: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    // One renderer for both paths: a block's style is decided once it is parsed, and the
    // measure-time pin in SessionScreen places the grown item in the same frame, so a
    // style landing is no longer the dip it used to be under coroutine pins.
    @Composable
    fun renderBlock(b: Block) {
            when (b) {
                is Block.Paragraph -> InlineMd(b.text, onLink, color, fontSize, lineHeight = fontSize * 1.4f)
                is Block.Heading -> InlineMd(
                    b.text, onLink, color,
                    fontSize = when (b.level) { 1 -> fontSize * 1.35f; 2 -> fontSize * 1.2f; else -> fontSize * 1.05f },
                    fontWeight = FontWeight.Bold,
                )
                is Block.Bullet -> Row(Modifier.padding(start = (b.indent * 14).dp)) {
                    Text(b.marker, color = Gray, fontSize = fontSize, modifier = Modifier.width(if (b.marker == "•") 16.dp else 24.dp))
                    InlineMd(b.text, onLink, color, fontSize, lineHeight = fontSize * 1.4f)
                }
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(Gray.copy(alpha = 0.5f)))
                    InlineMd(b.text, onLink, Gray, fontSize, modifier = Modifier.padding(start = 8.dp), fontStyle = FontStyle.Italic)
                }
                is Block.Code -> Box(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier.fillMaxWidth().background(Color(0xFF161616), RoundedCornerShape(6.dp))
                            .horizontalScroll(rememberScrollState()).padding(10.dp).padding(end = 28.dp),
                    ) {
                        Text(b.text, color = color, fontFamily = Mono, fontSize = 12.sp, lineHeight = 16.sp, softWrap = false)
                    }
                    // Copy overlay (Kyle's spec): grabs the whole code block so a snippet can be
                    // pasted straight into an email or the editor. Sits over the top-right corner;
                    // the end padding keeps the last code line from hiding under it when scrolled.
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(b.text)) },
                        modifier = Modifier.align(Alignment.TopEnd).size(26.dp),
                    ) {
                        Icon(Icons.Filled.ContentCopy, "Copy code", tint = Gray, modifier = Modifier.size(14.dp))
                    }
                }
                is Block.Table -> {
                    val cols = maxOf(b.header.size, b.rows.maxOfOrNull { it.size } ?: 0, 1)
                    fun padded(cells: List<String>): List<String> = if (cells.size == cols) cells else cells + List(cols - cells.size) { "" }
                    Column(Modifier.fillMaxWidth().background(Color(0xFF161616), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 4.dp)) {
                        if (b.header.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                padded(b.header).forEach { cell ->
                                    InlineMd(cell, onLink, color, fontSize * 0.92f, modifier = Modifier.weight(1f).padding(horizontal = 5.dp), fontWeight = FontWeight.Bold)
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Gray.copy(alpha = 0.35f)))
                        }
                        b.rows.forEachIndexed { idx, r ->
                            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Gray.copy(alpha = 0.12f)))
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                padded(r).forEach { cell ->
                                    InlineMd(cell, onLink, color, fontSize * 0.92f, modifier = Modifier.weight(1f).padding(horizontal = 5.dp))
                                }
                            }
                        }
                    }
                }
                is Block.Image -> MarkdownImage(b.alt, b.url, imageClient, imageSessionId, imageCacheDir, onOpenImage) { f, bytes, name -> onSaveMedia(f, bytes, name) }
                is Block.ViewedImage -> ViewedImageChip(b.name, b.url, imageClient, imageSessionId, imageCacheDir, onOpenImage)
                is Block.Video -> MarkdownVideo(b.alt, b.url, imageClient, imageSessionId, imageCacheDir, onOpenVideo) { f, name -> onSaveMedia(f, null, name) }
                Block.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(SurfaceHigh))
            }
    }
    // While streaming, render the whole text through parseBlocks, trailing partial
    // block included (1.6.129): the old blank-line split flipped the trailing block
    // from plain Text to markdown (heading/bullet/quote heights) the moment a blank
    // line arrived, and that height change was a jitter source. The parser already
    // degrades what is incomplete: unterminated code fences stay paragraph text, and
    // inlineMarkdown leaves unclosed **, backticks and [ literal, so a partial
    // construct measures the same as plain text until it completes. Only genuine
    // block boundaries (fence close, table delimiter) still change style, once.
    // A trailing image/video block stays as source text while live: its URL is still
    // streaming in, and rendering it would fire fetches against half-typed URLs.
    if (live) {
        val blocks = remember(text) { parseBlocks(text) }
        val last = blocks.lastOrNull()
        val head = if (last is Block.Image || last is Block.Video) blocks.dropLast(1) else blocks
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            head.forEach { renderBlock(it) }
            when (last) {
                is Block.Image -> Text("![${last.alt}](${last.url})", color = color, fontSize = fontSize, lineHeight = fontSize * 1.4f)
                is Block.Video -> Text("![${last.alt}](${last.url})", color = color, fontSize = fontSize, lineHeight = fontSize * 1.4f)
                else -> Unit
            }
        }
        return
    }
    val blocks = remember(text) { parseBlocks(text) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { renderBlock(it) }
    }
}
