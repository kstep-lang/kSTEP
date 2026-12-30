package dev.kstep.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kstep.desktop.about.BUNDLE_DIR_PROPERTY
import dev.kstep.desktop.about.ThirdPartyLicense
import dev.kstep.desktop.about.currentNativeGeometryStatus
import dev.kstep.desktop.about.loadLicenseTexts
import dev.kstep.desktop.about.loadThirdPartyLicenses
import dev.kstep.desktop.menu.AboutInfo
import dev.kstep.desktop.menu.AboutLink
import dev.kstep.desktop.menu.AboutRow
import dev.kstep.desktop.menu.MenuOs
import dev.kstep.desktop.menu.keysText
import dev.kstep.desktop.menu.shortcutOverview
import dev.kstep.desktop.menu.shortcutsMaxHeightDp
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private val SHORTCUTS_MIN_WIDTH = 280.dp
private val SHORTCUTS_MAX_WIDTH = 420.dp
private val SCROLLBAR_GAP = 8.dp
private val ABOUT_MIN_WIDTH = 320.dp
private val ABOUT_MAX_WIDTH = 420.dp
private val ABOUT_LABEL_WIDTH = 120.dp
private const val COPIED_LABEL_MS = 2_000L
private const val LICENSES_UNAVAILABLE =
    "License texts are not available. See https://www.apache.org/licenses/LICENSE-2.0"

