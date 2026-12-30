package dev.kstep.mcp

import dev.kstep.core.DslViolation
import dev.kstep.mcp.tools.HostPaths
import dev.kstep.mcp.tools.MAX_PARAMETER_KEY_CHARS
import dev.kstep.mcp.tools.plainText
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Path

const val MAX_STRING_FIELD_LENGTH = 4096
const val MAX_LIST_ITEMS = 64

private val logger = KotlinLogging.logger {}

/** Thrown for a decoded-but-still-invalid tool argument (oversized field/list) — routed into the same
 * malformed-input [CallToolResult] shape as a [SerializationException] by [mcpToolCall], since both are
 * "the caller's JSON didn't satisfy the tool's real contract", not a validation-rule or reference problem.
 */
class ToolInputException(
    message: String,
) : RuntimeException(message)

fun requireBoundedString(
    field: String,
    value: String,
) {
    if (value.length > MAX_STRING_FIELD_LENGTH) {
        throw ToolInputException(
            "field '$field' exceeds the maximum allowed length of $MAX_STRING_FIELD_LENGTH characters",
        )
    }
}

fun requireBoundedList(
    field: String,
    items: List<*>,
) {
    if (items.size > MAX_LIST_ITEMS) {
        throw ToolInputException("field '$field' exceeds the maximum allowed item count of $MAX_LIST_ITEMS")
    }
}

// Matches a JVM stack-frame-looking fragment ("at dev.kstep...(File.kt:42)" or a bare "File.kt:42")
// so a future kotlinx-serialization version change to its exception message text can't leak internal
// paths/line numbers to the untrusted MCP caller — defense-in-depth on top of never forwarding raw
// exception messages for anything but the two hand-authored cases (SerializationException, the
// Part21*Exception family) that are already known-safe by construction.
private val STACK_FRAME_PATTERN = Regex("""\bat [\w.$]+\([^)]*:\d+\)|\b[\w.$]+\.kt:\d+\b""")

// kotlinx.serialization's MissingFieldException/UnknownKeyException message text embeds the
// fully-qualified internal DTO class name verbatim (e.g. "type with serial name
// 'dev.kstep.mcp.dto.BuildProductArgs'") — an internal package/class-naming detail, not
// something the caller's own tool-input contract exposes anywhere else. Collapsed to just the
// simple class name so the error stays actionable without leaking internal package structure.
private val QUALIFIED_INTERNAL_CLASS_NAME_PATTERN = Regex("""\bdev\.kstep(?:\.\w+)*\.(\w+)\b""")

private fun sanitizeMessage(message: String?): String {
    val withoutStackFrames = STACK_FRAME_PATTERN.replace(message ?: "unknown error", "[omitted]")
    return QUALIFIED_INTERNAL_CLASS_NAME_PATTERN.replace(withoutStackFrames) { it.groupValues[1] }
}

data class UnknownReference(
    val field: String,
    val id: String,
    val expectedEntityType: String?,
)

/**
 * Runs [block], routing every exception the tool-specific logic doesn't itself catch into one of
 * this file's structured [CallToolResult] error shapes instead of letting it reach the SDK's own
 * `Server.handleCallTool` catch — which interpolates a raw `e.message` into the response. Handling
 * it here first is what keeps that raw message from ever reaching the untrusted caller.
 */
suspend fun mcpToolCall(
    toolName: String,
    block: suspend () -> CallToolResult,
): CallToolResult {
    val result =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SerializationException) {
            malformedInputError(toolName, e.message ?: "invalid arguments")
        } catch (e: ToolInputException) {
            malformedInputError(toolName, e.message ?: "invalid arguments")
        } catch (e: Exception) {
            internalError(e::class.simpleName)
        }
    logToolOutcome(toolName, result)
    return result
}

