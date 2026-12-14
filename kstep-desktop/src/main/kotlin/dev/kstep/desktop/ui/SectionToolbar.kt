package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.menu.MenuIconId
import dev.kstep.desktop.menu.MenuIcons
import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.menu.sectionTooltip
import dev.kstep.desktop.pick.ContourKeep
import dev.kstep.desktop.pick.SectionKeep
import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.sectionSummary
import kotlin.math.roundToInt

private const val PERCENT = 100f
private const val PAGE_STEP = 10
private const val DISABLED_ALPHA = 0.38f

/** The label of a mode in the dropdown of the toolbar, the same words as in the View menu. */
internal fun sectionModeLabel(mode: SectionMode): String =
    when (mode) {
        SectionMode.Off -> "Off"
        SectionMode.X -> "Cut X"
        SectionMode.Y -> "Cut Y"
        SectionMode.Z -> "Cut Z"
        SectionMode.Box -> "Section box"
        SectionMode.Contour -> "Contour cut"
    }

/**
 * The section control of the toolbar (ADR-0155): mode dropdown, position or box size slider and the flip button. A
 * disabled control says why in its tooltip and its state description.
 */
@Composable
internal fun SectionControls(
    state: SectionState,
    disabledReason: String?,
    onMode: (SectionMode) -> Unit,
    onPosition: (Double) -> Unit,
    onBoxSize: (Double) -> Unit,
    onFlip: () -> Unit,
    onContourAxis: (Int) -> Unit = {},
    onEditContour: () -> Unit = {},
    /** Why the face across an axis cannot hold a contour, or `null`. */
    faceReason: (Int) -> String? = { null },
) {
    val enabled = disabledReason == null
    val summary = sectionSummary(state)
    var open by remember { mutableStateOf(false) }
    ToolbarTooltipArea(sectionTooltip(summary, disabledReason)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(
                    onClick = { open = true },
                    enabled = enabled,
                    modifier =
                        Modifier.size(TOOLBAR_BUTTON_SIZE).semantics {
                            contentDescription = "Section mode"
                            stateDescription = disabledReason ?: sectionModeLabel(state.mode)
                        },
                ) {
                    Icon(
                        painter = menuIcon(MenuIcons.SECTION_CONTROL, enabled)!!,
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(TOOLBAR_ICON_SIZE),
                    )
                }
                DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
                    SectionMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(sectionModeLabel(mode)) },
                            leadingIcon = {
                                Text(
                                    if (mode == state.mode) "✓" else "",
                                    modifier = Modifier.width(14.dp).clearAndSetSemantics {},
                                )
                            },
                            onClick = {
                                open = false
                                onMode(mode)
                            },
                            modifier =
                                Modifier.semantics {
                                    stateDescription = if (mode == state.mode) "selected" else "not selected"
                                },
                        )
                    }
                }
            }
            if (state.mode == SectionMode.Contour) {
                ContourControls(state, disabledReason, faceReason, onContourAxis, onEditContour)
            } else {
                SectionSlider(state, enabled, onPosition, onBoxSize)
            }
            FlipButton(state, disabledReason, onFlip)
        }
    }
}

