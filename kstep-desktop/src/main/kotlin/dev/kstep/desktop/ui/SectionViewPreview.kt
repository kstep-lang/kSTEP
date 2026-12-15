package dev.kstep.desktop.ui

import dev.kstep.desktop.edit.EditorState
import dev.kstep.desktop.run.DesktopState
import dev.kstep.desktop.run.PreviewOrigin

/**
 * Whether the picture on screen comes from exactly the saved script (ADR-0156): a section view is saved from the
 * planes of that picture while the worker runs the saved file, so both must be the same text.
 */
internal fun previewMatchesSaved(
    preview: DesktopState,
    editor: EditorState,
): Boolean {
    val ok = preview as? DesktopState.Ok ?: return false
    val editing = editor as? EditorState.Editing ?: return false
    return !editing.dirty &&
        ok.file == editing.path &&
        ok.model.origin is PreviewOrigin.SavedFile &&
        ok.model.sourceText == editing.base
}
