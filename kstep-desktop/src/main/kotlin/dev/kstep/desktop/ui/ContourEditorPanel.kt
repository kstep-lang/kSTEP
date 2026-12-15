package dev.kstep.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.model.PartTable
import dev.kstep.desktop.pick.ContourCheck
import dev.kstep.desktop.pick.ContourKeep
import dev.kstep.desktop.pick.ContourRules
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.contourPlaneAxes
import kotlin.math.roundToInt

private val LONG_SIDE = 240.dp
private val SHORT_SIDE = 80.dp

/** Half the side of the 24 dp target of a point. */
private val HIT_RADIUS = 12.dp
private val DASH = 6.dp
private val POINT_RADIUS = 4.dp
private const val MAX_BOXES = 500
private const val GRID_LINES = 10
private const val GRID_ALPHA = 0.25f

/** The colours of the editor's drawing; every outline must keep a contrast of 3:1 on [background]. */
internal class ContourColors(
    val background: Color,
    val parts: Color,
    val contour: Color,
)

internal fun contourColors(scheme: ColorScheme) =
    ContourColors(background = scheme.surface, parts = scheme.onSurfaceVariant, contour = scheme.primary)

/** What a screen reader says about the drawing. */
internal fun contourDescription(
    state: SectionState,
    editor: ContourEditorState,
): String {
    val face = "XYZ"[state.contourAxis]
    val shape = if (editor.closed) "closed" else "open"
    val keeps = if (state.contourKeep == ContourKeep.Outside) "keeps outside" else "keeps inside"
    val check = ContourRules.validate(editor.flat()).takeIf { editor.closed } as? ContourCheck.Ok
    val area = check?.let { ", area ${it.areaPercent.roundToInt()} %" }.orEmpty()
    return "Contour on $face face, ${editor.points.size} points, $shape, $keeps$area"
}

/** The boxes of the visible parts on the face across [axis], as `u0, v0, u1, v1` in percent. */
internal fun contourPartBoxes(
    parts: PartTable?,
    frame: SectionFrame,
    axis: Int,
    hidden: BooleanArray?,
): List<DoubleArray> {
    if (parts == null || !frame.contourFaceUsable(axis)) return emptyList()
    val (u, v) = contourPlaneAxes(axis)

    fun percent(
        value: Double,
        a: Int,
    ) = (value - frame.min[a]) / (frame.max[a] - frame.min[a]) * 100.0
    return parts.parts
        .asSequence()
        .filterIndexed { i, p -> p.triangleCount > 0 && !(hidden != null && i < hidden.size && hidden[i]) }
        .map { p ->
            doubleArrayOf(
                percent(p.bboxMin[u], u),
                percent(p.bboxMin[v], v),
                percent(p.bboxMax[u], u),
                percent(p.bboxMax[v], v),
            )
        }.filter { box -> box.all { it.isFinite() } }
        .take(MAX_BOXES + 1)
        .toList()
}

/**
 * The contour editor below the toolbar (ADR-0155 D11): a drawing of the face across the axis and the same points as
 * text. It is no dialog: the window stays usable. It only takes keys while it has the focus.
 */
