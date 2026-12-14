package dev.kstep.desktop.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import dev.kstep.desktop.recent.HistoryNav

/**
 * The unsent AI prompt (text, caret, selection and the place in the history). It lives in the window, so hiding the AI
 * panel (Ctrl/Cmd+K, the knowledge view, a narrow window) does not lose it. Memory only: never persisted or logged.
 *
 * Deliberately not a data class, so that [toString] cannot contain the text. [HistoryNav] is a data class that holds
 * the prompt text in its `draft`, so [nav] must never be logged either.
 */
@Stable
internal class AiPromptDraft {
    var field by mutableStateOf(TextFieldValue(""))
    var nav by mutableStateOf(HistoryNav())

    override fun toString(): String = "AiPromptDraft(length=${field.text.length})"
}
