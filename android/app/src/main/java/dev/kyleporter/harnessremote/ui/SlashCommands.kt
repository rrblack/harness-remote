package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyleporter.harnessremote.net.BuiltinCommand
import dev.kyleporter.harnessremote.net.SkillInfo

/**
 * Slash commands for the chat composer.
 *
 * Two kinds:
 *  - App commands ([action] set): run in the harness app itself through bridge calls that already
 *    exist (stop, fork, model/effort settings, rename, ...). Tapping one executes it and clears the
 *    draft. They are offered for every harness.
 *  - Harness commands ([action] null): inserted into the composer for the harness/model to
 *    interpret, the same as typing them on the PC. Bionic first, then the other harnesses this
 *    bridge runs. Bionic's own module commands resolve live in Bionic; this list covers the
 *    commands every Bionic chat accepts as prompts plus its session controls.
 */
data class SlashCommand(
    val name: String, // without the leading slash
    val usage: String = "", // shown after the name, e.g. "<model>"
    val description: String,
    val takesArgs: Boolean = false, // inserted with a trailing space so the user types the argument
    val action: SlashAction? = null,
    val isSkill: Boolean = false, // a real Bionic skill (SKILL.md on the computer); picked skills highlight red in the composer
    val isBuiltin: Boolean = false, // a Bionic built-in (module slash command, e.g. /compact); also highlights red
    val resolvedSlashCommandId: String = "", // Bionic module slash commands submit by this id, not as text
    val insert: String = "", // verbatim text a pick drops into the composer instead of "/name"
) {
    fun insertText(): String = insert.ifBlank { "/$name" + if (takesArgs) " " else "" }
}

enum class SlashAction { STOP, NEW, MODEL, EFFORT, FORK, SIDE, RENAME, DELETE, HELP, STATUS, CLEAR, ARCHIVE }

private fun appCommands(harnessId: String?): List<SlashCommand> {
    val bionic = listOf(
        SlashCommand("fork", description = "Fork this chat into a new chat", action = SlashAction.FORK),
        SlashCommand("side", description = "Open a side chat off this one", action = SlashAction.SIDE),
    )
    return listOf(
        SlashCommand("help", description = "Show all slash commands", action = SlashAction.HELP),
        SlashCommand("status", description = "Model, effort and state of this chat", action = SlashAction.STATUS),
        SlashCommand("stop", description = "Stop the current run", action = SlashAction.STOP),
        SlashCommand("new", description = "Start a new session", action = SlashAction.NEW),
        SlashCommand("model", description = "Switch model (settings)", action = SlashAction.MODEL),
        SlashCommand("effort", description = "Change reasoning effort (settings)", action = SlashAction.EFFORT),
        *bionic.toTypedArray().filter { harnessId == "bionic" }.toTypedArray(),
        SlashCommand("rename", description = "Rename this chat", action = SlashAction.RENAME),
        SlashCommand("delete", description = "Delete this chat (asks first)", action = SlashAction.DELETE),
        SlashCommand("clear", description = "Clear the composer draft", action = SlashAction.CLEAR),
    )
}

private val CLAUDE_COMMANDS = listOf(
    SlashCommand("compact", description = "Compact the conversation context"),
    SlashCommand("init", description = "Create a MUSE.md from the codebase"),
    SlashCommand("review", description = "Review the current changes", takesArgs = true),
    SlashCommand("plan", description = "Plan before making changes", takesArgs = true),
    SlashCommand("agents", description = "Manage sub-agents"),
    SlashCommand("mcp", description = "Manage MCP servers"),
    SlashCommand("skills", description = "Manage skills"),
    SlashCommand("cost", description = "Show token usage and cost for this session"),
    SlashCommand("doctor", description = "Diagnose the installation"),
    SlashCommand("config", description = "Open settings"),
    SlashCommand("resume", description = "Resume a previous session"),
    SlashCommand("export", description = "Export the conversation"),
    SlashCommand("diff", description = "Show uncommitted changes"),
    SlashCommand("commit", description = "Commit the current changes"),
    SlashCommand("test", description = "Run the tests", takesArgs = true),
    SlashCommand("memory", description = "Edit long-term memory"),
    SlashCommand("bug", description = "Report a bug"),
    SlashCommand("insights", description = "Session insights"),
    SlashCommand("login", description = "Sign in"),
    SlashCommand("logout", description = "Sign out"),
    SlashCommand("theme", description = "Change the theme"),
    SlashCommand("vim", description = "Toggle vim mode"),
    SlashCommand("terminal-setup", description = "Set up terminal bindings"),
)

private val PI_COMMANDS = listOf(
    SlashCommand("new", description = "Start a new session", action = SlashAction.NEW),
    SlashCommand("resume", description = "Resume a previous session"),
    SlashCommand("sessions", description = "List sessions"),
    SlashCommand("export", description = "Export the session"),
    SlashCommand("fork", description = "Fork the session"),
    SlashCommand("tree", description = "Show the session tree"),
    SlashCommand("compact", description = "Compact the context"),
    SlashCommand("model", description = "Switch model"),
    SlashCommand("settings", description = "Open settings"),
    SlashCommand("hotkeys", description = "Show keyboard shortcuts"),
    SlashCommand("reload", description = "Reload extensions and config"),
    SlashCommand("login", description = "Sign in to a provider"),
    SlashCommand("logout", description = "Sign out"),
    SlashCommand("quit", description = "Quit Pi"),
    SlashCommand("trust", description = "Trust this project"),
)

