package dev.kstep.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.desktop.menu.shortcutsMaxHeightDp
import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ShownConfiguration

private val MIN_WIDTH = 360.dp
private val MAX_WIDTH = 560.dp
private val SCROLLBAR_SPACE = 16.dp
private val INDENT = "    "
private const val ARROW_STEP_DP = 40
private const val PAGE_FRACTION = 0.9f
private const val HEADER_DP = 60f
private const val MIN_LIST_DP = 100f

/** What the configuration data says about the script's own declarations; kSTEP checks none of it. */
internal const val CONFIGURATION_DECLARED_NOTE = "Declared by the script. kSTEP has not verified any approval."

/**
 * View > Configuration Data (ADR-0240). The status line is one node that is always there; state changes move neither
 * the focus nor the scroll position. Escape and Close close it; arrows, Page Up/Down, Home and End scroll.
 */
@Composable
internal fun ConfigurationDialog(
    shown: ShownConfiguration,
    windowHeightDp: Float,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val step = with(LocalDensity.current) { ARROW_STEP_DP.dp.toPx() }
    val sections =
        remember(shown.data) { (shown.data as? ConfigurationData.Data)?.let(::configurationCards).orEmpty() }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.onPreviewKeyEvent { closeOnEscape(it, onClose) || scrollByKey(it, scroll, step) },
        title = { Text("Configuration Data") },
        text = {
            val height = windowHeightDp.takeIf { it > 0f } ?: windowHeightDp()
            val listHeight = (shortcutsMaxHeightDp(height) - HEADER_DP).coerceAtLeast(MIN_LIST_DP).dp
            Column(
                Modifier.widthIn(min = MIN_WIDTH, max = MAX_WIDTH),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(CONFIGURATION_DECLARED_NOTE, fontSize = 12.sp, color = DIM)
                Text(
                    configurationStatusText(shown),
                    fontSize = 13.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Box(Modifier.heightIn(max = listHeight)) {
                    Column(
                        Modifier.verticalScroll(scroll).padding(end = SCROLLBAR_SPACE),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                for (section in sections) Section(section)
                            }
                        }
                    }
                    if (sections.isNotEmpty()) {
                        VerticalScrollbar(
                            rememberScrollbarAdapter(scroll),
                            Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            // inside the dialog: from outside, the button is not attached yet when the effect runs
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            TextButton(
                onClick = onClose,
                modifier = Modifier.focusRequester(focus).heightIn(min = MIN_TARGET),
            ) { Text("Close") }
        },
    )
}

@Composable
private fun windowHeightDp(): Float = LocalWindowInfo.current.containerSize.height / LocalDensity.current.density

@Composable
private fun Section(section: ConfigurationSection) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            section.heading,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        for (card in section.cards) {
            Column(Modifier.padding(start = 12.dp)) {
                Text(
                    card.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (card.lines.isNotEmpty()) {
                    Text(
                        card.lines.joinToString("\n") { if (it.indented) INDENT + it.text else it.text },
                        fontSize = 13.sp,
                    )
                }
            }
        }
        section.note?.let { Text(it, fontSize = 12.sp, color = DIM) }
    }
}

/** Scrolls the list; only keys without modifiers, and only key down (the key up is consumed too). */
private fun scrollByKey(
    event: KeyEvent,
    scroll: ScrollState,
    step: Float,
): Boolean {
    if (event.isShiftPressed || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
    val page = scroll.viewportSize * PAGE_FRACTION
    val delta =
        when (event.key) {
            Key.DirectionUp -> -step
            Key.DirectionDown -> step
            Key.PageUp -> -page
            Key.PageDown -> page
            Key.MoveHome -> -scroll.value.toFloat()
            Key.MoveEnd -> (scroll.maxValue - scroll.value).toFloat()
            else -> return false
        }
    if (event.type == KeyEventType.KeyDown) scroll.dispatchRawDelta(delta)
    return true
}
