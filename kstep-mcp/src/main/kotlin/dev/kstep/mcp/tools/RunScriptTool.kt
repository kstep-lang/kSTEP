package dev.kstep.mcp.tools

import dev.kstep.core.io.PrivateFiles
import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.PmiReadRequest
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.ScriptRunRequest
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.mcpToolCall
import dev.kstep.mcp.runScriptFailedError
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private val logger = KotlinLogging.logger {}

private const val TOOL_NAME = "run_script"
internal const val MAX_RESPONSE_BYTES = 64 * 1024
private const val MAX_SKETCHES = 64
private const val MAX_FINDING_LINES = 20
private const val MAX_DIAGNOSTIC_LINES = 5
private const val PMI_KEY_OVERHEAD_BYTES = 16
private const val SCRIPT_SUFFIX = ".kstep.kts"

private fun inputSchema(withPmi: Boolean) =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Script file (*.kstep.kts), relative to the server's working folder.")
                }
                putJsonObject("validate_model") {
                    put("type", "boolean")
                    put("description", "Check the model before reporting success (default false).")
                }
                putJsonObject("out") {
                    put("type", "string")
                    put(
                        "description",
                        "Optional new .step/.stp/.stpZ/.dxf/.svg file inside the working folder; " +
                            "without it nothing is kept. .stpZ is ZIP-compressed STEP. " +
                            "DXF and SVG draw the registered sketches.",
                    )
                }
                if (withPmi) {
                    putJsonObject("include_pmi") {
                        put("type", "boolean")
                        put(
                            "description",
                            "STEP output only: also read the PMI of the written file back and report it as pmi " +
                                "(same form as read_pmi, default false). Requires --allow-pmi-read.",
                        )
                    }
                }
            },
        required = listOf("path"),
    )

/**
 * Registers `run_script` (ADR-0133). Only called when the server was started with `--allow-scripts`. The working
 * folder is fixed here once, as a real path; every argument is checked against it on each call.
 */
fun registerRunScriptTool(
    server: Server,
    runner: ScriptRunner,
    workDir: Path = Path.of("").toRealPath(),
    pmiReader: PmiReader? = null,
) = registerRunScriptTool(server, runner, workDir, pmiReader, ::createRunDirectory)

/** [newRunDir] is injectable so that "no private folder" can be tested. */
internal fun registerRunScriptTool(
    server: Server,
    runner: ScriptRunner,
    workDir: Path,
    pmiReader: PmiReader?,
    newRunDir: () -> Path,
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = TOOL_NAME,
        description =
            "Executes the script as local code with your user rights. " +
                "Runs a *.kstep.kts script from the working folder in a separate, time-limited process, exactly like " +
                "`kstep export`, and reports sketches (name, status fully_constrained/under_constrained, " +
                "degrees of freedom, curve count) and the result. Without out nothing is written (dry run); with " +
                "out a new .step/.stp file or compressed .stpZ file (or a .dxf/.svg drawing of the registered " +
                "sketches, which needs at " +
                "least one sketchShape(...)) is written inside the working folder and never replaces a file. " +
                "validate_model=true checks the model first; findings stop the run. Only the first failing sketch " +
                "is reported. STEP output reports volume, surface area, bounding box, centroid and validity of every " +
                "registered shape (needs OCCT; otherwise measurements.available=false with the reason); a failed " +
                "expectShape { } check ends the run as expectation_failed with the measured and the expected values." +
                (
                    if (pmiReader != null) {
                        " include_pmi=true reads the semantic PMI of the written STEP file back (also in a dry run); include_pmi requires --allow-pmi-read."
                    } else {
                        ""
                    }
                ) + " Use only scripts you trust.",
        inputSchema = inputSchema(pmiReader != null),
    ) { request ->
        mcpToolCall(TOOL_NAME) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val allowed =
                setOf("path", "validate_model", "out") + if (pmiReader != null) setOf("include_pmi") else emptySet()
            val unknown = args.keys - allowed
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${unknown.first().take(40)}")
            val validate = strictBoolean(args["validate_model"], "validate_model") ?: false
            val includePmi = strictBoolean(args["include_pmi"], "include_pmi") ?: false
            val script =
                resolveScript(
                    root,
                    strictString(args["path"], "path") ?: throw ToolInputException("path is required"),
                )
            val outArg = strictString(args["out"], "out")
            val keptOut = outArg?.let { resolveOut(root, it) }
            val format = keptOut?.let { formatOf(it) } ?: "step"
            if (validate && format != "step") throw ToolInputException("validate_model applies to STEP output only")
            if (includePmi && format != "step") throw ToolInputException("include_pmi applies to STEP output only")
            val dryRunDir =
                try {
                    if (keptOut == null) newRunDir() else null
                } catch (_: IOException) {
                    return@mcpToolCall noRunDirectory(TOOL_NAME)
                }
            try {
                val out = keptOut ?: dryRunDir!!.resolve("out.step")
                logger.info { "run_script started: validate=$validate keepOutput=${keptOut != null}" }
                val response = runner.run(ScriptRunRequest(script, validate, out, format))
                // The PMI is read before the dry-run folder is removed below.
                val pmi =
                    if (includePmi && pmiReader != null && isSuccess(response)) readPmiBlock(pmiReader, out) else null
                toResult(response, validate, keptOut, pmi)
            } finally {
                dryRunDir?.let { deleteRecursively(it) }
            }
        }
    }
}

