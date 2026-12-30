package dev.kyleporter.harnessremote.ui

import dev.kyleporter.harnessremote.net.BionicChat
import dev.kyleporter.harnessremote.net.BionicProject
import dev.kyleporter.harnessremote.net.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

internal fun testBridgeRow(
    id: String = "s1",
    title: String = "Chat",
    harness: String = "bionic",
    model: String = "Muse-Glimmer-1.5-30B via Basalt",
    state: String = "idle",
    updatedAt: Long = 1000L,
    cwd: String = "C:\\Users\\Kyle\\workspace",
    preview: String = "",
    summary: String = "",
    reply: String = "",
    provider: String = "",
    thinking: String = "",
    bionicProject: String = "",
    bionicSession: String = "",
) = ChatRow.Bridge(
    key = id,
    s = SessionSummary(
        id = id, title = title, harness = harness, cwd = cwd, model = model, provider = provider,
        thinking = thinking, permissions = "", review = false, reviewModel = "",
        createdAt = updatedAt, updatedAt = updatedAt, turns = 0, state = state, runningSince = 0,
        seq = 0, preview = preview, summary = summary, reply = reply,
        bionicProject = bionicProject, bionicSession = bionicSession,
    ),
)

internal fun testDesktopRow(
    id: String = "d1",
    title: String = "Chat",
    model: String = "Muse-Glimmer-1.5-30B via Basalt",
    updatedAt: Long = 1000L,
    projectId: String = "p1",
    projectName: String = "No Project",
    effort: String = "xhigh",
    running: Boolean = false,
) = ChatRow.Desktop(
    key = "d:$id", title = title, subtitle = "", updatedAt = updatedAt,
    project = BionicProject(projectId, projectName),
    chat = BionicChat(id, title, model, updatedAt, effort, running),
)

class ChatFilterTest {

    @Test fun runningChatsAlwaysPinToTopUnderEverySort() {
        val rows = listOf(
            testBridgeRow(id = "a", title = "Alpha", updatedAt = 300),
            testBridgeRow(id = "b", title = "Zeta", state = "running", updatedAt = 100),
            testBridgeRow(id = "c", title = "Beta", updatedAt = 200),
            testBridgeRow(id = "d", title = "Omega", state = "running", updatedAt = 50),
        )
        fun titles(sort: ChatSortOrder) =
            rows.applyChatFilter(ChatFilter(sortMode = sort), now = 1000).map { it.rowTitle() }

        assertEquals(listOf("Zeta", "Omega", "Alpha", "Beta"), titles(ChatSortOrder.Newest))
        assertEquals(listOf("Omega", "Zeta", "Beta", "Alpha"), titles(ChatSortOrder.Oldest))
        assertEquals(listOf("Omega", "Zeta", "Alpha", "Beta"), titles(ChatSortOrder.Title))
    }

    @Test fun searchMatchesTitleModelProviderFolderAndSummary() {
        val row = testBridgeRow(
            title = "Fix login bug",
            model = "Muse-Glimmer",
            provider = "basalt",
            cwd = "C:\\Users\\Kyle\\workspace",
            preview = "previewword",
            summary = "summaryword",
            reply = "replyword",
        )
        fun matches(q: String) = listOf(row).applyChatFilter(ChatFilter(query = q), now = 0).size == 1

        assertTrue(matches("fix LOGIN"))
        assertTrue(matches("muse-glimmer"))
        assertTrue(matches("basalt"))
        assertTrue(matches("workspace"))
        assertTrue(matches("previewword"))
        assertTrue(matches("summaryword"))
        assertTrue(matches("replyword"))
        assertTrue(matches("  bug  "))
        assertFalse(matches("nothing-matches"))
    }

    @Test fun searchOnDesktopRowMatchesTitleModelEffortAndProject() {
        val row = testDesktopRow(title = "Open weights", model = "Muse", effort = "xhigh", projectName = "Android Pai App")
        fun matches(q: String) = listOf(row).applyChatFilter(ChatFilter(query = q), now = 0).size == 1

        assertTrue(matches("open weights"))
        assertTrue(matches("muse"))
        assertTrue(matches("xhigh"))
        assertTrue(matches("android pai"))
        assertFalse(matches("missing"))
    }

    @Test fun modelHarnessProjectAndStateFiltersCombine() {
        val b1 = testBridgeRow(id = "b1", model = "Muse", state = "running", bionicProject = "p1")
        val b2 = testBridgeRow(id = "b2", model = "Qwen", state = "idle", bionicProject = "p2")
        val b3 = testBridgeRow(id = "b3", harness = "pi", model = "Qwen coder", state = "idle")
        val d1 = testDesktopRow(id = "d1", model = "Muse", projectId = "d49037d8", projectName = "No Project")
        val rows = listOf(b1, b2, b3, d1)

        // Desktop row keys are "d:<id>" in the test factory ("d:<project>:<chat>" in the app); ids() strips it back to the id.
        fun ids(filter: ChatFilter) = rows.applyChatFilter(filter, 0).map { it.key.removePrefix("d:") }
        assertEquals(listOf("b1", "d1"), ids(ChatFilter(model = "Muse")))
        assertEquals(listOf("b1", "b2", "d1"), ids(ChatFilter(harness = "bionic")))
        assertEquals(listOf("b2"), ids(ChatFilter(project = "p2")))
        assertEquals(listOf("b1"), ids(ChatFilter(states = setOf("running"))))
        assertEquals(listOf("b2", "b3", "d1"), ids(ChatFilter(states = setOf("idle", "exited"))))
        assertEquals(4, rows.applyChatFilter(ChatFilter(), 0).size)
        assertEquals(listOf("d1"), ids(ChatFilter(harness = "bionic", model = "Muse", states = setOf("idle"))))
    }

