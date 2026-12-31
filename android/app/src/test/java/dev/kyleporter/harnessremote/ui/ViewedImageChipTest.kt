package dev.kyleporter.harnessremote.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Viewed Image chip's tap -> loading -> slow -> opened/failed state machine (1.6.213). */
class ViewedImageChipTest {

    @Test fun tapStartsLoadingAndRepeatedTapsAreIgnored() {
        val loading = viewedChipNext(ViewedChipState.Idle, ViewedChipEvent.Tap)
        assertEquals(ViewedChipState.Loading, loading)
        // A second tap while the fetch is out must not start another download of the same file.
        assertEquals(ViewedChipState.Loading, viewedChipNext(loading, ViewedChipEvent.Tap))
    }

    @Test fun slowTickMovesLoadingToSlowAndTapsStayIgnoredWhileSlow() {
        val loading = viewedChipNext(ViewedChipState.Idle, ViewedChipEvent.Tap)
        val slow = viewedChipNext(loading, ViewedChipEvent.SlowTick)
        assertEquals(ViewedChipState.Slow, slow)
        assertEquals(ViewedChipState.Slow, viewedChipNext(slow, ViewedChipEvent.Tap))
        assertEquals(ViewedChipState.Slow, viewedChipNext(slow, ViewedChipEvent.SlowTick))
    }

    @Test fun slowTickDoesNothingOutsideLoading() {
        assertEquals(ViewedChipState.Idle, viewedChipNext(ViewedChipState.Idle, ViewedChipEvent.SlowTick))
        assertEquals(ViewedChipState.Failed, viewedChipNext(ViewedChipState.Failed, ViewedChipEvent.SlowTick))
    }

    @Test fun openedViewerReturnsTheChipToIdle() {
        val loading = viewedChipNext(ViewedChipState.Idle, ViewedChipEvent.Tap)
        assertEquals(ViewedChipState.Idle, viewedChipNext(loading, ViewedChipEvent.Fetched(opened = true)))
        // Finishing after the row already turned amber still resets it.
        val slow = viewedChipNext(loading, ViewedChipEvent.SlowTick)
        assertEquals(ViewedChipState.Idle, viewedChipNext(slow, ViewedChipEvent.Fetched(opened = true)))
    }

    @Test fun failedFetchOrOpenShowsRetryAndTapRetries() {
        val loading = viewedChipNext(ViewedChipState.Idle, ViewedChipEvent.Tap)
        val failed = viewedChipNext(loading, ViewedChipEvent.Fetched(opened = false))
        assertEquals(ViewedChipState.Failed, failed)
        assertEquals(ViewedChipState.Loading, viewedChipNext(failed, ViewedChipEvent.Tap))
        // A fetch that timed out after the slow state ends in the same retry row.
        val slow = viewedChipNext(loading, ViewedChipEvent.SlowTick)
        assertEquals(ViewedChipState.Failed, viewedChipNext(slow, ViewedChipEvent.Fetched(opened = false)))
    }
}
