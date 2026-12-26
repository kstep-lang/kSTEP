package dev.kstep.script

import dev.kstep.core.DslViolation
import dev.kstep.rules.report.RuleResult

/**
 * Structured code family for the script layer, parallel to `dev.kstep.core.DslViolationCodes`'s
 * `KSTEP-W-xxx`/`KSTEP-M-xxx`. Never surfaced as a thrown exception or a raw stack trace to a
 * [KStepScriptHost] caller — always one of [KStepScriptOutcome]'s structured cases.
 */
object KStepScriptOutcomeCodes {
    const val COMPILATION_ERROR = "KSTEP-S-001"
    const val NO_MODEL_PRODUCED = "KSTEP-S-002"
    const val RUNTIME_ERROR = "KSTEP-S-003"

    /** Belt-and-braces fallback (see [KStepScriptHost]'s KDoc): a script used `getOrThrow()`
     * directly, which threw before [stepFile] ever ran. The original structured
     * [DslViolation] list cannot be recovered from the thrown exception's message — only its
     * rendered text — so this code marks a single *synthetic* violation, distinguishable from
     * a genuine [dev.kstep.core.DslViolationCodes.WHERE_RULE_NOT_SATISFIED]/
     * [dev.kstep.core.DslViolationCodes.MISSING_MANDATORY_REFERENCE] violation collected via
     * the preferred `root(ValidationResult)` aggregating form.
     */
    const val GET_OR_THROW_ABORT = "KSTEP-S-004"

    /** Opt-in population-level model validation (`kstep export --validate`, ADR-0024) could not
     * reach a verdict (limit exceeded, unsupported construct, ...). Fail closed: nothing may be
     * assumed valid. */
    const val MODEL_VALIDATION_UNAVAILABLE = "KSTEP-S-005"

    /** `kstep export --require-geometry` but the script registers no `shape(...)` (ADR-0027). */
    const val GEOMETRY_REQUIRED = "KSTEP-S-006"

    /** `kstep export --require-geometry` but OCCT is unavailable (ADR-0027). */
    const val GEOMETRY_UNAVAILABLE = "KSTEP-S-007"

    /** Merging the script's geometry into the exported file failed (ADR-0027). Fail closed. */
    const val GEOMETRY_EXPORT_FAILED = "KSTEP-S-008"

    /** A script used `sketch { }.solve()` but the native PlaneGCS bridge is unavailable (ADR-0031). */
    const val SKETCH_SOLVER_UNAVAILABLE = "KSTEP-S-009"

    /** A sketch failed with a structured [dev.kstep.sketch.SketchErrorKind] (limit, invalid input,
     * under-/over-constrained, solver failure, open or invalid profile; ADR-0031). */
    const val SKETCH_INVALID = "KSTEP-S-010"

    /** An edge, face or vertex selector matched nothing or the wrong number of sub-shapes, or a tracked
     * edge was deleted; the message lists the candidates (ADR-0031, ADR-0037). Also used when edges named
     * by what generated them (`GeneratedEdges`, ADR-0033) or faces (`GeneratedFaces`, ADR-0134) cannot be resolved. The constant keeps its name
     * `EDGE_SELECTION_FAILED` although it now covers faces and vertices as well. */
    const val EDGE_SELECTION_FAILED = "KSTEP-S-011"

    /** A colour is invalid: a component or the opacity is not a finite number in 0..1, not `#RRGGBB[AA]`, or an edge colour is transparent (ADR-0039, ADR-0042). */
    const val STYLE_INVALID_COLOUR = "KSTEP-S-012"

    /** A layer name is invalid: blank, longer than 128 characters, or containing a control character (ADR-0039). */
    const val STYLE_INVALID_LAYER = "KSTEP-S-013"

    /** A second colour or layer was given for the same part or face (ADR-0039). */
    const val STYLE_CONFLICT = "KSTEP-S-014"

    /** A style targets something that does not exist: a part without a shape or a face index out of range (ADR-0039). */
    const val STYLE_TARGET_UNKNOWN = "KSTEP-S-015"

    /** `inputFile`/`readInput` refused a path (invalid, absolute, `..`, link, not a file, no script folder, more than 64 files; ADR-0080). */
    const val INPUT_FILE_REFUSED = "KSTEP-S-016"

    /** `readInput` could not deliver the file: it is missing or larger than the limit (ADR-0080). */
    const val INPUT_FILE_UNREADABLE = "KSTEP-S-017"

