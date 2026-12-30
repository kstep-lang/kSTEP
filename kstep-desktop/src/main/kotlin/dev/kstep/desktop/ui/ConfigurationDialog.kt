package dev.kstep.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.cli.okf.DisplayName
import dev.kstep.desktop.menu.shortcutsMaxHeightDp
import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ShownConfiguration
import dev.kstep.desktop.status.StatusLineText

private val DIALOG_WIDTH = 520.dp
private val SCROLLBAR_SPACE = 16.dp
private val INDENT = 16.dp
private const val ARROW_STEP_DP = 40
private const val FILE_NAME_CHARS = 40

/** What the configuration data says about the script's own declarations; kSTEP checks none of it. */
internal const val CONFIGURATION_DECLARED_NOTE = "Declared by the script. kSTEP has not verified any approval."

/** The file name under the title: invisible characters are shown, a long name is cut in the middle. */
internal fun configurationFileLabel(name: String): String =
    StatusLineText.middle(DisplayName.escaped(name), FILE_NAME_CHARS, endShare = 0.5)

/**
 * View > Configuration Data (ADR-0240). The status line is one node that is always there; state changes move neither
 * the focus nor the scroll position. Escape and Close close it; arrows, Page Up/Down, Home and End scroll.
 */
@Composable
internal fun ConfigurationDialog(
    shown: ShownConfiguration,
    windowHeightDp: Float,
    fileName: String? = null,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val step = with(LocalDensity.current) { ARROW_STEP_DP.dp.toPx() }
    val data = shown.data as? ConfigurationData.Data
    val sections = remember(shown.data) { data?.let(::configurationCards).orEmpty() }
    val counts = remember(shown.data) { data?.let(::configurationCounts).orEmpty() }
    AlertDialog(
        onDismissRequest = onClose,
        modifier =
            Modifier.width(DIALOG_WIDTH).onPreviewKeyEvent {
                closeOnEscape(it, onClose) || scrollByKey(it, scroll, step)
            },
        title = {
            Column {
                Text("Configuration Data")
                fileName?.let { name ->
                    Text(
                        configurationFileLabel(name),
                        fontSize = 13.sp,
                        color = DIM,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = DisplayName.escaped(name) },
                    )
                }
            }
        },
        text = {
            val height = windowHeightDp.takeIf { it > 0f } ?: windowHeightDp()
            Column(
                Modifier.fillMaxWidth().heightIn(max = shortcutsMaxHeightDp(height).dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(CONFIGURATION_DECLARED_NOTE, fontSize = 12.sp, color = DIM)
                StatusRow(shown)
                if (counts.isNotEmpty()) Text(counts, fontSize = 12.sp, color = DIM)
                var focused by remember { mutableStateOf(false) }
                val accent = if (isSystemInDarkTheme()) ACCENT_DARK else ACCENT_LIGHT
                Box(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .testTag("configuration-list")
                        .onFocusChanged { focused = it.hasFocus }
                        .border(2.dp, if (focused) accent else Color.Transparent, RoundedCornerShape(4.dp))
                        .padding(4.dp),
                ) {
                    Column(Modifier.verticalScroll(scroll).padding(end = SCROLLBAR_SPACE)) {
                        if (sections.isNotEmpty()) {
                            SelectionContainer(
                                Modifier.semantics { contentDescription = "Configuration data list. $counts" },
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                    for (section in sections) Section(section)
                                }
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
            TextButton(onClick = onClose, modifier = Modifier.focusRequester(focus)) { Text("Close") }
        },
    )
}

/** The one status line. Old data gets the amber warning look; the text node is the same in both looks. */
@Composable
private fun StatusRow(shown: ShownConfiguration) {
    val dark = isSystemInDarkTheme()
    val stale = shown.stale
    val warning =
        if (stale) {
            Modifier
                .background(if (dark) WARNING_BACKGROUND_DARK else WARNING_BACKGROUND_LIGHT)
                .drawBehind { drawRect(MARK_WARNING, size = Size(4.dp.toPx(), size.height)) }
                .padding(start = 12.dp, top = 6.dp, end = 8.dp, bottom = 6.dp)
        } else {
            Modifier
        }
    Row(
        Modifier.fillMaxWidth().then(warning),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (stale) WarningTriangle(warningTextColor(dark))
        Text(
            configurationStatusText(shown),
            fontSize = 13.sp,
            color = if (stale) warningTextColor(dark) else Color.Unspecified,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** A triangle with the exclamation mark cut out; decoration only, the text says "Not current.". */
@Composable
private fun WarningTriangle(color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val path =
            Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(w / 2, 0f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
                val bar = Offset(w * 0.43f, h * 0.36f)
                addRoundRect(RoundRect(bar.x, bar.y, w * 0.57f, h * 0.68f, CornerRadius(w * 0.05f)))
                addOval(Rect(Offset(w / 2, h * 0.83f), w * 0.08f))
            }
        drawPath(path, color)
    }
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
                for (line in card.lines) {
                    Text(
                        line.text,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = if (line.indented) INDENT else 0.dp),
                    )
                }
            }
        }
        section.note?.let { Text(it, fontSize = 12.sp, color = DIM) }
    }
}
