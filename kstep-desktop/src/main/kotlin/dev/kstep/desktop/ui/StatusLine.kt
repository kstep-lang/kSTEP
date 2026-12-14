package dev.kstep.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.desktop.run.SandboxNotice
import dev.kstep.desktop.status.FittedStatus
import dev.kstep.desktop.status.PreviewOriginLabel
import dev.kstep.desktop.status.StatusLineText
import dev.kstep.desktop.status.StatusSegment
import dev.kstep.desktop.status.StatusSegments

internal const val TAG_STATUS_FILE = "status.file"
internal const val TAG_STATUS_EXPORT = "status.export"
internal const val TAG_STATUS_SANDBOX = "status.sandbox"
internal const val TAG_STATUS_RUN = "status.run"
internal const val TAG_STATUS_ORIGIN = "status.origin"
internal const val TAG_STATUS_AGENT = "status.agent"
private const val FILE_MIN_DP = 64
private const val FILE_MAX_DP = 220
private const val GROUP_WEIGHT = 2f

/** "Edited by agent" with an optional Undo link; [onUndo] null = text only. */
internal data class AgentEditPart(
    val text: String,
    val onUndo: (() -> Unit)?,
)

internal fun Modifier.tagged(
    tag: String,
    probe: ((String, Rect) -> Unit)?,
): Modifier =
    testTag(tag).let { tagged ->
        if (probe == null) tagged else tagged.onGloballyPositioned { probe(tag, it.boundsInRoot()) }
    }

/**
 * The left part of the bottom status bar (ADR-0099, formerly the right part of the toolbar, ADR-0064): file name, then
 * the export line, the sandbox notice, the agent edit, the run status and the preview label. Separators only stand
 * between things that are shown.
 *
 * When the room is short, things give way in this order: the file name (it has its own share, one third of the row
 * besides the right group's two thirds, between 64 and 220 dp; an unused part of that share is not handed over), then
 * the export line, then the low, medium and high run segments, the essential run segments last (they stay as segments
 * and end in an ellipsis only once the export line has nothing left to give). "Show in Folder", the sandbox notice, the
 * agent edit and the preview label are never cut.
 * [probe] reports the bounds of the tagged parts (tests only).
 */
@Composable
internal fun RowScope.StatusLine(
    fileName: String?,
    exportText: String?,
    onShowInFolder: () -> Unit,
    sandboxNotice: SandboxNotice?,
    statusSegments: List<StatusSegment>,
    /** Reports what the run status shows after fitting (tests only). */
    fitProbe: ((FittedStatus) -> Unit)? = null,
    probe: ((String, Rect) -> Unit)? = null,
    /** What the picture came from (ADR-0086); drawn in the accent colour when it is an unsaved buffer. */
    previewLabel: PreviewOriginLabel? = null,
    accent: Color = ACCENT_LIGHT,
    /** The last edit of an agent (ADR-0097), its own part that is never cut. */
    agentEdit: AgentEditPart? = null,
    /** Tooltip of the export line, which is the first thing to be cut on the right side. */
    exportTip: String? = null,
) {
    val hasRight =
        exportText != null ||
            sandboxNotice != null ||
            agentEdit != null ||
            statusSegments.isNotEmpty() ||
            previewLabel != null
    Text(
        StatusLineText.fileLabel(fileName),
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier
                .padding(start = 8.dp)
                .widthIn(min = FILE_MIN_DP.dp, max = FILE_MAX_DP.dp)
                .weight(1f, fill = false)
                .tagged(TAG_STATUS_FILE, probe),
    )
    if (!hasRight) return
    StatusSeparator()
    Row(
        Modifier.weight(GROUP_WEIGHT),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (exportText != null) {
            // the only weighted child: it gets what the others leave, so it is cut before the run status
            Box(Modifier.weight(1f, fill = false)) {
                WithTip(exportTip) {
                    Text(
                        exportText,
                        fontSize = 12.sp,
                        color = DIM,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.tagged(TAG_STATUS_EXPORT, probe),
                    )
                }
            }
            StatusBarLink("Show in Folder", onShowInFolder)
            if (sandboxNotice != null || agentEdit != null || statusSegments.isNotEmpty() || previewLabel != null) {
                StatusSeparator()
            }
        }
        if (sandboxNotice != null) {
            SandboxMark(
                sandboxNotice,
                warningTextColor(isSystemInDarkTheme()),
                Modifier.tagged(TAG_STATUS_SANDBOX, probe),
            )
            if (agentEdit != null || statusSegments.isNotEmpty() || previewLabel != null) StatusSeparator()
        }
        if (agentEdit != null) {
            AgentEdit(agentEdit, Modifier.tagged(TAG_STATUS_AGENT, probe))
            if (statusSegments.isNotEmpty() || previewLabel != null) StatusSeparator()
        }
        if (statusSegments.isNotEmpty()) {
            // Unweighted: measured before the export line. Compose measures unweighted children in order, so the room
            // of the preview label (declared after it) is held back.
            val reserve =
                if (previewLabel == null) {
                    0.dp
                } else {
                    statusTextWidth(StatusLineText.SEPARATOR) + statusTextWidth(previewLabel.text)
                }
            RunStatusText(
                statusSegments,
                fitProbe,
                Modifier.reservingTrailing(reserve).tagged(TAG_STATUS_RUN, probe),
            )
        }
        if (previewLabel != null) {
            if (statusSegments.isNotEmpty()) StatusSeparator()
            Text(
                previewLabel.text,
                fontSize = 12.sp,
                color = if (previewLabel == PreviewOriginLabel.SAVED) DIM else accent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                // Unweighted (ADR-0094 D3d-2): it takes its natural width, the run status leaves room for it.
                modifier = Modifier.tagged(TAG_STATUS_ORIGIN, probe),
            )
        }
    }
}

