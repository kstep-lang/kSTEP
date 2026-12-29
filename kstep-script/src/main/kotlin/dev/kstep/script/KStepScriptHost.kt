package dev.kstep.script

import dev.kstep.core.DslViolation
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.FaceNamingException
import dev.kstep.geometry.select.TopologySelectionException
import dev.kstep.geometry.style.StyleErrorKind
import dev.kstep.geometry.style.StyleException
import dev.kstep.rules.report.RuleResult
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.pmi.PmiException
import dev.kstep.sketch.SketchException
import dev.kstep.sketch.SketchSolverUnavailableException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.script.experimental.api.EvaluationResult
import kotlin.script.experimental.api.ResultValue
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptDiagnostic
import kotlin.script.experimental.api.SourceCode
import kotlin.script.experimental.host.toScriptSource
import kotlin.script.experimental.jvmhost.BasicJvmScriptingHost
import kotlin.script.experimental.jvmhost.createJvmCompilationConfigurationFromTemplate

private val logger = KotlinLogging.logger {}

// The exact marker text `dev.kstep.core.getOrThrow()` embeds at the start of the
// IllegalStateException message it throws for an Invalid ValidationResult (see
// ValidationResult.kt: `error("kSTEP DSL validation failed: ...")`). Recognized here so a
// script author who calls getOrThrow() directly still gets a structured ValidationErrors
// outcome instead of an opaque RuntimeError -- see KStepScriptOutcomeCodes.GET_OR_THROW_ABORT.
private const val VALIDATION_FAILURE_MARKER = "kSTEP DSL validation failed:"

/** The outcome of one file evaluation plus the input files the script named (see [KStepScriptHost.evalRecording]). */
data class RecordedEvaluation(
    val outcome: KStepScriptOutcome,
    val dependencies: List<String>,
    /** How often the run called [stepFile]; results are collected per call, only the returned model is handed out. */
    val stepFileCalls: Int = 0,
    /** The rule packages the run loaded through `standards { use(...) }` (ADR-0202), in load order. */
    val rulePackages: List<UsedRulePackage> = emptyList(),
)

/**
 * Collects the relative input paths and rule packages of one evaluation; owned by exactly one thread. [asOf] is the day
 * the run is judged on (ADR-0202), `null` outside `verify`.
 */
internal class InputRecorder(
    val baseReal: java.nio.file.Path,
    val asOf: LocalDate? = null,
    val standardValues: StandardValueFiles = StandardValueFiles.NONE,
) {
    private val paths = LinkedHashSet<String>()
    private val usedPackages = mutableListOf<UsedRulePackage>()
    private val delivered = HashSet<Double>()
    private val requirementTexts = HashMap<String, String>()

    /** Keeps a requirement text until the run is cleaned: its hash must not cover a withheld number (ADR-0205). */
    fun recordRequirementText(
        hash: String,
        text: String,
    ) {
        if (standardValues.size == 0) return
        synchronized(requirementTexts) { requirementTexts[hash] = text }
    }

    fun requirementText(hash: String): String? = synchronized(requirementTexts) { requirementTexts[hash] }

    /** Remembers a number handed out from a values file, so that messages can withhold it (ADR-0205). */
    fun recordWithheld(number: Double) {
        synchronized(delivered) { delivered.add(kotlin.math.abs(number)) }
    }

    fun withheldNumbers(): WithheldNumbers = synchronized(delivered) { WithheldNumbers(delivered) }

    fun recordPackage(used: UsedRulePackage) {
        usedPackages += used
    }

    fun packages(): List<UsedRulePackage> = usedPackages.toList()

    /** Records [relative]; `false` when it would be the first file beyond [ScriptInputLimits.MAX_INPUT_FILES]. */
    fun record(relative: String): Boolean {
        if (relative in paths) return true
        if (paths.size >= ScriptInputLimits.MAX_INPUT_FILES) return false
        paths.add(relative)
        return true
    }

    fun sorted(): List<String> = paths.sorted()
}

