package dev.kyleporter.harnessremote.ui

import androidx.compose.ui.text.font.FontWeight
import dev.kyleporter.harnessremote.net.BuiltinCommand
import dev.kyleporter.harnessremote.net.SkillInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashCommandsTest {

    // ---------------------------------------------------------------- slashToken

    @Test fun slashTokenFindsTokenAtCursor() {
        assertEquals(SlashToken("", 0), slashToken("/", 1))
        assertEquals(SlashToken("com", 0), slashToken("/com", 4))
        assertEquals(SlashToken("co", 6), slashToken("hello /co", 9))
        assertEquals(SlashToken("", 6), slashToken("hello /", 7))
        assertEquals(SlashToken("compact", 7), slashToken("please /compact", 15))
    }

    @Test fun slashTokenClosesAfterWhitespace() {
        assertNull(slashToken("", 0))
        assertNull(slashToken("/ ", 2))
        assertNull(slashToken("/compact ", 9))
        assertNull(slashToken("hello /co ", 10))
        assertNull(slashToken("/\t", 2))
    }

    @Test fun slashTokenRequiresCursorAtEndAndLeadingSlash() {
        assertNull(slashToken("/compact", 4))
        assertNull(slashToken("hello", 5))
        assertNull(slashToken("http://host", 11))
        assertNull(slashToken("word/slash", 10))
    }

    // ---------------------------------------------------------------- filterSlashCommands

    private val sample = listOf(
        SlashCommand("alpha", description = "does zed things"),
        SlashCommand("zed", description = "does alpha things"),
        SlashCommand("beta-zed", description = "other"),
    )

    @Test fun emptyQueryReturnsAllCommandsInOrder() {
        assertEquals(sample, filterSlashCommands(sample, ""))
        assertEquals(sample, filterSlashCommands(sample, "   "))
        assertEquals(sample, filterSlashCommands(sample, "/"))
    }

    @Test fun prefixMatchesComeBeforeNameAndDescriptionMatches() {
        assertEquals(listOf("zed", "alpha", "beta-zed"), filterSlashCommands(sample, "zed").map { it.name })
    }

    @Test fun queryIgnoresCaseSlashesAndSurroundingSpaces() {
        assertEquals(listOf("alpha", "zed"), filterSlashCommands(sample, "/ALP").map { it.name })
        assertEquals(listOf("zed", "alpha", "beta-zed"), filterSlashCommands(sample, "  /ZED  ").map { it.name })
        assertEquals(emptyList<SlashCommand>(), filterSlashCommands(sample, "nothing"))
    }

    // ---------------------------------------------------------------- slashCommandsFor

    @Test fun bionicGetsAppCommandsBuiltinsComposerActionsAndSkills() {
        val cmds = slashCommandsFor(
            "bionic",
            skills = listOf(SkillInfo("reverse-engineer-anything", "RE toolkit")),
            builtins = listOf(BuiltinCommand("compact", "Compact", "Compact the conversation context", "mod", "resolved-id")),
        )
        assertEquals(
            listOf(
                "help", "status", "stop", "new", "model", "effort", "fork", "side", "rename", "delete", "clear",
                "compact", "install-skill", "create-skill", "archive", "reverse-engineer-anything",
            ),
            cmds.map { it.name },
        )
        val compact = cmds.first { it.name == "compact" }
        assertTrue(compact.isBuiltin)
        assertEquals("resolved-id", compact.resolvedSlashCommandId)
        assertEquals("Compact the conversation context", compact.description)
        assertFalse(compact.takesArgs)

        val skill = cmds.first { it.name == "reverse-engineer-anything" }
        assertTrue(skill.isSkill)
        assertTrue(skill.takesArgs)
        assertEquals("RE toolkit", skill.description)

        val archive = cmds.first { it.name == "archive" }
        assertEquals(SlashAction.ARCHIVE, archive.action)

        val installSkill = cmds.first { it.name == "install-skill" }
        assertEquals("Install a skill from a file, a folder, or a URL: ", installSkill.insertText())
    }

    @Test fun appCommandsWinNameClashes() {
        val cmds = slashCommandsFor(
            "bionic",
            skills = listOf(SkillInfo("compact", "skill compact"), SkillInfo("help", "skill help")),
            builtins = listOf(BuiltinCommand("help", "Help builtin", "builtin help"), BuiltinCommand("compact", "Compact builtin", "builtin compact")),
        )
        assertEquals(1, cmds.count { it.name == "help" })
        val help = cmds.first { it.name == "help" }
        assertEquals(SlashAction.HELP, help.action)
        assertFalse(help.isBuiltin)
        // Builtin compact comes before the skill of the same name, so the builtin wins.
        val compact = cmds.first { it.name == "compact" }
        assertTrue(compact.isBuiltin)
        assertEquals(1, cmds.count { it.name == "compact" })
    }

    @Test fun bionicWithoutBuiltinsStillHasComposerActions() {
        val names = slashCommandsFor("bionic").map { it.name }
        assertTrue(names.containsAll(listOf("install-skill", "create-skill", "archive", "fork", "side")))
        assertFalse(names.contains("compact"))
    }

    @Test fun everyHarnessTableIsWired() {
        assertTrue(slashCommandsFor("pi").map { it.name }.contains("tree"))
        val aider = slashCommandsFor("aider")
        assertEquals("<files>", aider.first { it.name == "add" }.usage)
        assertTrue(aider.first { it.name == "add" }.takesArgs)
        assertTrue(slashCommandsFor("opencode").map { it.name }.contains("redo"))
        assertTrue(slashCommandsFor("codex").map { it.name }.contains("approvals"))
        assertTrue(slashCommandsFor("goose").map { it.name }.contains("web"))
    }

    @Test fun unknownHarnessGetsOnlyAppCommands() {
        val names = slashCommandsFor("mystery").map { it.name }
        assertEquals(listOf("help", "status", "stop", "new", "model", "effort", "rename", "delete", "clear"), names)
    }

    // ---------------------------------------------------------------- insertText + skill highlighting

    @Test fun insertTextAddsTrailingSpaceOnlyWhenArgsAreExpected() {
        assertEquals("/review ", SlashCommand("review", description = "", takesArgs = true).insertText())
        assertEquals("/compact", SlashCommand("compact", description = "").insertText())
        assertEquals("verbatim text", SlashCommand("x", description = "", insert = "verbatim text").insertText())
    }

    @Test fun skillVisualTransformationHighlightsOnlyExactSkillTokens() {
        val vt = skillVisualTransformation(listOf("compact", "reverse-engineer-anything"))

        val hit = vt.filter(androidx.compose.ui.text.AnnotatedString("/compact now"))
        val styles = hit.text.spanStyles
        assertEquals(1, styles.size)
        assertEquals(0, styles[0].start)
        assertEquals(8, styles[0].end)
        assertEquals(FontWeight.Bold, styles[0].item.fontWeight)
        assertNotNull(styles[0].item.color)

        val mid = vt.filter(androidx.compose.ui.text.AnnotatedString("see /compact now"))
        assertEquals(1, mid.text.spanStyles.size)
        assertEquals(4, mid.text.spanStyles[0].start)
        assertEquals(12, mid.text.spanStyles[0].end)

        assertTrue(vt.filter(androidx.compose.ui.text.AnnotatedString("/compa")).text.spanStyles.isEmpty())
        assertTrue(vt.filter(androidx.compose.ui.text.AnnotatedString("/compactx")).text.spanStyles.isEmpty())
        assertTrue(vt.filter(androidx.compose.ui.text.AnnotatedString("compact")).text.spanStyles.isEmpty())

        val two = vt.filter(androidx.compose.ui.text.AnnotatedString("/compact /reverse-engineer-anything"))
        assertEquals(2, two.text.spanStyles.size)
    }

    // ---------------------------------------------------------------- skillPathsIn (skills sent as Bionic resource parts)

    @Test fun skillPathsInFindsEveryMatchingSkillToken() {
        val skills = listOf(
            SkillInfo("deploy", "ship", "C:\\skills\\deploy\\SKILL.md"),
            SkillInfo("kyle-nas", "nas", "C:\\skills\\kyle-nas\\SKILL.md"),
        )
        assertEquals(
            listOf("C:\\skills\\deploy\\SKILL.md"),
            skillPathsIn("/deploy fix the build", skills),
        )
        assertEquals(
            listOf("C:\\skills\\deploy\\SKILL.md", "C:\\skills\\kyle-nas\\SKILL.md"),
            skillPathsIn("please /deploy then /kyle-nas and /deploy again", skills),
        )
    }

    @Test fun skillPathsInIgnoresUnknownPartialAndBlankPathSkills() {
        val skills = listOf(
            SkillInfo("deploy", "ship", "C:\\skills\\deploy\\SKILL.md"),
            SkillInfo("no-path", "listed without a resourceId"),
        )
        assertTrue(skillPathsIn("", skills).isEmpty())
        assertTrue(skillPathsIn("/de /deployx /DEPLOY /no-path", skills).isEmpty())
        assertTrue(skillPathsIn("plain text", skills).isEmpty())
        assertTrue(skillPathsIn("/deploy", emptyList()).isEmpty())
        // Matches the composer highlight's rule: any /token (whitespace-delimited) whose name is a skill.
        assertEquals(listOf("C:\\skills\\deploy\\SKILL.md"), skillPathsIn("then/deploy", skills))
    }

    @Test fun bionicSkillCommandsCarryTheirSkillPath() {
        val cmds = slashCommandsFor(
            "bionic",
            skills = listOf(SkillInfo("deploy", "ship", "C:\\skills\\deploy\\SKILL.md")),
        )
        val deploy = cmds.first { it.name == "deploy" }
        assertTrue(deploy.isSkill)
        assertEquals("C:\\skills\\deploy\\SKILL.md", deploy.skillPath)
        // The path list the send uses comes from the same skill entries, not from the command.
        assertEquals(listOf("C:\\skills\\deploy\\SKILL.md"), skillPathsIn(deploy.insertText() + "do it", listOf(SkillInfo("deploy", "ship", "C:\\skills\\deploy\\SKILL.md"))))
    }
}
