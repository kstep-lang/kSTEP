package dev.kstep.mcp.tools

import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.parameterToolError
import dev.kstep.mcp.runScriptFailedError
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private const val LIST_TOOL = "list_parameters"
private const val SET_TOOL = "set_parameters"

/** The share of the answer the `run_script` part of `set_parameters` may take. */
private const val MAX_RUN_PART_BYTES = 24 * 1024

/** Room for the frame of the result around structured content and text. */
private const val ENVELOPE_BYTES = 512

/** Room for the `truncation` object and its sentence in the text. */
private const val TRUNCATION_RESERVE_BYTES = 1024

private const val MAX_TEXT_PARAMETERS = 20
private const val MAX_TEXT_MASSES = 20
private const val MAX_TEXT_ID_CHARS = 64
private const val MAX_TEXT_MATERIAL_CHARS = 40
private const val MAX_RUN_SKETCHES = 64
private const val MAX_RUN_TEXT_CHARS = 2000
private val PARAMETER_ERROR_CODE = Regex("KSTEP-P-[0-9]{3}")
private val PARAMETER_ERROR_NUMBERS = (1..7) + (10..24)

private const val COMMON_DESCRIPTION =
    "Experimental until 1.0. Runs the whole *.kstep.kts script from the working folder in a separate, " +
        "time-limited process (up to 120 s). The list holds only what the run reached. Nothing is written " +
        "and nothing is set permanently. Parts with a material report their mass in kg, computed from the " +
        "model in mm; material and mass are not written to STEP. Use only scripts you trust."

private const val STANDARD_DESCRIPTION =
    "A parameter bound to a value of a rule package (standard(...)) has `standard` with its provenance and `deviates`. "

private fun schema(withValues: Boolean) =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("script") {
                    put("type", "string")
                    put("description", "Script file (*.kstep.kts), relative to the server's working folder.")
                }
                if (withValues) {
                    putJsonObject("values") {
                        put("type", "object")
                        put("description", "Parameter key <partId>.<name> (as list_parameters reports it) to number.")
                        putJsonObject("additionalProperties") { put("type", "number") }
                    }
                }
            },
        required = if (withValues) listOf("script", "values") else listOf("script"),
    )

/**
 * Registers `list_parameters` and `set_parameters` (ADR-0193). Only called when the server was started with
 * `--allow-scripts`. [runner] is shared by both tools. The working folder is fixed here once, as a real path.
 */
fun registerParameterTools(
    server: Server,
    runner: ScriptRunner,
    workDir: Path = Path.of("").toRealPath(),
) = registerParameterTools(server, runner, workDir, ::createRunDirectory)

/** [newRunDir] is injectable so that "no private folder" can be tested. */
internal fun registerParameterTools(
    server: Server,
    runner: ScriptRunner,
    workDir: Path,
    newRunDir: () -> Path,
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = LIST_TOOL,
        description =
            "Executes the script as local code with your user rights. " +
                "Lists the parts of a script with their parameters (by param: key, value, default, range) and " +
                "feature protocol. " + STANDARD_DESCRIPTION + COMMON_DESCRIPTION,
        inputSchema = schema(withValues = false),
    ) { request ->
        mcpToolCall(LIST_TOOL) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val script = scriptArgument(root, args, setOf("script"))
            logger.info { "$LIST_TOOL started" }
            val response =
                execute(runner, newRunDir, script, emptyMap(), measure = false)
                    ?: return@mcpToolCall noRunDirectory(LIST_TOOL)
            failure(response, LIST_TOOL) ?: listResult(response.json!!)
        }
    }
    server.addTool(
        name = SET_TOOL,
        description =
            "Executes the script as local code with your user rights. " +
                "Runs a script with other values for its part parameters and reports the measured result and the " +
                "parameters used. " + STANDARD_DESCRIPTION + COMMON_DESCRIPTION,
        inputSchema = schema(withValues = true),
    ) { request ->
        mcpToolCall(SET_TOOL) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val script = scriptArgument(root, args, setOf("script", "values"))
            try {
                val values = parseParameterValues(args["values"])
                logger.info { "$SET_TOOL started: overrides=${values.size}" }
                val response =
                    execute(runner, newRunDir, script, values, measure = true)
                        ?: return@mcpToolCall noRunDirectory(SET_TOOL)
                failure(response, SET_TOOL) ?: setResult(response.json!!, values.keys)
            } catch (e: ParameterInputException) {
                parameterToolError(SET_TOOL, e.code, e.message.orEmpty(), e.parameter)
            }
        }
    }
}