/**
 * Evaluates `*.kstep.kts` scripts using [KStepScriptCompilationConfiguration], mapping every
 * outcome -- successful or not -- into a [KStepScriptOutcome]. Never lets a raw
 * `kotlin.script.experimental.*` type, an unhandled exception, or a stack trace escape to the
 * caller (`kstep-cli`'s `export` subcommand): a `.kstep.kts` script is arbitrary user input, and
 * this host is the "compiler as oracle" boundary that turns whatever it does -- compile
 * cleanly, fail to compile, run and validate, or throw -- into one of [KStepScriptOutcome]'s
 * structured cases.
 *
 * The host is reused across calls — do not create multiple instances.
 *
 * **Deliberately no sandbox** (see kSTEP's M2 scripting-wave plan, §8.3, for the full
 * reasoning): [KStepScriptCompilationConfiguration] uses `wholeClasspath = true` with no
 * curated/allowlisted classpath, mirroring kUML's *trusted in-process* script path (kUML's
 * equivalent *sandboxed* path exists only for its hosted-portal "compile someone else's
 * script" scenario, which kSTEP has no equivalent of yet). A `.kstep.kts` script run via
 * `kstep export` is local, operator-invoked, arbitrary Kotlin — the same trust level as running
 * `kotlinc -script` or a `build.gradle.kts` on one's own machine. If kSTEP later grows a
 * hosted surface that compiles third-party scripts, port kUML's curated-classpath + worker-
 * process approach then, not now.
 */
object KStepScriptHost {
    private const val MAX_CAUSE_DEPTH = 8
    private const val MAX_DETAIL_LINES = 16

    private val host = BasicJvmScriptingHost()
    private val compilationConfig = createJvmCompilationConfigurationFromTemplate<KStepScript>()

    // Input files a script names through inputFile/readInput (ADR-0080), recorded per evaluating thread. The
    // scripting host runs the script body on the calling thread; the value is always removed in a finally block,
    // so nothing leaks into the next evaluation of this reused host.
    private val context = ThreadLocal<InputRecorder?>()

    /** The recorder of the running file evaluation on this thread, or `null` (inline source, other thread). */
    internal fun currentRecorder(): InputRecorder? = context.get()

    // The source name of the running evaluation (ADR-0091): the file name JVM stack frames of the script carry.
    // Set by the host only, never read from user code; always restored in a finally block.
    private val sourceName = ThreadLocal<String?>()

    /** The source name of the running evaluation on this thread, or `null` (not inside the host). */
    internal fun currentSourceName(): String? = sourceName.get()

    // Parameter overrides of the running evaluation (ADR-0192). Not on the input recorder, which is null for inline
    // source. Set for every evaluation (also when empty) so a nested one inherits nothing; restored in a finally block.
    private val parameterValues = ThreadLocal<Map<String, Double>?>()

    /** The parameter overrides of the running evaluation on this thread; empty outside the host. */
    internal fun currentParameters(): Map<String, Double> = parameterValues.get().orEmpty()

    // Counts the stepFile calls of the running evaluation (ADR-0198). Inheritable, so that a thread the script starts
    // counts into the same evaluation; restored in a finally block.
    private val stepFileCounter = InheritableThreadLocal<StepFileCounter?>()

    // `active` ends with the run: a pool thread that inherited the counter must not count as inside an evaluation.
    private class StepFileCounter {
        val calls = AtomicInteger()

        @Volatile var active = true
    }

    internal fun recordStepFileCall() {
        stepFileCounter.get()?.calls?.incrementAndGet()
    }

    /** `true` on the thread of a running evaluation and on threads it started (ADR-0205). */
    internal fun insideEvaluation(): Boolean = stepFileCounter.get()?.active == true

    /**
     * Evaluates a `*.kstep.kts` file. [parameters] override `by param(...)` values of the script's parts, keyed
     * `"<partId>.<name>"` (split at the last dot); they are data only and never become source text (ADR-0192). An
     * override the run does not use is an error (`KSTEP-P-001`).
     */
    fun eval(
        file: File,
        parameters: Map<String, Double> = emptyMap(),
        standardValues: StandardValueFiles = StandardValueFiles.NONE,
    ): KStepScriptOutcome = evalRecording(file, parameters, standardValues).outcome

    /**
     * Evaluates a `*.kstep.kts` file and reports the input files the script named through `inputFile`/`readInput`
     * (ADR-0080): relative, `/`-separated, sorted, duplicate-free. A file is recorded before it is read, so a
     * missing file is reported too. Empty after a compilation error (the script never ran).
     *
     * [standardValues] are the values files the user gave for rule skeletons (ADR-0205). They are refused inside a
     * running evaluation (`KSTEP-N-010`).
     */
    fun evalRecording(
        file: File,
        parameters: Map<String, Double> = emptyMap(),
        standardValues: StandardValueFiles = StandardValueFiles.NONE,
    ): RecordedEvaluation {
        requireNoValuesFromAScript(standardValues)
        return evalWith(createRecorder(file, standardValues), file.name, parameters) { file.toScriptSource() }
    }