private val AIDER_COMMANDS = listOf(
    SlashCommand("add", usage = "<files>", description = "Add files to the chat", takesArgs = true),
    SlashCommand("drop", usage = "<files>", description = "Remove files from the chat", takesArgs = true),
    SlashCommand("run", usage = "<command>", description = "Run a shell command", takesArgs = true),
    SlashCommand("shell", usage = "<command>", description = "Run a shell command (no LLM)", takesArgs = true),
    SlashCommand("test", usage = "<command>", description = "Run tests and show failures", takesArgs = true),
    SlashCommand("lint", description = "Lint the chat files"),
    SlashCommand("diff", description = "Show the pending diff"),
    SlashCommand("commit", description = "Commit the current changes"),
    SlashCommand("undo", description = "Undo the last edit"),
    SlashCommand("reset", description = "Reset the chat history"),
    SlashCommand("copy", description = "Copy the last response"),
    SlashCommand("ls", description = "List chat files"),
    SlashCommand("map", description = "Show the repo map"),
    SlashCommand("models", description = "List available models"),
    SlashCommand("voice", description = "Toggle voice input"),
    SlashCommand("edit", description = "Edit the last response"),
    SlashCommand("watch", description = "Watch files for changes"),
    SlashCommand("paste", description = "Paste the clipboard"),
    SlashCommand("clear", description = "Clear the chat", action = SlashAction.CLEAR),
    SlashCommand("quit", description = "Quit Aider"),
)

private val OPENCODE_COMMANDS = listOf(
    SlashCommand("init", description = "Create project docs from the codebase"),
    SlashCommand("undo", description = "Undo the last change"),
    SlashCommand("redo", description = "Redo the last undone change"),
    SlashCommand("share", description = "Share the session"),
    SlashCommand("models", description = "List models"),
    SlashCommand("sessions", description = "List sessions"),
    SlashCommand("compact", description = "Compact the context"),
    SlashCommand("cost", description = "Show session cost"),
    SlashCommand("new", description = "Start a new session", action = SlashAction.NEW),
    SlashCommand("theme", description = "Change the theme"),
    SlashCommand("editor", description = "Open the editor"),
    SlashCommand("connect", description = "Connect a provider"),
    SlashCommand("exit", description = "Exit OpenCode"),
)

private val CODEX_COMMANDS = listOf(
    SlashCommand("model", description = "Switch model"),
    SlashCommand("approvals", description = "Show approval policy"),
    SlashCommand("status", description = "Session status"),
    SlashCommand("clear", description = "Clear the terminal"),
    SlashCommand("compact", description = "Compact the context"),
    SlashCommand("diff", description = "Show changes"),
    SlashCommand("review", description = "Review the current changes"),
    SlashCommand("init", description = "Create AGENTS.md from the codebase"),
    SlashCommand("mention", usage = "<file>", description = "Mention a file", takesArgs = true),
    SlashCommand("skills", description = "Manage skills"),
    SlashCommand("plugins", description = "Manage plugins"),
    SlashCommand("mcp", description = "Manage MCP servers"),
    SlashCommand("personality", description = "Set the personality"),
    SlashCommand("keymap", description = "Show key bindings"),
    SlashCommand("ps", description = "List background processes"),
    SlashCommand("stop", description = "Stop the current run", action = SlashAction.STOP),
    SlashCommand("quit", description = "Quit Codex"),
)

private val GOOSE_COMMANDS = listOf(
    SlashCommand("session", description = "Session commands"),
    SlashCommand("exit", description = "Exit Goose"),
    SlashCommand("undo", description = "Undo the last action"),
    SlashCommand("repair", description = "Repair the session"),
    SlashCommand("think", description = "Think step by step", takesArgs = true),
    SlashCommand("web", description = "Search the web", takesArgs = true),
    SlashCommand("image", description = "Generate an image", takesArgs = true),
    SlashCommand("schedule", description = "Schedule a task", takesArgs = true),
)

/**
 * The desktop composer's hard-coded actions, which are not module slash commands: archive
 * (setSessionArchived), rename and fork (already app commands above, deduped by name), and
 * install-skill / create-skill, which on the desktop insert a bundled skill document into the
 * editor. The phone has no draft-document insert, so those two drop editable prompt text into
 * the composer for the user to finish and send.
 */
private val BIONIC_COMPOSER_ACTIONS = listOf(
    SlashCommand("install-skill", description = "Install a skill from a file, a folder, or a URL", insert = "Install a skill from a file, a folder, or a URL: "),
    SlashCommand("create-skill", description = "Create reusable guidance to perform certain tasks", insert = "Create a reusable skill for: "),
    SlashCommand("archive", description = "Archive this chat", action = SlashAction.ARCHIVE),
)

