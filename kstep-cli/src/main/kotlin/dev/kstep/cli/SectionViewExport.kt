package dev.kstep.cli

import dev.kstep.shape.Ap242SavedViews
import dev.kstep.shape.SectionViewException
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.abs

private val logger = KotlinLogging.logger {}

internal const val SECTION_VIEW_FAILED = "section_view_failed"
internal const val SECTION_VIEW_FAILED_CODE = dev.kstep.script.KStepScriptOutcomeCodes.SECTION_VIEW_FAILED

private const val SELF_CHECK_FAILED = "the written saved view does not read back"
private const val TOLERANCE = 1e-12

/**
 * [step] with [request] appended as a saved view, checked by reading it back: the same name and the same planes.
 *
 * @throws SectionViewException with a fixed text; nothing is written then.
 */
internal fun appendSectionView(
    step: String,
    request: SectionViewRequest,
): String {
    val spec = request.toSpec()
    val result = Ap242SavedViews.append(step, spec)
    val view = Ap242SavedViews.read(result).lastOrNull()
    val same =
        view != null &&
            view.name == spec.viewName &&
            view.intersection &&
            view.planes.size == spec.planes.size &&
            view.planes.zip(spec.planes).all { (read, wanted) ->
                (0 until 3).all {
                    abs(read.origin[it] - wanted.origin[it]) <= TOLERANCE &&
                        abs(read.normal[it] - wanted.normal[it]) <= TOLERANCE
                }
            }
    if (!same) throw SectionViewException(SELF_CHECK_FAILED)
    logger.info { "added a saved view with ${spec.planes.size} plane(s)" }
    return result
}