    /**
     * Evaluates [code] as if it were the file [displayName] in [scriptDir] (ADR-0086): input files resolve against
     * the real path of [scriptDir], the same rule as for a file, so an unsaved buffer reads the files next to the
     * script it belongs to. [displayName] is what compiler diagnostics call the source.
     */
    fun evalRecording(
        code: String,
        displayName: String,
        scriptDir: File,
        parameters: Map<String, Double> = emptyMap(),
        asOf: LocalDate? = null,
        standardValues: StandardValueFiles = StandardValueFiles.NONE,
    ): RecordedEvaluation {
        requireNoValuesFromAScript(standardValues)
        return evalWith(createRecorderForDir(scriptDir, asOf, standardValues), displayName, parameters) {
            code.toScriptSource(displayName)
        }
    }

    private fun requireNoValuesFromAScript(standardValues: StandardValueFiles) {
        if (standardValues.size > 0) StandardValueFiles.requireOutsideEvaluation()
    }

    private fun evalWith(
        recorder: InputRecorder?,
        scriptSourceName: String,
        parameters: Map<String, Double>,
        source: () -> SourceCode,
    ): RecordedEvaluation {
        val overrides = parameters.toMap()
        // Before anything is compiled or run.
        ParamRules.checkOverrides(overrides)?.let { return RecordedEvaluation(parameterFailure(it), emptyList()) }
        val previous = context.get()
        val previousName = sourceName.get()
        val previousParameters = parameterValues.get()
        val previousCounter = stepFileCounter.get()
        val counter = StepFileCounter()
        stepFileCounter.set(counter)
        context.set(recorder)
        sourceName.set(scriptSourceName)
        parameterValues.set(overrides)
        try {
            val outcome =
                withheld(
                    requireUsedParameters(
                        evalToOutcome(recorder) { host.eval(source(), compilationConfig, null) },
                        overrides,
                    ),
                    recorder,
                )
            val dependencies =
                if (outcome is KStepScriptOutcome.CompilationError) emptyList() else recorder?.sorted().orEmpty()
            val packages =
                if (outcome is KStepScriptOutcome.CompilationError) emptyList() else recorder?.packages().orEmpty()
            return RecordedEvaluation(outcome, dependencies, counter.calls.get(), packages)
        } finally {
            counter.active = false
            if (previousCounter == null) stepFileCounter.remove() else stepFileCounter.set(previousCounter)
            if (previous == null) context.remove() else context.set(previous)
            if (previousName == null) sourceName.remove() else sourceName.set(previousName)
            if (previousParameters == null) parameterValues.remove() else parameterValues.set(previousParameters)
        }
    }

    // ADR-0205: no number of a values file in a message, a failed expectation or a rule result of the run.
    private fun withheld(
        outcome: KStepScriptOutcome,
        recorder: InputRecorder?,
    ): KStepScriptOutcome {
        val numbers = recorder?.withheldNumbers() ?: return outcome
        if (numbers.isEmpty) return outcome
        val clean = { result: RuleResult -> numbers.clean(result) { recorder.requirementText(it) } }
        return when (outcome) {
            is KStepScriptOutcome.RuntimeError ->
                outcome.copy(
                    message = numbers.clean(outcome.message),
                    sketch =
                        outcome.sketch?.let { sketch ->
                            sketch.copy(details = sketch.details.map { numbers.clean(it) })
                        },
                    expectations = outcome.expectations?.map { numbers.clean(it) },
                    ruleResults = outcome.ruleResults?.map(clean),
                )
            is KStepScriptOutcome.ValidationErrors ->
                outcome.copy(
                    violations =
                        outcome.violations.map { it.copy(message = numbers.clean(it.message)) },
                )
            is KStepScriptOutcome.Success ->
                KStepScriptOutcome.Success(withheldModel(outcome.model, DisplayText(numbers), clean))
            else -> outcome
        }
    }

    // Only what is shown is cleaned: shape and sketch names go into the STEP file and stay.
    private fun withheldModel(
        model: KStepModel,
        display: DisplayText,
        clean: (RuleResult) -> RuleResult,
    ): KStepModel =
        model.copy(
            ruleResults = model.ruleResults.map(clean),
            parts = model.parts.map { withheldPart(it, display) },
            revisions = model.revisions.map { it.copy(info = it.info.cleaned(display)) },
            parameters = model.parameters.map { it.copy(unit = display.clean(it.unit)) },
            display = display,
        )