/**
 * App commands first (they always work), then the harness's own; first entry wins on a name clash.
 * Bionic has no invented command list: its entries are the built-ins Bionic itself registers for
 * this chat ([builtins], read live from its module diagnostics: /compact, /code-review) plus the
 * skills actually installed on the computer ([skills]), so a picked /skill-name is one Bionic
 * loads and a picked /compact is one Bionic's compaction module handles.
 */
fun slashCommandsFor(harnessId: String?, skills: List<SkillInfo> = emptyList(), builtins: List<BuiltinCommand> = emptyList()): List<SlashCommand> {
    val harness = when (harnessId) {
        "bionic" -> builtins.map {
            SlashCommand(it.keyword, description = it.description.ifBlank { it.label }, isBuiltin = true, resolvedSlashCommandId = it.resolvedSlashCommandId)
        } + BIONIC_COMPOSER_ACTIONS + skills.map { SlashCommand(it.name, description = it.description, takesArgs = true, isSkill = true) }
        "vibe", "claude-ollama" -> CLAUDE_COMMANDS
        "pi" -> PI_COMMANDS
        "aider" -> AIDER_COMMANDS
        "opencode" -> OPENCODE_COMMANDS
        "codex" -> CODEX_COMMANDS
        "goose" -> GOOSE_COMMANDS
        else -> emptyList()
    }
    return (appCommands(harnessId) + harness).distinctBy { it.name }
}

/** The `/query` token under the cursor: the query after the slash and the index of the slash. */
data class SlashToken(val query: String, val start: Int)

/**
 * The `/query` token at the cursor end of the composer, wherever it sits in the message: the
 * whitespace-delimited word ending at the cursor, when it starts with `/`. Null when the menu
 * should be hidden (cursor not at the end, or the word under the cursor is not a `/` token).
 * Typing "/" in the middle of a message works the same as at the start.
 */
fun slashToken(input: String, cursor: Int): SlashToken? {
    if (cursor == 0 || cursor != input.length) return null
    var start = cursor - 1
    while (start > 0 && !input[start - 1].isWhitespace()) start--
    if (input[start] != '/') return null
    return SlashToken(input.substring(start + 1, cursor), start)
}

/**
 * Colors every complete `/skill-name` token in the composer red and bold (like Claude's app
 * highlighting a picked skill), so a picked skill reads as "this will load on send" instead of
 * plain text. Only exact skill names at a word boundary highlight; a partial "/skill" while
 * typing stays normal until the token is a real skill.
 */
fun skillVisualTransformation(skills: List<String>): VisualTransformation {
    val names = skills.toSet()
    return VisualTransformation { text ->
        val builder = AnnotatedString.Builder(text.text)
        var i = 0
        while (i < text.text.length) {
            if (text.text[i] == '/') {
                var j = i + 1
                while (j < text.text.length && !text.text[j].isWhitespace()) j++
                if (text.text.substring(i + 1, j) in names) {
                    builder.addStyle(SpanStyle(color = Red, fontWeight = FontWeight.Bold), i, j)
                }
                i = j
            } else {
                i++
            }
        }
        TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}

/** Prefix matches first, then substring matches on the name or description; order within each group is preserved. */
fun filterSlashCommands(commands: List<SlashCommand>, query: String): List<SlashCommand> {
    val q = query.trimStart('/').lowercase()
    if (q.isEmpty()) return commands
    val prefix = commands.filter { it.name.startsWith(q, ignoreCase = true) }
    val rest = commands.filter { it !in prefix && (it.name.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true)) }
    return prefix + rest
}

@Composable
fun SlashCommandMenu(commands: List<SlashCommand>, onPick: (SlashCommand) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp)
            .background(Surface)
            .border(1.dp, SurfaceHigh, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .padding(vertical = 4.dp),
    ) {
        item(key = "header") {
            Text(
                "${commands.size} COMMANDS",
                color = Gray,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        items(commands, key = { it.name }) { cmd ->
            Row(
                Modifier.fillMaxWidth().clickable { onPick(cmd) }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildString {
                        append("/${cmd.name}")
                        if (cmd.usage.isNotBlank()) append(" ${cmd.usage}")
                        if (cmd.isSkill) append("  SKILL")
                        if (cmd.isBuiltin) append("  BUILTIN")
                    },
                    color = Red,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    cmd.description,
                    color = Gray,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun SlashHelpDialog(commands: List<SlashCommand>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        title = { Text("Slash commands", color = OffWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(commands, key = { it.name }) { cmd ->
                    // Name above, description below at full width: long skill names
                    // (reverse-engineer-anything) used to squeeze the description into a sliver.
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(
                            buildString {
                                append("/${cmd.name}")
                                if (cmd.usage.isNotBlank()) append(" ${cmd.usage}")
                                if (cmd.isSkill) append("  SKILL")
                                if (cmd.isBuiltin) append("  BUILTIN")
                            },
                            color = Red,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            cmd.description,
                            color = Gray,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = Red) } },
    )
}