// Reuses the errorKind this file's own *Error() builders already put into structuredContent,
// rather than a second parallel taxonomy. internal_error (an unexpected, unhandled exception) is
// ERROR -- an operator-actionable anomaly; every other structured error is WARN -- caller-driven
// and expected, but worth seeing; a clean result is DEBUG. Never reads e.message directly: only
// the already-sanitized fields (toolName, errorKind) that the CallToolResult itself carries, so
// nothing reaches the log that the response wasn't already safe to send to the caller.
private fun logToolOutcome(
    toolName: String,
    result: CallToolResult,
) {
    if (result.isError != true) {
        logger.debug { "tool call succeeded: tool=$toolName" }
        return
    }
    val errorKind =
        result.structuredContent
            ?.get("errorKind")
            ?.jsonPrimitive
            ?.content
    if (errorKind == "internal_error") {
        logger.error { "tool call failed: tool=$toolName errorKind=$errorKind" }
    } else {
        logger.warn { "tool call failed: tool=$toolName errorKind=$errorKind" }
    }
}

fun malformedInputError(
    toolName: String,
    message: String,
): CallToolResult {
    val sanitized = sanitizeMessage(message)
    return CallToolResult(
        content = listOf(TextContent(text = "Malformed input for tool '$toolName': $sanitized")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "malformed_input")
                put("message", sanitized)
            },
    )
}

fun unknownReferenceError(references: List<UnknownReference>): CallToolResult {
    val summary =
        references.joinToString("; ") { ref ->
            "field '${ref.field}': unknown ${ref.expectedEntityType ?: "entity"} id '${ref.id}'"
        }
    return CallToolResult(
        content = listOf(TextContent(text = "Unknown or wrong-type reference(s): $summary")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "unknown_reference")
                put(
                    "references",
                    buildJsonArray {
                        for (ref in references) {
                            add(
                                buildJsonObject {
                                    put("field", ref.field)
                                    put("id", ref.id)
                                    put("expectedEntityType", ref.expectedEntityType)
                                },
                            )
                        }
                    },
                )
            },
    )
}

fun validationFailedError(violations: List<DslViolation>): CallToolResult {
    val summary = violations.joinToString("; ") { it.message }
    return CallToolResult(
        content = listOf(TextContent(text = summary)),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "validation_failed")
                put(
                    "violations",
                    buildJsonArray {
                        for (violation in violations) {
                            add(
                                buildJsonObject {
                                    put("code", violation.code)
                                    put("entityName", violation.entityName)
                                    put("ruleLabel", violation.ruleLabel)
                                    put("expressionText", violation.expressionText)
                                    put("message", violation.message)
                                },
                            )
                        }
                    },
                )
            },
    )
}

fun storeCapacityExceededError(
    currentSize: Int,
    maxEntities: Int,
): CallToolResult =
    CallToolResult(
        content =
            listOf(
                TextContent(
                    text = "Entity store capacity exceeded ($currentSize/$maxEntities entities already stored)",
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "store_capacity_exceeded")
                put("currentSize", currentSize)
                put("maxEntities", maxEntities)
            },
    )

fun storeCharacterBudgetExceededError(
    projectedTotalCharacters: Long,
    maxTotalCharacters: Long,
): CallToolResult =
    CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "Entity store character budget exceeded (this call would bring the store's total " +
                            "stored string content to $projectedTotalCharacters/$maxTotalCharacters characters)",
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "store_character_budget_exceeded")
                put("projectedTotalCharacters", projectedTotalCharacters)
                put("maxTotalCharacters", maxTotalCharacters)
            },
    )

fun typeMismatchError(
    id: String,
    existingEntityType: String,
    newEntityType: String,
): CallToolResult =
    CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "id '$id' is already in use by a '$existingEntityType' entity; cannot store a " +
                            "'$newEntityType' under the same id",
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "id_type_mismatch")
                put("id", id)
                put("existingEntityType", existingEntityType)
                put("newEntityType", newEntityType)
            },
    )

data class UniqueConstraintFieldValue(
    val field: String,
    val value: String,
)

/** A `UNIQUE` rule violated by a newly-built entity against one already in the [EntityStore] —
 * the fields named in [fieldValues] duplicate a combination another entity ([conflictingId])
 * already holds.
 */
fun uniqueConstraintViolatedError(
    entityType: String,
    ruleLabel: String,
    conflictingId: String,
    fieldValues: List<UniqueConstraintFieldValue>,
): CallToolResult {
    val summary = fieldValues.joinToString(", ") { "${it.field}='${it.value}'" }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "UNIQUE constraint '$ruleLabel' on '$entityType' violated: ($summary) already used by " +
                            "id '$conflictingId'",
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "unique_constraint_violated")
                put("entityType", entityType)
                put("ruleLabel", ruleLabel)
                put("conflictingId", conflictingId)
                put(
                    "fields",
                    buildJsonArray {
                        for (fieldValue in fieldValues) {
                            add(
                                buildJsonObject {
                                    put("field", fieldValue.field)
                                    put("value", fieldValue.value)
                                },
                            )
                        }
                    },
                )
            },
    )
}