    private fun withheldPart(
        part: PartSummary,
        display: DisplayText,
    ): PartSummary =
        part.copy(
            name = display.clean(part.name),
            material = part.material?.let { it.copy(name = display.clean(it.name)) },
            purchased = part.purchased?.cleaned(display),
            revision = part.revision?.cleaned(display),
            features =
                part.features.map { record ->
                    val outcome = record.outcome
                    record.copy(
                        name = display.clean(record.name),
                        outcome =
                            if (outcome is FeatureOutcome.Failed) {
                                outcome.copy(message = display.clean(outcome.message))
                            } else {
                                outcome
                            },
                    )
                },
        )

    // Only a successful run is checked: a script error wins. A refused model is never handed out, so its native
    // shapes are released here.
    private fun requireUsedParameters(
        outcome: KStepScriptOutcome,
        overrides: Map<String, Double>,
    ): KStepScriptOutcome {
        if (outcome !is KStepScriptOutcome.Success) return outcome
        val failure = ParamRules.checkUsed(overrides, outcome.model.parameters) ?: return outcome
        outcome.model.shapes.forEach { assignment -> runCatching { assignment.shape.close() } }
        return parameterFailure(failure)
    }

    private fun parameterFailure(failure: PartException): KStepScriptOutcome.RuntimeError =
        KStepScriptOutcome.RuntimeError(
            message = "[${failure.code}] ${failure.message}",
            exceptionClass = PartException::class.qualifiedName ?: "unknown",
            code = failure.code,
            parameter = failure.parameter,
        )

    // Same base the desktop derives from the script path: the real path of the script's folder. Failing to
    // resolve it just means no recorder (the helpers then answer NO_SCRIPT_FOLDER).
    private fun createRecorder(
        file: File,
        standardValues: StandardValueFiles,
    ): InputRecorder? =
        file
            .toPath()
            .toAbsolutePath()
            .normalize()
            .parent
            ?.let { createRecorderFor(it, standardValues = standardValues) }

    private fun createRecorderForDir(
        dir: File,
        asOf: LocalDate?,
        standardValues: StandardValueFiles,
    ): InputRecorder? = createRecorderFor(dir.toPath().toAbsolutePath().normalize(), asOf, standardValues)

