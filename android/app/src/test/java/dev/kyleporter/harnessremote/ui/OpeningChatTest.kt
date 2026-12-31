package dev.kyleporter.harnessremote.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opening a chat from the Chats overview: bar delay, wait cap and the instant-open rule (1.6.219). */
class OpeningChatTest {
    private val idle: OpeningState = OpeningState.Idle
    private val opening = OpeningState.Opening(startedAt = 1_000L)

    @Test fun idleShowsNoBarAndNeverExpires() {
        assertFalse(openingBarShown(idle, 1_000L))
        assertFalse(openingBarShown(idle, 1_000L + OPENING_BAR_DELAY_MS))
        assertFalse(openingBarShown(idle, Long.MAX_VALUE))
        assertFalse(openingWaitExpired(idle, Long.MAX_VALUE))
    }

    @Test fun barWaitsForTheFlashDelayAfterTheTap() {
        assertFalse(openingBarShown(opening, 1_000L))
        assertFalse(openingBarShown(opening, 1_000L + OPENING_BAR_DELAY_MS - 1))
        assertTrue(openingBarShown(opening, 1_000L + OPENING_BAR_DELAY_MS))
        assertTrue(openingBarShown(opening, 1_000L + 5_000L))
    }

    @Test fun waitCapEndsTheOverviewWaitAndHandsOverToTheChatScreen() {
        assertFalse(openingWaitExpired(opening, 1_000L))
        assertFalse(openingWaitExpired(opening, 1_000L + OPENING_WAIT_CAP_MS - 1))
        assertTrue(openingWaitExpired(opening, 1_000L + OPENING_WAIT_CAP_MS))
    }

    @Test fun barIsUpWellBeforeTheWaitCap() {
        // A slow open shows the bar the whole time up to the cap; then the chat screen takes over.
        assertTrue(OPENING_BAR_DELAY_MS < OPENING_WAIT_CAP_MS)
        assertTrue(openingBarShown(opening, 1_000L + OPENING_BAR_DELAY_MS))
        assertTrue(openingWaitExpired(opening, 1_000L + OPENING_WAIT_CAP_MS))
    }

    @Test fun onlyAChatAlreadyInMemoryOrSyncedOpensWithoutTheBar() {
        assertTrue(chatOpensInstantly(hasEvents = true, synced = false))
        assertTrue(chatOpensInstantly(hasEvents = false, synced = true))
        assertTrue(chatOpensInstantly(hasEvents = true, synced = true))
        // Nothing in memory and no history synced: the open waits under the bar.
        assertFalse(chatOpensInstantly(hasEvents = false, synced = false))
    }

    @Test fun bionicChatStillReplayingWaitsEvenWithEventsInMemory() {
        // The bridge says the replay is still running (false): the open waits under the bar.
        assertFalse(chatOpensInstantly(hasEvents = true, synced = true, replayed = false))
        assertFalse(chatOpensInstantly(hasEvents = false, synced = false, replayed = false))
        // Replay done (true): the normal rule applies.
        assertTrue(chatOpensInstantly(hasEvents = true, synced = false, replayed = true))
        assertTrue(chatOpensInstantly(hasEvents = false, synced = true, replayed = true))
        assertFalse(chatOpensInstantly(hasEvents = false, synced = false, replayed = true))
        // An older bridge that does not report the flag (null, or a plain session): normal rule.
        assertTrue(chatOpensInstantly(hasEvents = true, synced = true, replayed = null))
        assertFalse(chatOpensInstantly(hasEvents = false, synced = false, replayed = null))
    }
}
