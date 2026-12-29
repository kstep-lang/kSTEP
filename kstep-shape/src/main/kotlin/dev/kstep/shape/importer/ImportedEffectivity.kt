package dev.kstep.shape.importer

/**
 * What a STEP file states about the effectivity of one assembly usage (ADR-0237). Only a named effectivity is read:
 * [ImportedEffectivity.ids] is filled for [READ] alone. Experimental until 1.0.
 */
enum class ImportedEffectivityState { READ, NOT_EVALUATED, INVALID, UNREADABLE }

/**
 * The effectivity of one assembly usage. [ids] are names as stated in the file, not interpreted: no date, serial number
 * or lot. Experimental until 1.0.
 */
class ImportedEffectivity(
    val state: ImportedEffectivityState,
    val ids: List<String> = emptyList(),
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
