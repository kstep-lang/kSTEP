package dev.kstep.desktop.run

/** How the last run of the preview ended, as the configuration data says it (ADR-0240). */
enum class LastRun(
    val id: String,
) {
    NONE("none"),
    OK("ok"),
    RUNNING("running"),
    FAILED("failed"),
    WAITING("waiting"),
    UNAVAILABLE("unavailable"),
}

/**
 * The configuration data that is shown and how current it is (ADR-0240). The dialog and the MCP tool use only this, so
 * they never disagree. [line] is never empty and holds no value of the script.
 */
class ShownConfiguration(
    val data: ConfigurationData?,
    val lastRun: LastRun,
    val line: String,
    val textChangedSinceRun: Boolean?,
) {
    val stale: Boolean get() = data != null && (lastRun != LastRun.OK || textChangedSinceRun == true)

    override fun toString(): String = "ShownConfiguration(lastRun=${lastRun.id})"
}

private const val RUN_FIRST = "Run the script to see its configuration data."

internal fun shownConfiguration(
    state: DesktopState,
    editorText: String?,
    dirty: Boolean,
    editorShowsRunFile: Boolean,
): ShownConfiguration {
    // NativeUnavailable shows nothing old, like the picture
    val model = if (state is DesktopState.NativeUnavailable) null else state.lastGood
    val data = model?.configurationData
    val changed =
        when {
            model == null || !editorShowsRunFile || editorText == null -> null
            model.sourceText != null -> model.sourceText != editorText
            model.origin == PreviewOrigin.SavedFile -> dirty
            else -> null
        }
    val (lastRun, line) =
        when (state) {
            DesktopState.Idle -> LastRun.NONE to RUN_FIRST
            is DesktopState.Ok ->
                LastRun.OK to
                    if (changed == true) "The script has changed since this run." else "Shown: the latest run."
            is DesktopState.Running ->
                LastRun.RUNNING to
                    if (data != null) {
                        "The preview is running. Shown: the last successful run."
                    } else {
                        "The preview is running."
                    }
            is DesktopState.Error ->
                LastRun.FAILED to
                    if (data != null) {
                        "The last run failed. Shown: the last successful run."
                    } else {
                        "The last run failed. There is no configuration data to show."
                    }
            is DesktopState.Waiting ->
                LastRun.WAITING to
                    if (data != null) "The script was not run again. Shown: the last successful run." else RUN_FIRST
            is DesktopState.NativeUnavailable ->
                LastRun.UNAVAILABLE to "Geometry is unavailable, so the script gave no result."
        }
    return ShownConfiguration(data, lastRun, line, changed)
}
