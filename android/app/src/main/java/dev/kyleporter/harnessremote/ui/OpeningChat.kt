package dev.kyleporter.harnessremote.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.kyleporter.harnessremote.net.BridgeClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// Opening a chat from the Chats overview (1.6.219): the same thin red bar the Projects tab shows
// while a project chat is being opened. The overview keeps the bar up while the chat is prepared
// (the Bionic attach for a desktop-only row, the history subscribe for a bridge row whose events
// are not in memory yet, or the bridge's Bionic history replay still landing) and then moves to
// the chat screen once it can paint. Every timing rule lives here as plain functions so it can be
// unit tested without Compose.

/** The top bar stays hidden this long after the tap, so a chat that opens quickly never flashes it. */
internal const val OPENING_BAR_DELAY_MS = 120L

/** Longest the overview waits for a chat's history before opening the chat screen anyway; the chat
 *  screen's own loader, retry loop and error snackbar take over from there. */
internal const val OPENING_WAIT_CAP_MS = 10_000L

/** One open from the overview: idle (nothing tapped or the open already handed over), or in flight
 *  since [Opening.startedAt] (uptime ms). */
internal sealed interface OpeningState {
    data object Idle : OpeningState
    data class Opening(val startedAt: Long) : OpeningState
}

/** Whether the top loading bar should be painted at [now] for [state]: an open in flight that has
 *  lasted at least the flash delay. */
internal fun openingBarShown(state: OpeningState, now: Long): Boolean =
    state is OpeningState.Opening && now - state.startedAt >= OPENING_BAR_DELAY_MS

/** Whether an open in flight at [now] has waited long enough for the chat's history and should hand
 *  over to the chat screen, whose own loader and retry loop continue from there. */
internal fun openingWaitExpired(state: OpeningState, now: Long): Boolean =
    state is OpeningState.Opening && now - state.startedAt >= OPENING_WAIT_CAP_MS

/**
 * A chat tapped in the overview opens at once, with no bar, only when nothing it still needs is on
 * its way: its events are already in memory (visible rows are prefetched) or its history is synced,
 * and a Bionic chat is not still replaying in the bridge. [replayed] is the bridge's flag: true =
 * the Bionic history is in the transcript, false = the replay is still running, null = not a
 * Bionic chat or an older bridge that does not report it.
 */
internal fun chatOpensInstantly(hasEvents: Boolean, synced: Boolean, replayed: Boolean? = null): Boolean =
    (hasEvents || synced) && replayed != false

/** The thin red indeterminate bar at the top of a list while a chat is being opened. The Projects
 *  tab and the Chats overview both use this one, so the two feel the same. */
@Composable
fun OpeningProgressBar(modifier: Modifier = Modifier) {
    LinearProgressIndicator(modifier.fillMaxWidth(), color = Red)
}

/** The bridge's replay flag for [id]: the live sessions list wins over the bionic-open reply. */
private fun bionicReplayedNow(client: BridgeClient, id: String, fromReply: Boolean?): Boolean? =
    client.sessions.value.firstOrNull { it.id == id }?.bionicReplayed ?: fromReply

/**
 * Waits, bounded by [OPENING_WAIT_CAP_MS] from the tap, until [id] can paint in the chat screen:
 * its history subscribed, and (for a Bionic chat whose bridge reports the flag) the driver's replay
 * landed, which can take seconds after the attach session exists. A failed subscribe or an expired
 * wait falls through silently: the chat screen's own subscribe loop retries with backoff and
 * reports the error there. [replayedFromReply] carries the bionic-open reply's flag (the new
 * session may not be in the sessions list yet).
 */
internal suspend fun awaitChatHistory(client: BridgeClient, id: String, opening: OpeningState.Opening, replayedFromReply: Boolean? = null) {
    if (chatOpensInstantly(client.events(id).value.isNotEmpty(), client.isSynced(id), bionicReplayedNow(client, id, replayedFromReply))) return
    val remaining = { (OPENING_WAIT_CAP_MS - (SystemClock.uptimeMillis() - opening.startedAt)).coerceAtLeast(0L) }
    val forSubscribe = remaining()
    if (forSubscribe > 0) withTimeoutOrNull(forSubscribe) { runCatchingCancellable { client.subscribe(id) } }
    // The attach session answers subscribe before its Bionic history has been replayed; wait for
    // the bridge's replay flag to flip so the chat opens with the transcript already in place.
    if (bionicReplayedNow(client, id, replayedFromReply) == false) {
        val forReplay = remaining()
        if (forReplay > 0) withTimeoutOrNull(forReplay) { client.sessions.first { list -> list.any { it.id == id && it.bionicReplayed == true } } }
    }
}
