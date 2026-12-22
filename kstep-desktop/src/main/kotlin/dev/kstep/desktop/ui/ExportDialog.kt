package dev.kstep.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.cli.DesktopExportWorker
import dev.kstep.desktop.export.ExportAvailability
import dev.kstep.desktop.export.ExportFormat
import dev.kstep.desktop.export.ExportPathText
import dev.kstep.desktop.export.ExportPhase
import dev.kstep.desktop.export.ExportState
import dev.kstep.desktop.export.ExportText
import dev.kstep.desktop.export.FormatKind
import dev.kstep.desktop.export.Overwrite
import dev.kstep.desktop.export.SketchAvailability
import dev.kstep.desktop.run.ErrorParser
import dev.kstep.desktop.run.SandboxNotice

internal const val DIALOG_WIDTH_DP = 480

/** What the dialog needs to know besides the export state (all of it from the window, none of it from a worker). */
internal class ExportDialogContext(
    val scriptName: String,
    /** The editor has unsaved changes: the export runs on the saved file (ADR-0057, ADR-0086). */
    val dirty: Boolean,
    /** The preview shows an unsaved buffer (Run Unsaved, ADR-0086); the export still uses the saved file. */
    val previewIsBuffer: Boolean = false,
    /** The preview reported "native bridge unavailable": every format needs it, so the rows are disabled. */
    val nativeUnavailable: Boolean,
    /** The save before an export failed (the export was not started). */
    val saveError: String?,
    /** Changes every second while an export runs, so the dialog redraws its elapsed time. */
    val tick: Long,
    val elapsedSince: (Long) -> Long,
    /** The "check the model before saving" choice (ADR-0133); remembered between sessions. */
    val validateModel: Boolean = false,
    /** What the preview run said about the sketches of the saved script (ADR-0137). */
    val sketches: SketchAvailability = SketchAvailability.Unknown,
)

/**
 * The export dialog (ADR-0057): format first, then the target, then a single action. Format rows are plain text rows
 * (name, extension, purpose), no icons. A replacement is confirmed inline with a destructive primary button; while the
 * export runs, one indeterminate bar, the phase and the elapsed time are shown and Esc or Cmd/Ctrl+. stops it. A failed
 * export shows its code and message here and keeps all settings.
 */
@Composable
internal fun ExportDialog(
    state: ExportState,
    context: ExportDialogContext,
    onFormat: (ExportFormat) -> Unit,
    onChoose: () -> Unit,
    onExport: (saveFirst: Boolean) -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
    sandboxNotice: SandboxNotice? = null,
    onScriptTarget: (Int) -> Unit = {},
    onValidateModel: (Boolean) -> Unit = {},
) {
    val running = state as? ExportState.Running
    AlertDialog(
        onDismissRequest = { if (running != null) onStop() else onClose() },
        modifier =
            Modifier.width(DIALOG_WIDTH_DP.dp).onPreviewKeyEvent { event ->
                val stop = event.key == Key.Period && (event.isMetaPressed || event.isCtrlPressed)
                if (stop && running != null && event.type == KeyEventType.KeyDown) {
                    onStop()
                    true
                } else {
                    false
                }
            },
        title = { Text("Export ${context.scriptName}") },
        text = {
            // The content scrolls, so nothing is cut off in a small window; the buttons stay outside.
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (state) {
                    is ExportState.Configuring ->
                        ConfiguringBody(
                            state,
                            context,
                            onFormat,
                            onChoose,
                            onScriptTarget,
                            onValidateModel,
                        )
                    is ExportState.Running -> RunningBody(state, context)
                    is ExportState.Succeeded -> {
                        val line =
                            if (state.sectionView) {
                                ExportText.sectionSuccessLine(state.fileName)
                            } else {
                                ExportText.successLine(state.fileName, state.bytes)
                            }
                        Text(line, fontSize = 13.sp)
                        state.note?.let { Text(ErrorParser.sanitize(it), fontSize = 12.sp, color = DIM) }
                    }
                }
                sandboxNotice?.let { SandboxMark(it, DIM) }
            }
        },
        confirmButton = {
            when (state) {
                is ExportState.Configuring -> ConfiguringActions(state, context, onExport, onClose)
                is ExportState.Running ->
                    OutlinedButton(
                        onClick = onStop,
                        enabled =
                            state.phase != dev.kstep.desktop.export.ExportPhase.WRITING,
                    ) {
                        Text("Stop")
                    }
                is ExportState.Succeeded -> TextButton(onClick = onClose) { Text("Close") }
            }
        },
    )
}

