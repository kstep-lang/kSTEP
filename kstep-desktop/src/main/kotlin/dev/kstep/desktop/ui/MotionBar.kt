package dev.kstep.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionModel
import dev.kstep.desktop.pick.MotionPause
import dev.kstep.desktop.pick.MotionSelection
import dev.kstep.desktop.pick.MotionText
import dev.kstep.desktop.pick.freedomOf
import kotlin.math.roundToInt

/** From this width on the bar has its slider. */
internal val MOTION_BAR_FULL_DP = 240.dp

/** Below this width the bar draws nothing; "Reset Motion" in the View menu stays. */
internal val MOTION_BAR_MIN_DP = 96.dp

private val SLIDER_HEIGHT = 32.dp
private val RESET_WIDTH = 64.dp
private const val PAGE = 10
private const val PAUSE_LINES = 6

/** The chosen joint and value; kept over a re-run of the same file, reset for another file. */
@Composable
internal fun rememberMotionSelection(openCount: Int): MutableState<MotionSelection> =
    remember(openCount) { mutableStateOf(MotionSelection()) }

private class MotionFocus {
    val slider = FocusRequester()
    val reset = FocusRequester()
    val play = FocusRequester()
    var within = false
    var onReset = false
    var onPlay = false
}

/**
 * The motion of one freedom (ADR-0225): the value, a slider over the precomputed stops and Reset. It measures its own
 * width; narrow columns get the value, one way to make room and Reset. The full bar can also play the motion
 * (ADR-0227); every action of the user on the position stops it.
 */
@Suppress("LongParameterList")
@Composable
internal fun MotionBar(
    motion: MotionModel,
    selection: MotionSelection,
    pause: MotionPause?,
    remedy: (widthDp: Float) -> String,
    onSelect: (MotionSelection) -> Unit,
    canvasFocus: FocusRequester,
    player: MotionPlayer,
    remedyDetail: String = "",
) {
    val freedom = freedomOf(motion, selection) ?: return
    val focus = remember { MotionFocus() }
    BoxWithConstraints(
        Modifier.fillMaxWidth().onFocusChanged { focus.within = it.hasFocus },
    ) {
        val width = maxWidth
        val compact = width < MOTION_BAR_FULL_DP
        val hidden = width < MOTION_BAR_MIN_DP
        val playing = player.playing && !compact && pause == null
        // also while playing through the start position: Reset keeps its state and the focus
        val active = selection.value != null || playing
        FocusAfterSwitch(compact, hidden, active && !hidden, pause, focus, canvasFocus)
        LaunchedEffect(player, pause, compact) { if (pause != null || compact) player.stop() }
        DisposableEffect(player) { onDispose { player.stop() } }
        if (playing) PlayLoop(player, freedom, selection.value, onSelect)
        if (hidden) return@BoxWithConstraints
        val reset = {
            val hadFocus = focus.onReset
            player.reset()
            onSelect(MotionSelection(freedom.joint, null))
            if (hadFocus) {
                val target = if (compact || pause != null) canvasFocus else focus.slider
                runCatching { target.requestFocus() }
            }
            Unit
        }
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
            if (compact) {
                CompactBar(freedom, selection, pause, remedy(width.value), remedyDetail, active, focus, reset)
            } else {
                FullBar(motion, freedom, selection, pause, active, focus, canvasFocus, player, onSelect, reset)
            }
        }
    }
}