internal fun createRunDirectory(): Path = PrivateFiles.createTempDirectory("kstep-mcp-run")

/** The answer when [createRunDirectory] failed; the cause is not passed on (it may carry a path). */
internal fun noRunDirectory(toolName: String): CallToolResult =
    runScriptFailedError("io_error", "cannot create a private temporary folder", toolName = toolName)

/**
 * The script file: inside [root], named `*.kstep.kts`, a regular file, and no link anywhere on its way (the real path
 * must equal the normalized one; [root] is already a real path). A check before the start, not a lock: the script is
 * local code anyway (ADR-0133).
 */
internal fun resolveScript(
    root: Path,
    arg: String,
): Path = resolveExistingFile(root, arg, "path", listOf(SCRIPT_SUFFIX), ignoreCase = false)

/** The worker format of an [out] file the tool accepted: `dxf`, `svg` or (`.step`/`.stp`/`.stpZ`) `step`. */
internal fun formatOf(out: Path): String {
    val name = out.fileName.toString().lowercase()
    return when {
        name.endsWith(".dxf") -> "dxf"
        name.endsWith(".svg") -> "svg"
        else -> "step"
    }
}

/** The output file: new `.step`/`.stp`/`.stpZ`/`.dxf`/`.svg` inside [root], in an existing folder, never existing. */
internal fun resolveOut(
    root: Path,
    arg: String,
): Path = resolveNewFile(root, arg, "out", StepContainer.STEP_SUFFIXES + listOf(".dxf", ".svg"))

/**
 * A new file for the tools that write one: ending in one of [suffixes] (any case), inside [root], directly in an existing
 * folder without links, and never an existing file (nothing is replaced).
 */
internal fun resolveNewFile(
    root: Path,
    arg: String,
    field: String,
    suffixes: List<String>,
): Path {
    checkText(arg, field)
    val lower = arg.lowercase()
    if (suffixes.none { lower.endsWith(it) }) {
        val list =
            if (suffixes.size ==
                1
            ) {
                suffixes.first()
            } else {
                suffixes.dropLast(1).joinToString(", ") + " or " + suffixes.last()
            }
        throw ToolInputException("$field must end with $list")
    }
    return newPath(root, arg, field)
}

/**
 * A new folder for a tool that writes one (ADR-0231): like [resolveNewFile] without a suffix; its name does not start
 * with a dot.
 */
internal fun resolveNewFolder(
    root: Path,
    arg: String,
    field: String,
): Path {
    checkText(arg, field)
    val candidate = newPath(root, arg, field)
    if (candidate.fileName.toString().startsWith(".")) {
        throw ToolInputException("$field must not be a folder whose name starts with a dot")
    }
    return candidate
}

// Inside [root], directly in an existing folder without links, and not existing.
private fun newPath(
    root: Path,
    arg: String,
    field: String,
): Path {
    val candidate = inside(root, arg, field)
    val parent = candidate.parent ?: throw ToolInputException("$field has no folder")
    if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) || parent.toRealPath() != parent) {
        throw ToolInputException("$field must be in an existing folder without links")
    }
    if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
        throw ToolInputException("$field already exists and is never replaced")
    }
    return candidate
}

private fun isSuccess(response: ScriptRunResponse): Boolean =
    !response.timedOut && response.json?.str("status") == "success"

