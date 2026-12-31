package dev.kyleporter.harnessremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Rename a chat: prefilled with the current name (selected), the keyboard's Done submits, and the dialog
 * stays open with a spinner on the button while the rename runs. A failure is shown inline so the user can
 * fix the name and retry, unless [onFailure] is given: then the dialog hands the message to the caller.
 * Shared by the Bionic hub, the main session list and the computer list (its title says what is renamed).
 */
@Composable
fun RenameChatDialog(
    current: String,
    onRename: suspend (String) -> Unit,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
    failText: String = "Could not rename the chat",
    onFailure: ((String) -> Unit)? = null,
    title: String = "Rename chat",
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    fun submit() {
        val n = name.text.trim()
        if (busy || n.isEmpty()) return
        if (n == current) { onDismiss(); return }
        busy = true
        error = null
        scope.launch {
            runCatchingCancellable { onRename(n) }
                .onSuccess { onDone(n) }
                .onFailure {
                    if (it is CancellationException) throw it // the dialog left the screen: not a failure
                    val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: failText
                    busy = false
                    if (onFailure != null) onFailure(msg) else error = msg
                }
        }
    }

    LaunchedEffect(Unit) { runCatchingCancellable { focus.requestFocus() } }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Surface,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = if (it.text.length > 120) it.copy(text = it.text.take(120)) else it; error = null },
                    label = { Text("Name") },
                    singleLine = true,
                    enabled = !busy,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                error?.let { Text(it, color = Red, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.text.isNotBlank(), onClick = { submit() }) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OffWhite) else Text("Rename")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}