private fun scriptArgument(
    root: Path,
    args: JsonObject,
    allowed: Set<String>,
): Path {
    val unknown = args.keys - allowed
    if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${plainText(unknown.first(), 40)}")
    val script = strictString(args["script"], "script") ?: throw ToolInputException("script is required")
    return resolveExistingFile(root, script, "script", listOf(".kstep.kts"), ignoreCase = false)
}

// `null`: no private folder for the run, nothing was started.
private suspend fun execute(
    runner: ScriptRunner,
    newRunDir: () -> Path,
    script: Path,
    values: Map<String, Double>,
    measure: Boolean,
): ScriptRunResponse? {
    val dir =
        try {
            newRunDir()
        } catch (_: IOException) {
            return null
        }
    try {
        return runner.run(
            ScriptRunRequest(
                script,
                validateModel = false,
                out = dir.resolve("out.step"),
                parameters = values,
                measure = measure,
                partReport = true,
            ),
        )
    } finally {
        deleteRecursively(dir)
    }
}

// A KSTEP-P code of the worker gets the structured parameter form; everything else is reported like run_script does.
private fun failure(
    response: ScriptRunResponse,
    toolName: String,
): CallToolResult? {
    val json = response.json
    if (!response.timedOut && json != null && text(json["status"]) == "error") {
        val code = text(json["code"])
        if (code != null &&
            PARAMETER_ERROR_CODE.matches(code) &&
            code.takeLast(3).toInt() in PARAMETER_ERROR_NUMBERS
        ) {
            return parameterToolError(toolName, code, text(json["message"]).orEmpty(), text(json["parameter"]))
        }
    }
    return failureResult(response, toolName)
}

private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun invalidResult(
    toolName: String,
    message: String,
) = runScriptFailedError("invalid_result", message, toolName = toolName)

private fun listResult(json: JsonObject): CallToolResult {
    val report =
        cleanPartReport(json["partReport"]) ?: return invalidResult(LIST_TOOL, "the worker sent no part report")
    val parameters = report.parts.flatMap { it.parameters }
    val head =
        if (parameters.isEmpty()) {
            "${report.parts.size + report.partsOmitted} part(s), no parameters declared."
        } else {
            "${report.parts.size + report.partsOmitted} part(s), ${parameters.size} parameter(s):" +
                parameterLines(parameters)
        }
    return boundedResult(baseFields(report), emptyList(), null, report, head + massLines(report.parts), emptyList())
}

private fun setResult(
    json: JsonObject,
    requested: Set<String>,
): CallToolResult {
    val report = cleanPartReport(json["partReport"]) ?: return invalidResult(SET_TOOL, "the worker sent no part report")
    val parameters = report.parts.flatMap { it.parameters }
    val overridden = parameters.filter { it.overridden }.associateBy { it.key }
    // never report success for a value the worker did not confirm
    val changed =
        requested.sorted().map { key ->
            val parameter = overridden[key] ?: return invalidResult(SET_TOOL, "the worker did not confirm every value")
            buildJsonObject {
                put("key", key)
                put("value", parameter.json.getValue("value"))
                put("default", parameter.json.getValue("default"))
                parameter.standard?.let {
                    put("deviatesFromStandard", parameter.json.getValue("deviates"))
                }
            }
        }
    val run = successResult(json, validate = false, keptOut = null, pmi = null, maxBytes = MAX_RUN_PART_BYTES)
    val runFields = run.structuredContent!!
    val shortened = shortenedParts(json, runFields)
    val base = baseFields(report) + runFields.filterKeys { it != "status" && it != "truncated" }
    val head =
        plainText((run.content.single() as TextContent).text.orEmpty(), MAX_RUN_TEXT_CHARS) +
            "\n${changed.size} value(s) applied. Parameters:" + parameterLines(parameters) +
            massLines(report.parts)
    return boundedResult(base, changed, "changed", report, head, shortened)
}

