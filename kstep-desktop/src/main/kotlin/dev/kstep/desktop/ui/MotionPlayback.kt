package dev.kstep.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.pick.MotionPause
import dev.kstep.desktop.pick.MotionSelection
import dev.kstep.desktop.pick.MotionText
import dev.kstep.desktop.pick.playStart
import dev.kstep.desktop.pick.playStep
import dev.kstep.desktop.pick.playValue
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowListener

// Playing a motion (ADR-0227): a view setting only; it moves the selection of the motion bar, nothing else.

private val PLAY_TARGET = 32.dp
private val PLAY_FRAME = 24.dp
private val PLAY_SYMBOL = 12.dp
private val PLAY_LINE = 1.dp
private val PLAY_RING = 2.dp
private const val DISABLED_ALPHA = 0.38f

/** Whether the motion plays and which way it goes on. */
internal class MotionPlayer {
    var playing by mutableStateOf(false)
        private set

    /** The direction is kept over a pause; only the running loop writes it. */
    var forward = true

    fun play() {
        playing = true
    }

    /** Pause: the direction is kept. */
    fun stop() {
        playing = false
    }

    /** An action of the user on the position: stop, and the next start goes forward. */
    fun reset() {
        stop()
        forward = true
    }
}

/** A new file and a new run start stopped. */
@Composable
internal fun rememberMotionPlayer(
    openCount: Int,
    generation: Long,
): MotionPlayer = remember(openCount, generation) { MotionPlayer() }

/** "Reset Motion" of the View menu: stop and go to the start position. */
internal fun resetMotion(
    holder: MutableState<MotionSelection>,
    player: MotionPlayer,
) {
    player.reset()
    holder.value = holder.value.copy(value = null)
}

/** A minimized window stops the motion; it does not start again by itself. [owner] is the stable key of the window. */
@Composable
internal fun StopOnMinimize(
    owner: Any,
    add: (WindowListener) -> Unit,
    remove: (WindowListener) -> Unit,
    player: MotionPlayer,
) {
    DisposableEffect(owner, player) {
        val listener =
            object : WindowAdapter() {
                override fun windowIconified(e: WindowEvent?) = player.stop()
            }
        add(listener)
        onDispose { remove(listener) }
    }
}

/** Moves the selection frame by frame while [player] plays. */
@Composable
internal fun PlayLoop(
    player: MotionPlayer,
    freedom: MotionFreedom,
    value: Double?,
    onSelect: (MotionSelection) -> Unit,
) {
    val current by rememberUpdatedState(value)
    val select by rememberUpdatedState(onSelect)
    // the value is no key: a restart at every position would lose the time base and the rest at the ends
    LaunchedEffect(player, freedom) {
        var phase = playStart(freedom, current, player.forward)
        while (player.playing) {
            withFrameNanos { now ->
                if (player.playing) {
                    phase = playStep(freedom, phase, now)
                    player.forward = phase.forward
                    val next = playValue(freedom, phase.x)
                    if (next != current) select(MotionSelection(freedom.joint, next))
                }
            }
        }
    }
}

/** The play or pause button of the motion bar; the symbols are drawn, so they need no font and no icon file. */
@Composable
internal fun PlayButton(
    playing: Boolean,
    pause: MotionPause?,
    focus: FocusRequester,
    onFocus: (Boolean) -> Unit,
    onToggle: () -> Unit,
) {
    val label = if (playing) MotionText.PAUSE_PLAY else MotionText.PLAY
    val state = pause?.reason ?: if (playing) MotionText.PLAYING else MotionText.NOT_PLAYING
    val colors = MaterialTheme.colorScheme
    val disabled = colors.onSurface.copy(alpha = DISABLED_ALPHA)
    val frame = if (pause == null) colors.outline else disabled
    val symbol = if (pause == null) colors.primary else disabled
    val ring = colors.primary
    var focused by remember { mutableStateOf(false) }
    WithTooltip(pause?.reason ?: label) {
        Box(
            Modifier
                .size(PLAY_TARGET)
                .focusRequester(focus)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocus(it.isFocused)
                }
                // before clickable in the chain: drawn above its indication
                .drawWithContent {
                    drawContent()
                    drawPlayFrame(frame)
                    if (playing) drawPauseBars(symbol) else drawTriangle(symbol)
                    if (focused) drawRing(ring)
                }.clickable(enabled = pause == null, role = Role.Button, onClick = onToggle)
                .semantics {
                    contentDescription = label
                    stateDescription = state
                },
        )
    }
}

private fun DrawScope.drawPlayFrame(color: Color) {
    val side = PLAY_FRAME.toPx()
    val line = PLAY_LINE.toPx()
    drawRect(
        color,
        topLeft = Offset((size.width - side + line) / 2, (size.height - side + line) / 2),
        size = Size(side - line, side - line),
        style = Stroke(line),
    )
}

private fun DrawScope.drawTriangle(color: Color) {
    val side = PLAY_SYMBOL.toPx()
    val left = (size.width - side) / 2
    val top = (size.height - side) / 2
    val path =
        Path().apply {
            moveTo(left + side / 6, top)
            lineTo(left + side, top + side / 2)
            lineTo(left + side / 6, top + side)
            close()
        }
    drawPath(path, color)
}

private fun DrawScope.drawPauseBars(color: Color) {
    val side = PLAY_SYMBOL.toPx()
    val left = (size.width - side) / 2
    val top = (size.height - side) / 2
    val bar = Size(side / 3, side)
    drawRect(color, topLeft = Offset(left, top), size = bar)
    drawRect(color, topLeft = Offset(left + side - bar.width, top), size = bar)
}

private fun DrawScope.drawRing(color: Color) {
    val line = PLAY_RING.toPx()
    drawRect(
        color,
        topLeft = Offset(line / 2, line / 2),
        size = Size(size.width - line, size.height - line),
        style = Stroke(line),
    )
}