private const val UNIQUE_ERROR_KIND = "unique_constraint_violated"
private const val ACYCLIC_ERROR_KIND = "acyclic_relationship_violated"

/**
 * Every population rule a candidate entity violates against the store, in rule order (ADR-0023). The
 * top-level `errorKind` is that of the first violation (`unique_constraint_violated` or
 * `acyclic_relationship_violated`), with the first violation's fields (`ruleLabel`, `conflictingId`,
 * `fields` / `path`) at the top level for callers that only read one; `violations` lists all of them.
 */
fun ruleViolationsError(
    entityType: String,
    violations: List<RuleViolation>,
): CallToolResult {
    require(violations.isNotEmpty()) { "ruleViolationsError needs at least one violation" }

    fun describe(violation: RuleViolation): String =
        when (violation) {
            is RuleViolation.Unique ->
                "UNIQUE constraint '${violation.ruleLabel}' on '$entityType' violated: (" +
                    violation.fieldValues.joinToString(", ") { "${it.field}='${it.value}'" } +
                    ") already used by id '${violation.conflictingId}'"
            is RuleViolation.Cyclic ->
                "WHERE rule '${violation.ruleLabel}' on '$entityType' violated: the usage would close a cycle " +
                    "in the assembly structure (${violation.path.joinToString(" -> ") { "'$it'" }})"
        }

    fun detail(violation: RuleViolation) =
        buildJsonObject {
            put("ruleLabel", violation.ruleLabel)
            when (violation) {
                is RuleViolation.Unique -> {
                    put("kind", "unique")
                    put("conflictingId", violation.conflictingId)
                    put(
                        "fields",
                        buildJsonArray {
                            for (fieldValue in violation.fieldValues) {
                                add(
                                    buildJsonObject {
                                        put("field", fieldValue.field)
                                        put("value", fieldValue.value)
                                    },
                                )
                            }
                        },
                    )
                }
                is RuleViolation.Cyclic -> {
                    put("kind", "acyclic")
                    put("path", buildJsonArray { violation.path.forEach { add(it) } })
                }
            }
        }
    val first = violations.first()
    return CallToolResult(
        content = listOf(TextContent(text = violations.joinToString("\n") { describe(it) })),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", if (first is RuleViolation.Unique) UNIQUE_ERROR_KIND else ACYCLIC_ERROR_KIND)
                put("entityType", entityType)
                for ((key, value) in detail(first)) {
                    if (key != "kind") put(key, value)
                }
                put("violations", buildJsonArray { violations.forEach { add(detail(it)) } })
            },
    )
}

/** A bound (acyclic-check depth or visited nodes) was exceeded: the verdict is unknown and nothing was written. */
fun limitExceededError(message: String?): CallToolResult {
    val sanitized = sanitizeMessage(message)
    return CallToolResult(
        content = listOf(TextContent(text = "Limit exceeded: $sanitized")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "limit_exceeded")
                put("message", sanitized)
            },
    )
}

fun exportFailedError(message: String?): CallToolResult {
    val sanitized = sanitizeMessage(message)
    return CallToolResult(
        content = listOf(TextContent(text = "Part-21 export failed: $sanitized")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "export_failed")
                put("message", sanitized)
            },
    )
}

fun modelValidationFailedError(message: String?): CallToolResult {
    val sanitized = sanitizeMessage(message)
    return CallToolResult(
        content = listOf(TextContent(text = "Model validation could not be completed: $sanitized")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "model_validation_failed")
                put("message", sanitized)
            },
    )
}

/**
 * `export_part21` with `validate_model=true` found population-level violations in the export roots. The
 * Part-21 text is deliberately absent (fail closed). Shares errorKind `model_validation_failed` with
 * [modelValidationFailedError]; the structured `valid=false` and `findings` tell the two apart.
 */