    /** A saved section view could not be written or does not read back (ADR-0156). Used by `kstep export --section-view`. */
    const val SECTION_VIEW_FAILED = "KSTEP-S-018"

    /** A `pmi(...)` request cannot be written: a datum or distance targets a non-planar or non-parallel face, a diameter or radius a non-cylindrical face, a width faces that are not opposite parallel planes, a datum reference is unknown, duplicate or the toleranced face itself, a parallelism or perpendicularity does not match the orientation of the primary datum, a label or tolerance is invalid, the nominal value disagrees with the geometry, or a face could not be verified against its STEP entity (ADR-0164). Wrong or ambiguous face selections keep `KSTEP-S-011`. */
    const val PMI_INVALID = "KSTEP-S-019"

    /** An `expectShape { }` check failed: the measured volume, area, bounding box, centroid or validity differs from what the script asked for (ADR-0188). The outcome is a [KStepScriptOutcome.RuntimeError] carrying the failed checks in `expectations`. */
    const val EXPECTATION_FAILED = "KSTEP-S-020"
}

/** One compiler diagnostic, stripped down to what a CLI/JSON consumer needs: no internal
 * `kotlin.script.experimental.api.ScriptDiagnostic` types leak past [KStepScriptHost].
 */
data class ScriptDiagnosticView(
    val severity: String,
    val message: String,
    val line: Int?,
    val column: Int?,
)

/**
 * The outcome of [KStepScriptHost.eval] — never a thrown exception or a raw stack trace, always
 * one of these structured cases. See each case's KDoc for the [KStepScriptOutcomeCodes] it maps
 * to and the host-side condition that produces it.
 */
sealed interface KStepScriptOutcome {
    /** The script evaluated cleanly and produced a fully-valid [KStepModel] — every registered
     * root passed its own WHERE-rule/mandatory-reference validation. [model.header.timestamp]
     * is guaranteed non-blank (see [KStepScriptHost]).
     */
    data class Success(
        val model: KStepModel,
    ) : KStepScriptOutcome

    /** [KStepScriptOutcomeCodes.COMPILATION_ERROR] — the script failed to compile (a Kotlin
     * syntax error, an unresolved reference, a type error). [diagnostics] holds at least one
     * entry of severity `ERROR`.
     */
    data class CompilationError(
        val diagnostics: List<ScriptDiagnosticView>,
    ) : KStepScriptOutcome

    /** [KStepScriptOutcomeCodes.NO_MODEL_PRODUCED] — the script compiled and ran, but its last
     * expression did not evaluate to a [KStepModel] (e.g. it was `Unit`, or some other type).
     */
    data class NoModelProduced(
        val message: String,
    ) : KStepScriptOutcome

    /** The script produced a [KStepModel] whose [KStepModel.violations] is non-empty (the
     * `root(ValidationResult)` aggregating form), or a `getOrThrow()` call aborted the script
     * body — see [KStepScriptOutcomeCodes.GET_OR_THROW_ABORT] — in which case [violations]
     * holds exactly one synthetic entry carrying the original rendered message.
     */
    data class ValidationErrors(
        val violations: List<DslViolation>,
    ) : KStepScriptOutcome

    /** [KStepScriptOutcomeCodes.RUNTIME_ERROR] — the script threw an exception at runtime that
     * was not a `getOrThrow()` validation-failure abort. Carries only [exceptionClass] and
     * [message] — never a stack trace.
     */
    data class RuntimeError(
        val message: String,
        val exceptionClass: String,
        /** [KStepScriptOutcomeCodes.RUNTIME_ERROR] unless the failure is one of the structured
         *  script-layer families (sketch, edge selection); then that code, and [message] starts with it. */
        val code: String = KStepScriptOutcomeCodes.RUNTIME_ERROR,
        /** The structured sketch failure behind a `KSTEP-S-009`/`KSTEP-S-010` error, or `null` (L3, ADR-0133). */
        val sketch: SketchFailure? = null,
        /** The failed `expectShape { }` checks behind a `KSTEP-S-020` error, or `null` (ADR-0188). */
        val expectations: List<ExpectationFailure>? = null,
        /** The sanitised parameter key `<partId>.<name>` behind a `KSTEP-P-001` to `007` error, or `null` (ADR-0192). */
        val parameter: String? = null,
        /**
         * The rule results collected until a `KSTEP-S-020` error (ADR-0197), or until a `KSTEP-N-015` that ended a
         * judging run (ADR-0206); else `null`.
         */
        val ruleResults: List<RuleResult>? = null,
    ) : KStepScriptOutcome
}
