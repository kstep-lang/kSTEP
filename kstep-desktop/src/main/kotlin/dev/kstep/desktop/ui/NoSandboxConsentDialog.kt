package dev.kstep.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.kstep.desktop.run.RunOrigin
import dev.kstep.desktop.run.WorkerSandbox.UnavailableKind
import dev.kstep.desktop.run.reasonOf
import java.nio.file.Path

private const val CONSENT_WIDTH_DP = 480
private const val BUTTON_MIN_HEIGHT_DP = 32

/** The texts of the consent dialog and the paused-preview banner (ADR-0186 D4). */
internal object NoSandboxConsentText {
    const val TITLE = "Run without sandbox?"
    const val RUN = "Run without sandbox"
    const val DONT_RUN = "Don't run"
    const val BANNER = "Preview paused: no sandbox on this computer"
    const val BANNER_BUTTON = "Run without sandbox…"
    const val NOT_RUN = "Not run: no sandbox"

    fun body(
        fileName: String,
        kind: UnavailableKind,
    ): String =
        "$fileName is Kotlin code and runs with your rights: it can read your files and use the network. " +
            "${reasonOf(kind)} If you run it without a sandbox, kSTEP asks again after every restart."
}

/** What the user is being asked; [onRun] is called after the agreement was recorded. */
internal data class ConsentRequest(
    val file: Path,
    val kind: UnavailableKind,
    val origin: RunOrigin,
    val onRun: () -> Unit,
    /** The agent-edit epoch read synchronously when the run was requested, before any probe or dialog. */
    val epoch: Long,
) {
    /** False once an agent edited the buffer after the request: the user did not see that text, so no grant. */
    fun mayGrant(currentEpoch: Long): Boolean = epoch == currentEpoch
}

/** Only a manual run or an export opens the dialog; a preview and a knowledge block never do (ADR-0186 D4). */
internal fun RunOrigin.mayOpenConsentDialog(): Boolean = this == RunOrigin.MANUAL || this == RunOrigin.EXPORT

@Composable
internal fun NoSandboxConsentDialog(
    request: ConsentRequest,
    onDecision: (run: Boolean) -> Unit,
) {
    Dialog(onDismissRequest = { onDecision(false) }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            NoSandboxConsentContent(
                request.file.fileName
                    ?.toString()
                    .orEmpty(),
                request.kind,
                onDecision,
            )
        }
    }
}

/** Content apart from the window so that a headless test can drive it. Focus starts on "Don't run"; Enter and Esc decline. */
@Composable
internal fun NoSandboxConsentContent(
    fileName: String,
    kind: UnavailableKind,
    onDecision: (run: Boolean) -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val body = NoSandboxConsentText.body(fileName, kind)
    Column(
        Modifier
            .width(CONSENT_WIDTH_DP.dp)
            .padding(24.dp)
            .testTag("no-sandbox-consent")
            .semantics {
                paneTitle = NoSandboxConsentText.TITLE
                contentDescription = "${NoSandboxConsentText.TITLE} $body"
            }.onPreviewKeyEvent { event ->
                val declines = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Escape
                if (declines) {
                    if (event.type == KeyEventType.KeyDown) onDecision(false)
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(NoSandboxConsentText.TITLE, style = MaterialTheme.typography.titleLarge)
        Text(body, fontSize = 13.sp)
        Row(
            Modifier.padding(top = 12.dp).align(Alignment.End),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onDecision(true) },
                modifier = Modifier.heightIn(min = BUTTON_MIN_HEIGHT_DP.dp).testTag("no-sandbox-consent-run"),
            ) { Text(NoSandboxConsentText.RUN) }
            Button(
                onClick = { onDecision(false) },
                modifier =
                    Modifier
                        .heightIn(min = BUTTON_MIN_HEIGHT_DP.dp)
                        .focusRequester(focus)
                        .testTag("no-sandbox-consent-dont-run"),
            ) { Text(NoSandboxConsentText.DONT_RUN) }
        }
    }
}

/** The banner of a preview or knowledge run that is paused for lack of consent; the button opens the dialog. */
@Composable
internal fun NoSandboxPausedBanner(
    onRunWithoutSandbox: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = isSystemInDarkTheme()
    val text = warningTextColor(dark)
    Row(
        modifier
            .background(
                if (dark) {
                    androidx.compose.ui.graphics.Color(
                        0xFF4A3A00,
                    )
                } else {
                    androidx.compose.ui.graphics
                        .Color(0xFFFFF3CD)
                },
            ).heightIn(min = BUTTON_MIN_HEIGHT_DP.dp)
            .padding(start = 12.dp)
            .testTag("no-sandbox-banner")
            .semantics { contentDescription = NoSandboxConsentText.BANNER },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(NoSandboxConsentText.BANNER, fontSize = 12.sp, color = text)
        androidx.compose.material3.TextButton(
            onClick = onRunWithoutSandbox,
            modifier = Modifier.heightIn(min = BUTTON_MIN_HEIGHT_DP.dp).testTag("no-sandbox-banner-run"),
        ) { Text(NoSandboxConsentText.BANNER_BUTTON, fontSize = 12.sp, color = text) }
    }
}
