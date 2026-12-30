package dev.kyleporter.harnessremote.ui

import dev.kyleporter.harnessremote.net.BridgeEvent
import dev.kyleporter.harnessremote.net.EditedFile
import dev.kyleporter.harnessremote.net.EditedHunk
import dev.kyleporter.harnessremote.net.EditedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionItemsTest {

    // ---------------------------------------------------------------- helpers

    private fun ev(
        seq: Long,
        kind: String,
        text: String = "",
        ts: Long = seq * 1000,
        code: Int? = null,
        tool: String = "",
        toolId: String = "",
        isError: Boolean = false,
        durationMs: Long = 0,
        askId: String = "",
        options: List<String> = emptyList(),
        placeholder: String = "",
        verdict: String = "",
        sideChat: String = "",
        args: String = "",
        editedFiles: List<EditedFile> = emptyList(),
        cid: String = "",
    ) = BridgeEvent(
        seq = seq, ts = ts, kind = kind, text = text, code = code, tool = tool, toolId = toolId,
        isError = isError, durationMs = durationMs, askId = askId, options = options,
        placeholder = placeholder, verdict = verdict, sideChat = sideChat, args = args,
        editedFiles = editedFiles, cid = cid,
    )

    private fun editedFile(path: String, additions: Int = 1, deletions: Int = 0, hunks: Int = 1) = EditedFile(
        path, additions, deletions,
        List(hunks) { i -> EditedHunk(oldStart = i * 10 + 1, newStart = i * 10 + 1, truncated = false, lines = listOf(EditedLine("add", "line $i"))) },
    )

    // ---------------------------------------------------------------- splitThinkTags

    @Test fun plainTextBecomesOneAssistantPart() {
        assertEquals(listOf(Item.Assistant("k.a0", "hello", 5)), splitThinkTags("k", "hello", 5))
    }

    @Test fun closingTagAloneMakesEverythingBeforeItThinking() {
        val items = splitThinkTags("k", "reasoning\n</think>answer", 5)
        assertEquals(2, items.size)
        val t = items[0] as Item.Thinking
        assertEquals("k.k0", t.key)
        assertEquals("reasoning", t.text)
        assertTrue(t.done)
        val a = items[1] as Item.Assistant
        assertEquals("k.a0", a.key)
        assertEquals("answer", a.text)
    }

    @Test fun unclosedOpenTagKeepsAssistantKeyStableAndThinkingOpen() {
        val items = splitThinkTags("k", "before<think>still thinking", 5)
        assertEquals(2, items.size)
        assertEquals(Item.Assistant("k.a0", "before", 5), items[0])
        val t = items[1] as Item.Thinking
        assertEquals("k.k0", t.key)
        assertEquals("still thinking", t.text)
        assertFalse(t.done)
    }

    @Test fun openAndCloseTagsNumberAssistantAndThinkingPartsIndependently() {
        val items = splitThinkTags("k", "a<think>b</think>c<think>d</think>e", 5)
        assertEquals(
            listOf("a0:Assistant:a", "k0:Thinking:b", "a1:Assistant:c", "k1:Thinking:d", "a2:Assistant:e"),
            items.map { item ->
                when (item) {
                    is Item.Assistant -> "${item.key.removePrefix("k.")}:Assistant:${item.text}"
                    is Item.Thinking -> "${item.key.removePrefix("k.")}:Thinking:${item.text}"
                    else -> "other"
                }
            },
        )
    }

    @Test fun thinkTagsAreCaseInsensitiveAndBlankPartsAreDropped() {
        val items = splitThinkTags("k", "  <THINK>  </THINK>  hi  ", 5)
        assertEquals(1, items.size)
        assertEquals(Item.Assistant("k.a0", "hi", 5), items[0])

        val mixed = splitThinkTags("k", "x<thinking>y</reasoning>z", 5)
        assertEquals(3, mixed.size)
        assertTrue(mixed[1] is Item.Thinking)
    }

    // ---------------------------------------------------------------- tool labels

    @Test fun toolKeyNormalizesCaseDashesAndSpaces() {
        assertEquals("shell_command", toolKey("Shell-Command"))
        assertEquals("edit_file_tool", toolKey("Edit File Tool"))
        assertEquals("view_images", toolKey("view_images"))
    }

    @Test fun finishedToolLabelsArePastTense() {
        assertEquals("Ran Shell Command", toolFancyLabel("run_shell"))
        assertEquals("Ran Shell Command", toolFancyLabel("shell_command"))
        assertEquals("Ran Shell Command", toolFancyLabel("Shell-Command"))
        assertEquals("Ran Python", toolFancyLabel("run_python"))
        assertEquals("Read a File", toolFancyLabel("read_file_lines"))
        assertEquals("Edited a File", toolFancyLabel("edit_file_tool"))
        assertEquals("Edited a File", toolFancyLabel("replace_file"))
        assertEquals("Wrote a File", toolFancyLabel("write_file"))
        assertEquals("Searched", toolFancyLabel("search_file_line"))
        assertEquals("Listed a Folder", toolFancyLabel("list_dir"))
        assertEquals("Started a Subagent", toolFancyLabel("spawn_subagent"))
        assertEquals("Used a Skill", toolFancyLabel("skill"))
    }

    @Test fun runningToolLabelsArePresentTenseNeverRan() {
        assertEquals("Shell Command", toolRunningLabel("run_shell"))
        assertEquals("Python", toolRunningLabel("run_python"))
        assertEquals("Reading a File", toolRunningLabel("read_file_lines"))
        assertEquals("Editing a File", toolRunningLabel("edit_file_tool"))
        assertEquals("Writing a File", toolRunningLabel("write_file"))
        assertEquals("Searching", toolRunningLabel("search_file_line"))
        assertEquals("Listing a Folder", toolRunningLabel("list_dir"))
        assertEquals("Subagent", toolRunningLabel("spawn_subagent"))
        for (name in listOf("run_shell", "shell_command", "read_file_lines", "edit_file_tool", "write_file", "search_file_line", "list_dir", "view_images", "tool")) {
            assertFalse("running label for $name must not be past tense", toolRunningLabel(name).startsWith("Ran "))
        }
    }

    @Test fun unknownToolsFallBackToHumanizedNames() {
        assertEquals("Mystery Tool", toolFancyLabel("mystery_tool"))
        assertEquals("Mystery Tool", toolRunningLabel("mystery_tool"))
        assertEquals("Snake Case Name", toolHumanized("snake_case-name"))
        assertEquals("Tool", toolHumanized(""))
        assertEquals("Ran a Tool", toolFancyLabel("tool"))
    }

    @Test fun viewImagesRowHiddenOnlyOnSuccess() {
        fun tool(name: String, isError: Boolean = false) =
            Item.Tool("t", "id", false, name, "", "", isError, 0)
        assertTrue(isHiddenViewImages(tool("view_images")))
        assertTrue(isHiddenViewImages(tool("View-Images")))
        assertFalse(isHiddenViewImages(tool("view_images", isError = true)))
        assertFalse(isHiddenViewImages(tool("run_shell")))
    }

    // ---------------------------------------------------------------- mergeEditedFiles

    @Test fun mergeEditedFilesAppendsNewFilesAndCombinesSamePaths() {
        val h1 = EditedHunk(1, 1, false, listOf(EditedLine("add", "a")))
        val h2 = EditedHunk(20, 20, false, listOf(EditedLine("del", "b")))
        val base = listOf(EditedFile("a.kt", 3, 1, listOf(h1)))
        val more = listOf(EditedFile("a.kt", 2, 4, listOf(h2)), EditedFile("b.kt", 5, 0, emptyList()))
        val merged = mergeEditedFiles(base, more)

        assertEquals(listOf("a.kt", "b.kt"), merged.map { it.path })
        assertEquals(5, merged[0].additions)
        assertEquals(5, merged[0].deletions)
        assertEquals(listOf(h1, h2), merged[0].hunks)
        assertEquals(EditedFile("b.kt", 5, 0, emptyList()), merged[1])
        // The inputs are untouched.
        assertEquals(listOf("a.kt"), base.map { it.path })
        assertEquals(3, base[0].additions)
    }

    // ---------------------------------------------------------------- cleanTerminal

    @Test fun cleanTerminalStripsAnsiAndOscSequences() {
        assertEquals("red", cleanTerminal("\u001B[31mred\u001B[0m"))
        assertEquals("text", cleanTerminal("\u001B]0;title\u0007text"))
        assertEquals("a\nb", cleanTerminal("a\r\nb"))
    }

    @Test fun cleanTerminalKeepsLastCarriageReturnSegment() {
        assertEquals("100%", cleanTerminal("10%\r20%\r100%"))
        assertEquals("abc", cleanTerminal("abc\r"))
        assertEquals("b\nc\nd", cleanTerminal("a\rb\nc\nd"))
    }

    @Test fun cleanTerminalAppliesBackspaces() {
        assertEquals("ac", cleanTerminal("ab\bc"))
        assertEquals("", cleanTerminal("\b\b"))
        assertEquals("xz", cleanTerminal("abc\rxy\bz"))
    }

    // ---------------------------------------------------------------- buildItems: tools + text

    @Test fun buildItemsFoldsUserTextToolAndFinalPartialText() {
        val items = buildItems(
            listOf(
                ev(1, "user", "hello", ts = 1000),
                ev(2, "text", "Hello back", ts = 1100),
                ev(3, "tool", "ls", tool = "run_shell", toolId = "t1", ts = 1200),
                ev(4, "toolres", "out", toolId = "t1", durationMs = 120, ts = 1300),
                ev(5, "text", "Done", ts = 1400),
            ),
            interactive = true,
        )
        assertEquals(4, items.size)
        assertTrue(items[0] is Item.User)
        assertEquals(Item.Assistant("text2.a0", "Hello back", 1100), items[1])
        val tool = items[2] as Item.Tool
        assertEquals("t3", tool.key)
        assertEquals("run_shell", tool.name)
        assertEquals("ls", tool.summary)
        assertEquals("out", tool.result)
        assertEquals(120L, tool.durationMs)
        assertFalse(tool.isError)
        assertFalse(tool.suppressed)
        assertEquals(Item.Assistant("text5.a0", "Done", 1400), items[3])
    }

    @Test fun buildItemsKeepsTheSendCidOnUserEvents() {
        // Phone sends carry their cid on the confirmed user event (the pending -> sent
        // animation keys on it); PC-typed/steered entries have none and stay settled.
        val items = buildItems(
            listOf(
                ev(1, "user", "from phone", cid = "cid-1"),
                ev(2, "user", "typed on pc"),
            ),
            interactive = true,
        )
        assertEquals("cid-1", (items[0] as Item.User).cid)
        assertEquals("", (items[1] as Item.User).cid)
        assertEquals("cid-1", (buildItems(listOf(ev(1, "user", "from phone", cid = "cid-1")), interactive = true)[0] as Item.User).cid)
    }

    @Test fun buildItemsUpdatesAToolInPlaceWhenItsArgsArriveLater() {
        val items = buildItems(
            listOf(
                ev(1, "tool", "", tool = "run_shell", toolId = "t1"),
                ev(2, "tool", "", tool = "run_shell", toolId = "t1", args = "{\"cmd\":\"ls\"}"),
                ev(3, "toolres", "ok", toolId = "t1", durationMs = 5),
            ),
            interactive = true,
        )
        assertEquals(1, items.size)
        val tool = items[0] as Item.Tool
        assertEquals("{\"cmd\":\"ls\"}", tool.argsJson)
        assertEquals("", tool.summary)
        assertEquals("ok", tool.result)
    }

    @Test fun buildItemsWithoutPriorToolEventStillShowsToolResult() {
        val items = buildItems(
            listOf(ev(1, "toolres", "boom", tool = "run_shell", toolId = "x", isError = true, durationMs = 30)),
            interactive = true,
        )
        assertEquals(1, items.size)
        val tool = items[0] as Item.Tool
        assertEquals("t1", tool.key)
        assertEquals("run_shell", tool.name)
        assertEquals("boom", tool.result)
        assertTrue(tool.isError)
        assertEquals(30L, tool.durationMs)
    }

    // ---------------------------------------------------------------- buildItems: edited files

    @Test fun editedEventSuppressesEditToolAndMergesTurnEditsIntoOneCard() {
        val f1 = editedFile("C:\\w\\a.kt", additions = 3, deletions = 1)
        val f1b = editedFile("C:\\w\\a.kt", additions = 2, deletions = 1)
        val f2 = editedFile("C:\\w\\b.kt", additions = 5, deletions = 0)
        val items = buildItems(
            listOf(
                ev(1, "user", "edit the files"),
                ev(2, "tool", "edit a", tool = "edit_file_tool", toolId = "e1"),
                ev(3, "toolres", "ok", toolId = "e1"),
                ev(4, "edited", editedFiles = listOf(f1)),
                ev(5, "text", "between edits"),
                ev(6, "tool", "edit a again", tool = "edit_file_tool", toolId = "e2"),
                ev(7, "toolres", "ok", toolId = "e2"),
                ev(8, "edited", editedFiles = listOf(f1b)),
                ev(9, "tool", "edit b", tool = "edit_file_tool", toolId = "e3"),
                ev(10, "toolres", "ok", toolId = "e3"),
                ev(11, "edited", editedFiles = listOf(f2)),
            ),
            interactive = true,
        )
        val cards = items.filterIsInstance<Item.EditedFiles>()
        assertEquals(1, cards.size)
        assertFalse(cards[0].summary)
        assertEquals(listOf("C:\\w\\a.kt", "C:\\w\\b.kt"), cards[0].files.map { it.path })
        assertEquals(5, cards[0].files[0].additions)
        assertEquals(2, cards[0].files[0].deletions)
        assertEquals(2, cards[0].files[0].hunks.size)
        assertEquals(5, cards[0].files[1].additions)
        // Every edit tool block of the turn is replaced by the card.
        val tools = items.filterIsInstance<Item.Tool>()
        assertEquals(listOf("e1", "e2", "e3"), tools.map { it.toolId })
        assertTrue(tools.all { it.suppressed })
        assertTrue(items.any { it is Item.Assistant && it.text == "between edits" })
    }

    @Test fun editedEventDoesNotSuppressANonEditTool() {
        val items = buildItems(
            listOf(
                ev(1, "user", "hi"),
                ev(2, "tool", "ls", tool = "shell_command", toolId = "s1"),
                ev(3, "toolres", "out", toolId = "s1"),
                ev(4, "edited", editedFiles = listOf(editedFile("a.kt"))),
            ),
            interactive = true,
        )
        val tool = items.filterIsInstance<Item.Tool>().single()
        assertFalse(tool.suppressed)
        assertEquals(1, items.filterIsInstance<Item.EditedFiles>().size)
    }

    @Test fun editedEventWithNoFilesChangesNothing() {
        val items = buildItems(
            listOf(
                ev(1, "user", "hi"),
                ev(2, "tool", "edit", tool = "edit_file_tool", toolId = "e1"),
                ev(3, "toolres", "ok", toolId = "e1"),
                ev(4, "edited", editedFiles = emptyList()),
            ),
            interactive = true,
        )
        assertTrue(items.filterIsInstance<Item.EditedFiles>().isEmpty())
        assertFalse(items.filterIsInstance<Item.Tool>().single().suppressed)
    }

    @Test fun turnSummaryReplacesTheEditCardInPlaceAndKeepsUncoveredFiles() {
        val perEditA = editedFile("C:\\w\\a.kt", additions = 3, deletions = 1)
        val summaryA = EditedFile("C:\\w\\a.kt", 6, 3, listOf(EditedHunk(1, 1, false, listOf(EditedLine("add", "val x = 1")))))
        val perEditB = editedFile("C:\\w\\b.kt", additions = 5, deletions = 0)
        val items = buildItems(
            listOf(
                ev(1, "user", "edit both"),
                ev(2, "tool", "edit a", tool = "edit_file_tool", toolId = "e1"),
                ev(3, "toolres", "ok", toolId = "e1"),
                ev(4, "edited", editedFiles = listOf(perEditA)),
                ev(5, "tool", "edit b", tool = "edit_file_tool", toolId = "e2"),
                ev(6, "toolres", "ok", toolId = "e2"),
                ev(7, "edited", editedFiles = listOf(perEditB)),
                ev(8, "turnsummary", editedFiles = listOf(summaryA)),
            ),
            interactive = true,
        )
        val cards = items.filterIsInstance<Item.EditedFiles>()
        assertEquals(1, cards.size)
        assertTrue(cards[0].summary)
        assertEquals("ef4", cards[0].key)
        assertEquals(listOf("C:\\w\\a.kt", "C:\\w\\b.kt"), cards[0].files.map { it.path })
        assertEquals(summaryA, cards[0].files[0])
        assertEquals(perEditB, cards[0].files[1])
    }

    @Test fun turnSummaryWithoutAPriorCardCreatesOneMarkedSummary() {
        val summaryA = EditedFile("C:\\w\\a.kt", 6, 3, emptyList())
        val items = buildItems(
            listOf(ev(1, "user", "hi"), ev(2, "turnsummary", editedFiles = listOf(summaryA))),
            interactive = true,
        )
        val card = items.filterIsInstance<Item.EditedFiles>().single()
        assertTrue(card.summary)
        assertEquals("ts2", card.key)
        assertEquals(listOf(summaryA), card.files)
    }

    @Test fun newUserTurnStartsANewEditedFilesCard() {
        val f1 = editedFile("a.kt")
        val f2 = editedFile("b.kt")
        val items = buildItems(
            listOf(
                ev(1, "user", "first"),
                ev(2, "tool", "edit a", tool = "edit_file_tool", toolId = "e1"),
                ev(3, "toolres", "ok", toolId = "e1"),
                ev(4, "edited", editedFiles = listOf(f1)),
                ev(5, "user", "second"),
                ev(6, "tool", "edit b", tool = "edit_file_tool", toolId = "e2"),
                ev(7, "toolres", "ok", toolId = "e2"),
                ev(8, "edited", editedFiles = listOf(f2)),
            ),
            interactive = true,
        )
        val cards = items.filterIsInstance<Item.EditedFiles>()
        assertEquals(listOf("ef4", "ef8"), cards.map { it.key })
        assertEquals(listOf("a.kt"), cards[0].files.map { it.path })
        assertEquals(listOf("b.kt"), cards[1].files.map { it.path })
    }

    @Test fun afterTurnSummaryLaterEditsGetTheirOwnCard() {
        val f1 = editedFile("a.kt")
        val summaryA = EditedFile("a.kt", 9, 9, emptyList())
        val f2 = editedFile("b.kt")
        val items = buildItems(
            listOf(
                ev(1, "user", "first"),
                ev(2, "edited", editedFiles = listOf(f1)),
                ev(3, "turnsummary", editedFiles = listOf(summaryA)),
                ev(4, "edited", editedFiles = listOf(f2)),
            ),
            interactive = true,
        )
        val cards = items.filterIsInstance<Item.EditedFiles>()
        assertEquals(listOf("ef2", "ef4"), cards.map { it.key })
        assertTrue(cards[0].summary)
        assertFalse(cards[1].summary)
        assertEquals(listOf("b.kt"), cards[1].files.map { it.path })
    }

    // ---------------------------------------------------------------- buildItems: thinking, output, ask, review, side chat, exit

    @Test fun streamingTextIsReturnedAsPartialItemsWithThinkSplit() {
        val items = buildItems(listOf(ev(1, "text", "before<think>mid</think>after", ts = 500)), interactive = true)
        assertEquals(
            listOf("text1.a0:before", "text1.k0:mid", "text1.a1:after"),
            items.map { item ->
                when (item) {
                    is Item.Assistant -> "${item.key}:${item.text}"
                    is Item.Thinking -> "${item.key}:${item.text}"
                    else -> "other"
                }
            },
        )
        (items[1] as Item.Thinking).let { assertTrue(it.done) }
    }

    @Test fun streamingThinkBufferIsOneOpenThinkingItem() {
        val items = buildItems(listOf(ev(7, "think", "pondering", ts = 700)), interactive = true)
        val t = items.single() as Item.Thinking
        assertEquals("think7", t.key)
        assertEquals("pondering", t.text)
        assertEquals(700L, t.startTs)
        assertNull(t.endTs)
        assertFalse(t.done)
    }

    @Test fun thinkThenTextClosesTheThinkingBlock() {
        val items = buildItems(
            listOf(ev(1, "think", "plan", ts = 700), ev(2, "text", "answer", ts = 800)),
            interactive = true,
        )
        assertEquals(2, items.size)
        val t = items[0] as Item.Thinking
        assertEquals("think1", t.key)
        assertEquals("plan", t.text)
        assertEquals(800L, t.endTs)
        assertTrue(t.done)
        assertEquals(Item.Assistant("text2.a0", "answer", 800), items[1])
    }

    @Test fun stdoutAndStderrBuffersBecomeOutputItems() {
        val items = buildItems(
            listOf(
                ev(1, "out", "\u001B[31mline1\u001B[0m\nline2\n", ts = 10),
                ev(2, "err", "bad\n", ts = 20),
            ),
            interactive = true,
        )
        assertEquals(2, items.size)
        assertEquals(Item.Output("out1", "line1\nline2", err = false), items[0])
        assertEquals(Item.Output("err2", "bad", err = true), items[1])
    }

    @Test fun askAndAnswerMergeIntoOneAnswerableItem() {
        val items = buildItems(
            listOf(
                ev(1, "ask", "Allow this command?", askId = "a1", options = listOf("Yes", "No"), placeholder = "type", ts = 100),
                ev(2, "answer", "Yes", askId = "a1", ts = 200),
            ),
            interactive = true,
        )
        val ask = items.single() as Item.Ask
        assertEquals("a1", ask.askId)
        assertEquals("Allow this command?", ask.title)
        assertEquals(listOf("Yes", "No"), ask.options)
        assertEquals("type", ask.placeholder)
        assertEquals("Yes", ask.answer)
    }

    @Test fun reviewAttachesToTheLastToolOrStandsAlone() {
        val attached = buildItems(
            listOf(
                ev(1, "tool", "ls", tool = "run_shell", toolId = "t1"),
                ev(2, "toolres", "ok", toolId = "t1"),
                ev(3, "review", "looks fine", verdict = "approved"),
            ),
            interactive = true,
        )
        val tool = attached.filterIsInstance<Item.Tool>().single()
        assertNotNull(tool.review)
        assertEquals("approved", tool.review!!.verdict)
        assertEquals("looks fine", tool.review!!.text)
        assertTrue(attached.none { it is Item.Review })

        val alone = buildItems(listOf(ev(1, "review", "hmm", verdict = "denied")), interactive = true)
        val review = alone.single() as Item.Review
        assertEquals("denied", review.verdict)
        assertEquals("hmm", review.text)
    }

    @Test fun oldSideChatCardInsertsUnderItsTurnInsteadOfAtTheBottom() {
        val items = buildItems(
            listOf(
                ev(1, "user", "first", ts = 1000),
                ev(2, "text", "first reply", ts = 2000),
                ev(3, "user", "second", ts = 4000),
                ev(4, "sidechat", "Side chat", ts = 3000, sideChat = "side-1"),
            ),
            interactive = true,
        )
        assertEquals(
            listOf("User:first", "Assistant:first reply", "SideChat:side-1:Side chat", "User:second"),
            items.map { item ->
                when (item) {
                    is Item.User -> "User:${item.text}"
                    is Item.Assistant -> "Assistant:${item.text}"
                    is Item.SideChat -> "SideChat:${item.sideChatId}:${item.title}"
                    else -> "other"
                }
            },
        )
    }

    @Test fun sideChatWithNoTimeOrNoEarlierTurnGoesAtTheEnd() {
        val items = buildItems(
            listOf(
                ev(1, "user", "first", ts = 5000),
                ev(2, "sidechat", "Late side", ts = 0, sideChat = "s1"),
                ev(3, "sidechat", "Old side", ts = 100, sideChat = "s2"),
            ),
            interactive = true,
        )
        assertEquals(3, items.size)
        assertTrue(items[0] is Item.User)
        assertEquals(Item.SideChat("sc2", "s1", "Late side"), items[1])
        assertEquals(Item.SideChat("sc3", "s2", "Old side"), items[2])
    }

    @Test fun exitEventsBecomeNotes() {
        assertEquals(Item.Note("n1", "Interrupted", false), buildItems(listOf(ev(1, "exit", "Stopped by user", code = 0)), true).single())
        assertEquals(Item.Note("n1", "crashed", true), buildItems(listOf(ev(1, "exit", "crashed", code = -1)), true).single())
        assertEquals(Item.Note("n1", "Session ended (code 3)", false), buildItems(listOf(ev(1, "exit", "x", code = 3)), true).single())
        assertEquals(Item.Note("n1", "Session ended", false), buildItems(listOf(ev(1, "exit", "x", code = 0)), true).single())
        assertTrue(buildItems(listOf(ev(1, "exit", "x", code = 0)), interactive = false).isEmpty())
    }

    // ---------------------------------------------------------------- chat loading gate

    @Test fun chatLoadingStaysUpUntilBuildAndSeedCheckFinish() {
        // No content yet: still loading while the build is running or the seed read has not resolved.
        assertTrue(chatStillLoading(shownCount = 0, historySettled = false, seedChecked = false))
        assertTrue(chatStillLoading(shownCount = 0, historySettled = true, seedChecked = false))
        assertTrue(chatStillLoading(shownCount = 0, historySettled = false, seedChecked = true))
        // Empty chat confirmed by subscribe + seed check: stop loading and show the empty chat.
        assertFalse(chatStillLoading(shownCount = 0, historySettled = true, seedChecked = true))
        // Any content (live build or disk seed) hides the loading state immediately.
        assertFalse(chatStillLoading(shownCount = 1, historySettled = false, seedChecked = false))
    }
}
