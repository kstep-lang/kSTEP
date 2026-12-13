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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.menu.MenuIconId
import dev.kstep.desktop.menu.explodeTooltip
import dev.kstep.desktop.pick.EXPLODE_PERCENT_PER_STEP
import dev.kstep.desktop.pick.EXPLODE_STEPS
import kotlin.math.roundToInt

/** The exploded view control of the toolbar (ADR-0152): an icon and a slider; a disabled one says why in its tooltip. */
@Composable
internal fun ExplodeControls(
    step: Int,
    disabledReason: String?,
    onStep: (Int) -> Unit,
) {
    val enabled = disabledReason == null
    ToolbarTooltipArea(explodeTooltip(step, disabledReason)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = menuIcon(MenuIconId.EXPLODE, enabled)!!,
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(TOOLBAR_ICON_SIZE).clearAndSetSemantics {},
            )
            ExplodeSlider(step, enabled, onStep)
        }
    }
}

/** 0 % to 100 % in 5 % steps, drawn like [OpacitySlider]: a thin track, a round handle and no tick marks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExplodeSlider(
    step: Int,
    enabled: Boolean,
    onStep: (Int) -> Unit,
) {
    val colors = SliderDefaults.colors()
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val active = dragged || focused
    val thumbColor = if (enabled) colors.thumbColor else colors.disabledThumbColor
    Slider(
        value = step.toFloat() / EXPLODE_STEPS,
        onValueChange = { value ->
            if (value.isFinite()) onStep((value * EXPLODE_STEPS).roundToInt().coerceIn(0, EXPLODE_STEPS))
        },
        modifier =
            Modifier
                .width(80.dp)
                .height(TOOLBAR_BUTTON_SIZE)
                .semantics {
                    contentDescription = "Exploded view"
                    stateDescription = "${step * EXPLODE_PERCENT_PER_STEP} %"
                },
        enabled = enabled,
        valueRange = 0f..1f,
        steps = EXPLODE_STEPS - 1,
        thumb = {
            Box(Modifier.size(THUMB_SIZE, TOOLBAR_BUTTON_SIZE), contentAlignment = Alignment.Center) {
                val size = if (active) THUMB_ACTIVE_SIZE else THUMB_SIZE
                Box(Modifier.requiredSize(size).background(thumbColor, CircleShape))
            }
        },
        interactionSource = interactions,
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                modifier = Modifier.height(TRACK_HEIGHT),
                enabled = enabled,
                colors = colors,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 0.dp,
            )
        },
    )
}

/** The slider step of the open file: kept over re-runs, 0 again when another file is opened. Not saved. */
@Composable
internal fun rememberExplodeStep(openCount: Int): MutableState<Int> = remember(openCount) { mutableStateOf(0) }