    private fun createRecorderFor(
        dir: java.nio.file.Path,
        asOf: LocalDate? = null,
        standardValues: StandardValueFiles = StandardValueFiles.NONE,
    ): InputRecorder? =
        try {
            InputRecorder(dir.toRealPath(), asOf, standardValues)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

    /** Evaluates inline `*.kstep.kts` source — useful for tests. */
    fun eval(
        code: String,
        fileName: String = "inline.kstep.kts",
        parameters: Map<String, Double> = emptyMap(),
    ): KStepScriptOutcome = evalWith(null, fileName, parameters) { code.toScriptSource(fileName) }.outcome

    // Wraps the actual host.eval(...) invocation itself in a broad catch: kotlin-scripting
    // normally reports both compile errors (ResultWithDiagnostics.Failure) and script-runtime
    // exceptions (ResultValue.Error, handled in mapReturnValue below) *within* its result type,
    // never as a thrown exception out of eval() itself -- but a script source that can't even
    // be read (e.g. a file deleted between resolveCommand and eval), or an internal scripting-
    // host failure, could still throw directly. Catching here is what keeps that from ever
    // reaching kstep-cli as a raw stack trace.
    private fun evalToOutcome(
        recorder: InputRecorder?,
        block: () -> ResultWithDiagnostics<EvaluationResult>,
    ): KStepScriptOutcome =
        try {
            mapResult(block())
        } catch (e: Exception) {
            // ADR-0205: the message of the exception could hold a number of a values file.
            val cause = e.takeIf { recorder?.withheldNumbers()?.isEmpty != false }
            logger.warn(cause) { "kSTEP script evaluation threw before producing a scripting result" }
            KStepScriptOutcome.RuntimeError(
                message = e.message ?: "unknown error",
                exceptionClass = e::class.qualifiedName ?: "unknown",
            )
        }

    private fun mapResult(result: ResultWithDiagnostics<EvaluationResult>): KStepScriptOutcome {
        val errorDiagnostics = result.reports.filter { it.severity >= ScriptDiagnostic.Severity.ERROR }
        // Mirrors kUML's own compile-error detection (KumlCliCommand callers): a Failure result
        // is always a compile error, but a Success result can *also* carry ERROR-severity
        // reports (e.g. warnings escalated by a future config) -- checking both is what makes
        // this robust rather than relying on the sealed-variant check alone.
        if (result is ResultWithDiagnostics.Failure || errorDiagnostics.isNotEmpty()) {
            // DEBUG/INFO reports are the scripting host's own internal chatter (JDK/module
            // resolution, classpath diagnostics) -- never useful to a script author and noisy
            // enough to bury the actual error, so only WARNING and above are surfaced here.
            // Mirrors kUML's own DiagnosticsCommand threshold (`severity >= WARNING`).
            val relevantDiagnostics = result.reports.filter { it.severity >= ScriptDiagnostic.Severity.WARNING }
            return KStepScriptOutcome.CompilationError(relevantDiagnostics.map { it.toView() })
        }
        val success = result as ResultWithDiagnostics.Success
        return mapReturnValue(success.value.returnValue)
    }

    private fun mapReturnValue(returnValue: ResultValue): KStepScriptOutcome =
        when (returnValue) {
            is ResultValue.Value -> mapProducedValue(returnValue.value)
            is ResultValue.Unit ->
                KStepScriptOutcome.NoModelProduced(
                    "script's last expression is Unit -- a *.kstep.kts script must end with a " +
                        "`stepFile { ... }` call whose result becomes the script's return value",
                )
            is ResultValue.Error -> mapRuntimeException(returnValue.error)
            is ResultValue.NotEvaluated ->
                KStepScriptOutcome.NoModelProduced("script did not evaluate to a result")
        }

    private fun mapProducedValue(value: Any?): KStepScriptOutcome =
        when {
            value is KStepModel && value.isValid -> KStepScriptOutcome.Success(withDefaultedTimestamp(value))
            value is KStepModel -> KStepScriptOutcome.ValidationErrors(value.violations)
            else ->
                KStepScriptOutcome.NoModelProduced(
                    "script's last expression evaluated to a " +
                        "'${value?.let { it::class.qualifiedName } ?: "null"}', not a " +
                        "dev.kstep.script.KStepModel -- did you forget to end the script with a " +
                        "`stepFile { ... }` call?",
                )
        }

    private fun mapRuntimeException(error: Throwable): KStepScriptOutcome {
        val message = error.message
        // ADR-0191: an exception from a part feature carries the feature name as a suppressed marker.
        val context = error.suppressed.filterIsInstance<FeatureContext>().firstOrNull()
        val prefix = context?.let { "feature '${PartRules.shown(it.feature)}' failed: " }.orEmpty()
        return if (message != null && message.startsWith(VALIDATION_FAILURE_MARKER)) {
            KStepScriptOutcome.ValidationErrors(
                violations =
                    listOf(
                        DslViolation(
                            code = KStepScriptOutcomeCodes.GET_OR_THROW_ABORT,
                            entityName = "(unknown -- getOrThrow() aborted the script before stepFile could run)",
                            ruleLabel = null,
                            expressionText = null,
                            message = prefix + message.removePrefix(VALIDATION_FAILURE_MARKER).trim(),
                        ),
                    ),
            )
        } else {
            structuredFailure(error, prefix)
                ?: KStepScriptOutcome.RuntimeError(
                    message = prefix + (message ?: (error::class.qualifiedName ?: "unknown error")),
                    exceptionClass = error::class.qualifiedName ?: "unknown",
                )
        }
    }

    // Welle L (ADR-0031): sketch and edge-selection failures are user-facing, structured families
    // with their own codes. They may arrive wrapped (FeatureRebuildException carries the selector
    // failure as its cause), so the cause chain is walked (bounded). No stack trace is ever kept.
    private fun structuredFailure(
        error: Throwable,
        prefix: String,
    ): KStepScriptOutcome.RuntimeError? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            val (code, text) =
                when (current) {
                    is SketchSolverUnavailableException ->
                        KStepScriptOutcomeCodes.SKETCH_SOLVER_UNAVAILABLE to
                            (current.message ?: "PlaneGCS bridge unavailable")
                    is SketchException ->
                        KStepScriptOutcomeCodes.SKETCH_INVALID to
                            (
                                "${current.kind}: ${current.message}" +
                                    current.details.take(MAX_DETAIL_LINES).joinToString("") { "\n  - $it" }
                            )
                    // Edges, faces and vertices (Welle Q, ADR-0037) share one family and one code.
                    is TopologySelectionException ->
                        KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED to
                            (current.message ?: "selection failed")
                    // Welle N (ADR-0033): edges named by what generated them are the same user-facing family.
                    is EdgeNamingException ->
                        KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED to
                            (current.message ?: "edge naming failed")
                    // Welle L4a (ADR-0134): faces named by what generated them are the same family.
                    is FaceNamingException ->
                        KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED to
                            (current.message ?: "face naming failed")
                    // Welle S (ADR-0039): colours and layers of the export.
                    is StyleException ->
                        when (current.kind) {
                            StyleErrorKind.INVALID_COLOUR -> KStepScriptOutcomeCodes.STYLE_INVALID_COLOUR
                            StyleErrorKind.INVALID_LAYER -> KStepScriptOutcomeCodes.STYLE_INVALID_LAYER
                            StyleErrorKind.CONFLICT -> KStepScriptOutcomeCodes.STYLE_CONFLICT
                            StyleErrorKind.TARGET -> KStepScriptOutcomeCodes.STYLE_TARGET_UNKNOWN
                        } to (current.message ?: "invalid style")
                    // ADR-0188: expectations declared by the script failed.
                    is ExpectationFailedException ->
                        KStepScriptOutcomeCodes.EXPECTATION_FAILED to (current.message ?: "expectation failed")
                    // ADR-0191: part { } blocks.
                    is PartException -> current.code to (current.message ?: "invalid part")
                    // ADR-0197: requirement(...) declarations; ADR-0200: waive(...) and attest(...).
                    is RequirementException -> current.code to (current.message ?: "invalid requirement")
                    // ADR-0202: standards { use(...) }.
                    is StandardsException -> current.code to (current.message ?: "invalid standards")
                    // ADR-0218: mechanism declarations.
                    is KinematicsException -> current.code to (current.message ?: "invalid mechanism")
                    // ADR-0164: semantic PMI of the export.
                    is PmiException -> KStepScriptOutcomeCodes.PMI_INVALID to (current.message ?: "invalid PMI")
                    // ADR-0080: input files read next to the script.
                    is ScriptInputException ->
                        when (current.kind) {
                            ScriptInputErrorKind.MISSING,
                            ScriptInputErrorKind.TOO_LARGE,
                            -> KStepScriptOutcomeCodes.INPUT_FILE_UNREADABLE
                            else -> KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
                        } to (current.message ?: "input file refused")
                    else -> null to null
                }
            if (code != null && text != null) {
                return KStepScriptOutcome.RuntimeError(
                    message = "[$code] $prefix$text",
                    exceptionClass = current::class.qualifiedName ?: "unknown",
                    code = code,
                    sketch = sketchFailureOf(current),
                    expectations = (current as? ExpectationFailedException)?.failures,
                    parameter = (current as? PartException)?.parameter,
                    ruleResults =
                        (current as? ExpectationFailedException)?.ruleResults
                            ?: partialResults(error, current),
                )
            }
            current = current.cause
            depth++
        }
        return null
    }

    // ADR-0206: only for the exception that itself left the script, never for one wrapped as a cause.
    private fun partialResults(
        error: Throwable,
        current: Throwable,
    ): List<RuleResult>? =
        if (current === error && current is StandardsException) {
            error.suppressed
                .filterIsInstance<PartialRuleResults>()
                .lastOrNull()
                ?.results
        } else {
            null
        }

    private fun sketchFailureOf(error: Throwable): SketchFailure? =
        when (error) {
            is SketchSolverUnavailableException ->
                SketchFailure(SketchStatus.FAILED, null, null, emptyList(), solverUnavailable = true)
            is SketchException ->
                SketchFailure(
                    status = error.status(),
                    kind = error.kind.name,
                    degreesOfFreedom = error.degreesOfFreedom,
                    details = error.details.take(MAX_DETAIL_LINES),
                    solverUnavailable = false,
                )
            else -> null
        }

    // A blank timestamp is a legitimate way for a script author to say "I don't care, use now"
    // -- substituted here rather than in stepFile()/KStepModelBuilder so that DSL surface stays
    // pure/deterministic and independently testable. Only ever applied to a model already known
    // to be isValid (see mapProducedValue), so this never masks a validation failure.
    private fun withDefaultedTimestamp(model: KStepModel): KStepModel =
        if (model.header.timestamp.isBlank()) {
            model.copy(header = model.header.copy(timestamp = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()))
        } else {
            model
        }

    private fun ScriptDiagnostic.toView(): ScriptDiagnosticView =
        ScriptDiagnosticView(
            severity = severity.name,
            message = message,
            line = location?.start?.line,
            column = location?.start?.col,
        )
}