/** The Help dialog with every shortcut, built from the menu model (ADR-0076). Esc and Close close it. */
@Composable
internal fun ShortcutsDialog(
    os: MenuOs,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val groups = remember(os) { shortcutOverview(os) }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.onPreviewKeyEvent { closeOnEscape(it, onClose) },
        title = { Text("Keyboard Shortcuts") },
        text = {
            val windowHeightPx = LocalWindowInfo.current.containerSize.height
            val density = LocalDensity.current
            val maxHeight = shortcutsMaxHeightDp(windowHeightPx / density.density).dp
            val scroll = rememberScrollState()
            // The Box has a bounded height, so the scrollbar has a length (D3d-3).
            Box(Modifier.widthIn(min = SHORTCUTS_MIN_WIDTH, max = SHORTCUTS_MAX_WIDTH).heightIn(max = maxHeight)) {
                Column(Modifier.verticalScroll(scroll).padding(end = SCROLLBAR_GAP + 8.dp)) {
                    for (group in groups) {
                        Text(
                            group.title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        for (row in group.rows) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(row.label, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Text(
                                    keysText(row),
                                    fontSize = 13.sp,
                                    color = DIM,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = SCROLLBAR_GAP),
                                )
                            }
                        }
                        group.footnote?.let {
                            Text(
                                it,
                                fontSize = 12.sp,
                                color = DIM,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
                VerticalScrollbar(
                    rememberScrollbarAdapter(scroll),
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        },
        confirmButton = {
            // inside the dialog: from outside, the button is not attached yet when the effect runs
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            TextButton(onClick = onClose, modifier = Modifier.focusRequester(focus)) { Text("Close") }
        },
    )
}

/**
 * The About dialog (ADR-0076): description, copyright, the fixed links, version rows with "Copy version info", and a
 * licence view inside the same dialog. Escape and Enter close it; in the licence view they go back. A focused button
 * takes Enter itself, so only an Enter that nothing consumed counts.
 */
@Composable
internal fun AboutDialog(
    info: AboutInfo,
    onClose: () -> Unit,
    clipboard: (String) -> Unit = ::writeSystemClipboard,
    licenseTexts: () -> String? = ::loadLicenseTexts,
    thirdPartyLicenses: () -> List<ThirdPartyLicense> = ::bundledThirdPartyLicenses,
    nativeGeometry: () -> String = ::currentNativeGeometryStatus,
) {
    var view by remember { mutableStateOf(AboutView.ABOUT) }
    var selected by remember { mutableStateOf<ThirdPartyLicense?>(null) }
    // the first call loads the native bridges: not on the UI thread
    val geometry by produceState<String?>(null) { value = withContext(Dispatchers.IO) { nativeGeometry() } }
    val shown = geometry?.let { info.copy(rows = info.rows + AboutRow("Native geometry", it)) } ?: info
    val closeFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    fun handle(
        key: Key,
        type: KeyEventType,
    ): Boolean =
        when (aboutKey(view, key, type)) {
            AboutKeyResult.CLOSE -> {
                onClose()
                true
            }
            AboutKeyResult.BACK -> {
                view = if (view == AboutView.LICENSE_DETAIL) AboutView.LICENSES else AboutView.ABOUT
                true
            }
            AboutKeyResult.NONE -> false
        }

    AlertDialog(
        onDismissRequest = onClose,
        modifier =
            Modifier
                .onPreviewKeyEvent { it.key == Key.Escape && handle(it.key, it.type) }
                .onKeyEvent { (it.key == Key.Enter || it.key == Key.NumPadEnter) && handle(it.key, it.type) },
        title = {
            Text(
                when (view) {
                    AboutView.ABOUT -> info.name
                    AboutView.LICENSES -> "Licenses"
                    AboutView.LICENSE_DETAIL -> selected?.component.orEmpty()
                },
            )
        },
        text = {
            when (view) {
                AboutView.ABOUT -> AboutContent(shown, clipboard)
                AboutView.LICENSES ->
                    LicenseContent(licenseTexts, thirdPartyLicenses) {
                        selected = it
                        view = AboutView.LICENSE_DETAIL
                    }
                AboutView.LICENSE_DETAIL ->
                    ScrollingText(selected?.let { "${it.spdx}\n\n${it.text}".trim() }.orEmpty())
            }
        },
        confirmButton = {
            // inside the dialog: from outside, the button is not attached yet when the effect runs. The button changes
            // with the view, so the focus is asked for again each time.
            LaunchedEffect(view) {
                runCatching { (if (view == AboutView.ABOUT) closeFocus else backFocus).requestFocus() }
            }
            if (view == AboutView.ABOUT) {
                TextButton(onClick = onClose, modifier = Modifier.focusRequester(closeFocus)) { Text("Close") }
            } else {
                TextButton(
                    onClick = {
                        view = if (view == AboutView.LICENSE_DETAIL) AboutView.LICENSES else AboutView.ABOUT
                    },
                    modifier = Modifier.focusRequester(backFocus),
                ) { Text("Back") }
            }
        },
        dismissButton =
            if (view == AboutView.ABOUT) {
                { TextButton(onClick = { view = AboutView.LICENSES }) { Text("Licenses") } }
            } else {
                null
            },
    )
}

@Composable
private fun AboutContent(
    info: AboutInfo,
    clipboard: (String) -> Unit,
) {
    var copied by remember { mutableStateOf(false) }
    var browserFailed by remember { mutableStateOf<AboutLink?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(copied) {
        if (copied) {
            // frame time, not the wall clock, so that a test can drive it
            val started = withFrameNanos { it }
            while (withFrameNanos { it } - started < COPIED_LABEL_MS * 1_000_000L) Unit
            copied = false
        }
    }
    Column(
        Modifier.widthIn(min = ABOUT_MIN_WIDTH, max = ABOUT_MAX_WIDTH),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(info.description, fontSize = 13.sp)
        Text(info.note, fontSize = 13.sp, color = DIM)
        Spacer(Modifier.height(8.dp))
        Text(info.copyright, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (link in info.links) {
                TextButton(
                    onClick = {
                        scope.launch {
                            // Desktop.browse can hang on Linux without a handler: never on the UI thread.
                            val ok = withContext(Dispatchers.IO) { openUrl(link.url) }
                            browserFailed = if (ok) null else link
                        }
                    },
                ) { Text(link.label, fontSize = 13.sp) }
            }
        }
        browserFailed?.let {
            Text("Could not open the browser: ${it.url}", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(8.dp))
        for (row in info.rows) {
            Row {
                Text(row.label, fontSize = 13.sp, color = DIM, modifier = Modifier.width(ABOUT_LABEL_WIDTH))
                SelectionContainer { Text(row.value, fontSize = 13.sp) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = {
                    runCatching { clipboard(AboutInfo.clipboardText(info.name, info.rows)) }
                        .onSuccess { copied = true }
                        .onFailure { logger.warn { "Could not copy the version info (${it::class.simpleName})." } }
                },
            ) { Text(if (copied) "Copied" else "Copy version info", fontSize = 13.sp) }
        }
    }
}

@Composable
private fun LicenseContent(
    licenseTexts: () -> String?,
    thirdPartyLicenses: () -> List<ThirdPartyLicense>,
    onOpen: (ThirdPartyLicense) -> Unit,
) {
    // loaded only when this view opens
    val text = remember { licenseTexts() ?: LICENSES_UNAVAILABLE }
    val thirdParty = remember { thirdPartyLicenses() }
    ScrollingText(text) {
        if (thirdParty.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("Third-party (bundled native libraries)", fontSize = 13.sp)
            for (license in thirdParty) {
                TextButton(onClick = { onOpen(license) }) { Text(license.component, fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun ScrollingText(
    text: String,
    below: @Composable () -> Unit = {},
) {
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val maxHeight = shortcutsMaxHeightDp(windowHeightPx / LocalDensity.current.density).dp
    val scroll = rememberScrollState()
    Box(Modifier.widthIn(min = ABOUT_MIN_WIDTH).heightIn(max = maxHeight)) {
        Column(Modifier.verticalScroll(scroll).padding(end = SCROLLBAR_GAP + 8.dp)) {
            SelectionContainer { Text(text, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
            below()
        }
        VerticalScrollbar(
            rememberScrollbarAdapter(scroll),
            Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

private fun bundledThirdPartyLicenses(): List<ThirdPartyLicense> =
    loadThirdPartyLicenses(System.getProperty(BUNDLE_DIR_PROPERTY)?.let(Path::of))

private fun writeSystemClipboard(text: String) {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
}

internal fun closeOnEscape(
    event: androidx.compose.ui.input.key.KeyEvent,
    onClose: () -> Unit,
): Boolean {
    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
        onClose()
        return true
    }
    return false
}

/** Opens [url] in the default browser; false (and a log line, without any user path) if that is not possible. */
internal fun openUrl(url: String): Boolean =
    try {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
            true
        } else {
            logger.warn { "No default browser is available to open $url." }
            false
        }
    } catch (e: IOException) {
        logger.warn(e) { "Could not open $url in the browser." }
        false
    } catch (e: UnsupportedOperationException) {
        logger.warn(e) { "Could not open $url in the browser." }
        false
    } catch (e: SecurityException) {
        logger.warn(e) { "Could not open $url in the browser." }
        false
    } catch (e: URISyntaxException) {
        logger.warn(e) { "Could not open $url in the browser." }
        false
    }