fun exportBlockedByValidationError(
    rawFindingLines: List<String>,
    instanceCount: Int,
): CallToolResult {
    val findingLines = rawFindingLines.map { sanitizeMessage(it) }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "Export refused: ${findingLines.size} population-level violation(s) in the exported " +
                            "model (validate_model=true); no Part 21 text produced:\n" +
                            findingLines.joinToString("\n") { "- $it" },
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "model_validation_failed")
                put("valid", false)
                put("instanceCount", instanceCount)
                put("violationCount", findingLines.size)
                putJsonArray("violations") { findingLines.forEach { add(JsonPrimitive(it)) } }
            },
    )
}

private const val RUN_ERROR_TEXT_MAX = 500
private const val RUN_ERROR_LINES_MAX = 20

private fun runErrorText(text: String): String =
    sanitizeMessage(text.map { if (it.isISOControl()) ' ' else it }.joinToString("")).take(RUN_ERROR_TEXT_MAX)

/**
 * A `run_script` failure (ADR-0133). [errorKind] is one of `sketch_failed`, `sketch_solver_unavailable`,
 * `model_validation_failed`, `model_validation_unavailable`, `script_failed`, `timeout`. [detail] is the small,
 * already selected part of the worker's error document (the `sketch` block, a few finding lines); every string in it is
 * cut and cleaned here, so a script can never push a large or odd text to the caller.
 */
fun runScriptFailedError(
    errorKind: String,
    message: String,
    sketch: kotlinx.serialization.json.JsonObject? = null,
    lines: List<String> = emptyList(),
    expectations: kotlinx.serialization.json.JsonArray? = null,
    toolName: String = "run_script",
): CallToolResult {
    val cleanMessage = runErrorText(message)
    val cleanLines = lines.take(RUN_ERROR_LINES_MAX).map { runErrorText(it) }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "$toolName failed ($errorKind): $cleanMessage" +
                            cleanLines.joinToString("") { "\n- $it" },
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
                if (sketch != null) put("sketch", sketch)
                if (expectations != null) put("expectations", expectations)
                if (cleanLines.isNotEmpty()) putJsonArray("details") { cleanLines.forEach { add(JsonPrimitive(it)) } }
            },
    )
}

/**
 * A `KSTEP-P-nnn` failure of `list_parameters` or `set_parameters` (ADR-0193): [code] `001` to `007` is a
 * `parameter_error`, `010` to `024` a `part_error`. Message and [parameter] are cut and reduced to printable ASCII;
 * `parameter` is an explicit JSON `null` when no single parameter is affected.
 */
fun parameterToolError(
    toolName: String,
    code: String,
    message: String,
    parameter: String?,
): CallToolResult {
    val kind = if ((code.takeLast(3).toIntOrNull() ?: 0) < FIRST_PART_CODE) "parameter_error" else "part_error"
    val cleanMessage = plainText(runErrorText(message), RUN_ERROR_TEXT_MAX)
    val cleanParameter = parameter?.let { plainText(it, MAX_PARAMETER_KEY_CHARS) }
    return CallToolResult(
        content = listOf(TextContent(text = "$toolName failed ($kind $code): $cleanMessage")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", kind)
                put("code", code)
                put("message", cleanMessage)
                put("parameter", cleanParameter)
            },
    )
}

private const val FIRST_PART_CODE = 10

/**
 * A `read_pmi` failure (ADR-0164 wave 6h). [errorKind] is one of the import error kinds of the worker (`not_step`,
 * `external_reference`, `file_not_found`, `read_failed`, `archive_rejected`, ...); the message is cut and cleaned like a `run_script` one.
 */
fun readPmiFailedError(
    errorKind: String,
    message: String,
): CallToolResult {
    val cleanMessage = runErrorText(message)
    return CallToolResult(
        content = listOf(TextContent(text = "read_pmi failed ($errorKind): $cleanMessage")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
            },
    )
}

/**
 * A `drawing` failure (ADR-0168). [errorKind] is one of `native_unavailable`, `timeout`, `drawing_no_shape`,
 * `drawing_empty`, `drawing_failed`, `invalid_request`, `script_error`, `import_error`, `too_large_inline`, `io_error`
 * or `invalid_result`. The message and the few detail [lines] are cut and cleaned like a `run_script` failure.
 */