private fun formatReason(
    format: ExportFormat,
    context: ExportDialogContext,
): String? = ExportAvailability.reason(format, context.nativeUnavailable, context.sketches)

@Composable
private fun ConfiguringBody(
    state: ExportState.Configuring,
    context: ExportDialogContext,
    onFormat: (ExportFormat) -> Unit,
    onChoose: () -> Unit,
    onScriptTarget: (Int) -> Unit,
    onValidateModel: (Boolean) -> Unit,
) {
    // The focus starts on the chosen format (if it can be chosen); there is no Enter default that would export.
    val formatFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!state.sectionView && formatReason(state.format, context) == null) {
            runCatching { formatFocus.requestFocus() }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ScriptTargetsRow(state, onScriptTarget)
        // a section view is always a STEP file: there is nothing to choose
        if (state.sectionView) {
            Text("Section view as STEP AP242", fontSize = 13.sp)
            formatReason(state.format, context)?.let { Text(it, fontSize = 12.sp, color = WARN) }
        } else {
            Text("Format", fontSize = 12.sp, color = DIM)
        }
        (if (state.sectionView) emptyList() else ExportFormat.ALL).forEach { format ->
            if (format.kind == FormatKind.DRAWING &&
                format == ExportFormat.ALL.first { it.kind == FormatKind.DRAWING }
            ) {
                Text("Drawing (2D views)", fontSize = 12.sp, color = DIM, modifier = Modifier.padding(top = 4.dp))
            }
            if (format.kind == FormatKind.SKETCH && format == ExportFormat.ALL.first { it.kind == FormatKind.SKETCH }) {
                Text("Sketch (2D)", fontSize = 12.sp, color = DIM, modifier = Modifier.padding(top = 4.dp))
            }
            val reason = formatReason(format, context)
            val enabled = reason == null
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = state.format == format,
                    onClick = { onFormat(format) },
                    enabled = enabled,
                    modifier = if (state.format == format) Modifier.focusRequester(formatFocus) else Modifier,
                )
                Column(Modifier.padding(start = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            format.label,
                            fontSize = 13.sp,
                            color = if (enabled) androidx.compose.ui.graphics.Color.Unspecified else DIM,
                        )
                        Text(
                            format.extension,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = DIM,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    Text(format.purpose, fontSize = 12.sp, color = DIM)
                    if (reason != null) {
                        Text(
                            reason,
                            fontSize = 12.sp,
                            color = if (format.kind != FormatKind.SKETCH) WARN else DIM,
                        )
                    } else if (format.kind == FormatKind.DRAWING && state.format == format) {
                        Text(ExportText.DRAWING_VIEWS_NOTE, fontSize = 12.sp, color = DIM)
                    } else {
                        ExportAvailability
                            .hint(
                                format,
                                context.sketches,
                            )?.let { Text(it, fontSize = 12.sp, color = DIM) }
                    }
                }
            }
        }
        Text("Save to", fontSize = 12.sp, color = DIM, modifier = Modifier.padding(top = 8.dp))
        val label = state.target?.let(ExportPathText::label)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (label == null) {
                Text(
                    "No target chosen",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Box(Modifier.weight(1f)) {
                    WithTip(label.full) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                label.fileName,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                label.folder,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = DIM,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            TextButton(onClick = onChoose) { Text("Choose…", fontSize = 13.sp) }
        }
        if (state.format.kind == FormatKind.SOLID) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = context.validateModel, onCheckedChange = onValidateModel)
                Text(ExportText.VALIDATE_LABEL, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
            }
        }
        (state.overwrite as? Overwrite.NeedsConfirm)?.let { overwrite ->
            Text(
                ExportText.overwriteLine(
                    state.target
                        ?.fileName
                        ?.toString()
                        .orEmpty(),
                    overwrite.bytes,
                ),
                fontSize = 12.sp,
                color = WARN,
            )
        }
        for (note in ExportText.unsavedNotes(context.dirty, context.previewIsBuffer)) {
            Text(note, fontSize = 12.sp, color = DIM)
        }
        state.notice?.let { Text(it, fontSize = 12.sp, color = DIM) }
        (state.error?.let { ExportText.errorLine(it) } ?: context.saveError)?.let {
            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * The names the script suggested (ADR-0063): one muted line for a single name, a row of plain text buttons for two to
 * four. Nothing is drawn without an `export { }` block, so the dialog of an ordinary script is unchanged.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptTargetsRow(
    state: ExportState.Configuring,
    onScriptTarget: (Int) -> Unit,
) {
    val targets = state.scriptTargets
    when {
        targets.isEmpty() -> Unit
        targets.size == 1 ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("From script: ", fontSize = 12.sp, color = DIM)
                Text(targets[0].fileName, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = DIM)
            }
        else -> {
            Text("From script", fontSize = 12.sp, color = DIM)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                targets.forEachIndexed { index, target ->
                    TextButton(onClick = { onScriptTarget(index) }) {
                        Text(
                            target.fileName,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            color =
                                if (state.selectedScriptTarget == index) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    DIM
                                },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfiguringActions(
    state: ExportState.Configuring,
    context: ExportDialogContext,
    onExport: (saveFirst: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val replace = state.overwrite is Overwrite.NeedsConfirm
    val ready = state.target != null && formatReason(state.format, context) == null
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val cancelFocus = remember { FocusRequester() }
        LaunchedEffect(state.sectionView) {
            if (state.sectionView) runCatching { cancelFocus.requestFocus() }
        }
        TextButton(onClick = onClose, modifier = Modifier.focusRequester(cancelFocus)) { Text("Cancel") }
        if (context.dirty) {
            OutlinedButton(onClick = { onExport(false) }, enabled = ready) { Text("Export Saved Version") }
        }
        Button(
            onClick = { onExport(context.dirty) },
            enabled = ready,
            colors =
                if (replace) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                },
        ) {
            Text(
                when {
                    replace && context.dirty -> "Save and Replace"
                    replace -> "Replace"
                    context.dirty -> "Save and Export"
                    else -> "Export"
                },
            )
        }
    }
}

@Composable
private fun RunningBody(
    state: ExportState.Running,
    context: ExportDialogContext,
) {
    val fraction =
        if (state.phase ==
            ExportPhase.WRITING
        ) {
            ExportText.progressFraction(state.writtenBytes, state.totalBytes)
        } else {
            null
        }
    val line =
        ExportText.stepLine(
            state.phase,
            context.elapsedSince(state.startedAtMs),
            DesktopExportWorker.EXPORT_TIMEOUT_MILLIS,
            state.writtenBytes,
            state.totalBytes,
        )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val barModifier =
            Modifier.fillMaxWidth().semantics {
                contentDescription = line
                progressBarRangeInfo =
                    if (fraction != null) ProgressBarRangeInfo(fraction, 0f..1f) else ProgressBarRangeInfo.Indeterminate
            }
        if (fraction != null) {
            LinearProgressIndicator(progress = { fraction }, modifier = barModifier)
        } else {
            LinearProgressIndicator(modifier = barModifier)
        }
        Text(line, fontSize = 13.sp, style = TextStyle(fontFeatureSettings = "tnum"))
        Text(
            state.target.fileName
                ?.toString()
                .orEmpty(),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = DIM,
        )
    }
}