@Composable
private fun StatusSeparator() {
    Text(StatusLineText.SEPARATOR, fontSize = 12.sp, color = DIM, maxLines = 1, softWrap = false)
}

@Composable
private fun AgentEdit(
    part: AgentEditPart,
    modifier: Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(part.text, fontSize = 12.sp, color = DIM, maxLines = 1, softWrap = false)
        part.onUndo?.let { undo ->
            StatusBarLink("Undo", undo, Modifier.semantics { contentDescription = "Undo agent edit" })
        }
    }
}

/** The width of [text] as one unwrapped line of the status bar (12 sp with the letter spacing of the theme). */
@Composable
private fun statusTextWidth(text: String): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = 12.sp))
    val width = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
    return with(LocalDensity.current) { width.toDp() }
}

/** Measures with [reserve] of the incoming width held back for what follows. */
private fun Modifier.reservingTrailing(reserve: Dp): Modifier =
    layout { measurable, constraints ->
        val max =
            if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - reserve.roundToPx()).coerceAtLeast(0)
            } else {
                constraints.maxWidth
            }
        val placeable =
            measurable.measure(constraints.copy(minWidth = constraints.minWidth.coerceAtMost(max), maxWidth = max))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

/**
 * The run status (ADR-0094): whole segments, the least important ones left out when the room is short. The full text is
 * the accessibility description and the tooltip once something is left out (or the last segment is still cut).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RunStatusText(
    segments: List<StatusSegment>,
    fitProbe: ((FittedStatus) -> Unit)?,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier) {
        val fitted = StatusSegments.fit(segments, StatusSegments.maxChars(maxWidth.value))
        fitProbe?.invoke(fitted)
        var cut by remember { mutableStateOf(false) }
        val long = if (fitted.detail.isEmpty()) fitted.full else fitted.full + "\n" + fitted.detail
        val text: @Composable () -> Unit = {
            Text(
                fitted.shown,
                fontSize = 12.sp,
                color = DIM,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { cut = it.hasVisualOverflow },
                modifier = Modifier.semantics { contentDescription = long },
            )
        }
        if (fitted.droppedCount > 0 || cut || fitted.detail.isNotEmpty()) {
            TooltipArea(
                tooltip = {
                    Box(Modifier.background(Color.Black.copy(alpha = 0.8f)).padding(6.dp)) {
                        Text(
                            long,
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                    }
                },
            ) { text() }
        } else {
            text()
        }
    }
}
