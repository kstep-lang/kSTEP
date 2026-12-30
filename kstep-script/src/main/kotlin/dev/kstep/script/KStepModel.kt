package dev.kstep.script

import dev.kstep.core.DslViolation
import dev.kstep.core.ValidationResult
import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.DescriptionAttribute
import dev.kstep.generated.ap242v1.IdAttribute
import dev.kstep.generated.ap242v1.NameAttribute
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.Product
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.generated.ap242v1.ProductDefinitionOccurrence
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.style.EdgeStyle
import dev.kstep.geometry.style.FaceStyle
import dev.kstep.geometry.style.LayerNames
import dev.kstep.geometry.style.ShapeStyle
import dev.kstep.geometry.style.StepColour
import dev.kstep.geometry.style.StyleErrorKind
import dev.kstep.geometry.style.StyleException
import dev.kstep.rules.report.RequirementRef
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.shape.ChangeOrder
import dev.kstep.shape.ChangeRequest
import dev.kstep.shape.ChangeRequester
import dev.kstep.shape.ConfigurationItem
import dev.kstep.shape.ContactStructure
import dev.kstep.shape.DeclaredContact
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.ProductConcept
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionSequence
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.RevisionStatusAssignment
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Rotation
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.SketchAssignment
import dev.kstep.shape.UsageEffectivity
import dev.kstep.shape.UsagePlacement
import dev.kstep.shape.UsageStyle
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.KinematicsException
import dev.kstep.shape.kinematics.KinematicsLimits
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismStructure
import dev.kstep.shape.pmi.PartPmi
import dev.kstep.shape.pmi.PmiErrorKind
import dev.kstep.shape.pmi.PmiException
import dev.kstep.sketch.SolvedSketch
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21Value
import dev.kstep.step21.Part21WriteException
import dev.kstep.step21.Part21Writer
import java.time.Clock

/**
 * The single artifact a `*.kstep.kts` script produces: a Part-21 [header] plus its [roots]
 * object set, ready for `Part21Writer.write(header, roots)` — unless one or more entities
 * registered via [KStepModelBuilder.root] failed their own WHERE-rule/mandatory-reference
 * validation, in which case [violations] carries every collected [DslViolation] instead and
 * [roots] only ever contains the entities that *did* validate successfully.
 *
 * [shapes] is the separate, additive geometry channel introduced in kSTEP's
 * headless-preview-rendering wave (see docs/adr/ADR-0011-headless-preview-rendering.adoc): a
 * [dev.kstep.shape.ShapeAssignment] registered via [KStepModelBuilder.shape] never becomes a
 * `roots` entry on its own (only an explicit `root(...)` call does that — see [hasGeometry]'s
 * KDoc for why that distinction matters), so `kstep export`'s `Part21Writer.write` behavior is
 * completely unchanged by a script that also calls `shape(...)`.
 *
 * A script's last expression must evaluate to this type (built via the top-level [stepFile]
 * DSL entry point) — see [KStepScriptHost] for how the host extracts it, defaults a blank
 * [Part21Header.timestamp], and what happens when the last expression is something else.
 */
data class KStepModel(
    val header: Part21Header,
    val roots: List<Any>,
    val violations: List<DslViolation>,
    val shapes: List<ShapeAssignment> = emptyList(),
    /**
     * 1-based script line of the call that registered each entry of [shapes] (ADR-0091); empty or as long as
     * [shapes]. Access only through `getOrNull`: an entry is `null` when the call site is unknown.
     */
    val shapeSourceLines: List<Int?> = emptyList(),
    /**
     * Component placements registered via [KStepModelBuilder.place] (ADR-0028). Like [shapes], a
     * separate additive channel: it never becomes a `roots` entry and is only consulted when
     * `kstep export` merges geometry.
     */
    val placements: List<UsagePlacement> = emptyList(),
    /** Like [shapeSourceLines], parallel to [placements] (ADR-0091); empty or as long as [placements]. */
    val placementSourceLines: List<Int?> = emptyList(),
    /**
     * Instance colours registered via [KStepModelBuilder.styleInstance] (ADR-0044): one colour for one placed occurrence.
     * A separate additive channel like [placements]; only `kstep export` consults it when geometry is merged.
     */
    val usageStyles: List<UsageStyle> = emptyList(),
    /**
     * File names declared by the script's `export { }` block (ADR-0063). Pure declaration: the desktop app suggests
     * them in its export dialog, nothing is written by the script.
     */
    val exportTargets: List<ScriptExportTarget> = emptyList(),
    /**
     * Sketch exports registered via [KStepModelBuilder.sketchShape] (ADR-0130): a separate additive channel like
     * [shapes]. At most one entry is accepted by the builder; `kstep export` writes it as wireframe geometry.
     */
    val sketches: List<SketchAssignment> = emptyList(),
    /** Like [shapeSourceLines], parallel to [sketches] (ADR-0130). */
    val sketchSourceLines: List<Int?> = emptyList(),
    /**
     * Semantic PMI registered via [KStepModelBuilder.pmi] (ADR-0164): another additive channel, consulted only by the
     * STEP export when geometry is merged. Every entry is bound to the exact shape registered for its part.
     */
    val pmi: List<PartPmi> = emptyList(),
    /**
     * The `drawing { }` declaration (ADR-0166): projection method and views of the 2D drawing `kstep drawing` derives
     * from the model's shape. `null` when the script declares none. Pure declaration, like [exportTargets].
     */
    val drawing: DrawingSpec? = null,
    /** Number of `expectShape { }` checks that were evaluated and passed (ADR-0188); a failing check never yields a model. */
    val expectationsChecked: Int = 0,
    /**
     * The parameters declared by the `part { }` blocks of this run, across all parts in run order (ADR-0192). Only what
     * the run actually reached is listed.
     */
    val parameters: List<ParamInfo> = emptyList(),
    /**
     * The finished `part { }` blocks of this run in run order (ADR-0193). A part that failed is not listed.
     * Experimental until 1.0.
     */
    val parts: List<PartSummary> = emptyList(),
    /**
     * One result per `requirement(...)` and per check of `expectShape { }`, in the order they were evaluated (ADR-0197),
     * followed by `not_checked` results for what a caught error left unevaluated (ADR-0198). `waive` and `attest` are
     * applied to the evaluated results; a statement without effect adds a result of its own after them (ADR-0200).
     * Then follows one `kstep#rulePackage/<n>` per package of `standards { }`, which is never `satisfied` because no
     * rule of a package is checked (ADR-0202). Then follow one `kstep#standardValue/<n>` per different value read
     * with `standard(...)` and one `kstep#standardDeviation/<n>` per parameter that does not use its standard value
     * (ADR-0203); neither is ever `satisfied`. Then one `kstep#missingStandardValue/<n>` per different cell that gave no
     * value, always `not_checked` (ADR-0206). Experimental until 1.0.
     */
    val ruleResults: List<RuleResult> = emptyList(),
    /**
     * The different values read with `standard(...)` in this run, in the order of the first read (ADR-0203).
     * Experimental until 1.0.
     */
    val standardValues: List<StandardValue> = emptyList(),
    /**
     * Apply to every name or message of the script before showing it (ADR-0205). The names in [parts] and the units in
     * [parameters] are already cleaned; the names of [shapes] and [sketches] are not, because they are written to STEP.
     * Experimental until 1.0.
     */
    val display: DisplayText = DisplayText.NONE,
    /**
     * The mechanisms declared with [KStepModelBuilder.mechanism] (ADR-0218): another additive channel, consulted only
     * for a position (`--at`); the STEP export writes the `place(...)` position. Experimental until 1.0.
     */
    val mechanisms: List<Mechanism> = emptyList(),
    /** The components meant to touch, declared with [KStepModelBuilder.contact] (ADR-0219). Experimental until 1.0. */
    val contacts: List<DeclaredContact> = emptyList(),
    /**
     * The release statuses declared with [PartScope.revision] (ADR-0232); written by the STEP export of merged
     * geometry. Experimental until 1.0.
     */
    val revisionStatuses: List<RevisionStatusAssignment> = emptyList(),
    /**
     * The revisions declared with [PartScope.revision] and [KStepModelBuilder.revision] (ADR-0234), in the order of the
     * declarations. Look one up with [declaredRevisionOf]. Experimental until 1.0.
     */
    val revisions: List<DeclaredRevision> = emptyList(),
    /**
     * The sequences of earlier revisions declared with [PartScope.earlierRevision] (ADR-0236); written by the STEP
     * export of merged geometry. Like shape names they carry the original texts. Experimental until 1.0.
     */
    val revisionSequences: List<RevisionSequence> = emptyList(),
    /**
     * The effectivities of assembly usages declared with [KStepModelBuilder.effectivity] and its range forms (ADR-0237), in the order of
     * the calls; written by the STEP export of merged geometry. Experimental until 1.0.
     */
    val usageEffectivities: List<UsageEffectivity> = emptyList(),
    /**
     * The configuration items declared with [KStepModelBuilder.configurationItem] (ADR-0238), in the order of the calls;
     * written by the STEP export of merged geometry. Like shape names they carry the original texts. Experimental until
     * 1.0.
     */
    val configurations: List<ConfigurationItem> = emptyList(),
    /**
     * The change requests declared with [KStepModelBuilder.changeRequest] (ADR-0239), in the order of the calls; written
     * by the STEP export of merged geometry. A requester is personal data. Experimental until 1.0.
     */
    val changeRequests: List<ChangeRequest> = emptyList(),
    /** The change orders declared with [KStepModelBuilder.changeOrder] (ADR-0239). Experimental until 1.0. */
    val changeOrders: List<ChangeOrder> = emptyList(),
) {
    val isValid: Boolean get() = violations.isEmpty()

    /**
     * `true` iff this model registered at least one [ShapeAssignment] via
     * [KStepModelBuilder.shape] — the definition `kstep render` uses to decide whether a script
     * "contains geometry" (see docs/adr/ADR-0011-headless-preview-rendering.adoc). Deliberately
     * NOT satisfied by a [ShapeAssignment] reachable only via `roots` (which cannot happen today
     * anyway — no `kstep-core` AP242 entity type wraps geometry) nor by the mere presence of
     * `kstep-geometry` on the classpath.
     */
    val hasGeometry: Boolean get() = shapes.isNotEmpty()

    /** `true` iff the script registered a sketch via [KStepModelBuilder.sketchShape]; deliberately not part of [hasGeometry]. */
    val hasSketch: Boolean get() = sketches.isNotEmpty()
}

