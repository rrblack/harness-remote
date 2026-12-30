package dev.kyleporter.harnessremote.ui

import dev.kyleporter.harnessremote.net.EditedFile
import dev.kyleporter.harnessremote.net.EditedHunk
import dev.kyleporter.harnessremote.net.EditedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptSeedTest {

    @Test fun dumpSeedKeepsNewestItemsUnderCharBudget() {
        val items = (1..12).map { Item.Assistant("a$it", "msg $it " + "x".repeat(120), it.toLong()) }
        val json = TranscriptCache.dumpSeed(items, maxChars = 700, maxItems = 100)
        assertNotNull(json)
        val parsed = TranscriptCache.parse(json!!)
        assertNotNull(parsed)
        parsed!!
        assertTrue("expected trimming, got ${parsed.size}", parsed.size in 1 until items.size)
        // Oldest items drop off first; the newest item always survives, in the original order.
        assertEquals(items.takeLast(parsed.size), parsed)
        assertEquals("a12", parsed.last().key)
        assertTrue("dump must respect the char budget", json.length <= 700)
    }

    @Test fun dumpSeedHonorsItemCountBudget() {
        val items = (1..20).map { Item.Assistant("a$it", "m$it", it.toLong()) }
        val json = TranscriptCache.dumpSeed(items, maxChars = 1_000_000, maxItems = 5)
        val parsed = TranscriptCache.parse(json!!)!!
        assertEquals((16..20).map { "a$it" }, parsed.map { it.key })
    }

    @Test fun dumpSeedAlwaysKeepsNewestItemEvenWhenItAloneExceedsBudget() {
        val items = listOf(Item.Assistant("a1", "x".repeat(5000), 1))
        val json = TranscriptCache.dumpSeed(items, maxChars = 50, maxItems = 1)
        assertNotNull(json)
        assertEquals(items, TranscriptCache.parse(json!!))
    }

    @Test fun dumpSeedOfEmptyListIsNull() {
        assertNull(TranscriptCache.dumpSeed(emptyList()))
    }

    @Test fun dumpSeedRoundTripsEveryItemKind() {
        val items = listOf(
            Item.User(
                "u1", "hi", steer = false, queued = false, thumbs = emptyList(), interrupt = false,
                files = listOf("a.txt"), fileSizes = listOf(12L), photos = listOf("p1"), seq = 7, entryId = "e1", ts = 100,
                cid = "cid-1",
            ),
            Item.EditedFiles(
                "ef1",
                listOf(
                    EditedFile(
                        "a.kt", 3, 1,
                        listOf(
                            EditedHunk(
                                1, 1, false,
                                listOf(EditedLine("add", "val x = 1", listOf(4 to 11)), EditedLine("ctx", "val y = 2")),
                            ),
                        ),
                    ),
                ),
            ),
            Item.SideChat("sc1", "side1", "Side chat"),
            Item.Review("r1", "allow", "safe"),
            Item.Output("o1", "raw output", true),
            Item.Note("n1", "Interrupted", false),
            Item.Assistant("a1", "answer", 200),
            Item.Thinking("k1", "thinking", 300, 400, done = true),
            Item.Tool(
                "t1", "tid1", nested = false, name = "shell_command", summary = "ls", result = "ok",
                isError = false, durationMs = 12, argsJson = "{}", suppressed = false, preparing = false,
                review = Item.Review("r2", "deny", "no"),
            ),
            Item.Ask("q1", "ask1", "select", "Title", "msg", listOf("A", "B"), "type here", "A", listOf("", "type here")),
        )
        val json = TranscriptCache.dumpSeed(items, maxChars = 1_000_000, maxItems = 100)
        assertEquals(items, TranscriptCache.parse(json!!))
    }
}