/** The PMI of the file the run wrote; a failure to read it never fails the run itself. */
private suspend fun readPmiBlock(
    reader: PmiReader,
    out: Path,
): JsonObject =
    try {
        when (val outcome = interpretPmi(reader.read(PmiReadRequest(out)).json)) {
            is PmiOutcome.Ok -> outcome.pmi
            is PmiOutcome.Failed -> pmiNotReadBlock("the PMI could not be read")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        pmiNotReadBlock("the PMI could not be read")
    }

private fun toResult(
    response: ScriptRunResponse,
    validate: Boolean,
    keptOut: Path?,
    pmi: JsonObject?,
): CallToolResult = failureResult(response) ?: successResult(response.json!!, validate, keptOut, pmi)

/** The error answer of a run for [toolName], or `null` when the worker reported success. */
internal fun failureResult(
    response: ScriptRunResponse,
    toolName: String = TOOL_NAME,
): CallToolResult? {
    if (response.timedOut) {
        return runScriptFailedError(
            "timeout",
            "the script ran longer than the limit and was stopped",
            toolName = toolName,
        )
    }
    val json =
        response.json
            ?: return runScriptFailedError(
                "script_failed",
                "the worker produced no readable result" + (response.exitCode?.let { " (exit code $it)" } ?: ""),
                toolName = toolName,
            )
    return when (json.str("status")) {
        "success" -> null
        "error" -> errorResult(json, toolName)
        else -> runScriptFailedError("script_failed", "the worker result has no status", toolName = toolName)
    }
}

/** The success answer of a run; [maxBytes] bounds the structured content (ADR-0193 passes a smaller share). */
internal fun successResult(
    json: JsonObject,
    validate: Boolean,
    keptOut: Path?,
    pmi: JsonObject?,
    maxBytes: Int = MAX_RESPONSE_BYTES,
): CallToolResult {
    val sketchCount = json.int("sketchCount") ?: 0
    val curveCount = json.int("curveCount") ?: 0
    val shapeCount = json.int("shapeCount") ?: 0
    val sketches = (json["sketches"] as? JsonArray)?.take(MAX_SKETCHES)?.mapNotNull { sketchLine(it) } ?: emptyList()
    val expectationsChecked = (json["expectations"] as? JsonObject)?.int("checked")

    fun build(
        withSketches: Boolean,
        maxMeasured: Int = MAX_MEASURED_SHAPES_REPORTED,
    ): JsonObject =
        buildJsonObject {
            put("status", "ok")
            put("sketchCount", sketchCount)
            put("curveCount", curveCount)
            put("shapeCount", shapeCount)
            put("validated", validate && json["validation"] != null)
            put("written", keptOut?.toString())
            // ADR-0188: the measured values of the registered shapes (STEP output only)
            val measurements = cleanMeasurements(json["measurements"], maxMeasured)
            if (measurements != null) put("measurements", measurements)
            if (expectationsChecked != null && expectationsChecked > 0) put("expectationsChecked", expectationsChecked)
            if (withSketches) put("sketches", JsonArray(sketches)) else put("truncated", true)
        }

    fun tooBig(o: JsonObject) = o.toString().toByteArray(Charsets.UTF_8).size > maxBytes
    var structured = build(true)
    // bound the answer: the worker's JSON is hostile input. The measurements win over the sketches.
    if (tooBig(structured)) structured = build(false)
    var maxMeasured = MAX_MEASURED_SHAPES_REPORTED
    while (tooBig(structured) && maxMeasured > 0) {
        maxMeasured /= 2
        structured = build(false, maxMeasured)
    }
    if (structured["measurements"] is JsonObject &&
        structured["truncated"] != null &&
        maxMeasured < MAX_MEASURED_SHAPES_REPORTED
    ) {
        structured = JsonObject(structured + ("measurementsTruncated" to JsonPrimitive(true)))
    }
    // the PMI only gets what the rest leaves of the bound, so it can never push the sketches out
    val pmiBlock =
        pmi?.let {
            val left =
                maxBytes - structured.toString().toByteArray(Charsets.UTF_8).size - PMI_KEY_OVERHEAD_BYTES
            boundedPmi(it, left)
        }
    if (pmiBlock != null) structured = JsonObject(structured + ("pmi" to pmiBlock))
    val text =
        "Script ran: $sketchCount sketch(es), $curveCount curve(s), $shapeCount shape(s)" +
            (if (structured["validated"]?.toString() == "true") ", model checked" else "") +
            (if (keptOut != null) ", written to $keptOut" else ", nothing written (dry run)") + "." +
            measurementSummary(structured["measurements"] as? JsonObject) +
            (if (pmiBlock != null) " " + pmiSummary(pmiBlock) + "." else "")
    return CallToolResult(content = listOf(TextContent(text = text)), structuredContent = structured)
}

private fun measurementSummary(m: JsonObject?): String {
    if (m == null) return ""
    if ((m["available"] as? JsonPrimitive)?.booleanOrNull != true) {
        return " Measurements not available: ${m.str("reason") ?: "unknown reason"}."
    }
    val count = (m["shapes"] as? JsonArray)?.size ?: 0
    val totals = m["totals"] as? JsonObject
    val volume = (totals?.get("volume") as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    val allValid = (totals?.get("allValid") as? JsonPrimitive)?.booleanOrNull
    return " Measured $count shape(s)" +
        (if (volume != null) ": total volume $volume mm3" else "") +
        (
            if (allValid == true) {
                ", all valid"
            } else if (allValid == false) {
                ", not all valid"
            } else {
                ""
            }
        ) + "."
}

private fun sketchLine(element: JsonElement): JsonObject? {
    val o = element as? JsonObject ?: return null
    return buildJsonObject {
        put("name", (o.str("name") ?: "").take(200))
        put("status", (o.str("status") ?: "").take(40))
        put("degreesOfFreedom", o.int("degreesOfFreedom") ?: 0)
        put("curveCount", o.int("curveCount") ?: 0)
    }
}

private fun errorResult(
    json: JsonObject,
    toolName: String,
): CallToolResult {
    val kind = json.str("errorKind").orEmpty()
    val message = json.str("message") ?: json.str("reason") ?: kind.ifBlank { "the script failed" }
    if (kind == "runtime_error" && json.str("code") == "KSTEP-S-020") {
        return runScriptFailedError(
            "expectation_failed",
            message,
            expectations = cleanExpectations(json["expectations"]),
            toolName = toolName,
        )
    }
    return when (kind) {
        "sketch_failed", "sketch_solver_unavailable" -> {
            val sketch = json["sketch"] as? JsonObject
            val clean =
                sketch?.let {
                    buildJsonObject {
                        put("status", (it.str("status") ?: "").take(40))
                        put("kind", it.str("kind")?.take(40))
                        put("degreesOfFreedom", it.int("degreesOfFreedom"))
                        put("detailsTruncated", (it["detailsTruncated"] as? JsonPrimitive)?.booleanOrNull ?: false)
                    }
                }
            val details =
                ((sketch?.get("details") as? JsonArray) ?: JsonArray(emptyList())).mapNotNull {
                    (it as? JsonPrimitive)?.contentOrNull
                }
            runScriptFailedError(kind, message, clean, details, toolName = toolName)
        }
        "model_validation_failed" ->
            runScriptFailedError(
                kind,
                "model validation found violations",
                null,
                findingLines(json),
                toolName = toolName,
            )
        "model_validation_unavailable" -> runScriptFailedError(kind, message, toolName = toolName)
        "sketch_required" ->
            runScriptFailedError(
                kind,
                "this script registers no sketch, so there is nothing to draw; add sketchShape(...). Nothing was written",
                toolName = toolName,
            )
        "sketch_export_failed" ->
            runScriptFailedError(kind, "the sketch drawing could not be written: $message", toolName = toolName)
        "compilation_error" ->
            runScriptFailedError(
                "script_failed",
                "the script did not compile",
                null,
                diagnosticLines(json),
                toolName = toolName,
            )
        else -> runScriptFailedError("script_failed", message, toolName = toolName)
    }
}

private fun findingLines(json: JsonObject): List<String> =
    (json["findings"] as? JsonArray)
        .orEmpty()
        .flatMap { f ->
            val o = f as? JsonObject ?: return@flatMap emptyList()
            val type = o.str("entityType").orEmpty()
            (o["violations"] as? JsonArray).orEmpty().mapNotNull { v ->
                (v as? JsonObject)?.let { "$type: [${it.str("code").orEmpty()}] ${it.str("message").orEmpty()}" }
            }
        }.take(MAX_FINDING_LINES)

private fun diagnosticLines(json: JsonObject): List<String> =
    (json["diagnostics"] as? JsonArray)
        .orEmpty()
        .mapNotNull { d ->
            (d as? JsonObject)?.takeIf { it.str("severity") == "ERROR" }?.let {
                (it.int("line")?.let { l -> "line $l: " } ?: "") + it.str("message").orEmpty()
            }
        }.take(MAX_DIAGNOSTIC_LINES)

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

/** Removes [dir] and everything below it without following links; failures are only logged (a dry-run leftover). */
internal fun deleteRecursively(dir: Path) {
    try {
        Files.walkFileTree(
            dir,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult {
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    } catch (_: IOException) {
        logger.warn { "could not remove the dry-run folder" }
    }
}