private const val MAX_FAILED_PARTS = 256

/**
 * Builder receiver for [stepFile]. Two ways to register a root, both supported deliberately
 * (the V1 acceptance criterion #3 discussion, see the M2 scripting-wave plan):
 *
 * - [root] with an already-unwrapped entity — the concise `getOrThrow()` pattern. A validation
 *   failure throws *inside the script body*, before this builder or [stepFile] ever runs, so
 *   [KStepScriptHost]'s runtime-exception handling is what surfaces it (as a
 *   [KStepScriptOutcome.ValidationErrors], via its `getOrThrow()`-marker-message recognition —
 *   see that class's KDoc), not [KStepModel.violations].
 * - [root] with a raw [ValidationResult] — the preferred, non-throwing form for LLM/JSON
 *   consumption: every violation across every registered root is aggregated into
 *   [KStepModel.violations] instead of the script aborting at the first bad entity.
 */
class KStepModelBuilder internal constructor(
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val validRoots = mutableListOf<Any>()
    private val collectedViolations = mutableListOf<DslViolation>()
    private val registeredShapes = mutableListOf<ShapeAssignment>()
    private val registeredRevisionStatuses = mutableListOf<RevisionStatusAssignment>()
    private val registeredRevisions = mutableListOf<DeclaredRevision>()
    private val registeredRevisionSequences = mutableListOf<RevisionSequence>()
    private val registeredEffectivities = mutableListOf<UsageEffectivity>()

    // Product concepts by identity and their ids, configuration items and their ids (ADR-0238).
    private val registeredConcepts = java.util.IdentityHashMap<ProductConcept, Boolean>()
    private val conceptIds = HashSet<String>()
    private val usedConcepts = java.util.IdentityHashMap<ProductConcept, Boolean>()
    private val registeredConfigurations = mutableListOf<ConfigurationItem>()
    private val configurationIds = HashSet<String>()
    private var configurationDesigns = 0

    // Change requests by identity, their ids, and the change orders (ADR-0239).
    private val registeredChanges = java.util.IdentityHashMap<ChangeRequest, Boolean>()
    private val registeredChangeRequests = mutableListOf<ChangeRequest>()
    private val changeRequestIds = HashSet<String>()
    private var changeRevisions = 0
    private val registeredChangeOrders = mutableListOf<ChangeOrder>()
    private val changeOrderIds = HashSet<String>()
    private var changeOrderRequests = 0

    // The ids per usage, by identity (ADR-0237).
    private val effectivityIds = java.util.IdentityHashMap<NextAssemblyUsageOccurrence, LinkedHashSet<String>>()

    // Formations with a declared revision, by identity (ADR-0234).
    private val revisedFormations = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
    private val registeredPlacements = mutableListOf<UsagePlacement>()
    private val registeredUsageStyles = mutableListOf<UsageStyle>()
    private val registeredPmi = mutableListOf<PartPmi>()
    private val registeredMechanisms = mutableListOf<Mechanism>()
    private val registeredContacts = mutableListOf<DeclaredContact>()
    private val shapeLines = mutableListOf<Int?>()
    private val registeredSketches = mutableListOf<SketchAssignment>()
    private val sketchLines = mutableListOf<Int?>()
    private val placementLines = mutableListOf<Int?>()
    private val expectationFailures = mutableListOf<ExpectationFailure>()
    private var expectationsEvaluated = 0
    private var expectationFailuresTruncated = false
    private var expectationBlocks = 0

    // Blocks that ended at a missing value: they count against the limit, but were not checked (ADR-0206).
    private var expectationsSkipped = 0
    private val ruleResults = mutableListOf<RuleResult>()
    private val requirements = RequirementRegistry()
    private val statements = StatementRegistry()

    // Rule packages of standards { } (ADR-0202). After `requirements`, which it marks.
    private val standards = StandardsRegistry { requirements.markRejected() }

    // Rules whose requirement has only notMeasurable(...) conditions: the only ones an attestation can act on.
    private val notMeasurableRules = HashSet<String>()

    // Raw ids of part(...) calls that failed and were not repeated successfully (ADR-0198).
    private val failedParts = LinkedHashSet<String>()

    // A failed nested call is never cleared: the outer part succeeding says nothing about the inner block.
    private val nestedFailedParts = HashSet<String>()

    // Read once at construction, inside the host's evaluation on the calling thread (ADR-0091); null elsewhere.
    private val scriptSourceName: String? = KStepScriptHost.currentSourceName()

    // Host overrides (ADR-0192), read once like the source name; grouped by part id (split at the last dot).
    private val overrides: Map<String, Map<String, Double>> =
        KStepScriptHost
            .currentParameters()
            .entries
            .groupBy { it.key.substringBeforeLast('.') }
            .mapValues { (_, entries) -> entries.associate { it.key.substringAfterLast('.') to it.value } }
    private val declaredParameters = mutableListOf<ParamInfo>()
    private val finishedParts = mutableListOf<PartSummary>()
    private var partsWithParameters = 0
    private var declaredExportTargets: List<ScriptExportTarget>? = null
    private var declaredDrawing: DrawingSpec? = null
    private val styles = java.util.IdentityHashMap<ProductDefinition, StyleAccumulator>()

    // Parts created by part(...) (ADR-0191): their definitions with the one registered shape, and the used part numbers.
    private val partDefinitions = java.util.IdentityHashMap<ProductDefinition, OcctShape>()
    private val partIds = HashSet<String>()
    private val partProducts = HashMap<String, Product>()
    private var partRunning = false
    private var partContexts: PartContexts? = null

    // Colours and layers of one part (ADR-0039), collected in any call order and applied in build().
    private class StyleAccumulator {
        var colour: StepColour? = null
        var layer: String? = null
        val faces = java.util.TreeMap<Int, Pair<StepColour?, String?>>()
        val edges = java.util.TreeMap<Int, StepColour>()
    }

    /** Registers an already-validated entity (typically the result of a builder's `getOrThrow()`). */
    fun root(entity: Any) {
        addRoot(entity)
    }

    /**
     * Experimental until 1.0. Creates one part: product, formation `"<id>-F"` (with [PartScope.revision] the revision
     * id, ADR-0232) and product definition `"<id>-D"` with
     * the shared contexts, registered as a root together with the shape the block passes to [PartScope.result]
     * (ADR-0191). What `part` registers itself is all or nothing: a failing block leaves no definition, shape,
     * parameters or reserved part number. Calls the block made on the outer builder (`root`, `shape`, `style`, ...)
     * stay if the script catches the error. Parts cannot be nested, and a part number can be used by only one product
     * anywhere in the registered product structure (`KSTEP-P-011`). Parameters declared with [PartScope.param] take the
     * host overrides for this part id (ADR-0192). A [PartScope.material] gives the part a mass, computed from the
     * volume of the shape (ADR-0194).
     */
    fun part(
        id: String,
        name: String,
        block: PartScope.() -> Unit,
    ): PartHandle {
        // Before the block runs: the line of the part(...) call itself.
        val line = ScriptCallSite.line(scriptSourceName)
        val nested = partRunning
        var scope: PartScope? = null
        var finished = false
        try {
            if (nested) {
                throw PartException(KStepPartCodes.NESTED_PART, "part(...) cannot be called inside a part block")
            }
            PartRules.requireText("part id", id, PartRules.MAX_PART_ID)
            PartRules.requireText("part name", name, PartRules.MAX_PART_NAME)
            requireFreePartId(id)
            val created =
                PartScope(
                    id,
                    overrides[id].orEmpty(),
                    partsWithParameters < ParamRules.MAX_PARTS_WITH_PARAMS,
                    requirements,
                )
            scope = created
            return runPart(id, name, line, created, block).also { finished = true }
        } finally {
            recordPartOutcome(id, finished, nested)
            // A failed part leaves no requirement behind and frees its requirement ids (ADR-0197).
            if (!finished) scope?.let { requirements.release(it.pendingRequirements) }
        }
    }

    /**
     * Declares the revision of an assembly or a raw product definition [of] (ADR-0234): the id and description of its
     * formation become its revision, shown in the bill of materials and in the title block of a drawing. With [status]
     * the STEP export of merged geometry also writes an approval that states this status; it is a statement of the
     * script author, not a signature. A definition of a `part(...)` block uses `revision(...)` inside its block instead
     * (`KSTEP-P-025`). [of] must be reachable from a `root(...)` or a sketch at the end of the `stepFile` block.
     * [approver] and [approvalDate] (`yyyy-MM-dd`, ADR-0235, `KSTEP-P-026`) need a [status]; they are personal data
     * and a statement of the script author. Experimental until 1.0.
     */
    fun revision(
        of: ProductDefinition,
        status: RevisionStatus? = null,
        approver: RevisionApprover? = null,
        approvalDate: String? = null,
    ) {
        val formation = of.formation
        val number = formation.ofProduct.id
        if (partDefinitions.keys.any { it.formation === formation }) {
            throw revisionTarget(number, "was created by part(...); use revision(...) inside the part block")
        }
        if (revisedFormations.containsKey(formation)) {
            throw PartException(
                KStepPartCodes.SECOND_REVISION,
                "product '${PartRules.shown(number)}': revision(...) may be declared only once per formation",
            )
        }
        val id = formation.id
        val description = formation.description
        PartRules.requireRevisionText("id", id, PartRules.MAX_REVISION_ID)
        description?.let { PartRules.requireRevisionText("description", it, PartRules.MAX_REVISION_DESCRIPTION) }
        if (id == "$number-F") {
            throw PartException(
                KStepPartCodes.INVALID_REVISION,
                "invalid revision id '${PartRules.shown(
                    id,
                )}': '<productId>-F' is reserved for a product without a revision",
            )
        }
        val date = PartRules.requireApproval(status, approver, approvalDate)
        val info = RevisionInfo(id, description, status, approver, date)
        registeredRevisions += DeclaredRevision(of, info, fromPart = false)
        revisedFormations[formation] = true
        status?.let { registeredRevisionStatuses += RevisionStatusAssignment(of, it, approver, date) }
    }

    private fun revisionTarget(
        number: String,
        problem: String,
    ) = PartException(KStepPartCodes.REVISION_TARGET, "product '${PartRules.shown(number)}' $problem")

    // ADR-0234: a declared revision must be part of the written structure and belong to one product definition only.
    private fun requireWalkableRevisions() {
        val declared = registeredRevisions.filter { !it.fromPart }
        if (declared.isEmpty()) return
        val emitted =
            try {
                Part21Writer.emit(validRoots + registeredSketches.map { it.productDefinition }, startId = 1)
            } catch (e: Part21WriteException) {
                throw unwalkable()
            } catch (e: Part21LimitExceededException) {
                throw unwalkable()
            }
        val definitionsOf = HashMap<Part21Value, Int>()
        emitted.instances
            .filter { it.entityName == "PRODUCT_DEFINITION" }
            .forEach { definitionsOf.merge(it.args[2], 1, Int::plus) }
        for (entry in declared) {
            val number = entry.productDefinition.formation.ofProduct.id
            val formationId =
                try {
                    emitted.idOf(entry.productDefinition)
                    emitted.idOf(entry.productDefinition.formation)
                } catch (e: NoSuchElementException) {
                    throw revisionTarget(number, "has a revision but is not part of the registered product structure")
                }
            if ((definitionsOf[Part21Value.Ref(formationId)] ?: 0) > 1) {
                throw revisionTarget(number, "has a revision that two product definitions share")
            }
        }
    }

    private fun unwalkable() =
        PartException(
            KStepPartCodes.REVISION_TARGET,
            "a revision cannot be declared: the product structure cannot be walked",
        )

    private fun recordPartOutcome(
        id: String,
        finished: Boolean,
        nested: Boolean,
    ) {
        // Keyed by the raw id: cleaned ids would let different part numbers clear each other's marker.
        if (finished) {
            if (id !in nestedFailedParts) failedParts.remove(id)
        } else if (id !in failedParts && failedParts.size >= MAX_FAILED_PARTS) {
            requirements.markRejected()
        } else {
            failedParts += id
            if (nested) nestedFailedParts += id
        }
    }

    // The evaluated results plus one not_checked result for everything a caught error left unevaluated, so that such a
    // script can never pass. "kstep#" cannot collide with the "local#" rules.
    private fun finalRuleResults(ended: Boolean = false): List<RuleResult> =
        buildList {
            // Only the evaluated results: a lost requirement has the same rule id and must never be attested.
            addAll(
                RuleStatementEvaluator.apply(
                    ruleResults,
                    notMeasurableRules,
                    statements.waivers,
                    statements.attestations,
                ),
            )
            // After the evaluator: no statement can ever act on a package result.
            addAll(standards.results())
            standards.values().forEachIndexed { index, value ->
                add(StandardValueEvaluator.valueResult(index + 1, value))
            }
            declaredParameters
                .filter { it.deviates }
                .mapIndexedNotNull { index, it -> StandardValueEvaluator.deviationResult(index + 1, it) }
                .let(::addAll)
            standards.missingValues().forEachIndexed { index, value ->
                add(StandardValueEvaluator.missingResult(index + 1, value))
            }
            requirements.lost().forEach { ref ->
                add(
                    notEvaluated(
                        "local#${ref.id}",
                        "requirement",
                        Subject("model", ref.id),
                        "its part block failed, the requirement was not evaluated",
                        ref,
                    ),
                )
            }
            failedParts.forEachIndexed { index, id ->
                add(
                    notEvaluated(
                        "kstep#failedPart/${index + 1}",
                        "model",
                        Subject("part", ReportText.line(id) ?: "part"),
                        "a part(...) call failed; what its block would have declared is unknown",
                    ),
                )
            }
            if (requirements.rejected) {
                add(
                    notEvaluated(
                        "kstep#rejectedDeclaration",
                        "model",
                        Subject("model", "script"),
                        "a requirement, expectShape, waive, attest, standards or standard declaration failed " +
                            "and was not evaluated",
                    ),
                )
            }
            if (ended) {
                add(
                    notEvaluated(
                        "kstep#scriptEnded",
                        "model",
                        Subject("model", "script"),
                        "the script ended at a value that was not delivered; " +
                            "nothing after that point was declared or checked",
                    ),
                )
            }
        }

    /**
     * ADR-0206: in a judging run a value that was not delivered ends the script with what was judged until then. Only
     * the exception that leaves `stepFile` carries the results.
     */
    internal fun attachPartialResults(e: StandardsException) {
        if (e.missing != null && requirements.judging) {
            e.addSuppressed(PartialRuleResults(finalRuleResults(ended = true)))
        }
    }

    private fun notEvaluated(
        rule: String,
        domain: String,
        subject: Subject,
        reason: String,
        requirement: RequirementRef? = null,
    ) = RuleResult(
        rule = rule,
        domain = domain,
        subject = subject,
        status = RuleStatus.NOT_CHECKED,
        reason = reason,
        requirement = requirement,
    )

    private fun runPart(
        id: String,
        name: String,
        line: Int?,
        scope: PartScope,
        block: PartScope.() -> Unit,
    ): PartHandle {
        partRunning = true
        try {
            scope.block()
        } finally {
            scope.close()
            partRunning = false
        }
        // before anything is registered, so a refused sequence leaves nothing behind (ADR-0236)
        val revision = scope.resolveRevision()
        val shape =
            scope.shape
                ?: throw PartException(
                    KStepPartCodes.MISSING_RESULT,
                    "part '${PartRules.shown(id)}': the block ended without result(...)",
                )
        // Again: the block itself may have registered raw roots or shapes.
        requireFreePartId(id)
        // Measured only when there is a material, independently of any measurement option of the caller (ADR-0194).
        val mass = PartMass.of(scope.material) { shape.measurement }
        val subject = partSubject(id, name)
        val results = scope.pendingRequirements.map { evaluateRequirement(it, subject, shape, mass) }
        val definition = newPartDefinition(id, name, revision)
        ruleResults += results
        validRoots += definition
        registeredShapes += ShapeAssignment(definition, shape, scope.shapeName)
        revision?.status?.let {
            registeredRevisionStatuses +=
                RevisionStatusAssignment(definition, it, revision.approver, revision.approvalDate)
        }
        revision?.let {
            registeredRevisions += DeclaredRevision(definition, it, fromPart = true)
            revisedFormations[definition.formation] = true
            if (it.earlier.isNotEmpty()) registeredRevisionSequences += RevisionSequence(definition, it.earlier)
        }
        shapeLines += line
        partDefinitions[definition] = shape
        partIds += id
        partProducts[id] = definition.formation.ofProduct
        val parameters = scope.parameters()
        if (parameters.isNotEmpty()) partsWithParameters++
        declaredParameters += parameters
        val history = scope.history()
        finishedParts += PartSummary(id, name, history, scope.material, mass, scope.purchased, revision)
        return PartHandle(definition, shape, history, parameters, scope.material, mass)
    }

    // ADR-0192: the early checks see only product definitions. Walk everything registered and refuse any second product
    // instance with a part's number, however it is reached. By identity, like Part21Writer deduplicates.
    private fun requireUniquePartNumbers() {
        val pending = ArrayDeque<Any>()
        pending.addAll(validRoots)
        registeredShapes.forEach { pending.add(it.productDefinition) }
        registeredSketches.forEach { pending.add(it.productDefinition) }
        registeredPlacements.forEach { pending.add(it.usage) }
        registeredUsageStyles.forEach { pending.add(it.usage) }
        val visited = java.util.IdentityHashMap<Any, Unit>()
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (visited.put(node, Unit) != null) continue
            when (node) {
                is Product -> {
                    val own = partProducts[node.id]
                    if (own != null && own !== node) throw duplicatePart(node.id)
                }
                is ProductDefinition -> pending.add(node.formation)
                is ProductDefinitionFormation -> pending.add(node.ofProduct)
                is NextAssemblyUsageOccurrence -> {
                    pending.add(node.relatingProductDefinition)
                    pending.add(node.relatedProductDefinition)
                }
                is ProductDefinitionOccurrence -> node.definition?.let { pending.add(it) }
                is NameAttribute -> pending.add(node.namedItem)
                is DescriptionAttribute -> pending.add(node.describedItem)
                is IdAttribute -> pending.add(node.identifiedItem)
            }
        }
    }

    private fun requireFreePartId(id: String) {
        val used =
            id in partIds ||
                validRoots.any { it is ProductDefinition && it.formation.ofProduct.id == id } ||
                registeredShapes.any { it.productDefinition.formation.ofProduct.id == id }
        if (used) throw duplicatePart(id)
    }

    private fun duplicatePart(id: String) =
        PartException(KStepPartCodes.DUPLICATE_PART, "part number '${PartRules.shown(id)}' is already used")

    private fun newPartDefinition(
        id: String,
        partName: String,
        revision: RevisionInfo?,
    ): ProductDefinition {
        val contexts = partContexts ?: newPartContexts().also { partContexts = it }
        val partProduct =
            product(id) {
                name = partName
                frameOfReference = setOf(contexts.product)
            }.getOrThrow()
        val partFormation =
            productDefinitionFormation(revision?.id ?: "$id-F") {
                ofProduct = partProduct
                description = revision?.description
            }.getOrThrow()
        return productDefinition("$id-D") {
            formation = partFormation
            frameOfReference = contexts.definition
        }.getOrThrow()
    }

    private fun newPartContexts(): PartContexts {
        val application = applicationContext { application = "configuration control" }.getOrThrow()
        val productCtx =
            productContext {
                name = "engineering"
                frameOfReference = application
                disciplineType = "mechanical"
            }.getOrThrow()
        val definitionCtx =
            productDefinitionContext {
                name = "engineering"
                frameOfReference = application
                lifeCycleStage = "design"
            }.getOrThrow()
        return PartContexts(productCtx, definitionCtx)
    }

    // A definition created by part(...) is already a root; a foreign one must not reuse a part number.
    private fun addRoot(entity: Any) {
        if (entity is ProductDefinition && partIds.isNotEmpty()) {
            if (partDefinitions.containsKey(entity)) return
            val number = entity.formation.ofProduct.id
            if (number in partIds) throw duplicatePart(number)
        }
        validRoots += entity
    }

    // True when the part-owned definition is registered again with its own shape: then only the style applies.
    private fun isRegisteredPartShape(
        productDefinition: ProductDefinition,
        shape: OcctShape,
    ): Boolean {
        if (partIds.isEmpty()) return false
        val number = productDefinition.formation.ofProduct.id
        val own = partDefinitions[productDefinition]
        if (own == null) {
            if (number in partIds) throw duplicatePart(number)
            return false
        }
        if (own !== shape) {
            throw PartException(
                KStepPartCodes.SECOND_SHAPE,
                "part '${PartRules.shown(number)}' already has a shape; part(...) registered it",
            )
        }
        return true
    }

    /**
     * Registers a [ShapeAssignment] on [KStepModel.shapes] — the geometry channel `kstep render`
     * reads (see [KStepModel.hasGeometry]). Deliberately does NOT also add [assignment] (or its
     * [ShapeAssignment.shape]) to `roots`: `Part21Writer.write` has no entity type for geometry
     * today, so a script that wants both a Part-21 export AND a rendered preview must call both
     * `root(...)` (for its AP242 product structure) and `shape(...)` (for the preview) — see
     * `kstep export`'s stderr warning when `shapes` is non-empty, added alongside this in the
     * same wave.
     */
    fun shape(assignment: ShapeAssignment) {
        if (isRegisteredPartShape(assignment.productDefinition, assignment.shape)) {
            applyStyle(assignment.productDefinition, assignment.style)
            return
        }
        registeredShapes += assignment.copy(style = ShapeStyle.NONE)
        shapeLines += ScriptCallSite.line(scriptSourceName)
        applyStyle(assignment.productDefinition, assignment.style)
    }

    /**
     * Checks measured properties of [shape] (ADR-0188): volume, area, bounding box, centroid, validity. The shape is
     * measured immediately (so it may be closed afterwards); failures are collected and the script fails at the end of
     * the `stepFile` block with `KSTEP-S-020`, naming every failed check with the measured and the expected value.
     * At most 256 checks per script.
     */
    fun expectShape(
        shape: OcctShape,
        label: String = "",
        block: ShapeExpectationsBuilder.() -> Unit,
    ) {
        try {
            evaluateExpectations(shape, label, block)
        } catch (e: Throwable) {
            // Also when the script catches the error: these checks are missing from the results (ADR-0198).
            requirements.markRejected()
            throw e
        }
    }

    private fun evaluateExpectations(
        shape: OcctShape,
        label: String,
        block: ShapeExpectationsBuilder.() -> Unit,
    ) {
        val builder = ShapeExpectationsBuilder()
        var missing: MissingStandardValue? = null
        try {
            builder.block()
        } catch (e: StandardsException) {
            // ADR-0206: the checks declared before the missing value are still judged.
            missing = e.missing?.takeIf { requirements.judging } ?: throw e
        }
        val checks = builder.checks.toList()
        // Numbered per call, also for an empty block, so that the rule ids follow the source (ADR-0197).
        val blockNumber = ++expectationBlocks
        if (checks.isEmpty() && missing == null) return
        val counted = expectationsEvaluated + expectationsSkipped + checks.size + if (missing == null) 0 else 1
        require(counted <= ExpectationLimits.MAX_CHECKS) {
            "expectShape: at most ${ExpectationLimits.MAX_CHECKS} checks per script"
        }
        val line = ScriptCallSite.line(scriptSourceName)
        var measurement: ShapeMeasurement? = null
        var reason: String? = null
        if (checks.isNotEmpty()) {
            try {
                measurement = shape.measurement
            } catch (e: RuntimeException) {
                reason = "shape could not be measured: ${e::class.simpleName}"
            }
        }
        expectationsEvaluated += checks.size
        val subject = expectationSubject(blockNumber, label, scriptSourceName, line)
        for (check in checks) {
            val failure =
                ShapeExpectationEvaluator.evaluate(label, line, measurement, reason, listOf(check)).singleOrNull()
            ruleResults += expectationRuleResult(blockNumber, subject, check, failure, measurement, reason)
            if (failure == null) continue
            if (expectationFailures.size < ExpectationLimits.MAX_FAILURES) {
                expectationFailures += failure
            } else {
                expectationFailuresTruncated = true
            }
        }
        missing?.let {
            expectationsSkipped++
            ruleResults += missingExpectationResult(blockNumber, subject, it)
        }
    }

    /**
     * Declares a requirement and evaluates it at once against [shape] (ADR-0197). A violated or not measurable
     * requirement does not end the script; it is recorded in [KStepModel.ruleResults]. Inside a `part` block without
     * `shape =` the requirement of the part applies instead. Experimental until 1.0.
     *
     * With `shape =` inside a `part` block this is a requirement of the outer builder: its subject is the shape, it is
     * evaluated at once, it has no mass, and its id is not freed when the part fails.
     */
    fun requirement(
        id: String,
        text: String,
        source: String? = null,
        shape: OcctShape? = null,
        block: RequirementScope.() -> Unit,
    ) {
        val pending = requirements.declare(id, text, source, block)
        ruleResults += evaluateRequirement(pending, shapeSubject(pending.ref.id, shape != null), shape, null)
    }

    /**
     * Records an exception for the violated requirement [rule] (`local#<id>`, as `kstep verify` shows it), from the day
     * [on] up to and including [until] (`YYYY-MM-DD`; without [until] there is no end date). It never changes a status:
     * an effective waiver gives the verdict `passed_with_waivers`, an expired or not yet valid one leaves `violated`.
     * Without a violated result to act on it shows up as `kstep#unusedWaiver/<n>`. A statement of the script author,
     * not a signature (ADR-0200). Experimental until 1.0.
     */
    fun waive(
        rule: String,
        reason: String,
        by: String,
        on: String,
        until: String? = null,
    ) {
        declaring { statements.waive(rule, reason, by, on, until) }
    }

    /**
     * States that the requirement [rule] (`local#<id>`) is fulfilled, with the file [evidence] (relative to the script,
     * rules of [inputFile]) whose SHA-256 must be [sha256]. It acts only on a requirement whose conditions are all
     * `notMeasurable(...)`; the result is then `satisfied` and marked as stated, not measured. Without such a result it
     * shows up as `kstep#unusedAttestation/<n>`. A statement of the script author, not a signature (ADR-0200).
     * Experimental until 1.0.
     */
    fun attest(
        rule: String,
        by: String,
        on: String,
        evidence: String,
        sha256: String,
    ) {
        declaring { statements.attest(rule, by, on, evidence, sha256) }
    }

    /**
     * Names the rule packages of the project for one [jurisdiction] (for example `DE`) and one [sector] (for example
     * `machinery`), at most once per script (ADR-0202). The packages are loaded and listed, but none of their rules is
     * checked. Also reachable from inside `part { }`. Experimental until 1.0.
     */
    fun standards(
        jurisdiction: String,
        sector: String,
        block: StandardsScope.() -> Unit,
    ) {
        declaring { standards.declare(jurisdiction, sector, block) }
    }

    /**
     * Reads one value of a table of a loaded rule package (ADR-0203): the cell of [column] in the row of [table] of
     * [packageId] whose key cells are [row], given as named pairs such as `"size" to "A1"`. Names and cells must match
     * exactly, [unit] must be the unit of the column, nothing is converted, rounded or interpolated. The package must
     * have been loaded before with `standards { use(...) }`. No rule is checked. Also reachable from inside
     * `part { }`. Experimental until 1.0.
     */
    fun standard(
        packageId: String,
        table: String,
        vararg row: Pair<String, String>,
        column: String,
        unit: String,
    ): StandardValue =
        try {
            standards.lookup(packageId, table, row.toList(), column, unit)
        } catch (e: Throwable) {
            // ADR-0206: a missing value is already held by the registry as its own result.
            if ((e as? StandardsException)?.missing == null) requirements.markRejected()
            throw e
        }

    // Also when the script catches the error: something was not recorded, so the script cannot pass.
    private inline fun <T> declaring(declare: () -> T): T {
        try {
            return declare()
        } catch (e: Throwable) {
            requirements.markRejected()
            throw e
        }
    }

    private fun evaluateRequirement(
        pending: PendingRequirement,
        subject: Subject,
        shape: OcctShape?,
        mass: PartMass?,
    ): RuleResult {
        // Set or removed every time: an id can be declared again after a failed part.
        val rule = "local#${pending.ref.id}"
        val conditions = pending.conditions
        if (conditions.isNotEmpty() && conditions.all { it is RequirementCondition.Manual }) {
            notMeasurableRules += rule
        } else {
            notMeasurableRules -= rule
        }
        var measurement: ShapeMeasurement? = null
        var problem: String? = null
        if (shape != null && pending.conditions.any { it.needsMeasurement() }) {
            try {
                measurement = shape.measurement
            } catch (e: RuntimeException) {
                problem = "shape could not be measured: ${e::class.simpleName}"
            }
        }
        return RequirementEvaluator.evaluate(pending.ref, subject, pending.conditions, measurement, problem, mass)
    }

    /**
     * Registers the curves of one solved sketch for wireframe export (ADR-0130). A snapshot: later drags create a new
     * [SolvedSketch], so pass the current one. Never adds a `roots` entry. Several sketches may be registered; each
     * becomes one product of its own, and they may be combined with `shape(...)` and `root(...)` (ADR-0132).
     */
    fun sketchShape(assignment: SketchAssignment) {
        registeredSketches += assignment
        sketchLines += ScriptCallSite.line(scriptSourceName)
    }

    /** Convenience overload: snapshots [solved] via `solved.curves()`. */
    fun sketchShape(
        productDefinition: ProductDefinition,
        solved: SolvedSketch,
        shapeName: String = "",
    ) {
        sketchShape(
            SketchAssignment(productDefinition, solved.curves(), shapeName, degreesOfFreedom = solved.degreesOfFreedom),
        )
    }

    /** Convenience overload: builds a [ShapeAssignment] from its two required parts inline,
     *  matching [ShapeAssignment]'s own constructor shape. */
    fun shape(
        productDefinition: ProductDefinition,
        shape: OcctShape,
        shapeName: String = "",
        colour: StepColour? = null,
        layer: String? = null,
    ) {
        if (!isRegisteredPartShape(productDefinition, shape)) {
            registeredShapes += ShapeAssignment(productDefinition, shape, shapeName)
            shapeLines += ScriptCallSite.line(scriptSourceName)
        }
        if (colour != null || layer != null) style(productDefinition, colour, layer)
    }

    /**
     * Gives the part of [productDefinition] a [colour] and/or a [layer] in the exported STEP file (ADR-0039). An
     * annotation on the result, not a shape operation. May be called before or after [shape]; the product definition
     * must have a shape by the end of the `stepFile` block. A second colour or a second layer for the same part is an
     * error (`KSTEP-S-014`).
     */
    fun style(
        productDefinition: ProductDefinition,
        colour: StepColour? = null,
        layer: String? = null,
    ) {
        layer?.let { LayerNames.require(it) }
        val acc = styles.getOrPut(productDefinition) { StyleAccumulator() }
        if (colour != null) {
            if (acc.colour != null) throw conflict("part '${productDefinition.id}' already has a colour")
            acc.colour = colour
        }
        if (layer != null) {
            if (acc.layer != null) throw conflict("part '${productDefinition.id}' already has a layer")
            acc.layer = layer
        }
    }

    /**
     * Gives the faces [faces] resolves to a [colour] and/or a [layer] (ADR-0039). The selector is resolved right away
     * against the shape already registered for [productDefinition] and never guesses: no match or a count different
     * from [expected] fails with `KSTEP-S-011` and the candidate list. Because the script is evaluated again on every
     * rebuild, `Faces.atMax(Direction3.Z)` keeps meaning the top face when a dimension changes. A face can get a colour
     * and a layer once each (`KSTEP-S-014`).
     */
    fun styleFaces(
        productDefinition: ProductDefinition,
        faces: FaceSelector,
        colour: StepColour? = null,
        layer: String? = null,
        expected: Int? = null,
    ) {
        if (colour == null && layer == null) {
            throw StyleException(StyleErrorKind.CONFLICT, "styleFaces needs a colour or a layer")
        }
        layer?.let { LayerNames.require(it) }
        val assignment =
            registeredShapes.lastOrNull { it.productDefinition === productDefinition }
                ?: throw StyleException(
                    StyleErrorKind.TARGET,
                    "styleFaces: product definition '${productDefinition.id}' has no shape yet; call shape(...) first",
                )
        val indices = OcctKernel.selectFaces(assignment.shape, faces, expected)
        val acc = styles.getOrPut(productDefinition) { StyleAccumulator() }
        for (index in indices) {
            val (oldColour, oldLayer) = acc.faces[index] ?: (null to null)
            if (colour != null && oldColour != null) throw conflict("face $index already has a colour")
            if (layer != null && oldLayer != null) throw conflict("face $index already has a layer")
            acc.faces[index] = (colour ?: oldColour) to (layer ?: oldLayer)
        }
    }

    /**
     * Gives the edges of the shape of [productDefinition] that match [edges] an (opaque) colour (ADR-0042). The
     * selector resolves geometrically, like for [styleFaces]; an empty result or a count different from [expected]
     * fails with `KSTEP-S-011` listing the candidates. An edge can get a colour once (`KSTEP-S-014`); a transparent
     * colour is refused with `KSTEP-S-012` because the STEP curve style has no transparency.
     */
    fun styleEdges(
        productDefinition: ProductDefinition,
        edges: EdgeSelector,
        colour: StepColour,
        expected: Int? = null,
    ) {
        if (!colour.isOpaque) {
            throw StyleException(
                StyleErrorKind.INVALID_COLOUR,
                "styleEdges: edge colours cannot be transparent (CURVE_STYLE has no transparency), alpha was ${colour.a}",
            )
        }
        val assignment =
            registeredShapes.lastOrNull { it.productDefinition === productDefinition }
                ?: throw StyleException(
                    StyleErrorKind.TARGET,
                    "styleEdges: product definition '${productDefinition.id}' has no shape yet; call shape(...) first",
                )
        val indices = OcctKernel.selectEdges(assignment.shape, edges, expected)
        val acc = styles.getOrPut(productDefinition) { StyleAccumulator() }
        for (index in indices) {
            if (acc.edges.containsKey(index)) throw conflict("edge $index already has a colour")
            acc.edges[index] = colour
        }
    }

    /**
     * Attaches semantic AP242 PMI to the part of [productDefinition] (ADR-0164, waves 6a to 6e): datum letters on planar
     * faces, the linear distance between two parallel planar faces, diameter, radius and width with a plus/minus tolerance,
     * the form tolerances flatness, cylindricity and straightness, and parallelism, perpendicularity and position with a
     * datum system (whose datums must be defined in this or an earlier block of the part). Faces are selected geometrically
     * against the shape registered last for the part and never guessed: no match or more than one match fails with
     * `KSTEP-S-011`. The nominal distance is computed from the geometry. The block is an annotation on the result, no shape
     * operation; call it after the final `shape(...)` of the part. A second block for the same part is merged.
     */
    fun pmi(
        productDefinition: ProductDefinition,
        block: PmiScope.() -> Unit,
    ) {
        val assignment =
            registeredShapes.lastOrNull { it.productDefinition === productDefinition }
                ?: throw PmiException(
                    PmiErrorKind.TARGET,
                    "pmi: product definition '${productDefinition.id}' has no shape yet; call shape(...) first",
                )
        val scope = PmiScope(assignment.shape)
        scope.block()
        val old = registeredPmi.indexOfFirst { it.productDefinition === productDefinition }
        val previous = if (old >= 0) registeredPmi[old] else null
        if (previous != null && previous.shape !== assignment.shape) {
            throw PmiException(
                PmiErrorKind.TARGET,
                "pmi: the shape of '${productDefinition.id}' was replaced after its first pmi block; declare pmi after the final shape(...)",
            )
        }
        val merged =
            PartPmi(
                productDefinition,
                assignment.shape,
                previous?.datums.orEmpty() + scope.datums,
                previous?.distances.orEmpty() + scope.distances,
                previous?.sizes.orEmpty() + scope.sizes,
                previous?.forms.orEmpty() + scope.forms,
                previous?.datumTolerances.orEmpty() + scope.datumTolerances,
            )
        if (old >= 0) registeredPmi[old] = merged else registeredPmi += merged
    }

    private fun conflict(message: String) = StyleException(StyleErrorKind.CONFLICT, message)

    private fun applyStyle(
        productDefinition: ProductDefinition,
        style: ShapeStyle,
    ) {
        if (style.isEmpty) return
        style(productDefinition, style.colour, style.layer)
        for (face in style.faces) {
            val acc = styles.getOrPut(productDefinition) { StyleAccumulator() }
            val (oldColour, oldLayer) = acc.faces[face.faceIndex] ?: (null to null)
            if (face.colour != null && oldColour != null) throw conflict("face ${face.faceIndex} already has a colour")
            if (face.layer != null && oldLayer != null) throw conflict("face ${face.faceIndex} already has a layer")
            acc.faces[face.faceIndex] = (face.colour ?: oldColour) to (face.layer ?: oldLayer)
        }
        for (edge in style.edges) {
            val acc = styles.getOrPut(productDefinition) { StyleAccumulator() }
            if (acc.edges.containsKey(edge.edgeIndex)) throw conflict("edge ${edge.edgeIndex} already has a colour")
            acc.edges[edge.edgeIndex] = edge.colour
        }
    }

    /**
     * Gives one placed occurrence, the component of [usage], its own [colour] in the exported STEP file (ADR-0044). The
     * colour belongs to the usage, like [place]: one part used twice can be red once and blue once, whatever colour the part
     * itself has. The colour may be translucent (Welle Y, alpha < 1; an alpha outside 0..1 or not finite is refused by
     * [StepColour] with `KSTEP-S-012`); a second colour for the same usage is `KSTEP-S-014`. The
     * usage must be registered via `root(...)` and its child must have a shape of its own or carry shapes below it,
     * otherwise the export fails closed. The child may also be a sketch product (ADR-0144); its colour must then be
     * opaque (a STEP curve style has no transparency) and sketches below a coloured sub-assembly stay uncoloured. The child may be a sub-assembly (ADR-0046): the colour then applies to every
     * part below that occurrence, and the colour of a part or of an inner occurrence wins over it (ADR-0046 D5). It takes
     * effect in `kstep export`; `kstep render` draws it as well (ADR-0045), translucent where alpha < 1.
     */
    fun styleInstance(
        usage: NextAssemblyUsageOccurrence,
        colour: StepColour,
    ) {
        if (registeredUsageStyles.any { it.usage === usage }) {
            throw conflict("assembly usage '${usage.id}' already has an instance colour")
        }
        registeredUsageStyles += UsageStyle(usage, colour)
    }

    /** [styleInstance] for a raw [ValidationResult]: an invalid usage contributes its violations instead of aborting the script. */
    fun styleInstance(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        colour: StepColour,
    ) {
        when (usage) {
            is ValidationResult.Valid -> styleInstance(usage.value, colour)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    /**
     * Names an effectivity of an assembly usage (ADR-0237). [id] is a name only: kSTEP neither interprets it nor states a
     * date, serial number or lot (see [datedEffectivity], [serialEffectivity], [lotEffectivity]). Several different ids
     * per usage are allowed (`KSTEP-P-028`). It takes effect in `kstep export` when geometry is merged, and the usage
     * must be registered via `root(...)`. Experimental until 1.0.
     */
    fun effectivity(
        usage: NextAssemblyUsageOccurrence,
        id: String,
    ) {
        PartRules.requireEffectivityId(id)
        registerEffectivity(usage, id, null)
    }

    /** [effectivity] for a raw [ValidationResult]: an invalid usage contributes its violations instead of aborting the script. */
    fun effectivity(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        id: String,
    ) {
        when (usage) {
            is ValidationResult.Valid -> effectivity(usage.value, id)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    /**
     * States an effectivity with a date range (ADR-0237): at least one of [from] and [until] as `yyyy-MM-dd`, year 1582
     * to 9999, [from] not after [until]. The dates are stated as given; kSTEP takes no date from the system clock and
     * does not evaluate them. Otherwise as [effectivity]. Experimental until 1.0.
     */
    fun datedEffectivity(
        usage: NextAssemblyUsageOccurrence,
        id: String,
        from: String? = null,
        until: String? = null,
    ) {
        PartRules.requireEffectivityId(id)
        registerEffectivity(usage, id, PartRules.requireEffectivityDates(from, until))
    }

    /** [datedEffectivity] for a raw [ValidationResult]. */
    fun datedEffectivity(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        id: String,
        from: String? = null,
        until: String? = null,
    ) {
        when (usage) {
            is ValidationResult.Valid -> datedEffectivity(usage.value, id, from, until)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    /**
     * States an effectivity for serial numbers (ADR-0237): [from] and optionally [to], texts like [id]. Where both are
     * plain digits, [from] must not be the larger number; other texts are not interpreted. Otherwise as [effectivity].
     * Experimental until 1.0.
     */
    fun serialEffectivity(
        usage: NextAssemblyUsageOccurrence,
        id: String,
        from: String,
        to: String? = null,
    ) {
        PartRules.requireEffectivityId(id)
        registerEffectivity(usage, id, PartRules.requireSerialNumbers(from, to))
    }

    /** [serialEffectivity] for a raw [ValidationResult]. */
    fun serialEffectivity(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        id: String,
        from: String,
        to: String? = null,
    ) {
        when (usage) {
            is ValidationResult.Valid -> serialEffectivity(usage.value, id, from, to)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    /**
     * States an effectivity for a lot (ADR-0237): [lot] is a text like [id], [size] the number of pieces from 1 to
     * [UsageEffectivity.MAX_LOT_SIZE]. Otherwise as [effectivity]. Experimental until 1.0.
     */
    fun lotEffectivity(
        usage: NextAssemblyUsageOccurrence,
        id: String,
        lot: String,
        size: Int,
    ) {
        PartRules.requireEffectivityId(id)
        registerEffectivity(usage, id, PartRules.requireLot(lot, size))
    }

    /** [lotEffectivity] for a raw [ValidationResult]. */
    fun lotEffectivity(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        id: String,
        lot: String,
        size: Int,
    ) {
        when (usage) {
            is ValidationResult.Valid -> lotEffectivity(usage.value, id, lot, size)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    // ids are unique per usage across all kinds, and the limits count all of them
    private fun registerEffectivity(
        usage: NextAssemblyUsageOccurrence,
        id: String,
        range: EffectivityRange?,
    ) {
        if (registeredEffectivities.size >= UsageEffectivity.MAX_TOTAL) {
            throw PartRules.invalidEffectivity("more than ${UsageEffectivity.MAX_TOTAL} effectivities")
        }
        val ids = effectivityIds.getOrPut(usage) { LinkedHashSet() }
        if (id in ids) {
            throw PartRules.invalidEffectivity(
                "assembly usage '${PartRules.shown(usage.id)}' already has the effectivity '${PartRules.shown(id)}'",
            )
        }
        if (ids.size >= UsageEffectivity.MAX_PER_USAGE) {
            throw PartRules.invalidEffectivity(
                "assembly usage '${PartRules.shown(usage.id)}' has more than " +
                    "${UsageEffectivity.MAX_PER_USAGE} effectivities",
            )
        }
        ids.add(id)
        registeredEffectivities += UsageEffectivity(usage, id, range)
    }

    /**
     * Declares a product concept (ADR-0238): what is offered, to which [marketSegment]. It needs at least one
     * [configurationItem] (`KSTEP-P-029`), otherwise it would be lost. Texts are stated as given. Experimental until 1.0.
     */
    fun productConcept(
        id: String,
        name: String,
        marketSegment: String,
        description: String? = null,
    ): ProductConcept {
        PartRules.requireConfigurationText("product concept id", id, ConfigurationItem.MAX_ID_CHARS)
        PartRules.requireConfigurationText("product concept name", name, ConfigurationItem.MAX_TEXT_CHARS)
        PartRules.requireConfigurationText("market segment", marketSegment, ConfigurationItem.MAX_SEGMENT_CHARS)
        description?.let {
            PartRules.requireConfigurationText("product concept description", it, ConfigurationItem.MAX_TEXT_CHARS)
        }
        if (registeredConcepts.size >= ConfigurationItem.MAX_ITEMS) {
            throw PartRules.invalidConfiguration("more than ${ConfigurationItem.MAX_ITEMS} product concepts")
        }
        if (!conceptIds.add(id)) {
            throw PartRules.invalidConfiguration("product concept '${PartRules.shown(id)}' is declared twice")
        }
        val concept = ProductConcept(id, name, marketSegment, description)
        registeredConcepts[concept] = true
        return concept
    }

    /**
     * Declares a configuration of [concept] with the revisions that are its designs (ADR-0238, `KSTEP-P-029`): the
     * formation of every entry of [designs] is written. It takes effect in `kstep export` when geometry is merged; every
     * design must be part of the registered product structure at the end of the `stepFile` block. Nothing is selected
     * or filtered by it. Experimental until 1.0.
     */
    fun configurationItem(
        concept: ProductConcept,
        id: String,
        name: String,
        designs: List<ProductDefinition>,
        description: String? = null,
        purpose: String? = null,
    ) {
        PartRules.requireConfigurationText("configuration item id", id, ConfigurationItem.MAX_ID_CHARS)
        PartRules.requireConfigurationText("configuration item name", name, ConfigurationItem.MAX_TEXT_CHARS)
        description?.let {
            PartRules.requireConfigurationText("configuration item description", it, ConfigurationItem.MAX_TEXT_CHARS)
        }
        purpose?.let {
            PartRules.requireConfigurationText("configuration item purpose", it, ConfigurationItem.MAX_TEXT_CHARS)
        }
        val shownId = PartRules.shown(id)
        if (!registeredConcepts.containsKey(concept)) {
            throw PartRules.invalidConfiguration(
                "configuration item '$shownId': the product concept was not declared in this stepFile",
            )
        }
        if (registeredConfigurations.size >= ConfigurationItem.MAX_ITEMS) {
            throw PartRules.invalidConfiguration("more than ${ConfigurationItem.MAX_ITEMS} configuration items")
        }
        if (id in configurationIds) {
            throw PartRules.invalidConfiguration("configuration item '$shownId' is declared twice")
        }
        if (designs.size > ConfigurationItem.MAX_DESIGNS_PER_ITEM) {
            throw PartRules.invalidConfiguration(
                "configuration item '$shownId' has more than ${ConfigurationItem.MAX_DESIGNS_PER_ITEM} designs",
            )
        }
        val copy = designs.toList()
        if (copy.isEmpty()) throw PartRules.invalidConfiguration("configuration item '$shownId' has no design")
        val formations = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
        for (design in copy) {
            if (formations.put(design.formation, true) != null) {
                throw PartRules.invalidConfiguration("configuration item '$shownId' names one revision twice")
            }
        }
        if (configurationDesigns + copy.size > ConfigurationItem.MAX_DESIGNS_TOTAL) {
            throw PartRules.invalidConfiguration(
                "more than ${ConfigurationItem.MAX_DESIGNS_TOTAL} configuration designs",
            )
        }
        configurationDesigns += copy.size
        configurationIds.add(id)
        usedConcepts[concept] = true
        registeredConfigurations += ConfigurationItem(concept, id, name, copy, description, purpose)
    }

    /**
     * Declares a change request (ADR-0239, `KSTEP-P-030`) that names the revisions of [revisions]: the formation of
     * every entry is written. [requester] is the initiator; it is personal data, written unencrypted, and a statement of
     * the script author. It takes effect in `kstep export` when geometry is merged; every revision must be part of the
     * registered product structure at the end of the `stepFile` block. Nothing is approved, executed or tracked.
     * Experimental until 1.0.
     */
    fun changeRequest(
        id: String,
        description: String,
        revisions: List<ProductDefinition>,
        requester: ChangeRequester? = null,
    ): ChangeRequest {
        PartRules.requireChangeText("change request id", id, ChangeRequest.MAX_ID_CHARS)
        PartRules.requireChangeText("change request description", description, ChangeRequest.MAX_TEXT_CHARS)
        requester?.let { PartRules.requireRequester(it) }
        val shownId = PartRules.shown(id)
        if (registeredChangeRequests.size >= ChangeRequest.MAX_REQUESTS) {
            throw PartRules.invalidChange("more than ${ChangeRequest.MAX_REQUESTS} change requests")
        }
        if (id in changeRequestIds) {
            throw PartRules.invalidChange("change request '$shownId' is declared twice")
        }
        if (revisions.size > ChangeRequest.MAX_REVISIONS_PER_REQUEST) {
            throw PartRules.invalidChange(
                "change request '$shownId' names more than ${ChangeRequest.MAX_REVISIONS_PER_REQUEST} revisions",
            )
        }
        val copy = revisions.toList()
        if (copy.isEmpty()) throw PartRules.invalidChange("change request '$shownId' names no revision")
        val formations = java.util.IdentityHashMap<ProductDefinitionFormation, Boolean>()
        for (revision in copy) {
            if (formations.put(revision.formation, true) != null) {
                throw PartRules.invalidChange("change request '$shownId' names one revision twice")
            }
        }
        if (changeRevisions + copy.size > ChangeRequest.MAX_REVISIONS_TOTAL) {
            throw PartRules.invalidChange(
                "more than ${ChangeRequest.MAX_REVISIONS_TOTAL} revisions in change requests",
            )
        }
        val request = ChangeRequest(id, description, copy, requester)
        changeRevisions += copy.size
        changeRequestIds.add(id)
        registeredChanges[request] = true
        registeredChangeRequests += request
        return request
    }

    /**
     * Declares a change order (ADR-0239, `KSTEP-P-030`) that names change requests of this `stepFile`. The id is
     * written as the name of an action directive. Experimental until 1.0.
     */
    fun changeOrder(
        id: String,
        requests: List<ChangeRequest>,
        description: String? = null,
    ) {
        PartRules.requireChangeText("change order id", id, ChangeRequest.MAX_ID_CHARS)
        description?.let {
            PartRules.requireChangeText("change order description", it, ChangeRequest.MAX_TEXT_CHARS)
        }
        val shownId = PartRules.shown(id)
        if (registeredChangeOrders.size >= ChangeOrder.MAX_ORDERS) {
            throw PartRules.invalidChange("more than ${ChangeOrder.MAX_ORDERS} change orders")
        }
        if (id in changeOrderIds) {
            throw PartRules.invalidChange("change order '$shownId' is declared twice")
        }
        if (requests.size > ChangeOrder.MAX_REQUESTS_PER_ORDER) {
            throw PartRules.invalidChange(
                "change order '$shownId' names more than ${ChangeOrder.MAX_REQUESTS_PER_ORDER} requests",
            )
        }
        val copy = requests.toList()
        if (copy.isEmpty()) throw PartRules.invalidChange("change order '$shownId' names no request")
        val named = java.util.IdentityHashMap<ChangeRequest, Boolean>()
        for (request in copy) {
            if (!registeredChanges.containsKey(request)) {
                throw PartRules.invalidChange(
                    "change order '$shownId': a change request was not declared in this stepFile",
                )
            }
            if (named.put(request, true) != null) {
                throw PartRules.invalidChange("change order '$shownId' names one request twice")
            }
        }
        if (changeOrderRequests + copy.size > ChangeOrder.MAX_REQUESTS_TOTAL) {
            throw PartRules.invalidChange("more than ${ChangeOrder.MAX_REQUESTS_TOTAL} requests in change orders")
        }
        changeOrderRequests += copy.size
        changeOrderIds.add(id)
        registeredChangeOrders += ChangeOrder(id, copy, description)
    }

    // ADR-0239: every named revision must be part of the written structure.
    private fun requireWalkableChanges() {
        if (registeredChangeRequests.isEmpty()) return
        val emitted =
            try {
                Part21Writer.emit(validRoots + registeredSketches.map { it.productDefinition }, startId = 1)
            } catch (e: Part21WriteException) {
                throw unwalkableChange()
            } catch (e: Part21LimitExceededException) {
                throw unwalkableChange()
            }
        for (request in registeredChangeRequests) {
            for (revision in request.revisions) {
                try {
                    emitted.idOf(revision)
                    emitted.idOf(revision.formation)
                } catch (e: NoSuchElementException) {
                    throw PartRules.invalidChange(
                        "change request '${PartRules.shown(request.id)}': the revision of product " +
                            "'${PartRules.shown(revision.formation.ofProduct.id)}' is not part of the registered " +
                            "product structure",
                    )
                }
            }
        }
    }

    private fun unwalkableChange() =
        PartRules.invalidChange("the product structure of the change requests cannot be written")

    // ADR-0238: a concept without an item would be lost, and every design must be part of the written structure.
    private fun requireWalkableConfigurations() {
        for (concept in registeredConcepts.keys) {
            if (!usedConcepts.containsKey(concept)) {
                throw PartRules.invalidConfiguration(
                    "product concept '${PartRules.shown(concept.id)}' has no configuration item",
                )
            }
        }
        if (registeredConfigurations.isEmpty()) return
        val emitted =
            try {
                Part21Writer.emit(validRoots + registeredSketches.map { it.productDefinition }, startId = 1)
            } catch (e: Part21WriteException) {
                throw unwalkableConfiguration()
            } catch (e: Part21LimitExceededException) {
                throw unwalkableConfiguration()
            }
        for (item in registeredConfigurations) {
            for (design in item.designs) {
                try {
                    emitted.idOf(design)
                    emitted.idOf(design.formation)
                } catch (e: NoSuchElementException) {
                    throw PartRules.invalidConfiguration(
                        "configuration item '${PartRules.shown(item.id)}': the design of product " +
                            "'${PartRules.shown(design.formation.ofProduct.id)}' is not part of the registered " +
                            "product structure",
                    )
                }
            }
        }
    }

    private fun unwalkableConfiguration() =
        PartRules.invalidConfiguration("the product structure of the configurations cannot be written")

    // ADR-0237: the usage must be a root (by identity), otherwise the export could not write it.
    private fun requireEffectivityUsages() {
        if (registeredEffectivities.isEmpty()) return
        val roots = java.util.IdentityHashMap<Any, Boolean>()
        validRoots.forEach { roots[it] = true }
        for (e in registeredEffectivities) {
            if (!roots.containsKey(e.usage)) {
                throw PartRules.invalidEffectivity(
                    "assembly usage '${PartRules.shown(
                        e.usage.id,
                    )}' has an effectivity but is not registered with root(...)",
                )
            }
        }
    }

    /**
     * Positions the component of [usage] relative to its parent assembly: `pParent = R * pChild + t`
     * (translation in millimetres; [rotation] via `Rotation.about(axis, degrees)` or
     * `Rotation.fromAxes`). The placement belongs to the *usage*, not to the part, so one part can be
     * used several times (a screw) at different places. It only takes effect in `kstep export` when
     * geometry is merged, and the usage must be registered via `root(...)` and have a child that
     * carries geometry (a shape or, since ADR-0144, a sketch product) -- otherwise the export fails closed. A usage without `place(...)` whose
     * child has geometry is placed at the identity.
     *
     * A placement is rigid: no mirroring and no scaling (see ADR-0036). To mirror or scale a body use
     * `mirror(...)` / `scale(...)` on the shape instead.
     */
    fun place(
        usage: NextAssemblyUsageOccurrence,
        translation: Vec3 = Vec3.ZERO,
        rotation: Rotation = Rotation.IDENTITY,
    ) {
        registeredPlacements += UsagePlacement(usage, RigidPlacement(translation, rotation))
        placementLines += ScriptCallSite.line(scriptSourceName)
    }

    /** [place] with a ready-made [RigidPlacement]. */
    fun place(
        usage: NextAssemblyUsageOccurrence,
        placement: RigidPlacement,
    ) {
        registeredPlacements += UsagePlacement(usage, placement)
        placementLines += ScriptCallSite.line(scriptSourceName)
    }

    /** [place] for a raw [ValidationResult]: an invalid usage contributes its violations instead of aborting the script. */
    fun place(
        usage: ValidationResult<NextAssemblyUsageOccurrence>,
        translation: Vec3 = Vec3.ZERO,
        rotation: Rotation = Rotation.IDENTITY,
    ) {
        when (usage) {
            is ValidationResult.Valid -> place(usage.value, translation, rotation)
            is ValidationResult.Invalid -> collectedViolations += usage.violations
        }
    }

    /** Registers a raw [ValidationResult]: an [ValidationResult.Invalid] contributes its
     * violations to [KStepModel.violations] instead of aborting the script.
     */
    fun <T : Any> root(result: ValidationResult<T>) {
        when (result) {
            is ValidationResult.Valid -> addRoot(result.value)
            is ValidationResult.Invalid -> collectedViolations += result.violations
        }
    }

    /**
     * Registers several roots at once — see the two [root] overloads for the accepted shapes.
     *
     * A `vararg` parameter has a single static element type, so it cannot forward each argument
     * to the matching [root] overload via ordinary overload resolution — every element would be
     * seen as `Any`, always selecting [root]'s single-entity overload even for a raw
     * [ValidationResult] argument (which would then be stored, unwrapped, as a "root", silently
     * defeating validation instead of aggregating into [KStepModel.violations]). Each element is
     * therefore inspected at runtime and handled exactly as the matching [root] overload would.
     */
    fun roots(vararg entities: Any) {
        entities.forEach { entity ->
            when {
                entity is ValidationResult.Valid<*> ->
                    addRoot(
                        requireNotNull(entity.value) {
                            "roots(...): a ValidationResult.Valid root must not wrap a null value"
                        },
                    )
                entity is ValidationResult.Invalid -> collectedViolations += entity.violations
                else -> addRoot(entity)
            }
        }
    }

    /**
     * Declares the file names the desktop export dialog suggests (ADR-0063). At most one call per script, at least one
     * and at most four targets, each format once; an invalid name aborts the script with a clear message.
     */
    fun export(block: ExportBlockBuilder.() -> Unit) {
        require(declaredExportTargets == null) { "export { } may be declared only once" }
        declaredExportTargets = ExportBlockBuilder().apply(block).build()
    }

    /**
     * Declares the 2D drawing views `kstep drawing` derives from the shape (ADR-0166). At most one call per script.
     * [of] names the part to draw; it must have a registered shape by the time the model is built.
     */
    fun drawing(
        of: ProductDefinition? = null,
        block: DrawingBlockBuilder.() -> Unit = {},
    ) {
        require(declaredDrawing == null) { "drawing { } may be declared only once" }
        declaredDrawing = DrawingBlockBuilder(clock).apply(block).build(of)
    }

    /**
     * Experimental until 1.0. Declares how the components of the assembly [of] move against each other (ADR-0218): links,
     * joints and, optionally, driven joints. Every registered component of [of] belongs to exactly one link; the check
     * runs at the end of the `stepFile` block, so `root(...)` may follow. The mechanism changes nothing by itself:
     * `kstep render --at` and `kstep interference --at` show one position of it.
     */
    fun mechanism(
        of: ProductDefinition,
        name: String,
        block: MechanismBuilder.() -> Unit,
    ) {
        if (registeredMechanisms.size >= KinematicsLimits.MAX_MECHANISMS) {
            throw KinematicsException(
                KStepKinematicsCodes.LIMIT,
                "more than ${KinematicsLimits.MAX_MECHANISMS} mechanisms",
            )
        }
        val builder = MechanismBuilder(of, name)
        try {
            builder.block()
            registeredMechanisms += builder.close()
        } finally {
            builder.lock()
        }
    }

    /**
     * Experimental until 1.0. Declares that the components [a] and [b] (or what is inside them) are meant to touch
     * (ADR-0219): `kstep motion` and `kstep interference` then report their contact without a finding, a penetration
     * stays one. It replaces no proof. The check runs at the end of the `stepFile` block.
     */
    fun contact(
        a: NextAssemblyUsageOccurrence,
        b: NextAssemblyUsageOccurrence,
    ) {
        if (registeredContacts.size >= ContactStructure.MAX_CONTACTS) {
            throw KinematicsException(
                KStepKinematicsCodes.CONTACT,
                "more than ${ContactStructure.MAX_CONTACTS} declared contacts",
            )
        }
        registeredContacts += DeclaredContact(a, b)
    }

    private fun styledShapes(): List<ShapeAssignment> {
        for (productDefinition in styles.keys) {
            if (registeredShapes.none { it.productDefinition === productDefinition }) {
                throw StyleException(
                    StyleErrorKind.TARGET,
                    "style(...) for product definition '${productDefinition.id}', which has no shape",
                )
            }
        }
        return registeredShapes.map { a ->
            val acc = styles[a.productDefinition] ?: return@map a
            a.copy(
                style =
                    ShapeStyle(
                        colour = acc.colour,
                        layer = acc.layer,
                        faces = acc.faces.map { (index, v) -> FaceStyle(index, v.first, v.second) },
                        edges = acc.edges.map { (index, c) -> EdgeStyle(index, c) },
                    ),
            )
        }
    }

    internal fun build(header: Part21Header): KStepModel {
        if (expectationFailures.isNotEmpty()) {
            throw ExpectationFailedException(
                expectationFailures.toList(),
                expectationsEvaluated,
                expectationFailuresTruncated,
                scriptSourceName,
                finalRuleResults(),
            )
        }
        if (partIds.isNotEmpty()) requireUniquePartNumbers()
        if (collectedViolations.isEmpty()) requireWalkableRevisions()
        if (collectedViolations.isEmpty()) requireEffectivityUsages()
        if (collectedViolations.isEmpty()) requireWalkableConfigurations()
        if (collectedViolations.isEmpty()) requireWalkableChanges()
        val part = declaredDrawing?.part
        if (part != null) {
            require(registeredShapes.any { it.productDefinition === part }) {
                "drawing(of = ...) names a product definition that has no shape"
            }
        }
        // Only without violations: a missing component would hide the errors that caused it.
        if (collectedViolations.isEmpty()) {
            MechanismStructure.validate(registeredMechanisms, validRoots)
            ContactStructure.validate(registeredContacts, validRoots)
        }
        return KStepModel(
            header = header,
            roots = validRoots.toList(),
            violations = collectedViolations.toList(),
            shapes = styledShapes(),
            shapeSourceLines = shapeLines.toList(),
            placements = registeredPlacements.toList(),
            placementSourceLines = placementLines.toList(),
            usageStyles = registeredUsageStyles.toList(),
            exportTargets = declaredExportTargets.orEmpty(),
            sketches = registeredSketches.toList(),
            sketchSourceLines = sketchLines.toList(),
            pmi = registeredPmi.toList(),
            drawing = declaredDrawing,
            expectationsChecked = expectationsEvaluated,
            ruleResults = finalRuleResults(),
            standardValues = standards.values(),
            parameters = declaredParameters.toList(),
            parts = finishedParts.toList(),
            mechanisms = registeredMechanisms.toList(),
            contacts = registeredContacts.toList(),
            revisionStatuses = registeredRevisionStatuses.toList(),
            revisions = registeredRevisions.toList(),
            revisionSequences = registeredRevisionSequences.toList(),
            usageEffectivities = registeredEffectivities.toList(),
            configurations = registeredConfigurations.toList(),
            changeRequests = registeredChangeRequests.toList(),
            changeOrders = registeredChangeOrders.toList(),
        )
    }
}

/**
 * Top-level DSL entry point for a `*.kstep.kts` script: builds the single [KStepModel] the
 * script exports, with the Part-21 header fields supplied inline — the CLI has no other
 * channel to receive them from.
 *
 * [timestamp] may be left blank: [KStepScriptHost] substitutes the current time before handing
 * a successfully-validated model to `Part21Writer.write`, which keeps this function itself
 * pure/deterministic (and its own unit tests reproducible) rather than baking a wall-clock read
 * into the DSL surface.
 *
 * [clock] is read only for the opt-in title block date keyword `today` (ADR-0179); it exists for tests and defaults to
 * the system clock in the default zone.
 */
fun stepFile(
    fileName: String,
    schema: String = "AP242_MANAGED_MODEL_BASED_3D_ENGINEERING_MIM_LF {1 0 10303 442 1 1 4 }",
    timestamp: String = "",
    description: List<String> = emptyList(),
    author: List<String> = emptyList(),
    organization: List<String> = emptyList(),
    clock: Clock = Clock.systemDefaultZone(),
    block: KStepModelBuilder.() -> Unit,
): KStepModel {
    KStepScriptHost.recordStepFileCall()
    val builder = KStepModelBuilder(clock)
    try {
        builder.block()
    } catch (e: StandardsException) {
        builder.attachPartialResults(e)
        throw e
    }
    val header =
        Part21Header(
            fileName = fileName,
            timestamp = timestamp,
            schemaIdentifiers = listOf(schema),
            description = description,
            author = author,
            organization = organization,
        )
    return builder.build(header)
}
