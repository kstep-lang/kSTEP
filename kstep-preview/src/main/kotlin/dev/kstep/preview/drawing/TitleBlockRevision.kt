package dev.kstep.preview.drawing

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.TitleBlockGeometry
import dev.kstep.script.KStepModel
import dev.kstep.script.declaredRevisionOf

// The default of the REV. cell (ADR-0234): the declared revision of the one thing that is drawn. No geometry, so it
// is testable without OCCT. The warnings repeat no text of the script.

private const val NOT_SHOWN =
    "kstep drawing: the revision cannot be shown exactly in REV.; it is left empty; give --revision or shorten " +
        "the revision id"

private const val NO_SUBJECT =
    "kstep drawing: no single subject for REV.; set it in titleBlock { } or with --revision"

/**
 * [block] with the revision of [subject] filled in, and the warning if it cannot be. Only a block without a revision
 * of its own is completed, and only when the model declares revisions at all. [subject] is the definition the drawing
 * is about, `null` when there is no single one. The id is set only when it can be shown exactly.
 */
internal fun withModelRevision(
    model: KStepModel,
    block: TitleBlock?,
    subject: ProductDefinition?,
    format: DrawingFormat,
): Pair<TitleBlock?, String?> {
    if (block == null || block.revision != null || model.revisions.isEmpty()) return block to null
    if (subject == null) return block to NO_SUBJECT
    val id = model.declaredRevisionOf(subject)?.info?.id ?: return block to null
    // A number of a values file makes the shown id differ from the written one: then nothing is shown.
    val exact =
        id == subject.formation.id && showProblem(id, format) == null && TitleBlockGeometry.fitsRevisionCell(id)
    return if (exact) block.copy(revision = id) to null else block to NOT_SHOWN
}