// The focused control is removed when the bar changes its form: the state is read before that happens.
@Composable
private fun FocusAfterSwitch(
    compact: Boolean,
    hidden: Boolean,
    resetEnabled: Boolean,
    pause: MotionPause?,
    focus: MotionFocus,
    canvasFocus: FocusRequester,
) {
    val before = remember(compact, hidden) { focus.within to focus.onReset }
    val enabled by rememberUpdatedState(resetEnabled)
    val paused by rememberUpdatedState(pause != null)
    LaunchedEffect(compact, hidden) {
        val (within, onReset) = before
        if (!within) return@LaunchedEffect
        val target =
            when {
                hidden -> canvasFocus
                compact -> if (enabled) focus.reset else canvasFocus
                onReset && enabled -> focus.reset
                paused -> canvasFocus
                else -> focus.slider
            }
        runCatching { target.requestFocus() }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WithTooltip(
    full: String,
    content: @Composable () -> Unit,
) {
    TooltipArea(
        tooltip = {
            Surface(shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(full, Modifier.widthIn(max = 320.dp).padding(6.dp), style = MaterialTheme.typography.bodySmall)
            }
        },
        content = content,
    )
}

/** One or more full lines of fixed height; the full text is in the tooltip and for the screen reader. */
@Composable
private fun Line(
    text: String,
    full: String,
    lines: Int,
    modifier: Modifier = Modifier,
    fixed: Boolean = true,
    style: TextStyle = MaterialTheme.typography.bodySmall,
) {
    WithTooltip(full) {
        Text(
            text,
            modifier.fillMaxWidth().semantics { contentDescription = full },
            style = style,
            color = MaterialTheme.colorScheme.onSurface,
            minLines = if (fixed) lines else 1,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ResetButton(
    enabled: Boolean,
    focus: MotionFocus,
    onReset: () -> Unit,
    modifier: Modifier,
) {
    TextButton(
        onClick = onReset,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
        modifier =
            modifier
                .height(SLIDER_HEIGHT)
                .focusRequester(focus.reset)
                .onFocusChanged { focus.onReset = it.isFocused }
                .semantics { contentDescription = "Reset motion to start position" },
    ) {
        Text("Reset", maxLines = 1)
    }
}

@Suppress("LongParameterList")
@Composable
private fun CompactBar(
    freedom: MotionFreedom,
    selection: MotionSelection,
    pause: MotionPause?,
    remedy: String,
    remedyDetail: String,
    active: Boolean,
    focus: MotionFocus,
    onReset: () -> Unit,
) {
    val value = selection.value
    val state =
        when {
            value == null -> "Motion"
            pause != null -> "Paused at"
            else -> "Moved:"
        }
    // Name and value are separate lines: a long name is shortened, the value never is.
    val name = if (value == null) state else "$state ${MotionText.id(freedom.joint)}"
    val position = MotionText.position(freedom, value)
    val full = "$state ${MotionText.driver(freedom, value, cut = false)}"
    Column(Modifier.fillMaxWidth().padding(4.dp)) {
        Line(name, full, 2)
        Line(position, full, 2)
        if (pause != null) {
            Line(pause.reason, pause.reason, PAUSE_LINES, fixed = false)
        } else {
            Line(remedy, remedyDetail.ifEmpty { remedy }, 3)
        }
        ResetButton(active, focus, onReset, Modifier.fillMaxWidth())
    }
}

@Suppress("LongParameterList")
@Composable
private fun FullBar(
    motion: MotionModel,
    freedom: MotionFreedom,
    selection: MotionSelection,
    pause: MotionPause?,
    active: Boolean,
    focus: MotionFocus,
    canvasFocus: FocusRequester,
    player: MotionPlayer,
    onSelect: (MotionSelection) -> Unit,
    onReset: () -> Unit,
) {
    val value = selection.value
    val paused = pause != null && value != null
    val playing = player.playing && pause == null
    val choose: (MotionSelection) -> Unit = {
        player.reset()
        onSelect(it)
    }
    // Read in the composition, before the button is disabled and loses the focus.
    val playHadFocus = remember(pause != null) { focus.onPlay }
    LaunchedEffect(pause != null) {
        if (pause != null && playHadFocus) runCatching { canvasFocus.requestFocus() }
    }
    DisposableEffect(focus) { onDispose { focus.onPlay = false } }
    // Reset is composed last, so Tab goes selector, play, slider, Reset; it is placed at the top right.
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(end = RESET_WIDTH).heightIn(min = SLIDER_HEIGHT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Motion",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                if (motion.freedoms.size > 1) JointSelector(motion, freedom, pause == null, choose)
            }
            Line(
                if (paused) MotionText.PAUSED else MotionText.valueLine(freedom, value),
                if (paused) pause.reason else MotionText.valueLine(freedom, value, cut = false),
                2,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PlayButton(
                    playing = playing,
                    pause = pause,
                    focus = focus.play,
                    // a disabled button reports the loss of the focus; the value above was read before that
                    onFocus = { focus.onPlay = it },
                    onToggle = { if (player.playing) player.stop() else player.play() },
                )
                Bound(MotionText.number(freedom.from))
                MotionSlider(
                    freedom,
                    value,
                    pause,
                    playing,
                    focus,
                    Modifier.weight(1f).padding(horizontal = 4.dp),
                    player::reset,
                    choose,
                )
                Bound("${MotionText.number(freedom.to)} ${freedom.unit}")
            }
            Line(pause?.reason ?: MotionText.VIEW_ONLY, pause?.reason ?: MotionText.VIEW_ONLY, 2)
            val full = MotionText.hints(freedom, motion.notDrivable, cut = false)
            MotionText.hints(freedom, motion.notDrivable).forEachIndexed { i, hint ->
                Line(hint, full[i], 2, fixed = false)
            }
        }
        ResetButton(active, focus, onReset, Modifier.align(Alignment.TopEnd).widthIn(min = RESET_WIDTH))
    }
}

@Composable
private fun Bound(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

@Composable
private fun JointSelector(
    motion: MotionModel,
    freedom: MotionFreedom,
    enabled: Boolean,
    onSelect: (MotionSelection) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(start = 4.dp)) {
        TextButton(
            onClick = { open = true },
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            modifier =
                Modifier.height(SLIDER_HEIGHT).semantics {
                    contentDescription = "Joint to move"
                    stateDescription = freedom.joint
                },
        ) {
            // The arrow is its own element: only the name is shortened, the sign of a menu stays.
            Text(
                MotionText.id(freedom.joint),
                Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(" ▾", maxLines = 1, softWrap = false)
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            for (other in motion.freedoms) {
                DropdownMenuItem(
                    text = { Text(MotionText.id(other.joint)) },
                    onClick = {
                        open = false
                        if (other.joint != freedom.joint) onSelect(MotionSelection(other.joint, null))
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
private fun MotionSlider(
    freedom: MotionFreedom,
    value: Double?,
    pause: MotionPause?,
    playing: Boolean,
    focus: MotionFocus,
    modifier: Modifier,
    onPress: () -> Unit,
    onSelect: (MotionSelection) -> Unit,
) {
    val press by rememberUpdatedState(onPress)
    val last = freedom.stops.lastIndex
    // The value is the stop index; a value of another freedom or model cannot give an index out of range.
    val index = if (value == null) freedom.startIndex else freedom.nearestStop(value)
    val active = pause == null
    val emit: (Int) -> Unit = { next ->
        val stop = freedom.stops[next.coerceIn(0, last)].v
        onSelect(MotionSelection(freedom.joint, stop.takeIf { it != 0.0 }))
    }
    val colors =
        SliderDefaults.colors(
            thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = MaterialTheme.colorScheme.outline,
        )
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val thumbColor = if (active) colors.thumbColor else colors.disabledThumbColor
    Slider(
        value = index.toFloat(),
        onValueChange = { v -> if (v.isFinite()) emit(v.roundToInt()) },
        modifier =
            modifier
                .height(SLIDER_HEIGHT)
                .focusRequester(focus.slider)
                .pointerInput(Unit) {
                    // A press stops the playing at once: a press on the thumb changes no value, so
                    // onValueChange stays silent while the button is held. Nothing is consumed here.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        press()
                    }
                }.onPreviewKeyEvent { event ->
                    val target =
                        when (event.key) {
                            Key.DirectionRight, Key.DirectionUp -> index + 1
                            Key.DirectionLeft, Key.DirectionDown -> index - 1
                            Key.PageUp -> index + PAGE
                            Key.PageDown -> index - PAGE
                            Key.MoveHome -> 0
                            Key.MoveEnd -> last
                            else -> null
                        }
                    if (target == null || !active) {
                        false
                    } else {
                        if (event.type == KeyEventType.KeyDown) emit(target)
                        true
                    }
                }.semantics {
                    contentDescription = "Motion of joint ${freedom.joint}"
                    stateDescription =
                        if (playing) {
                            MotionText.playingSliderState(freedom)
                        } else {
                            MotionText.sliderState(freedom, value, pause)
                        }
                },
        enabled = active,
        valueRange = 0f..last.toFloat(),
        steps = (last - 1).coerceAtLeast(0),
        colors = colors,
        interactionSource = interactions,
        thumb = {
            Box(Modifier.size(THUMB_SIZE, SLIDER_HEIGHT), contentAlignment = Alignment.Center) {
                val size: Dp = if (dragged || focused) THUMB_ACTIVE_SIZE else THUMB_SIZE
                Box(Modifier.requiredSize(size).background(thumbColor, CircleShape))
            }
        },
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                modifier = Modifier.height(TRACK_HEIGHT),
                enabled = active,
                colors = colors,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
                thumbTrackGapSize = 2.dp,
                trackInsideCornerSize = 0.dp,
            )
        },
    )
}