@Composable
internal fun ContourEditorPanel(
    state: SectionState,
    parts: PartTable?,
    frame: SectionFrame,
    hidden: BooleanArray?,
    onApply: (DoubleArray) -> Unit,
    onKeep: (ContourKeep) -> Unit,
    onClose: () -> Unit,
) {
    var editor by remember { mutableStateOf(ContourEditorState.of(state.contourPoints)) }
    LaunchedEffect(state.contourPoints.contentHashCode()) {
        // changed from outside, for example by an agent
        if (!editor.applied.contentEquals(state.contourPoints)) editor = ContourEditorState.of(state.contourPoints)
    }
    var text by remember(editor.applied.contentHashCode()) { mutableStateOf(formatContourText(editor.applied)) }
    val apply by rememberUpdatedState(onApply)
    val close by rememberUpdatedState(onClose)
    val send: (ContourEvent) -> Unit =
        remember {
            { event ->
                val (next, effect) = ContourEditor.reduce(editor, event)
                editor = next
                when (effect) {
                    is ContourEffect.Apply -> apply(effect.points)
                    ContourEffect.ClosePanel -> close()
                    null -> Unit
                }
            }
        }
    Surface(tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().testTag("contour-editor")) {
        Row(
            Modifier.padding(8.dp).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else if (event.key == Key.Escape) {
                    send(ContourEvent.Escape)
                    true
                } else if (event.key == Key.Enter && (event.isCtrlPressed || event.isMetaPressed)) {
                    send(ContourEvent.ApplyText(text))
                    true
                } else {
                    false
                }
            },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (frame.contourFaceUsable(state.contourAxis)) {
                ContourCanvas(state, editor, parts, frame, hidden, send)
            } else {
                Text(ContourRules.FLAT_FACE, style = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.width(260.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Points in percent (u v per line)") },
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp).reportsTextInputFocus(),
                )
                Row {
                    TextButton(onClick = { send(ContourEvent.ApplyText(text)) }) { Text("Apply points") }
                    TextButton(onClick = { send(ContourEvent.Clear) }) { Text("Clear") }
                    TextButton(onClick = onClose) { Text("Close") }
                }
                editor.message?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            Column {
                KeepChoice("Keep outside (remove inside)", state.contourKeep == ContourKeep.Outside) {
                    onKeep(ContourKeep.Outside)
                }
                KeepChoice("Keep inside (remove outside)", state.contourKeep == ContourKeep.Inside) {
                    onKeep(ContourKeep.Inside)
                }
                Text(
                    "Click to add points, click the first point or press Enter to close.\n" +
                        "Drag a point to move it, Delete removes it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun KeepChoice(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        Modifier.heightIn(min = 32.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ContourCanvas(
    state: SectionState,
    editor: ContourEditorState,
    parts: PartTable?,
    frame: SectionFrame,
    hidden: BooleanArray?,
    send: (ContourEvent) -> Unit,
) {
    val (width, height) = canvasSize(frame, state.contourAxis)
    val boxes =
        remember(parts, frame, state.contourAxis, hidden) {
            contourPartBoxes(parts, frame, state.contourAxis, hidden)
        }
    val colors = contourColors(MaterialTheme.colorScheme)
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(editor)
    val density = LocalDensity.current
    val radiusPx = with(density) { HIT_RADIUS.toPx() }
    Column {
        Canvas(
            Modifier
                .size(width, height)
                .border(1.dp, if (focused) colors.contour else colors.parts)
                .testTag("contour-canvas")
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.Enter -> send(ContourEvent.Enter)
                        Key.Delete, Key.Backspace -> send(ContourEvent.Delete)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }.pointerInput(width, height) {
                    detectTapGestures { at ->
                        focus.requestFocus()
                        val radius = HitRadius(radiusPx * 100.0 / size.width, radiusPx * 100.0 / size.height)
                        send(ContourEvent.Click(percentAt(at, size.width, size.height), radius))
                    }
                }.pointerInput(width, height) {
                    detectDragGestures(
                        onDragStart = { at ->
                            focus.requestFocus()
                            val radius = HitRadius(radiusPx * 100.0 / size.width, radiusPx * 100.0 / size.height)
                            contourHit(current.points, percentAt(at, size.width, size.height), radius)
                                ?.let { send(ContourEvent.DragStart(it)) }
                        },
                        onDragEnd = { send(ContourEvent.DragEnd) },
                        onDragCancel = { send(ContourEvent.DragEnd) },
                    ) { change, _ ->
                        send(ContourEvent.DragMove(percentAt(change.position, size.width, size.height)))
                    }
                }.semantics { contentDescription = contourDescription(state, editor) },
        ) {
            drawFace(boxes.take(MAX_BOXES), editor, colors)
        }
        if (boxes.size > MAX_BOXES) {
            Text("Only the first $MAX_BOXES parts are outlined", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun percentAt(
    at: Offset,
    width: Int,
    height: Int,
) = toPercent(at.x, at.y, width.toFloat(), height.toFloat())

/** The proportions of the face, the longer side 240 dp and no side under 80 dp. */
private fun canvasSize(
    frame: SectionFrame,
    axis: Int,
): Pair<Dp, Dp> {
    val (u, v) = contourPlaneAxes(axis)
    val width = frame.max[u] - frame.min[u]
    val height = frame.max[v] - frame.min[v]
    val ratio = (width / height).toFloat()
    return if (ratio >= 1f) {
        LONG_SIDE to (LONG_SIDE / ratio).coerceAtLeast(SHORT_SIDE)
    } else {
        (LONG_SIDE * ratio).coerceAtLeast(SHORT_SIDE) to LONG_SIDE
    }
}

private fun DrawScope.drawFace(
    boxes: List<DoubleArray>,
    editor: ContourEditorState,
    colors: ContourColors,
) {
    fun at(
        u: Double,
        v: Double,
    ) = Offset((u / 100.0 * size.width).toFloat(), ((1.0 - v / 100.0) * size.height).toFloat())
    drawRect(colors.background)
    for (i in 1 until GRID_LINES) {
        val x = size.width * i / GRID_LINES
        val y = size.height * i / GRID_LINES
        drawLine(colors.parts.copy(alpha = GRID_ALPHA), Offset(x, 0f), Offset(x, size.height))
        drawLine(colors.parts.copy(alpha = GRID_ALPHA), Offset(0f, y), Offset(size.width, y))
    }
    boxes.forEach { b ->
        val topLeft = at(b[0], b[3])
        val bottomRight = at(b[2], b[1])
        drawRect(
            colors.parts,
            topLeft,
            Size(bottomRight.x - topLeft.x, bottomRight.y - topLeft.y),
            style = Stroke(1.dp.toPx()),
        )
    }
    val points = editor.points.map { at(it.u, it.v) }
    // dashed: these points are not the ones the section is cut with
    val dash =
        if (editor.unapplied()) {
            PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), DASH.toPx()))
        } else {
            null
        }
    for (i in points.indices) {
        if (i == points.lastIndex && !editor.closed) break
        drawLine(
            colors.contour,
            points[i],
            points[(i + 1) % points.size],
            strokeWidth = 2.dp.toPx(),
            pathEffect = dash,
        )
    }
    points.forEachIndexed { i, p ->
        drawCircle(colors.contour, POINT_RADIUS.toPx(), p)
        if (i == editor.selected) drawCircle(colors.contour, HIT_RADIUS.toPx() * 2 / 3, p, style = Stroke(2.dp.toPx()))
    }
}