/** What the `run_script` part of the answer had to cut: `sketches`, `measurements`, both or nothing. */
private fun shortenedParts(
    json: JsonObject,
    runFields: JsonObject,
): List<String> {
    val sketches = (json["sketches"] as? JsonArray)?.size ?: 0
    val measurements = runFields["measurements"] as? JsonObject
    val shapesCut = (measurements?.get("shapesTruncated") as? JsonPrimitive)?.content == "true"
    return buildList {
        if ("truncated" in runFields || sketches > MAX_RUN_SKETCHES) add("sketches")
        if ("measurementsTruncated" in runFields || shapesCut) add("measurements")
    }
}

private fun baseFields(report: CleanPartReport): Map<String, JsonElement> =
    linkedMapOf(
        "status" to JsonPrimitive("ok"),
        "experimental" to JsonPrimitive(true),
        "partCount" to JsonPrimitive(report.parts.size + report.partsOmitted),
        "parameterCount" to JsonPrimitive(report.parts.sumOf { it.parameters.size }),
        "featureCount" to JsonPrimitive(report.parts.sumOf { it.features.size } + report.featuresOmitted),
    )

private fun parameterLines(parameters: List<CleanParameter>): String =
    parameters.take(MAX_TEXT_PARAMETERS).joinToString("") { p ->
        val min = p.json.getValue("min").toString()
        val max = p.json.getValue("max").toString()
        val range = if (min == "null" || max == "null") "" else " (range $min..$max)"
        "\n- ${plainText(
            p.key,
            MAX_PARAMETER_KEY_CHARS,
        )} = ${p.json.getValue("value")}$range${standardSuffix(p.standard)}"
    } + if (parameters.size > MAX_TEXT_PARAMETERS) "\n... and ${parameters.size - MAX_TEXT_PARAMETERS} more" else ""

/** One line per part with a material, at most [MAX_TEXT_MASSES] (ADR-0194). Printable ASCII only. */
private fun massLines(parts: List<CleanPart>): String {
    val withMaterial = parts.filter { it.material != null }
    val lines =
        withMaterial.take(MAX_TEXT_MASSES).joinToString("") { part ->
            val material = part.material!!
            val name = (material.getValue("name") as JsonPrimitive).content
            val mass = part.massKg?.let { "mass $it kg" } ?: "mass not specified (${part.massUnavailable})"
            "\n- ${plainText(part.id, MAX_TEXT_ID_CHARS)}: material ${plainText(name, MAX_TEXT_MATERIAL_CHARS)} " +
                "(${material.getValue("densityKgPerM3")} kg/m3), $mass"
        }
    val more = withMaterial.size - MAX_TEXT_MASSES
    return lines + if (more > 0) "\n... and $more more with a material" else ""
}

private fun utf8(text: String): Int = text.toByteArray(Charsets.UTF_8).size

/** Bytes of an array element: its JSON and the comma. */
private fun cost(element: JsonElement): Int = utf8(element.toString()) + 1

private class Filled(
    var left: Int,
) {
    var full = false

    fun take(bytes: Int): Boolean {
        if (full || bytes > left) {
            full = true
            return false
        }
        left -= bytes
        return true
    }
}

private class PartSlot(
    val part: CleanPart,
) {
    var listed = false
    val parameters = ArrayList<JsonElement>()
    val features = ArrayList<JsonElement>()

    fun shell(
        parameters: List<JsonElement>,
        features: List<JsonElement>,
    ): JsonObject =
        buildJsonObject {
            put("id", part.id)
            put("name", part.name)
            put("material", part.material ?: JsonNull)
            put("massKg", part.massKg?.let { JsonPrimitive(it) } ?: JsonNull)
            put("massUnavailable", part.massUnavailable?.let { JsonPrimitive(it) } ?: JsonNull)
            put("parameters", JsonArray(parameters))
            put("features", JsonArray(features))
        }

    fun list(budget: Filled): Boolean {
        if (!listed) listed = budget.take(cost(shell(emptyList(), emptyList())))
        return listed
    }
}

