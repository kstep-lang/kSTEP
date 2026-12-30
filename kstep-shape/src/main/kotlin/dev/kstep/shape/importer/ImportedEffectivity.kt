package dev.kstep.shape.importer

import dev.kstep.shape.EffectivityRange

/**
 * What a STEP file states about the effectivity of one assembly usage (ADR-0237). [ImportedEffectivity.ids] and
 * [ImportedEffectivity.ranges] are filled for [READ] alone. Experimental until 1.0.
 */
enum class ImportedEffectivityState { READ, NOT_EVALUATED, INVALID, UNREADABLE }

/**
 * One effectivity with a stated restriction (ADR-0237). Texts are cleaned and shortened. [lotUnit] is the name of the
 * unit of a lot size. The restriction is reported as stated, not evaluated. Experimental until 1.0.
 */
class ImportedEffectivityRange(
    val id: String,
    val range: EffectivityRange,
    val lotUnit: String? = null,
)

/**
 * The effectivity of one assembly usage. [ids] are the names without a restriction, not interpreted; [ranges] are those
 * with a date, serial number or lot. A reader of [ids] alone therefore never takes a restriction for a plain name.
 * Experimental until 1.0.
 */
class ImportedEffectivity(
    val state: ImportedEffectivityState,
    val ids: List<String> = emptyList(),
    val ranges: List<ImportedEffectivityRange> = emptyList(),
)

/** Whether the effectivities of a file were read, none are stated, or they could not be read. Experimental until 1.0. */
enum class EffectivityReadStatus { READ, NONE, NOT_READ }

/**
 * Totals of the effectivity data of a file (ADR-0237): numbers only. [notEvaluated] counts effectivity instances of a
 * kind that is not read, [unassigned] usages whose effectivity could not be matched to a component by name,
 * [unrecognised] instances with a shape that is not understood. [reason] is set for `NOT_READ` and holds no file text.
 * Experimental until 1.0.
 */
class ImportedEffectivities(
    val status: EffectivityReadStatus,
    val notEvaluated: Int,
    val unassigned: Int,
    val unrecognised: Int,
    val truncated: Boolean,
    val reason: String?,
)
