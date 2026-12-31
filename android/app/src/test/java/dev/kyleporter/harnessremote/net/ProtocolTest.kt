package dev.kyleporter.harnessremote.net

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    // ---------------------------------------------------------------- Server

    @Test fun normalizeAddressAddsSchemeAndDefaultPort() {
        assertEquals("http://192.168.1.5:8787", Server.normalizeAddress("192.168.1.5"))
        assertEquals("http://192.168.1.5:8787", Server.normalizeAddress("  192.168.1.5/ "))
        assertEquals("http://host:9000", Server.normalizeAddress("host:9000"))
        assertEquals("http://host:9000", Server.normalizeAddress("http://host:9000/"))
        assertEquals("https://host:8787", Server.normalizeAddress("https://host"))
        assertEquals("http://[::1]:8787", Server.normalizeAddress("[::1]"))
        assertEquals("http://[::1]:9000", Server.normalizeAddress("[::1]:9000"))
    }

    @Test fun wsUrlSwitchesSchemeAndAppendsPath() {
        assertEquals("ws://host:8787/ws", Server("a", "b", "http://host:8787", "t").wsUrl())
        assertEquals("wss://host:8787/ws", Server("a", "b", "https://host:8787/", "t").wsUrl())
    }

    // ---------------------------------------------------------------- formatting helpers

    @Test fun humanSizeFormatsBytesAndUnits() {
        assertEquals("0 B", humanSize(0))
        assertEquals("1023 B", humanSize(1023))
        assertEquals("1.0 KB", humanSize(1024))
        assertEquals("1.5 KB", humanSize(1536))
        assertEquals("9.0 KB", humanSize(9 * 1024L))
        assertEquals("10 KB", humanSize(10 * 1024L))
        assertEquals("1.0 MB", humanSize(1024L * 1024))
        assertEquals("12 MB", humanSize(12L * 1024 * 1024))
    }

    @Test fun plainTextStripsTerminalAndMarkdownMarkup() {
        assertEquals("hello world", plainText("\u001B[31mhello\u001B[0m **world**"))
        assertEquals("Title", plainText("## Title"))
        assertEquals("• one\n• two", plainText("- one\n- two"))
        assertEquals("link text", plainText("[link text](https://example.com)"))
        assertEquals("a\n\nb", plainText("a\n\n\n\n\nb"))
        assertEquals("code", plainText("```kotlin\ncode\n```"))
        assertEquals("plain", plainText("  ~~plain~~  "))
    }

    @Test fun baseNameHandlesBothSeparators() {
        assertEquals("workspace", baseName("C:\\Users\\Kyle\\workspace"))
        assertEquals("kyle", baseName("/home/kyle/"))
        assertEquals("plain", baseName("plain"))
        assertEquals("", baseName(""))
    }

    @Test fun childPathUsesTheParentsSeparatorStyle() {
        assertEquals("C:\\Users\\Kyle\\proj", childPath("C:\\Users\\Kyle", "proj"))
        assertEquals("/home/kyle/proj", childPath("/home/kyle/", "proj"))
        assertEquals("C:\\mixed/path/x", childPath("C:\\mixed/path", "x"))
    }

    @Test fun completionTargetSplitsFolderAndNamePrefix() {
        assertEquals("C:\\" to "", completionTarget("C:", null))
        assertEquals("C:\\" to "Prog", completionTarget("C:\\Prog", null))
        assertEquals("/usr/" to "lo", completionTarget("/usr/lo", null))
        assertEquals("/home/kyle" to "Docu", completionTarget("Docu", "/home/kyle"))
        assertNull(completionTarget("Docu", null))
        assertEquals("/home/kyle/sub" to "fo", completionTarget("sub/fo", "/home/kyle"))
        assertEquals("C:\\" to "Prog", completionTarget("  \"C:\\Prog\"  ", null))
        assertNull(completionTarget("   ", "/home/kyle"))
    }

    @Test fun rankFoldersExactThenStartsThenContains() {
        val dirs = listOf("Documents", "Doctors", "doc", "Photos", "my doc")
        assertEquals(listOf("doc", "Documents", "Doctors", "my doc"), rankFolders(dirs, "doc"))
        assertEquals(dirs, rankFolders(dirs, ""))
        assertEquals(emptyList<String>(), rankFolders(dirs, "zzz"))
    }

    @Test fun isFilesystemRootRecognizesRootsOnly() {
        assertTrue(isFilesystemRoot("/"))
        assertTrue(isFilesystemRoot("C:"))
        assertTrue(isFilesystemRoot("C:\\"))
        assertTrue(isFilesystemRoot("C:/"))
        assertTrue(isFilesystemRoot("c:"))
        assertFalse(isFilesystemRoot("/home"))
        assertFalse(isFilesystemRoot("C:\\Users"))
    }

    @Test fun providerLabelMapsKnownProviders() {
        assertEquals("LM Studio", providerLabel("lmstudio"))
        assertEquals("Ollama", providerLabel("ollama"))
        assertEquals("Basalt", providerLabel("basalt"))
        assertEquals("NanoGPT", providerLabel("nanogpt"))
        assertEquals("OpenCode Go", providerLabel("opencode-go"))
        assertEquals("some-custom", providerLabel("some-custom"))
    }

    // ---------------------------------------------------------------- parsing

    @Test fun parseHelloReadsHostHarnessesAndFileLimit() {
        val o = JSONObject()
            .put("host", "pc").put("version", "1.5.73").put("platform", "win32")
            .put("roots", JSONArray(listOf("C:\\Users\\Kyle")))
            .put("now", 123L)
            .put("files", JSONObject().put("maxBytes", 4096L))
            .put(
                "harnesses",
                JSONArray(
                    listOf(
                        JSONObject()
                            .put("id", "bionic").put("name", "Bionic").put("description", "d")
                            .put("mode", "x").put("models", JSONArray(listOf("a/b")))
                            .put("requiresModel", false).put("effort", true).put("images", "none")
                            .put("available", true).put("command", "cmd")
                            .put("effortLevels", JSONArray(listOf("low", "high"))),
                    ),
                ),
            )
        val h = parseHello(o)
        assertEquals("pc", h.host)
        assertEquals("1.5.73", h.version)
        assertEquals(listOf("C:\\Users\\Kyle"), h.roots)
        assertEquals(4096L, h.fileMaxBytes)
        assertEquals(1, h.harnesses.size)
        val hi = h.harnesses[0]
        assertEquals("bionic", hi.id)
        assertEquals("Bionic", hi.name)
        assertEquals(listOf("a/b"), hi.models)
        assertEquals(listOf("low", "high"), hi.effortLevels)
        assertTrue(hi.available)
    }

    @Test fun parseHelloToleratesMissingOptionalFields() {
        val h = parseHello(JSONObject().put("host", "h"))
        assertEquals("", h.version)
        assertEquals(0L, h.fileMaxBytes)
        assertTrue(h.harnesses.isEmpty())
    }

    @Test fun parseSessionReadsEveryFieldAndDefaults() {
        val o = JSONObject()
            .put("id", "s1").put("title", "T").put("harness", "bionic").put("cwd", "C:\\w")
            .put("model", "m").put("provider", "lmstudio").put("thinking", "high")
            .put("permissions", "manual").put("review", false).put("createdAt", 10L)
            .put("updatedAt", 20L).put("turns", 3).put("state", "idle").put("seq", 9L)
            .put("preview", "hi")
            .put("aliases", JSONArray(listOf("a", "", "b")))
            .put("bionicProject", "p1").put("bionicSession", "bs1")
        val s = parseSession(o)
        assertEquals("s1", s.id)
        assertEquals("T", s.title)
        assertEquals("bionic", s.harness)
        assertEquals("C:\\w", s.cwd)
        assertEquals("lmstudio", s.provider)
        assertEquals("high", s.thinking)
        assertEquals("manual", s.permissions)
        assertEquals(20L, s.updatedAt)
        assertEquals("idle", s.state)
        assertEquals(listOf("a", "b"), s.aliases)
        assertEquals("p1", s.bionicProject)
        assertEquals("bs1", s.bionicSession)
        assertEquals("", s.lastError)
        assertEquals("", s.summary)
        assertFalse(s.busy)

        val busy = parseSession(JSONObject().put("id", "s2").put("state", "waiting"))
        assertTrue(busy.busy)
        assertTrue(parseSession(JSONObject().put("state", "running")).busy)
    }

    @Test fun parseSessionReadsBionicReplayedOnlyWhenReported() {
        assertEquals(false, parseSession(JSONObject().put("id", "s1").put("harness", "bionic").put("bionicReplayed", false)).bionicReplayed)
        assertEquals(true, parseSession(JSONObject().put("id", "s2").put("harness", "bionic").put("bionicReplayed", true)).bionicReplayed)
        // Older bridge without the field: unknown (null), never "still replaying".
        assertNull(parseSession(JSONObject().put("id", "s3").put("harness", "bionic")).bionicReplayed)
    }

    @Test fun parseEditedFileReadsHunksLinesAndHighlightRanges() {
        val o = JSONObject()
            .put("path", "C:\\w\\a.kt").put("additions", 3).put("deletions", 1)
            .put(
                "hunks",
                JSONArray(
                    listOf(
                        JSONObject().put("oldStart", 10).put("newStart", 42).put("truncated", true)
                            .put(
                                "lines",
                                JSONArray(
                                    listOf(
                                        JSONObject().put("t", "del").put("text", "val debug = true"),
                                        JSONObject().put("t", "add").put("text", "val fixed = true")
                                            .put("hl", JSONArray(listOf(JSONArray(listOf(4, 9)), JSONArray(listOf(12, 16))))),
                                    ),
                                ),
                            ),
                    ),
                ),
            )
        val f = parseEditedFile(o)
        assertEquals("C:\\w\\a.kt", f.path)
        assertEquals(3, f.additions)
        assertEquals(1, f.deletions)
        assertEquals(1, f.hunks.size)
        val h = f.hunks[0]
        assertEquals(10, h.oldStart)
        assertEquals(42, h.newStart)
        assertTrue(h.truncated)
        assertEquals(2, h.lines.size)
        assertEquals(EditedLine("del", "val debug = true"), h.lines[0])
        assertEquals(listOf(4 to 9, 12 to 16), h.lines[1].hl)
    }

    @Test fun parseEventParsesEditedFilesOnlyForEditKinds() {
        val files = JSONArray(listOf(JSONObject().put("path", "f.kt").put("additions", 1).put("deletions", 0)))
        val edited = parseEvent(JSONObject().put("seq", 5L).put("kind", "edited").put("files", files))
        assertEquals(1, edited.editedFiles.size)
        assertEquals("f.kt", edited.editedFiles[0].path)
        val summary = parseEvent(JSONObject().put("seq", 6L).put("kind", "turnsummary").put("files", files))
        assertEquals(1, summary.editedFiles.size)
        val tool = parseEvent(JSONObject().put("seq", 7L).put("kind", "tool").put("files", files))
        assertTrue(tool.editedFiles.isEmpty())
    }

    @Test fun parseEventReadsAttachmentsPhotosAndArgs() {
        val o = JSONObject()
            .put("seq", 3L).put("ts", 99L).put("kind", "user").put("text", "hi")
            .put("thumbs", JSONArray(listOf("t1")))
            .put("photos", JSONArray(listOf("p1.png")))
            .put("files", JSONArray(listOf("a.apk", "b.txt")))
            .put("fileSizes", JSONArray(listOf(100L, 200L)))
            .put("options", JSONArray(listOf("Yes", "No")))
            .put("code", 2)
            .put("args", "{\"cmd\":\"ls\"}")
            .put("isError", true)
            .put("queued", true)
        val e = parseEvent(o)
        assertEquals(3L, e.seq)
        assertEquals(99L, e.ts)
        assertEquals("hi", e.text)
        assertEquals(listOf("t1"), e.thumbs)
        assertEquals(listOf("p1.png"), e.photos)
        assertEquals(listOf("a.apk", "b.txt"), e.files)
        assertEquals(listOf(100L, 200L), e.fileSizes)
        assertEquals(listOf("Yes", "No"), e.options)
        assertEquals(2, e.code)
        assertEquals("{\"cmd\":\"ls\"}", e.args)
        assertTrue(e.isError)
        assertTrue(e.queued)
    }

    @Test fun parseEventReadsOptionFreeFormHints() {
        val o = JSONObject()
            .put("seq", 4L).put("kind", "ask").put("method", "select")
            .put("options", JSONArray(listOf("Working tree", "Base ref")))
            .put("optionFreeForm", JSONArray(listOf("", "Base ref, e.g. main")))
        val e = parseEvent(o)
        assertEquals(listOf("Working tree", "Base ref"), e.options)
        assertEquals(listOf("", "Base ref, e.g. main"), e.optionFreeForm)
        assertTrue(parseEvent(JSONObject().put("kind", "ask")).optionFreeForm.isEmpty())
    }

    @Test fun parseEventCodeIsNullWhenMissingOrNull() {
        assertNull(parseEvent(JSONObject().put("kind", "exit")).code)
        assertNull(parseEvent(JSONObject().put("kind", "exit").put("code", JSONObject.NULL)).code)
    }

    @Test fun parseBionicListSortsChatsAndReadsCatalogMetadata() {
        val o = JSONObject()
            .put(
                "projects",
                JSONArray(
                    listOf(
                        JSONObject().put("id", "p1").put("name", "No Project"),
                        JSONObject().put("id", "p2").put("name", ""),
                    ),
                ),
            )
            .put(
                "sessionsByProject",
                JSONObject().put(
                    "p1",
                    JSONArray(
                        listOf(
                            JSONObject().put("id", "c1").put("name", "Older").put("model", "m").put("updatedAt", 100L).put("effort", "high"),
                            JSONObject().put("id", "c2").put("name", "Newer").put("model", "m").put("updatedAt", 200L)
                                .put("effort", "low").put("running", true).put("parentSessionId", "c1").put("subSessionType", "sideChat"),
                        ),
                    ),
                ),
            )
            .put("effortLevels", JSONArray(listOf("low", "medium", "high")))
            .put("externalModels", JSONArray(listOf("Muse-Glimmer-1.5-30B via Basalt")))
            .put("localModels", JSONArray(listOf("qwen/qwen4")))
            .put(
                "modelReasoning",
                JSONObject().put("m1", JSONArray(listOf("low", "high"))).put("m2", JSONArray()),
            )
        val c = parseBionicList(o)
        assertEquals(listOf("p1", "p2"), c.projects.map { it.id })
        assertEquals("Untitled project", c.projects[1].name)
        assertEquals(listOf("c2", "c1"), c.sessionsByProject["p1"]!!.map { it.id })
        val newer = c.sessionsByProject["p1"]!![0]
        assertTrue(newer.running)
        assertEquals("c1", newer.parentSessionId)
        assertEquals("sideChat", newer.subSessionType)
        assertEquals(listOf("low", "medium", "high"), c.effortLevels)
        assertEquals(listOf("Muse-Glimmer-1.5-30B via Basalt"), c.externalModels)
        assertEquals(listOf("qwen/qwen4"), c.localModels)
        assertEquals(listOf("low", "high"), c.levelsFor("m1"))
        assertNull(c.levelsFor("m2"))
        assertNull(c.levelsFor("missing"))
    }

    @Test fun parseBionicListBlankChatNameBecomesUntitled() {
        val o = JSONObject()
            .put("projects", JSONArray(listOf(JSONObject().put("id", "p1").put("name", "P"))))
            .put("sessionsByProject", JSONObject().put("p1", JSONArray(listOf(JSONObject().put("id", "c1").put("name", "")))))
        val c = parseBionicList(o)
        assertEquals("Untitled chat", c.sessionsByProject["p1"]!![0].name)
    }

    @Test fun saneModelNamesKeepsOnlyUsableModels() {
        assertEquals(
            listOf("publisher/model", "stale/name", "ext/model"),
            saneModelNames(
                listOf("publisher/model", "C:\\models\\x.gguf", "", "stale/name"),
                listOf("ext/model"),
            ),
        )
    }

    @Test fun offeredModelsCombinesSessionsExternalAndLocalModels() {
        val cat = BionicCatalog(
            projects = listOf(BionicProject("p1", "P")),
            sessionsByProject = mapOf(
                "p1" to listOf(
                    BionicChat("c1", "C", "m1", 1),
                    BionicChat("c2", "C", "publisher/model", 2),
                    BionicChat("c3", "C", "C:\\models\\x.gguf", 3),
                ),
            ),
            externalModels = listOf("ext/m"),
            localModels = listOf("local/m"),
        )
        assertEquals(listOf("publisher/model", "ext/m", "local/m"), cat.offeredModels())
    }

    @Test fun withoutChatRemovesOnlyThatChatAndKeepsOthers() {
        val cat = BionicCatalog(
            projects = listOf(BionicProject("p1", "P"), BionicProject("p2", "Q")),
            sessionsByProject = mapOf(
                "p1" to listOf(BionicChat("c1", "C", "m", 1), BionicChat("c2", "D", "m", 2)),
                "p2" to listOf(BionicChat("c3", "E", "m", 3)),
            ),
        )
        val out = cat.withoutChat("p1", "c1")
        assertEquals(listOf("c2"), out.sessionsByProject["p1"]!!.map { it.id })
        assertEquals(listOf("c3"), out.sessionsByProject["p2"]!!.map { it.id })
        assertEquals(listOf("p1", "p2"), out.projects.map { it.id })
        // Absent chat or unknown project: same catalog instance, untouched.
        assertTrue(cat.withoutChat("p1", "nope") === cat)
        assertTrue(cat.withoutChat("nope", "c1") === cat)
    }

    @Test fun parseModelsReadsBothProvidersAndErrors() {
        val o = JSONObject()
            .put("lmstudio", JSONArray(listOf(JSONObject().put("name", "qwen").put("params", "35B").put("vision", true))))
            .put("ollama", JSONArray(listOf(JSONObject().put("name", "llama").put("params", "8B"))))
            .put("errors", JSONObject().put("lmstudio", "down"))
            .put("lms", true)
        val cat = parseModels(o)
        assertEquals(2, cat.models.size)
        assertEquals(ModelInfo("lmstudio", "qwen", "35B", true), cat.models[0])
        assertEquals(ModelInfo("ollama", "llama", "8B"), cat.models[1])
        assertEquals(mapOf("lmstudio" to "down"), cat.errors)
        assertTrue(cat.lms)
    }

    @Test fun parseModelsReadsExtraOpenAiCompatibleProviders() {
        // The bridge lists one array per provider id: lmstudio, ollama, and any configured OpenAI-compatible
        // server (basalt, nanogpt, ...). Extra providers must produce model entries the pickers can show.
        val o = JSONObject()
            .put("lmstudio", JSONArray(listOf(JSONObject().put("name", "qwen").put("params", ""))))
            .put("ollama", JSONArray())
            .put("basalt", JSONArray(listOf(
                JSONObject().put("name", "qwen4-unc").put("params", "loaded · vision").put("vision", true),
                JSONObject().put("name", "glimmer").put("params", ""),
            )))
            .put("nanogpt", JSONArray(listOf(JSONObject().put("name", "deepseek/deepseek-v4.1-flash-1214-uncensored:thinking").put("params", "nano-gpt"))))
            .put("errors", JSONObject().put("basalt", "down"))
            .put("lms", false)
        val cat = parseModels(o)
        assertEquals(listOf("lmstudio", "basalt", "basalt", "nanogpt"), cat.models.map { it.provider })
        assertEquals(ModelInfo("basalt", "qwen4-unc", "loaded · vision", true), cat.models[1])
        assertEquals("deepseek/deepseek-v4.1-flash-1214-uncensored:thinking", cat.models[3].name)
        assertEquals(mapOf("basalt" to "down"), cat.errors)
    }

    @Test fun parseListingReadsDirsFilesDrivesAndOptionalParent() {
        val o = JSONObject()
            .put("path", "C:\\w").put("git", true)
            .put("dirs", JSONArray(listOf("app", "build")))
            .put("drives", JSONArray(listOf("C:\\")))
            .put("files", JSONArray(listOf(JSONObject().put("name", "a.txt").put("size", 12L))))
        val l = parseListing(o)
        assertEquals("C:\\w", l.path)
        assertNull(l.parent)
        assertEquals(listOf("app", "build"), l.dirs)
        assertTrue(l.git)
        assertEquals(listOf("C:\\"), l.drives)
        assertEquals(listOf(DirFile("a.txt", 12L)), l.files)
    }

    // ---------------------------------------------------------------- history merge

    private fun event(seq: Long, text: String) = BridgeEvent(seq = seq, ts = seq, kind = "user", text = text, code = null)

    @Test fun mergeEventsSortsAndLetsTheServerCopyWinDuplicates() {
        val server = listOf(event(1, "server-1"), event(3, "server-3"), event(5, "server-5"))
        val local = listOf(event(1, "local-1"), event(2, "local-2"), event(4, "local-4"), event(5, "local-5"))
        val merged = mergeEvents(server, local)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), merged.map { it.seq })
        assertEquals(listOf("server-1", "local-2", "server-3", "local-4", "server-5"), merged.map { it.text })
    }

    @Test fun mergeEventsHandlesEmptySidesAndKeepsReferences() {
        val local = listOf(event(2, "local"))
        val server = listOf(event(1, "server"), event(3, "server"))
        assertTrue(mergeEvents(emptyList(), local) === local)
        assertTrue(mergeEvents(server, emptyList()) === server)
        assertEquals(listOf(1L, 2L, 3L), mergeEvents(server, local).map { it.seq })
    }

    // ---------------------------------------------------------------- tolerant parsing

    @Test fun parseSessionsSkipsMalformedEntriesInsteadOfDroppingTheList() {
        val a = JSONArray()
            .put(JSONObject().put("id", "ok1").put("title", "First"))
            .put(JSONObject.NULL)
            .put("not an object")
            .put(JSONObject().put("id", "ok2").put("title", "Second"))
        val list = parseSessions(a)
        assertEquals(listOf("ok1", "ok2"), list.map { it.id })
        assertEquals(listOf("First", "Second"), list.map { it.title })
    }

    @Test fun parseEventsSkipsNonObjectEntriesInsteadOfDroppingTheHistory() {
        val good = JSONObject().put("seq", 1L).put("kind", "user").put("text", "hi")
        val good2 = JSONObject().put("seq", 3L).put("kind", "text").put("text", "done")
        val list = parseEvents(JSONArray().put(good).put(JSONObject.NULL).put("oops").put(good2))
        assertEquals(listOf(1L, 3L), list.map { it.seq })
        // A wrong-typed optional field no longer throws either: it reads as empty.
        val odd = JSONObject().put("seq", 4L).put("kind", "ask").put("options", "not-a-list")
        assertEquals(listOf(4L), parseEvents(JSONArray().put(odd)).map { it.seq })
    }

    @Test fun optionalStringArraysIgnoreNonStringItems() {
        val o = JSONObject().put("id", "s").put("options", JSONArray().put("a").put(5).put(JSONObject.NULL).put("b"))
        assertEquals(listOf("a", "b"), parseEvent(o).options)
        val hello = JSONObject().put("roots", JSONArray().put("C:\\").put(7)).put("harnesses", JSONArray().put(JSONObject.NULL).put(JSONObject().put("id", "bionic")))
        val h = parseHello(hello)
        assertEquals(listOf("C:\\"), h.roots)
        assertEquals(listOf("bionic"), h.harnesses.map { it.id })
    }

    // ---------------------------------------------------------------- context usage

    @Test fun formatTokensCompactsThousandsAndMillions() {
        assertEquals("950", formatTokens(950))
        assertEquals("1.0k", formatTokens(1000))
        assertEquals("125.0k", formatTokens(124_952))
        assertEquals("229.4k", formatTokens(229_376))
        assertEquals("1.02M", formatTokens(1_015_808))
    }

    @Test fun contextUsageLabels() {
        val u = ContextUsage(used = 124_952, max = 229_376, model = "Muse-Glimmer-1.5-30B via Basalt")
        assertEquals("125.0k / 229.4k", contextUsageShort(u))
        assertEquals("125.0k of 229.4k tokens (54%)", contextUsageLong(u))
        assertEquals(124_952f / 229_376f, u.fraction, 0.0001f)
        val unknown = ContextUsage(used = 42_000, max = 0)
        assertEquals("42.0k", contextUsageShort(unknown))
        assertEquals("42.0k tokens used", contextUsageLong(unknown))
        assertEquals(-1f, unknown.fraction)
        val parsed = parseContextUsage(JSONObject().put("used", 1000).put("max", 4000).put("model", "m"))
        assertEquals(ContextUsage(1000, 4000, "m"), parsed)
    }

    // ---------------------------------------------------------------- forkable reply matching

    @Test fun forkableReplyMatching() {
        val long = "Found it. That session is the Milk Factory DLC Free Download Search chat, and I traced its entries."
        val mergedLong = "A merged prefix that is long enough to be trusted across merged entries in one item"
        val prefixes = setOf(long, "Short reply", mergedLong)
        assertEquals("a b c", squashReplyText("  a \n b\t c  "))
        assertEquals("Short reply", forkPrefixOf("Short  reply"))
        // Match ignores whitespace differences from the phone's trimmed/normalized reply text.
        assertTrue(isForkableReply("Found it. That session is the Milk Factory DLC Free Download Search chat,\n and I traced its entries.", prefixes))
        assertTrue(isForkableReply("  Short reply  ", prefixes))
        // A short prefix is only matched exactly, never by startsWith, so it cannot mark another reply forkable.
        assertFalse(isForkableReply("Short reply with different words", prefixes))
        assertFalse(isForkableReply("Something else entirely", prefixes))
        // The phone can merge consecutive assistant entries into one item that starts with a forkable reply.
        assertTrue(isForkableReply("$mergedLong plus another entry's text", prefixes))
        assertFalse(isForkableReply("", prefixes))
        assertFalse(isForkableReply(long, emptySet()))
    }
}
