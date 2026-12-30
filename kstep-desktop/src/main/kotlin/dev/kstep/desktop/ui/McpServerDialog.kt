package dev.kstep.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.desktop.mcp.DesktopMcpServerManager
import dev.kstep.desktop.mcp.McpDialogText
import dev.kstep.desktop.mcp.mcpDialogState
import dev.kstep.desktop.mcp.parsePortInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MCP_DIALOG_WIDTH_DP = 520
private const val COPIED_MS = 1500L
private const val ARROW_STEP_DP = 40
private val SCROLLBAR_SPACE = 16.dp

/**
 * The dialog of the built-in MCP server (ADR-0095). Closing it (Esc or Close) stores a valid port that was typed and
 * leaves the server as it is. The focus starts on "Close". The token is never shown; the command preview contains the
 * literal `<token>`. Copying is always a click, and the clipboard is never cleared by the application.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun McpServerDialog(
    manager: DesktopMcpServerManager,
    onClose: () -> Unit,
) {
    val status by manager.status.collectAsState()
    val settings by manager.settingsState.collectAsState()
    val saveFailed by manager.lastSaveFailed.collectAsState()
    val hasToken by manager.hasToken.collectAsState()
    val allowFiles by manager.allowFiles.collectAsState()
    val allowConfiguration by manager.allowConfiguration.collectAsState()
    val state = mcpDialogState(status, settings, hasToken, saveFailed, allowFiles, allowConfiguration)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf<String?>(null) }
    var confirmRegenerate by remember { mutableStateOf(false) }
    var regenerateFailed by remember { mutableStateOf(false) }
    var portText by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    var portInvalid by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(COPIED_MS)
            copied = null
        }
    }
    val commitPort = {
        val parsed = parsePortInput(portText)
        if (parsed == null) {
            portInvalid = true
        } else {
            portInvalid = false
            // the same value again retries a save that failed
            if (parsed != manager.settingsState.value.port || manager.lastSaveFailed.value) manager.setPort(parsed)
        }
    }
    // Closing takes over a typed port; an invalid text is dropped (the stored port stays) and never blocks closing.
    val closeWithCommit = {
        if (state.portEditable) commitPort()
        onClose()
    }
    val closeFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val step = with(LocalDensity.current) { ARROW_STEP_DP.dp.toPx() }
    AlertDialog(
        onDismissRequest = closeWithCommit,
        // only Page Up/Down: the arrows, Home and End belong to the port field
        modifier =
            Modifier.width(MCP_DIALOG_WIDTH_DP.dp).onPreviewKeyEvent {
                scrollByKey(it, scroll, step, pagesOnly = true)
            },
        title = { Text(McpDialogText.TITLE) },
        text = {
            // Scrollable: a Column hands each child only the height that is left, so in a window that is too low for
            // all the content the lower children (the copy buttons) were squeezed to nothing instead of scrolling.
            Box {
                Column(
                    Modifier.verticalScroll(scroll).padding(end = SCROLLBAR_SPACE),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LabeledSwitch(
                        title = McpDialogText.SWITCH,
                        subtitle = state.statusText,
                        extra = state.warningText,
                        checked = settings.enabled,
                        onCheckedChange = { manager.setEnabled(it) },
                        modifier = Modifier,
                        alignment = Alignment.CenterVertically,
                    )
                    LabeledSwitch(
                        title = McpDialogText.CONFIG_SWITCH,
                        subtitle = McpDialogText.CONFIG_SUBTITLE,
                        reason = state.configurationReason,
                        checked = state.configurationChecked,
                        enabled = state.configurationEnabled,
                        onCheckedChange = { manager.setAllowConfiguration(it) },
                    )
                    LabeledSwitch(
                        title = McpDialogText.ACTIONS_SWITCH,
                        subtitle = McpDialogText.ACTIONS_SUBTITLE,
                        reason = state.actionsReason,
                        checked = state.actionsChecked,
                        enabled = state.actionsEnabled,
                        onCheckedChange = { manager.setAllowActions(it) },
                    )
                    LabeledSwitch(
                        title = McpDialogText.FILES_SWITCH,
                        subtitle = McpDialogText.FILES_SUBTITLE,
                        reason = state.filesReason,
                        checked = state.filesChecked,
                        enabled = state.filesEnabled,
                        onCheckedChange = { manager.setAllowFiles(it) },
                    )
                    state.useActualPortLabel?.let { label ->
                        TextButton(onClick = { manager.adoptActualPort() }) { Text(label) }
                    }
                    OutlinedTextField(
                        value = portText,
                        onValueChange = {
                            portText = it
                            portInvalid = parsePortInput(it) == null
                        },
                        label = { Text("Port") },
                        singleLine = true,
                        enabled = state.portEditable,
                        isError = portInvalid,
                        supportingText = {
                            val reason = if (portInvalid) McpDialogText.PORT_RANGE else state.portReason
                            if (reason != null) Text(reason, fontSize = 12.sp)
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .reportsTextInputFocus()
                                .onFocusChanged { if (!it.isFocused && state.portEditable) commitPort() }
                                .onPreviewKeyEvent { event ->
                                    if (event.key == Key.Enter &&
                                        event.type == KeyEventType.KeyDown &&
                                        state.portEditable
                                    ) {
                                        commitPort()
                                        true
                                    } else {
                                        false
                                    }
                                },
                    )
                    Text(state.hintText, fontSize = 12.sp, color = DIM)
                    // not wrapped in a SelectionContainer: the preview cannot be selected, only copied with the buttons
                    Text(
                        state.commandPreview,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                    Text("Token  ${McpDialogText.TOKEN_MASK}", fontSize = 12.sp, color = DIM)
                    if (regenerateFailed) Text(McpDialogText.TOKEN_FAILED, fontSize = 12.sp, color = DIM)
                    state.copyReason?.let { Text(it, fontSize = 12.sp, color = DIM) }
                    // FlowRow, not Row: three buttons do not fit in one line of the dialog, and a Row squeezes the later
                    // ones to nothing (empty buttons, "Regenerate Token…" gone).
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            enabled = state.copyEnabled,
                            onClick = {
                                manager.copyCommand()?.let { text ->
                                    scope.launch { if (ClipboardText.write(clipboard, text)) copied = "command" }
                                }
                            },
                        ) { Text(if (copied == "command") "Copied" else "Copy Command") }
                        OutlinedButton(
                            enabled = state.copyEnabled,
                            onClick = {
                                manager.copyToken()?.let { text ->
                                    scope.launch { if (ClipboardText.write(clipboard, text)) copied = "token" }
                                }
                            },
                        ) { Text(if (copied == "token") "Copied" else "Copy Token") }
                        TextButton(
                            enabled = state.copyEnabled,
                            onClick = { confirmRegenerate = true },
                        ) { Text("Regenerate Token…") }
                    }
                }
                // as high as the content and no higher: the scrollbar must not stretch the dialog
                Box(Modifier.matchParentSize()) {
                    VerticalScrollbar(
                        rememberScrollbarAdapter(scroll),
                        Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        },
        confirmButton = {
            // inside the dialog: from outside, the button is not attached yet when the effect runs
            LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
            TextButton(onClick = closeWithCommit, modifier = Modifier.focusRequester(closeFocus)) { Text("Close") }
        },
    )
    if (confirmRegenerate) {
        AlertDialog(
            onDismissRequest = { confirmRegenerate = false },
            title = { Text(McpDialogText.REGEN_TITLE) },
            text = { Text(McpDialogText.REGEN_TEXT) },
            // Cancel is the primary button and the Esc target; replacing is the deliberate second choice
            confirmButton = { Button(onClick = { confirmRegenerate = false }) { Text("Cancel") } },
            dismissButton = {
                TextButton(
                    onClick = {
                        regenerateFailed = !manager.regenerateToken()
                        confirmRegenerate = false
                    },
                ) { Text("Regenerate") }
            },
        )
    }
}

/**
 * A switch with its title and subtitle. The switch carries the title as its name, so a screen reader can tell the four
 * apart; a locked one says why in its name. The row is not clickable.
 */
@Composable
private fun LabeledSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier.padding(start = 24.dp),
    enabled: Boolean = true,
    reason: String? = null,
    extra: String? = null,
    alignment: Alignment.Vertical = Alignment.Top,
) {
    Row(
        modifier,
        verticalAlignment = alignment,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier =
                Modifier.semantics {
                    contentDescription = if (enabled || reason == null) title else "$title. $reason"
                    stateDescription =
                        listOfNotNull(if (checked) "On" else "Off", reason, subtitle, extra).joinToString(". ")
                },
        )
        Column {
            Text(title, fontSize = 14.sp)
            Text(subtitle, fontSize = 12.sp, color = DIM)
            reason?.let { Text(it, fontSize = 12.sp, color = DIM) }
            extra?.let { Text(it, fontSize = 12.sp, color = DIM) }
        }
    }
}