fun drawingFailedError(
    errorKind: String,
    message: String,
    lines: List<String> = emptyList(),
): CallToolResult {
    val cleanMessage = runErrorText(message)
    val cleanLines = lines.take(RUN_ERROR_LINES_MAX).map { runErrorText(it) }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text = "drawing failed ($errorKind): $cleanMessage" + cleanLines.joinToString("") { "\n- $it" },
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
                if (cleanLines.isNotEmpty()) putJsonArray("details") { cleanLines.forEach { add(JsonPrimitive(it)) } }
            },
    )
}

/**
 * A `measure` failure (ADR-0188). [errorKind] is one of `geometry_unavailable`, `not_step`, `read_failed`,
 * `external_reference`, `invalid_path`, `file_not_found`, `symlink_rejected`, `not_a_regular_file`, `empty_file`,
 * `no_content`, `unit_unresolved`, `io_error`, `archive_rejected` or `invalid_result`; the message is cut and cleaned like a `run_script` one.
 */
fun measureFailedError(
    errorKind: String,
    message: String,
): CallToolResult {
    val cleanMessage = runErrorText(message)
    return CallToolResult(
        content = listOf(TextContent(text = "measure failed ($errorKind): $cleanMessage")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
            },
    )
}

/** A `read_configuration` failure (ADR-0240). The message never holds a value of the file. */
fun configurationReadFailedError(
    errorKind: String,
    message: String,
): CallToolResult {
    val cleanMessage = runErrorText(message)
    return CallToolResult(
        content = listOf(TextContent(text = "read_configuration failed ($errorKind): $cleanMessage")),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
            },
    )
}

/**
 * A `render` failure (ADR-0188). [errorKind] is one of `geometry_unavailable`, `script_failed`, `expectation_failed`,
 * `timeout`, `too_large`, `too_large_inline`, `io_error` or `invalid_result`. The message and the few detail [lines] are cut
 * and cleaned like a `run_script` failure; [expectations] (already rebuilt by the tool) only goes with `expectation_failed`.
 */
fun renderFailedError(
    errorKind: String,
    message: String,
    lines: List<String> = emptyList(),
    expectations: kotlinx.serialization.json.JsonArray? = null,
): CallToolResult {
    val cleanMessage = runErrorText(message)
    val cleanLines = lines.take(RUN_ERROR_LINES_MAX).map { runErrorText(it) }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text = "render failed ($errorKind): $cleanMessage" + cleanLines.joinToString("") { "\n- $it" },
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
                if (expectations != null) put("expectations", expectations)
                if (cleanLines.isNotEmpty()) putJsonArray("details") { cleanLines.forEach { add(JsonPrimitive(it)) } }
            },
    )
}

private val KSTEP_CODE = Regex("""KSTEP-[A-Z]-\d{3}""")

/**
 * A `verify` run without a verdict (ADR-0199). Every text is first cleared of paths of this computer ([roots] plus any
 * absolute path) and only then cut, so that a cut can never leave a part of a path behind. [code] only goes out when it
 * has the form of a kSTEP code.
 */
fun verifyFailedError(
    errorKind: String,
    message: String,
    code: String? = null,
    details: List<String> = emptyList(),
    roots: List<Path> = emptyList(),
): CallToolResult = scriptRunFailedError("verify", errorKind, message, code, details, roots)

/** A `bill_of_materials` run without a list (ADR-0212), cleaned like [verifyFailedError]. */
fun billOfMaterialsFailedError(
    errorKind: String,
    message: String,
    code: String? = null,
    details: List<String> = emptyList(),
    roots: List<Path> = emptyList(),
): CallToolResult = scriptRunFailedError("bill_of_materials", errorKind, message, code, details, roots)

/** An `interference` run without a report (ADR-0216), cleaned like [verifyFailedError]: no verdict at all. */
fun interferenceFailedError(
    errorKind: String,
    message: String,
    code: String? = null,
    details: List<String> = emptyList(),
    roots: List<Path> = emptyList(),
): CallToolResult = scriptRunFailedError("interference", errorKind, message, code, details, roots)

/** A `motion` or `list_joints` run without a result (ADR-0226), cleaned like [verifyFailedError]: no verdict at all. */
fun motionFailedError(
    errorKind: String,
    message: String,
    code: String? = null,
    details: List<String> = emptyList(),
    roots: List<Path> = emptyList(),
    toolName: String = "motion",
): CallToolResult = scriptRunFailedError(toolName, errorKind, message, code, details, roots)

