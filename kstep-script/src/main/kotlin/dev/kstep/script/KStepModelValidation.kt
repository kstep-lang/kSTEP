package dev.kstep.script

import dev.kstep.core.ap242.Ap242ModelValidator
import dev.kstep.core.ap242.InstanceFinding
import dev.kstep.core.ap242.ModelValidationResult
import dev.kstep.express.semantic.SemanticModelException
import dev.kstep.express.validation.IndeterminateDerivedValueException
import dev.kstep.express.validation.InstanceGraphException
import dev.kstep.express.validation.ReverseReferenceIndex
import dev.kstep.express.validation.UnknownInstanceTypeException
import dev.kstep.express.validation.UnsupportedInverseException
import dev.kstep.express.validation.UnsupportedUniqueRuleException
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluationException

/** Why a population-level validation produced no verdict (see [ModelValidationOutcome.Unavailable]). */
enum class UnavailableKind {
    /** A population or evaluation bound was exceeded (instances, references, depth, visited nodes). */
    LIMIT_EXCEEDED,

    /** A schema construct outside the supported EXPRESS subset (WHERE expression, INVERSE, UNIQUE). */
    UNSUPPORTED_CONSTRUCT,

    /** A rule could not be evaluated on the data at hand. */
    EVALUATION_FAILED,

    /** The population contains an instance whose type the AP242 describer does not know. */
    UNKNOWN_INSTANCE_TYPE,

    /** The schema model itself was unusable. */
    SCHEMA_MODEL,
}

/**
 * Result of [validateModel]: either a definite [Checked] verdict or [Unavailable] (no verdict;
 * fail closed -- a caller must never treat it as "valid").
 */
sealed interface ModelValidationOutcome {
    data class Checked(
        val result: ModelValidationResult,
    ) : ModelValidationOutcome

    data class Unavailable(
        val kind: UnavailableKind,
        val message: String,
        val exceptionClass: String,
    ) : ModelValidationOutcome
}

/**
 * Population-level validation (ADR-0022/0023: USEDIN/INVERSE/UNIQUE and the acyclic-assembly rule)
 * of the entities registered via `root(...)`. Opt-in (ADR-0024): neither [KStepScriptHost] nor the
 * builders run it. Registered `shape(...)` assignments are not validated -- they are no AP242
 * entity type. Only the expected failure types of the validator are mapped; anything else
 * propagates.
 */
fun KStepModel.validateModel(
    limits: ReverseReferenceIndex.Limits = ReverseReferenceIndex.Limits(),
): ModelValidationOutcome =
    try {
        ModelValidationOutcome.Checked(withheld(Ap242ModelValidator.validate(roots, limits), display))
    } catch (e: UnknownInstanceTypeException) {
        e.unavailable(UnavailableKind.UNKNOWN_INSTANCE_TYPE)
    } catch (e: InstanceGraphException) {
        // Covers ReverseReferenceIndexLimitExceededException and AcyclicEvaluationLimitExceededException.
        e.unavailable(UnavailableKind.LIMIT_EXCEEDED)
    } catch (e: UnsupportedWhereExpressionException) {
        e.unavailable(UnavailableKind.UNSUPPORTED_CONSTRUCT)
    } catch (e: UnsupportedInverseException) {
        e.unavailable(UnavailableKind.UNSUPPORTED_CONSTRUCT)
    } catch (e: UnsupportedUniqueRuleException) {
        e.unavailable(UnavailableKind.UNSUPPORTED_CONSTRUCT)
    } catch (e: WhereRuleEvaluationException) {
        e.unavailable(UnavailableKind.EVALUATION_FAILED)
    } catch (e: IndeterminateDerivedValueException) {
        e.unavailable(UnavailableKind.EVALUATION_FAILED)
    } catch (e: SemanticModelException) {
        e.unavailable(UnavailableKind.SCHEMA_MODEL)
    }.let { outcome ->
        if (outcome is ModelValidationOutcome.Unavailable) {
            outcome.copy(message = display.clean(outcome.message))
        } else {
            outcome
        }
    }

// ADR-0205: a UNIQUE finding quotes the field values of the script.
private fun withheld(
    result: ModelValidationResult,
    display: DisplayText,
): ModelValidationResult =
    ModelValidationResult(
        result.findings.map { finding ->
            InstanceFinding(
                finding.instance,
                finding.entityName,
                finding.violations.map { it.copy(message = display.clean(it.message)) },
            )
        },
        result.assumptions,
        result.instanceCount,
        result.suppressedFindingCount,
        result.indeterminateCount,
    )

private fun Exception.unavailable(kind: UnavailableKind): ModelValidationOutcome.Unavailable =
    ModelValidationOutcome.Unavailable(
        kind = kind,
        message = message ?: "model validation failed",
        exceptionClass = this::class.qualifiedName ?: "unknown",
    )

/** Human-readable failure text shared by `kstep export|render|asciidoc --validate`. */
fun ModelValidationResult.failureText(): String =
    buildString {
        append("Model validation failed: ${findings.size} instance(s) violate population-level constraints:")
        for (finding in findings) {
            for (v in finding.violations) {
                val rule = v.ruleLabel?.let { " ($it)" } ?: ""
                append("\n  [${v.code}] ${finding.entityName}$rule: ${v.message}")
            }
        }
        append(
            "\nChecked $instanceCount instance(s); indeterminate: $indeterminateCount; " +
                "suppressed: $suppressedFindingCount; assumptions applied: ${assumptions.size}",
        )
        append("\nNothing was written.")
    }

/** Human-readable text for a run that reached no verdict (fail closed). */
fun ModelValidationOutcome.Unavailable.failureText(): String {
    val reason = kind.name.lowercase().replace('_', ' ')
    return "Model validation could not be completed ($reason): $message. Nothing was written."
}

/** Success-path text of a clean run. */
fun ModelValidationResult.passedText(): String =
    buildString {
        append(
            "Model validation passed ($instanceCount instance(s) checked, " +
                "indeterminate: $indeterminateCount, suppressed: $suppressedFindingCount)",
        )
        if (indeterminateCount + suppressedFindingCount > 0) {
            append(
                "\nNote: ${indeterminateCount + suppressedFindingCount} rule(s) could not be decided " +
                    "(indeterminate or suppressed); they are neither findings nor passes.",
            )
        }
    }