/**
 * The answer, at most [MAX_RESPONSE_BYTES] for the structured content plus the JSON-encoded text. When everything does
 * not fit, it is filled element by element in this order: [changed] (under [changedKey]), parameters, features; what was
 * left out is counted and named. [shortened] names what the `run_script` part had already cut.
 */
private fun boundedResult(
    base: Map<String, JsonElement>,
    changed: List<JsonObject>,
    changedKey: String?,
    report: CleanPartReport,
    head: String,
    shortened: List<String>,
): CallToolResult {
    val limit = MAX_RESPONSE_BYTES - ENVELOPE_BYTES

    fun build(
        changedShown: List<JsonElement>,
        parts: List<JsonElement>,
        omittedChanged: Int,
        omittedParts: Int,
        omittedParameters: Int,
        omittedFeatures: Int,
    ): Pair<JsonObject, String> {
        val omitted = omittedChanged + omittedParts + omittedParameters + omittedFeatures
        val truncated = omitted > 0 || shortened.isNotEmpty()
        val leftOut =
            if (omitted > 0) {
                ": $omittedChanged changed value(s), $omittedParts part(s), " +
                    "$omittedParameters parameter(s) and $omittedFeatures feature(s) left out"
            } else {
                ""
            }
        val cut = if (shortened.isNotEmpty()) " (${shortened.joinToString(" and ")} were cut)" else ""
        val message = "The answer was shortened$leftOut$cut."
        val fields = LinkedHashMap<String, JsonElement>(base)
        if (changedKey != null) fields[changedKey] = JsonArray(changedShown)
        fields["parts"] = JsonArray(parts)
        fields["truncated"] = JsonPrimitive(truncated)
        if (truncated) {
            fields["truncation"] =
                buildJsonObject {
                    put("message", message)
                    put("changedOmitted", omittedChanged)
                    put("partsOmitted", omittedParts)
                    put("parametersOmitted", omittedParameters)
                    put("featuresOmitted", omittedFeatures)
                }
        }
        return JsonObject(fields) to (if (truncated) "$head\n$message" else head)
    }

    fun size(answer: Pair<JsonObject, String>): Int =
        utf8(answer.first.toString()) + utf8(JsonPrimitive(answer.second).toString())

    val slots = report.parts.map { PartSlot(it) }
    var answer =
        build(
            changed,
            slots.map { slot -> slot.shell(slot.part.parameters.map { it.json }, slot.part.features) },
            0,
            report.partsOmitted,
            0,
            report.featuresOmitted,
        )
    if (size(answer) > limit) {
        val empty = build(emptyList(), emptyList(), 0, 0, 0, 0)
        val budget = Filled(limit - size(empty) - TRUNCATION_RESERVE_BYTES)
        val changedShown = changed.takeWhile { budget.take(cost(it)) }
        // parameters, then the features (with the parts not listed yet). One budget for all passes: after the first
        // element that does not fit, nothing of a lower priority is added either.
        for (slot in slots) {
            for (parameter in slot.part.parameters) {
                if (!slot.list(budget) || !budget.take(cost(parameter.json))) break
                slot.parameters += parameter.json
            }
        }
        for (slot in slots) {
            if (!slot.list(budget)) continue
            for (feature in slot.part.features) {
                if (!budget.take(cost(feature))) break
                slot.features += feature
            }
        }
        val listed = slots.filter { it.listed }
        answer =
            build(
                changedShown,
                listed.map { it.shell(it.parameters, it.features) },
                changed.size - changedShown.size,
                report.partsOmitted + slots.size - listed.size,
                slots.sumOf { it.part.parameters.size - it.parameters.size },
                report.featuresOmitted + slots.sumOf { it.part.features.size - it.features.size },
            )
    }
    return CallToolResult(content = listOf(TextContent(text = answer.second)), structuredContent = answer.first)
}
