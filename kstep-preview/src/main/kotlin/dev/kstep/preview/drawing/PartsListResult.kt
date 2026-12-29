package dev.kstep.preview.drawing

import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.PartsListInput
import dev.kstep.render.drawing.PartsListLayout
import dev.kstep.render.drawing.PartsListRow
import dev.kstep.render.drawing.TitleBlockLayout
import dev.kstep.render.drawing.TitleBlockText
import dev.kstep.render.png.DrawingPngWriter
import dev.kstep.script.BillOfMaterials
import dev.kstep.script.BomAssembly
import dev.kstep.script.BomException
import dev.kstep.script.BomKind
import dev.kstep.script.BomLine
import dev.kstep.script.KStepBomCodes
import dev.kstep.script.KStepModel
import dev.kstep.script.billOfMaterials

// The content of the parts list of a drawing (ADR-0215): checks, texts and totals. No geometry and no layout, so it
// is testable without OCCT. No message and no warning repeats a text of the script.

/** The rows of the parts list with their warnings, or why there is none. */
internal sealed interface PartsListResult {
    class Ok(
        val input: PartsListInput,
        val warnings: List<String>,
    ) : PartsListResult

    class Failed(
        val kind: DrawingErrorKind,
        val message: String,
    ) : PartsListResult
}

private const val MAX_ROWS = 200
private const val MAX_MESSAGE_CHARS = 300
private const val MAX_POSITION_CHARS = 40
private const val REPLACEMENT = 0xFFFD

private class PartsListFailure(
    val kind: DrawingErrorKind,
    message: String,
) : RuntimeException(message)

private fun refuse(message: String): Nothing = throw PartsListFailure(DrawingErrorKind.INVALID_REQUEST, message)

/**
 * The parts list of the single top assembly of [model]. [drawnNumbers] are the part numbers that appear in the views,
 * [ofPart] is true for `drawing(of = ...)`.
 */
internal fun buildPartsList(
    model: KStepModel,
    sheet: DrawingSheet?,
    ofPart: Boolean,
    drawnNumbers: Set<String>,
    format: DrawingFormat,
): PartsListResult =
    try {
        if (sheet == null) {
            refuse("parts list needs a sheet; add --sheet (for example A3) or sheet(...) in drawing { }")
        }
        if (ofPart) refuse("parts list is for assembly drawings; remove drawing(of = ...)")
        build(singleAssembly(model), drawnNumbers, format)
    } catch (e: PartsListFailure) {
        PartsListResult.Failed(e.kind, e.message.orEmpty().take(MAX_MESSAGE_CHARS))
    }

private fun singleAssembly(model: KStepModel): Pair<BomAssembly, BillOfMaterials> {
    val bom =
        try {
            billOfMaterials(model)
        } catch (e: BomException) {
            val kind =
                if (e.code == KStepBomCodes.LIMIT) {
                    DrawingErrorKind.LIMIT_EXCEEDED
                } else {
                    DrawingErrorKind.INVALID_REQUEST
                }
            throw PartsListFailure(kind, "parts list: ${e.code}: ${e.message.orEmpty()}")
        }
    val assembly =
        bom.assemblies.singleOrNull()
            ?: refuse("parts list needs exactly one top assembly, the script has ${bom.assemblies.size}")
    if (assembly.items.size > MAX_ROWS) {
        throw PartsListFailure(
            DrawingErrorKind.LIMIT_EXCEEDED,
            "parts list: ${assembly.items.size} rows; the limit is $MAX_ROWS rows",
        )
    }
    return assembly to bom
}

private fun build(
    source: Pair<BomAssembly, BillOfMaterials>,
    drawnNumbers: Set<String>,
    format: DrawingFormat,
): PartsListResult {
    val (assembly, bom) = source
    val items = assembly.items
    for (line in items) checkPartNumber(line, format)
    val replaced = ArrayList<String>()

    fun text(
        value: String?,
        position: String,
    ): String? {
        if (value == null) return null
        val visible = visible(value)
        if (visible != value) replaced += position
        return TitleBlockText.sanitize(visible).ifEmpty { null }
    }
    val totals = assembly.totals.filter { it.partNumber != null }.associateBy { it.partNumber }
    val firstAt = HashMap<String, String>()
    val rows =
        items.map { line ->
            val number = line.partNumber
            var total: Long? = null
            var see: String? = null
            if (line.kind == BomKind.PART && number != null) {
                val first = firstAt[number]
                if (first == null) {
                    firstAt[number] = line.position
                    total = totals[number]?.totalQuantity
                } else {
                    see = first
                }
            }
            PartsListRow(
                position = line.position,
                quantity = line.quantity,
                partTotal = total,
                totalSeePosition = see,
                partNumber = number,
                name = text(line.name, line.position),
                material = text(line.material, line.position),
                purchased = text(line.purchased?.designation, line.position),
                assembly = line.kind == BomKind.ASSEMBLY,
            )
        }
    checkDesignations(items, format)

    val warnings = ArrayList<String>()
    // ADR-0234: the list has no revision column.
    if (items.any { it.revision != null }) {
        warnings += "parts list: revisions are not shown in this list; use kstep bom."
    }

    fun listed(
        message: String,
        positions: List<String>,
    ) {
        if (positions.isNotEmpty()) warnings += "parts list: $message ${PartsListLayout.positionList(positions)}"
    }
    if (replaced.isNotEmpty()) {
        warnings +=
            "parts list: invisible character(s) replaced by U+FFFD " +
            "(positions ${PartsListLayout.positionList(replaced)})"
    }
    val parts = items.filter { it.kind == BomKind.PART }
    listed(
        "not drawn (no shape): position(s)",
        parts.filter { it.partNumber != null && it.partNumber !in drawnNumbers }.map { it.position },
    )
    if (rows.any { it.totalSeePosition != null }) {
        warnings +=
            "parts list: some parts are listed at more than one position; TOTAL PER PART is shown at the first one"
    }
    listed(
        "no total per part (no part number): position(s)",
        parts.filter { it.partNumber == null }.map { it.position },
    )
    if (bom.unusedParts.isNotEmpty()) {
        warnings +=
            "parts list: ${bom.unusedParts.size} registered part(s) are used by no assembly and are not listed"
    }
    return PartsListResult.Ok(PartsListInput(rows), warnings)
}

