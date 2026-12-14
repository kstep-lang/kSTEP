@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** The focus of a real text field (the find bar) stops the single-key commands of the window. */
class TextInputFocusSceneTest :
    StringSpec({
        "single keys do nothing while a text field has the focus".config(timeout = 60.seconds) {
            val tracker = TextInputFocusTracker()
            var fired = 0
            var query = ""
            var shown by mutableStateOf(true)
            val other = FocusRequester()
            val scene = ImageComposeScene(width = 800, height = 300, density = Density(1f))
            val clock = SceneClock(scene)
            val keys = listOf(Key.H to false, Key.V to false, Key.T to false, Key.I to false, Key.V to true)

            fun press() {
                for ((key, shift) in keys) {
                    scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
                    scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
                }
                clock.frame()
            }
            try {
                scene.setContent {
                    CompositionLocalProvider(LocalTextInputFocus provides tracker) {
                        Column(
                            Modifier.onPreviewKeyEvent { event ->
                                // the same two decisions the window makes
                                if (event.type == KeyEventType.KeyDown) {
                                    val home = event.key == Key.H && !tracker.anyFocused
                                    val action =
                                        visibilityAction(
                                            event.key,
                                            event.isShiftPressed,
                                            false,
                                            false,
                                            tracker.anyFocused,
                                            false,
                                        )
                                    if (home || action != null) fired++
                                }
                                false
                            },
                        ) {
                            Box(Modifier.size(10.dp).focusRequester(other).focusable())
                            if (shown) {
                                FindBar(
                                    bar = EditorBar.Find(false, 1),
                                    initialQuery = "",
                                    initialReplacement = "",
                                    colors = EditorColors.LIGHT,
                                    counter = "No matches",
                                    matchCase = false,
                                    wholeWord = false,
                                    regex = false,
                                    queryInvalid = false,
                                    canReplace = true,
                                    replaceAllEnabled = true,
                                    replaceAllHint = null,
                                    notice = null,
                                    onQuery = { query = it },
                                    onReplacement = {},
                                    onMatchCase = {},
                                    onWholeWord = {},
                                    onRegex = {},
                                    onPrevious = {},
                                    onNext = {},
                                    onReplace = {},
                                    onReplaceAll = {},
                                    onClose = {},
                                    onQueryFocus = {},
                                    onReplaceFocus = {},
                                )
                            }
                        }
                    }
                }
                clock.renderUntil("the field has the focus") { tracker.anyFocused }
                press()
                fired shouldBe 0
                val field =
                    clock.nodes().first { it.config.getOrNull(SemanticsActions.InsertTextAtCursor) != null }
                field.config
                    .getOrNull(SemanticsActions.InsertTextAtCursor)
                    ?.action
                    ?.invoke(AnnotatedString("hvti"))
                clock.advance(100)
                query shouldBe "hvti"
                shown = false
                clock.renderUntil("the field left the composition") { !tracker.anyFocused }
                // counter check: without a focused text field H and the others do fire
                other.requestFocus()
                clock.advance(100)
                press()
                fired shouldBe keys.size
            } finally {
                scene.close()
            }
        }
    })