    @Test fun dateRangesFilterByLocalTime() {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val todayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        val today = now
        val yesterday = todayStart - 3600_000L
        val threeDaysAgo = now - 3 * 86_400_000L
        val twentyDaysAgo = now - 20 * 86_400_000L
        val old = now - 60 * 86_400_000L
        val rows = listOf(
            testBridgeRow(id = "today", updatedAt = today),
            testBridgeRow(id = "yesterday", updatedAt = yesterday),
            testBridgeRow(id = "week", updatedAt = threeDaysAgo),
            testBridgeRow(id = "month", updatedAt = twentyDaysAgo),
            testBridgeRow(id = "old", updatedAt = old),
            testBridgeRow(id = "zero", updatedAt = 0L),
        )
        fun ids(range: WhenRange) =
            rows.applyChatFilter(ChatFilter(dateRange = range), now).map { it.key }.toSet()

        assertEquals(setOf("today", "yesterday", "week", "month", "old", "zero"), ids(WhenRange.All))
        assertEquals(setOf("today"), ids(WhenRange.Today))
        assertEquals(setOf("yesterday"), ids(WhenRange.Yesterday))
        assertTrue(ids(WhenRange.Last7Days).containsAll(listOf("today", "yesterday", "week")))
        assertFalse("old" in ids(WhenRange.Last7Days))
        assertTrue(ids(WhenRange.Last30Days).containsAll(listOf("today", "yesterday", "week", "month")))
        assertFalse("old" in ids(WhenRange.Last30Days))
        assertFalse("zero" in ids(WhenRange.Last30Days))
    }

    @Test fun zeroTimestampOnlyMatchesAllTime() {
        val now = System.currentTimeMillis()
        for (range in WhenRange.values()) {
            assertEquals(range == WhenRange.All, chatDateRangeMatches(range, 0L, now))
        }
    }

    @Test fun activeCountCountsEachFilterKindOnce() {
        val none = ChatFilter()
        assertFalse(none.isActive)
        assertEquals(0, none.activeCount)
        assertFalse(ChatFilter(query = "   ").isActive)

        assertEquals(1, ChatFilter(query = "x").activeCount)
        assertEquals(1, ChatFilter(dateRange = WhenRange.Today).activeCount)
        assertEquals(1, ChatFilter(model = "m").activeCount)
        assertEquals(1, ChatFilter(harness = "bionic").activeCount)
        assertEquals(1, ChatFilter(project = "p").activeCount)
        assertEquals(1, ChatFilter(states = setOf("running")).activeCount)
        assertEquals(1, ChatFilter(sortMode = ChatSortOrder.Oldest).activeCount)

        val all = ChatFilter(
            query = "x", dateRange = WhenRange.Last7Days, model = "m", harness = "bionic",
            project = "p", states = setOf("idle"), sortMode = ChatSortOrder.Title,
        )
        assertTrue(all.isActive)
        assertEquals(7, all.activeCount)
    }

    @Test fun toggleInAddsAndRemoves() {
        assertEquals(setOf("a"), toggleIn(emptySet<String>(), "a"))
        assertEquals(setOf("a", "b"), toggleIn(setOf("a"), "b"))
        assertEquals(emptySet<String>(), toggleIn(setOf("a"), "a"))
    }

    @Test fun rowHelpersReadTheRightFields() {
        val bridge = testBridgeRow(id = "s1", title = "", harness = "bionic", model = "Muse", state = "", updatedAt = 42, bionicProject = "p9")
        assertEquals("Untitled chat", bridge.rowTitle())
        assertEquals(42L, bridge.rowUpdatedAt())
        assertEquals("Muse", bridge.rowModel())
        assertEquals("bionic", bridge.rowHarness())
        assertEquals("p9", bridge.rowProjectId())
        assertEquals("idle", bridge.rowStateKey())

        val desktop = testDesktopRow(id = "d1", title = "Title", model = "M2", updatedAt = 7, projectId = "px", running = true)
        assertEquals("Title", desktop.rowTitle())
        assertEquals(7L, desktop.rowUpdatedAt())
        assertEquals("M2", desktop.rowModel())
        assertEquals("bionic", desktop.rowHarness())
        assertEquals("px", desktop.rowProjectId())
        assertEquals("running", desktop.rowStateKey())
        assertEquals("idle", testDesktopRow(running = false).rowStateKey())
    }
}
