package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.desktop.feature.FeatureRow
import dev.kstep.desktop.feature.FeatureRowStatus
import dev.kstep.desktop.feature.FeatureText
import dev.kstep.desktop.feature.FeatureTreeModel
import dev.kstep.desktop.feature.FeatureTreeState

private val ROW_HEIGHT = 24.dp
private val HEADER_HEIGHT = 28.dp
private val ORDINAL_WIDTH = 28.dp
private val ACCENT_BAR = 2.dp
private const val NOT_REACHED_ALPHA = 0.45f
private const val SELECT_ALPHA = 0.18f
private const val HEADER_NAME_CHARS = 28

/**
 * The Features panel (ADR-0118): the rows of a stored feature history, a quiet status per row (nothing for ok, a "!"
 * in a circle for a failure, dimmed for "not reached"), a detail area for the selected row and a footer. All text and
 * logic come from [FeatureTreeModel]; this file only draws them.
 */
@Composable
internal fun FeaturePanel(
    state: FeatureTreeState,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    rebuildEnabled: Boolean,
    rebuildDisabledReason: String?,
    rebuilding: Boolean,
    notice: String?,
    onRebuild: () -> Unit,
    onClose: () -> Unit,
    dark: Boolean,
    background: Color,
    modifier: Modifier = Modifier,
) {
    if (state is FeatureTreeState.Empty) return
    val accent = if (dark) ACCENT_DARK else ACCENT_LIGHT
    val textColor = if (dark) Color(0xFFE6E6E6) else Color(0xFF1B1B1B)
    val panelBackground =
        androidx.compose.ui.graphics.lerp(
            background,
            if (dark) Color.White else Color.Black,
            if (dark) 0.04f else 0.03f,
        )
    val focus = remember { FocusRequester() }
    val rows = (state as? FeatureTreeState.Loaded)?.rows.orEmpty()
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex in rows.indices) listState.animateScrollToItem(selectedIndex.coerceAtLeast(0))
    }
    val name =
        when (state) {
            is FeatureTreeState.Loaded -> state.fileName
            is FeatureTreeState.LoadFailed -> state.fileName
            FeatureTreeState.Empty -> ""
        }
    Column(
        modifier
            .width(TREE_WIDTH)
            .background(panelBackground)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Escape -> {
                        onClose()
                        true
                    }
                    Key.DirectionDown -> {
                        if (rows.isNotEmpty()) onSelect((selectedIndex + 1).coerceIn(0, rows.size - 1))
                        true
                    }
                    Key.DirectionUp -> {
                        if (rows.isNotEmpty()) onSelect((selectedIndex - 1).coerceIn(0, rows.size - 1))
                        true
                    }
                    else -> false
                }
            },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Features — " + FeatureText.middle(name, HEADER_NAME_CHARS),
                color = DIM,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { contentDescription = "Features of $name" },
            )
            if (state is FeatureTreeState.Loaded) {
                val label = if (rebuilding) "Rebuilding…" else "Rebuild"
                ToolbarTooltipArea(rebuildDisabledReason ?: if (rebuilding) "Rebuilding…" else "Rebuild the geometry") {
                    HeaderButton(
                        description = "Rebuild the geometry",
                        enabled = rebuildEnabled,
                        onClick = onRebuild,
                    ) {
                        Text(
                            label,
                            color = if (rebuildEnabled) accent else DIM.copy(alpha = 0.6f),
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            ToolbarTooltipArea("Close the feature list") {
                HeaderButton(description = "Close the feature list", enabled = true, onClick = onClose) {
                    Text("×", color = DIM, fontSize = 14.sp)
                }
            }
        }
        when (state) {
            is FeatureTreeState.LoadFailed ->
                SelectionContainer(Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
                    Column {
                        Text(state.headline, color = MARK_ERROR, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text(state.detail, color = DIM, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            is FeatureTreeState.Loaded -> {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
                    itemsIndexed(rows) { i, row ->
                        FeatureRowView(row, i == selectedIndex, accent, textColor) {
                            onSelect(i)
                            runCatching { focus.requestFocus() }
                        }
                    }
                }
                val selected = rows.getOrNull(selectedIndex)
                if (selected != null) {
                    SelectionContainer(Modifier.fillMaxWidth().heightIn(max = 120.dp).padding(8.dp)) {
                        Column {
                            Text(
                                "#${selected.ordinal} ${selected.kind}",
                                color = textColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(selected.detail, color = DIM, fontSize = 11.sp)
                            selected.message?.let {
                                Text(
                                    it,
                                    color = MARK_ERROR,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (notice != null) {
                    Text(
                        notice,
                        color = DIM,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Box(
                    Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val structure = state.structureError
                    if (structure != null) {
                        Text(structure, color = WARN, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text(FeatureTreeModel.footer(state), color = DIM, fontSize = 11.sp)
                    }
                }
            }
            FeatureTreeState.Empty -> Unit
        }
    }
}

/**
 * A button of the panel header (ADR-0189 D3): at least [MIN_TARGET] in both directions, announced as a button with a
 * fixed description (the visible text changes while rebuilding, the description names the action).
 */
@Composable
private fun HeaderButton(
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .defaultMinSize(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.padding(horizontal = 6.dp)) { content() }
    }
}

@Composable
private fun FeatureRowView(
    row: FeatureRow,
    selected: Boolean,
    accent: Color,
    textColor: Color,
    onClick: () -> Unit,
) {
    val dimmed = row.status == FeatureRowStatus.NOT_REACHED
    val statusText =
        when (row.status) {
            FeatureRowStatus.FAILED -> ", failed"
            FeatureRowStatus.NOT_REACHED -> ", not reached"
            FeatureRowStatus.OK -> ", ok"
            FeatureRowStatus.NOT_CHECKED -> ""
        }
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .background(if (selected) accent.copy(alpha = SELECT_ALPHA) else Color.Transparent)
            .drawBehind {
                if (selected) {
                    drawRect(
                        accent,
                        size =
                            androidx.compose.ui.geometry
                                .Size(ACCENT_BAR.toPx(), size.height),
                    )
                }
            }.clickable(onClick = onClick)
            .alpha(if (dimmed) NOT_REACHED_ALPHA else 1f)
            .semantics(mergeDescendants = true) {
                contentDescription = "Feature ${row.ordinal}, ${row.kind}, ${row.parameters}$statusText"
                this.selected = selected
            }.padding(start = 6.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            row.ordinal,
            color = DIM,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(ORDINAL_WIDTH),
        )
        Text(row.kind, color = textColor, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(end = 6.dp))
        Text(
            row.parameters,
            color = DIM,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (row.status == FeatureRowStatus.FAILED) FailMark()
    }
}

/** An exclamation mark in a circle: the failure is a shape, not only a colour. */
@Composable
private fun FailMark() {
    Box(
        Modifier
            .size(12.dp)
            .drawBehind {
                val stroke = 1.2.dp.toPx()
                drawCircle(MARK_ERROR, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                val cx = size.width / 2
                drawLine(
                    MARK_ERROR,
                    Offset(cx, size.height * 0.26f),
                    Offset(cx, size.height * 0.58f),
                    strokeWidth = stroke,
                )
                drawCircle(MARK_ERROR, radius = stroke * 0.7f, center = Offset(cx, size.height * 0.76f))
            },
    )
}