private fun invisible(codePoint: Int): Boolean =
    when (Character.getType(codePoint).toByte()) {
        Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        Character.SURROGATE, Character.UNASSIGNED,
        -> true
        else -> false
    }

/** Invisible characters become U+FFFD, as in `kstep bom`: leaving them out would make two texts look alike. */
private fun visible(value: String): String {
    val out = StringBuilder(value.length)
    value.codePoints().forEach { out.appendCodePoint(if (invisible(it)) REPLACEMENT else it) }
    return out.toString()
}

private fun allWinAnsi(text: String): Boolean = text.codePoints().allMatch { TitleBlockLayout.isWinAnsi(it) }

/** Why [text] cannot be shown exactly as it is in a format (ADR-0215, ADR-0234). */
internal enum class ShowProblem {
    /** Invisible characters or repeated spaces. */
    INVISIBLE,

    /** A character outside WinAnsi, in PDF. */
    PDF_ENCODING,

    /** Not ASCII, or `%%` or `\U+`, which AutoCAD reads as codes, in DXF. */
    DXF_ENCODING,

    /** A character the font of the PNG writer has no glyph for. */
    PNG_GLYPH,
}

/** `null` when [text] appears in a drawing of [format] exactly as written. */
internal fun showProblem(
    text: String,
    format: DrawingFormat,
): ShowProblem? {
    if (text.codePoints().anyMatch { invisible(it) } || TitleBlockText.sanitize(text) != text) {
        return ShowProblem.INVISIBLE
    }
    return when (format) {
        DrawingFormat.SVG -> null
        DrawingFormat.PDF -> ShowProblem.PDF_ENCODING.takeIf { !allWinAnsi(text) }
        DrawingFormat.DXF ->
            ShowProblem.DXF_ENCODING.takeIf {
                TitleBlockLayout.countNonAscii(text) > 0 || "%%" in text || "\\U+" in text
            }
        DrawingFormat.PNG -> ShowProblem.PNG_GLYPH.takeIf { !DrawingPngWriter.canShow(text) }
    }
}

/** A part number is an identity: the drawing shows it exactly or not at all. */
private fun checkPartNumber(
    line: BomLine,
    format: DrawingFormat,
) {
    val number = line.partNumber ?: return
    val problem = showProblem(number, format) ?: return
    val rest =
        when (problem) {
            ShowProblem.INVISIBLE -> ": it has invisible characters or repeated spaces; change the product id"
            ShowProblem.PDF_ENCODING -> " in PDF (WinAnsi only); use SVG output or change the product id"
            ShowProblem.DXF_ENCODING -> {
                val other = if (allWinAnsi(number)) "PDF or SVG" else "SVG"
                " in DXF (ASCII only); use $other output, or change the product id"
            }
            ShowProblem.PNG_GLYPH -> " in PNG (missing glyph in this font); use SVG output or change the product id"
        }
    refuse(
        "parts list: the part number at position ${line.position.take(MAX_POSITION_CHARS)} " +
            "cannot be shown exactly$rest",
    )
}

/** What a reader sees of [text] in [format]; two texts with the same result cannot be told apart. */
private fun shown(
    text: String,
    format: DrawingFormat,
): String {
    val base = TitleBlockText.sanitize(visible(text))

    fun replaceUnless(canShow: (Int) -> Boolean): String {
        val out = StringBuilder(base.length)
        base.codePoints().forEach { out.appendCodePoint(if (canShow(it)) it else '?'.code) }
        return out.toString()
    }
    return when (format) {
        DrawingFormat.SVG -> base
        DrawingFormat.PDF -> replaceUnless { TitleBlockLayout.isWinAnsi(it) }
        // AutoCAD reads `%%%` as one percent sign.
        DrawingFormat.DXF -> replaceUnless { it in 0x20..0x7E }.replace("%%", "%")
        DrawingFormat.PNG -> replaceUnless { DrawingPngWriter.canShow(String(Character.toChars(it))) }
    }
}

private fun checkDesignations(
    items: List<BomLine>,
    format: DrawingFormat,
) {
    val seen = HashMap<String, Pair<String, String>>()
    for (line in items) {
        val raw = line.purchased?.designation ?: continue
        val first = seen.putIfAbsent(shown(raw, format), raw to line.position) ?: continue
        val (other, position) = first
        if (other == raw) continue
        val where =
            "parts list: the purchased designations at positions ${position.take(MAX_POSITION_CHARS)} and " +
                "${line.position.take(MAX_POSITION_CHARS)} would look the same"
        if (shown(other, DrawingFormat.SVG) == shown(raw, DrawingFormat.SVG)) {
            refuse("$where; remove the invisible characters or repeated spaces from purchased(...)")
        }
        refuse(
            "$where in ${format.name}; make them differ in characters this format can show, or use SVG output",
        )
    }
}
