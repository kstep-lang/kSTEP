@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner

/**
 * Stands in for the window's Escape handling: an [ImageComposeScene] has no window, so nothing turns an unconsumed
 * Escape into the "back" event that closes a dialog. ComposeSceneMediator does exactly that in the app. Wrap the
 * content under test in [BackInput.Provide].
 *
 * The scene's own dispatcher owner is an internal composition local of Compose UI, so the test reads it by
 * reflection; a Compose update that renames it fails these tests loudly.
 */
@Suppress("UNCHECKED_CAST")
private val dialogDispatcherOwner: ProvidableCompositionLocal<NavigationEventDispatcherOwner?> =
    Class
        .forName("androidx.compose.ui.platform.DefaultNavigationEventDispatcherOwner_skikoKt")
        .getMethod("getLocalInternalNavigationEventDispatcherOwner")
        .invoke(null) as ProvidableCompositionLocal<NavigationEventDispatcherOwner?>

internal class BackInput {
    val input = DirectNavigationEventInput()
    private val owner =
        object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }

    init {
        owner.navigationEventDispatcher.addInput(input)
    }

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        CompositionLocalProvider(dialogDispatcherOwner provides owner, content = content)
    }
}

/** KeyDown and KeyUp of [key], with a frame after each, then some time for the effects. */
internal fun SceneClock.pressKey(
    key: Key,
    back: BackInput? = null,
) {
    val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
    if (!consumed && key == Key.Escape) back?.input?.backCompleted()
    frame()
    scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    advance(300)
}

private fun SemanticsNode.shows(text: String): Boolean =
    config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true || children.any { it.shows(text) }

/** The focusable node that is, or contains, [text]. */
internal fun SceneClock.focusable(text: String): SemanticsNode =
    checkNotNull(
        nodes().lastOrNull { it.config.getOrNull(SemanticsActions.RequestFocus) != null && it.shows(text) },
    ) { "no focusable node with text $text" }

/** Gives the focus to the control with [text] and checks that it has it. */
internal fun SceneClock.focus(text: String) {
    checkNotNull(focusable(text).config.getOrNull(SemanticsActions.RequestFocus)?.action).invoke()
    advance(100)
    check(focusable(text).config.getOrNull(SemanticsProperties.Focused) == true) { "$text did not get the focus" }
}

/** The text fields of the scene, in layout order. */
internal fun SceneClock.textFields(): List<SemanticsNode> =
    nodes().filter { it.config.getOrNull(SemanticsActions.SetText) != null }

/** True if the one control that has the focus is, or contains, [text]. */
internal fun SceneClock.focusIsOn(text: String): Boolean =
    nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true && it.shows(text) }

internal fun SemanticsNode.type(text: String) {
    checkNotNull(config.getOrNull(SemanticsActions.InsertTextAtCursor)?.action).invoke(AnnotatedString(text))
}

internal fun SemanticsNode.replaceText(text: String) {
    checkNotNull(config.getOrNull(SemanticsActions.SetText)?.action).invoke(AnnotatedString(text))
}
