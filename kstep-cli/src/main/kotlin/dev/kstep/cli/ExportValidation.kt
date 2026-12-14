package dev.kstep.cli

import dev.kstep.core.ap242.ModelValidationResult
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.ModelValidationOutcome
import dev.kstep.script.failureText
import dev.kstep.script.validateModel
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.system.exitProcess

// `kstep export --validate` (ADR-0024). Plain outLine/errLine like the rest of the CLI's own result
// rendering (see Main.kt). Kept out of printExportError on purpose: that function is shared with
// `render` and takes a KStepScriptOutcome, which this opt-in check deliberately does not extend.

/**
 * Runs the opt-in population-level validation. Returns the summary of a clean run; on findings or
 * when no verdict could be reached it prints the structured error and exits with status 1
 * (fail closed) -- always before any output file is touched. [exit] defaults to the process exit;
 * `render` passes [RenderExit.exit] so a warm desktop worker is not killed.
 */
internal fun validateForExport(
    model: KStepModel,
    jsonOutput: Boolean,
    command: String = "export",
    exit: (Int) -> Nothing = { exitProcess(it) },
    beforeExit: () -> Unit = {},
): ModelValidationResult =
    when (val outcome = model.validateModel()) {
        is ModelValidationOutcome.Checked -> {
            if (!outcome.result.isValid) {
                beforeExit()
                printModelValidationFailure(jsonOutput, outcome.result, command, exit)
            }
            outcome.result
        }
        is ModelValidationOutcome.Unavailable -> {
            beforeExit()
            printModelValidationUnavailable(jsonOutput, outcome, command, exit)
        }
    }

internal fun printModelValidationFailure(
    jsonOutput: Boolean,
    result: ModelValidationResult,
    command: String,
    exit: (Int) -> Nothing,
): Nothing {
    if (jsonOutput) {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("errorKind", "model_validation_failed")
                put("command", command)
                put("instanceCount", result.instanceCount)
                put("indeterminateCount", result.indeterminateCount)
                put("suppressedFindingCount", result.suppressedFindingCount)
                put(
                    "findings",
                    buildJsonArray {
                        for (finding in result.findings) {
                            add(
                                buildJsonObject {
                                    put("entityType", finding.entityName)
                                    put(
                                        "violations",
                                        buildJsonArray {
                                            for (v in finding.violations) {
                                                add(
                                                    buildJsonObject {
                                                        put("code", v.code)
                                                        put("ruleLabel", v.ruleLabel)
                                                        put("expressionText", v.expressionText)
                                                        put("message", v.message)
                                                    },
                                                )
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
                put("assumptions", assumptionsJson(result))
            }.toString(),
        )
    } else {
        outLine(result.failureText())
    }
    exit(1)
}

internal fun printModelValidationUnavailable(
    jsonOutput: Boolean,
    outcome: ModelValidationOutcome.Unavailable,
    command: String,
    exit: (Int) -> Nothing,
): Nothing {
    if (jsonOutput) {
        outLine(
            buildJsonObject {
                put("status", "error")
                put("errorKind", "model_validation_unavailable")
                put("code", KStepScriptOutcomeCodes.MODEL_VALIDATION_UNAVAILABLE)
                put("reason", outcome.kind.name)
                put("message", outcome.message)
                put("command", command)
            }.toString(),
        )
    } else {
        outLine(outcome.failureText())
    }
    exit(1)
}

private fun assumptionsJson(result: ModelValidationResult): JsonElement =
    buildJsonArray {
        for ((assumption, count) in result.assumptions.groupingBy { it }.eachCount()) {
            add(
                buildJsonObject {
                    put("count", count)
                    put("entityType", assumption.entityName)
                    put("rule", assumption.ruleLabel?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("role", assumption.roleText)
                    put("reason", assumption.reason)
                },
            )
        }
    }

/** Success-path JSON object for the `"validation"` key. */
internal fun validationSummaryJson(result: ModelValidationResult): JsonElement =
    buildJsonObject {
        put("performed", true)
        put("valid", true)
        put("instanceCount", result.instanceCount)
        put("indeterminateCount", result.indeterminateCount)
        put("suppressedFindingCount", result.suppressedFindingCount)
        put("assumptionCount", result.assumptions.size)
    }