/** In place of the slider in contour mode: the axis of the extrusion and the way back to the editor. */
@Composable
private fun ContourControls(
    state: SectionState,
    disabledReason: String?,
    faceReason: (Int) -> String?,
    onAxis: (Int) -> Unit,
    onEdit: () -> Unit,
) {
    for (axis in 0..2) {
        val name = "XYZ"[axis]
        val reason = disabledReason ?: faceReason(axis)
        val selected = axis == state.contourAxis
        ToolbarTooltipArea(reason ?: "Contour on the $name face") {
            Box(
                Modifier
                    .size(TOOLBAR_BUTTON_SIZE)
                    .background(
                        if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        CircleShape,
                    ).selectable(
                        selected = selected,
                        enabled = reason == null,
                        role = Role.RadioButton,
                        onClick = { onAxis(axis) },
                    ).semantics {
                        contentDescription = "Contour axis $name"
                        stateDescription = reason ?: if (selected) "selected" else "not selected"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name.toString(),
                    color =
                        MaterialTheme.colorScheme.onSurface.copy(alpha = if (reason == null) 1f else DISABLED_ALPHA),
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
    TextButton(onClick = onEdit, enabled = disabledReason == null) { Text("Edit contour…") }
}

/** Plane position 0..100 % or symmetric box size 10..100 % in 1 % steps; arrows move 1 %, Page Up/Down 10 %. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SectionSlider(
    state: SectionState,
    enabled: Boolean,
    onPosition: (Double) -> Unit,
    onBoxSize: (Double) -> Unit,
) {
    val box = state.mode == SectionMode.Box
    val active = enabled && state.active
    val from = if (box) SectionState.MIN_BOX_SIZE.toInt() else 0
    val shown = if (box) state.boxSizePercent ?: SectionState.DEFAULT_SLIDER_BOX else state.positionPercent
    val value = shown.roundToInt().coerceIn(from, PERCENT.toInt())
    val emit: (Int) -> Unit = { v ->
        val next = v.coerceIn(from, PERCENT.toInt()).toDouble()
        if (box) onBoxSize(next) else onPosition(next)
    }
    val colors = SliderDefaults.colors()
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val thumbColor = if (active) colors.thumbColor else colors.disabledThumbColor
    Slider(
        value = value.toFloat(),
        onValueChange = { v -> if (v.isFinite()) emit(v.roundToInt()) },
        modifier =
            Modifier
                .width(80.dp)
                .height(TOOLBAR_BUTTON_SIZE)
                .onPreviewKeyEvent { event ->
                    val delta =
                        when (event.key) {
                            Key.DirectionRight, Key.DirectionUp -> 1
                            Key.DirectionLeft, Key.DirectionDown -> -1
                            Key.PageUp -> PAGE_STEP
                            Key.PageDown -> -PAGE_STEP
                            else -> 0
                        }
                    if (delta == 0 || !active) {
                        false
                    } else {
                        if (event.type == KeyEventType.KeyDown) emit(value + delta)
                        true
                    }
                }.semantics {
                    contentDescription = if (box) "Box size" else "Section position"
                    stateDescription = sectionSummary(state)
                },
        enabled = active,
        valueRange = from.toFloat()..PERCENT,
        steps = PERCENT.toInt() - from - 1,
        thumb = {
            Box(Modifier.size(THUMB_SIZE, TOOLBAR_BUTTON_SIZE), contentAlignment = Alignment.Center) {
                val size = if (dragged || focused) THUMB_ACTIVE_SIZE else THUMB_SIZE
                Box(Modifier.requiredSize(size).background(thumbColor, CircleShape))
            }
        },
        interactionSource = interactions,
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                modifier = Modifier.height(TRACK_HEIGHT),
                enabled = active,
                colors = colors,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 0.dp,
            )
        },
    )
}

@Composable
private fun FlipButton(
    state: SectionState,
    disabledReason: String?,
    onFlip: () -> Unit,
) {
    val reason =
        disabledReason
            ?: when (state.mode) {
                SectionMode.Off -> MenuReasons.SECTION_OFF_FIRST
                SectionMode.Box -> MenuReasons.SECTION_BOX_HAS_NO_SIDE
                else -> null
            }
    val keeps =
        if (state.mode == SectionMode.Contour) {
            if (state.contourKeep == ContourKeep.Outside) "keeps outside" else "keeps inside"
        } else if (state.keep == SectionKeep.Below) {
            "keeps below"
        } else {
            "keeps above"
        }
    IconButton(
        onClick = onFlip,
        enabled = reason == null,
        modifier =
            Modifier.size(TOOLBAR_BUTTON_SIZE).semantics {
                contentDescription = "Flip section side"
                stateDescription = reason ?: keeps
            },
    ) {
        Icon(
            painter = menuIcon(MenuIconId.SECTION_FLIP, reason == null)!!,
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(TOOLBAR_ICON_SIZE),
        )
    }
}