/** A `motion_video` failure (ADR-0231): the same small, cleaned error as of the other script tools. */
fun motionVideoFailedError(
    errorKind: String,
    message: String,
    code: String? = null,
    details: List<String> = emptyList(),
    roots: List<Path> = emptyList(),
): CallToolResult = scriptRunFailedError("motion_video", errorKind, message, code, details, roots)

private fun scriptRunFailedError(
    toolName: String,
    errorKind: String,
    message: String,
    code: String?,
    details: List<String>,
    roots: List<Path>,
): CallToolResult {
    fun clean(text: String) = runErrorText(HostPaths.redact(text, roots))
    val cleanMessage = clean(message)
    val cleanCode = code?.takeIf { KSTEP_CODE.matches(it) }
    val cleanLines = details.take(RUN_ERROR_LINES_MAX).map { clean(it) }
    return CallToolResult(
        content =
            listOf(
                TextContent(
                    text = "$toolName failed ($errorKind): $cleanMessage" + cleanLines.joinToString("") { "\n- $it" },
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", errorKind)
                put("message", cleanMessage)
                if (cleanCode != null) put("code", cleanCode)
                if (cleanLines.isNotEmpty()) putJsonArray("details") { cleanLines.forEach { add(JsonPrimitive(it)) } }
            },
    )
}

fun internalError(exceptionClassName: String?): CallToolResult =
    CallToolResult(
        content =
            listOf(
                TextContent(
                    text =
                        "Internal error while executing tool" + (exceptionClassName?.let { " ($it)" } ?: ""),
                ),
            ),
        isError = true,
        structuredContent =
            buildJsonObject {
                put("errorKind", "internal_error")
                put("message", exceptionClassName ?: "unknown")
            },
    )

/** Stores [entry] under [id], mapping an [EntityStore.PutOutcome.CapacityExceeded] or
 * [EntityStore.PutOutcome.CharacterBudgetExceeded] to its structured error shape and otherwise handing the
 * newly-stored entity to [onStored] to build the tool's success result.
 */
fun storeOrCapacityError(
    store: EntityStore,
    id: String,
    entry: EntityStoreEntry,
    onStored: () -> CallToolResult,
): CallToolResult = store.put(id, entry).toCallToolResult(onConflict = null, onStored = onStored)

/**
 * Same as [storeOrCapacityError], but atomically runs [findConflict] (a UNIQUE-rule / acyclic-rule scan
 * over the store) inside [EntityStore.putIfNoConflict]'s own lock before writing, mapping a
 * [EntityStore.PutOutcome.Conflict] to [ruleViolationsError] for [entityType] instead of writing
 * [entry] — see [EntityStore.putIfNoConflict]'s KDoc for why the scan and the write must share one lock.
 */
fun storeIfNoConflictOrError(
    store: EntityStore,
    id: String,
    entry: EntityStoreEntry,
    entityType: String,
    findConflict: (Map<String, EntityStoreEntry>) -> List<RuleViolation>,
    onStored: () -> CallToolResult,
): CallToolResult =
    store.putIfNoConflict(id, entry, findConflict).toCallToolResult({ ruleViolationsError(entityType, it) }, onStored)

private fun EntityStore.PutOutcome.toCallToolResult(
    onConflict: ((violations: List<RuleViolation>) -> CallToolResult)?,
    onStored: () -> CallToolResult,
): CallToolResult =
    when (this) {
        is EntityStore.PutOutcome.CapacityExceeded ->
            storeCapacityExceededError(
                currentSize,
                maxEntities,
            )
        is EntityStore.PutOutcome.CharacterBudgetExceeded ->
            storeCharacterBudgetExceededError(
                projectedTotalCharacters,
                maxTotalCharacters,
            )
        is EntityStore.PutOutcome.TypeMismatch ->
            typeMismatchError(
                id,
                existingEntityType,
                newEntityType,
            )
        is EntityStore.PutOutcome.Conflict ->
            // Only storeIfNoConflictOrError's callers ever pass a findConflict able to
            // produce this outcome, so onConflict is non-null exactly when it's needed.
            onConflict!!(violations)
        EntityStore.PutOutcome.Ok -> onStored()
    }
