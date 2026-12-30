package dev.kstep.script

import kotlin.script.experimental.annotations.KotlinScript
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.defaultImports
import kotlin.script.experimental.jvm.dependenciesFromCurrentContext
import kotlin.script.experimental.jvm.jvm

/**
 * kSTEP script definition.
 *
 * Files with the extension `*.kstep.kts` are compiled and evaluated using this definition. The
 * [defaultImports] make the sixteen `kstep-core` AP242 builders (kSTEP M2 Welle 10, ADR-0023), the
 * codegen-generated `dev.kstep.generated.ap242v1.*` entity types, the `dev.kstep.core`/
 * `dev.kstep.step21` runtime types, and the [stepFile] DSL entry point available without
 * explicit imports.
 *
 * Minimal script example — as of kSTEP M2 Welle 10, `product` and `productDefinition` both need
 * an explicit context built first (`frame_of_reference` is a mandatory attribute on the real
 * AP242 schema, not something `kstep-core` invents a default for; see
 * `docs/adr/ADR-0004-core-on-generated-types.adoc`):
 * ```kotlin
 * // hello.kstep.kts
 * val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
 * val prodCtx = productContext {
 *     name = "engineering"
 *     frameOfReference = appCtx
 *     disciplineType = "mechanical"
 * }.getOrThrow()
 * val defCtx = productDefinitionContext {
 *     name = "engineering"
 *     frameOfReference = appCtx
 *     lifeCycleStage = "design"
 * }.getOrThrow()
 *
 * val bracket = product("BRK-001") { name = "Bracket"; frameOfReference = setOf(prodCtx) }.getOrThrow()
 * val bracketFormation = productDefinitionFormation("BRK-001-F") { ofProduct = bracket }.getOrThrow()
 * val definition = productDefinition("BRK-001-D") {
 *     formation = bracketFormation
 *     frameOfReference = defCtx
 * }.getOrThrow()
 *
 * stepFile(fileName = "hello.step") {
 *     root(definition)
 * }
 * ```
 */
@KotlinScript(
    displayName = "kSTEP Script",
    fileExtension = "kstep.kts",
    compilationConfiguration = KStepScriptCompilationConfiguration::class,
)
abstract class KStepScript

/**
 * Compilation configuration for `*.kstep.kts` scripts.
 *
 * Uses [dependenciesFromCurrentContext] with `wholeClasspath = true` so the full classpath of
 * the calling JVM (which includes `kstep-core`, `kstep-step21`, and this module) is available
 * inside scripts without explicit dependency declarations. This is the *trusted, in-process*
 * path only — see [KStepScriptHost]'s KDoc for why no curated/sandboxed classpath is used here.
 */
object KStepScriptCompilationConfiguration : ScriptCompilationConfiguration({
    jvm {
        dependenciesFromCurrentContext(wholeClasspath = true)
    }
    // No default import for dev.kstep.shape.kinematics (ADR-0218): a script that only declares a mechanism needs
    // none, because the types of its block are inferred, and Link and Joint take no names in scripts.
    defaultImports(
        // ValidationResult, getOrThrow, isValid, DslViolation, DslViolationCodes
        "dev.kstep.core.*",
        // The sixteen AP242 builder functions (kSTEP M2 Welle 10 — six V1 entities plus six
        // support entities; ADR-0023 adds four): product, personAndOrganization, approval,
        // productDefinitionFormation, productDefinition, nextAssemblyUsageOccurrence,
        // applicationContext, productContext, productDefinitionContext, approvalStatus,
        // person, organization, productDefinitionOccurrence, nameAttribute,
        // descriptionAttribute, idAttribute
        "dev.kstep.core.ap242.*",
        // The codegen-generated entity types themselves (Product, Person, ProductContext, ...)
        // — needed for scripts that write an explicit type annotation on a builder result
        // (e.g. `val ctx: ProductContext = productContext { ... }.getOrThrow()`), since the
        // builder functions in dev.kstep.core.ap242 return these types but do not re-export
        // them. Added kSTEP M2 Welle 10 alongside kstep-core's move onto these generated types.
        "dev.kstep.generated.ap242v1.*",
        // Part21Header, Part21Writer, Part21Reader and their exception types
        "dev.kstep.step21.*",
        // OcctKernel, OcctShape, OcctAvailability, TriangleMesh, ProfilePoint and their
        // exception types -- added in kSTEP's headless-preview-rendering wave (see
        // docs/adr/ADR-0011-headless-preview-rendering.adoc) so a script can build geometry
        // (`OcctKernel.makeBox(...)`) and register it via `shape(...)` without an explicit
        // import. Welle J (ADR-0029) adds BooleanOperation, RevolveAxis, Placement and
        // OcctEmptyResultException to that set; none collides with another default import
        // (checked by grep, and no new vector type is introduced -- dev.kstep.shape owns Vec3).
        // Welle P (ADR-0036) adds MirrorPlane and the top-level mirror(...)/scale(...) shape operations;
        // no `fun mirror` / `fun scale` exists elsewhere in src/main and Kotlin's default imports have none.
        // Welle Q2 (ADR-0040) adds PocketProfile, PocketDepth, NeutralPlane and the script functions pocket(...), draft(...)
        // and thicken(...). Checked by grep on the sources and the generated AP242 types: no `pocket`, `draft`,
        // `thicken`, `PocketProfile`, `PocketDepth` or `NeutralPlane` exists elsewhere (the AP242 `Draughting*` entities
        // are different names).
        // Welle G5b (ADR-0112) adds the script function recess(...); checked by grep: no `recess` exists in the generated
        // AP242 types or any other default import.
        // Welle G5a (ADR-0111) adds PocketBoundary; checked by grep: the name exists nowhere in the generated AP242 types
        // or any other default import.
        // Wave 8a-2 (ADR-0175) adds the script function torus(...); checked by grep: no `torus` exists in the generated
        // AP242 types or any other default import.
        // Wave 8b (ADR-0182) adds the script function bsplineSurface(...) and BsplineKnots; checked by grep: neither
        // name exists in the generated AP242 types or any other default import (those are PascalCase `BSplineSurface...`).
        // Wave 8c (ADR-0183) adds the script function helix(...); checked by grep (`fun helix`, `class Helix`, case-insensitive
        // `helix` over all sources and generated AP242 types): no collision with the generated types or other default imports.
        // Welle G1 (ADR-0107) adds RevolveAxisSpec and RevolveAxisLine; checked by grep: neither name exists in the
        // generated AP242 types or any other default import.
        // Welle G2 (ADR-0108) adds SweepPath, PathSegment and LoftSection; checked by grep, no collision.
        // ADR-0188 adds ShapeMeasurement and CentroidKind (geometry) plus expectShape { }, ShapeExpectationsBuilder,
        // ExpectationFailure and ExpectationValue (script); checked by grep: no collision with the generated AP242 types or
        // other default imports. Bare `expect` is a Kotlin soft keyword (multiplatform), hence the name `expectShape`.
        // ADR-0235 adds RevisionApprover (shape, a default import already); checked by grep: the name exists nowhere in
        // the generated AP242 types or any other default import. person(...), organization(...) and approval(...) of
        // dev.kstep.core.ap242 are deliberately not overloaded.
        // ADR-0197 adds requirement(...), RequirementScope, RequirementCondition, RequirementValue, RequirementQuantity,
        // RequirementEvaluator and RequirementException (script); checked by grep: no collision with the generated AP242
        // types or other default imports. dev.kstep.rules.* is deliberately not a default import.
        // ADR-0200 adds the builder functions waive(...) and attest(...) and RuleStatementEvaluator (script); checked by
        // grep: no `waive`, `attest` or `RuleStatementEvaluator` in kstep-core or the generated AP242 types.
        // ADR-0202 adds standards(...) (builder), StandardsScope, StandardsException, KStepStandardsCodes and
        // UsedRulePackage (script); checked by grep: none of these names exists in kstep-core or the generated AP242
        // types (there `use` is only part of longer names).
        // ADR-0203 adds standard(...) (builder), StandardValue and StandardValueEvaluator (script); checked by grep:
        // none of these names exists in kstep-core, the generated AP242 types or any other default import.
        // ADR-0205 adds StandardValueFiles (script); checked by grep: the name exists nowhere else.
        // ADR-0214 adds FitKind and FitDeviations (script) and RequirementScope.fit(...) / deviations(...); checked by grep
        // on the sources and the generated AP242 types: no `FitKind`, `FitDeviations` or `fun deviations` exists
        // elsewhere, and `fun fit` only as a class member in render and desktop.
        "dev.kstep.geometry.*",
        // ADR-0166: ProjectionMethod, DrawingView for `drawing { }`; checked by grep, no collision.
        "dev.kstep.geometry.drawing.*",
        // Welle L (ADR-0031): Edges, Faces, Direction3, Point3, EdgeKind, FaceKind, EdgeSelector,
        // SelectionTolerance, EdgeSelectionException -- geometric edge selection for fillet/chamfer.
        // No name collides with the generated AP242 types, dev.kstep.geometry or kotlin.* (checked by grep).
        // Welle Q (ADR-0037) adds Vertices, VertexSelector, FaceSelection/VertexSelection (+ exceptions), `nearest`
        // and the script function shell(...), plus ShellDirection in dev.kstep.geometry. Checked by grep: no
        // generated AP242 entity or other default import has a `Vertices`, `Vertex*Selector`, `shell` or `nearest`.
        "dev.kstep.geometry.select.*",
        // Welle S (ADR-0039): StepColour, StepColours, ShapeStyle, FaceStyle, LayerNames, StyleException -- colours and
        // layers for the export. Checked by grep: none of these names exists in the generated AP242 types or other imports.
        "dev.kstep.geometry.style.*",
        // Welle L (ADR-0031): sketch { }, Sketch, SketchException and the sketch error types.
        "dev.kstep.sketch.*",
        // ShapeAssignment -- the type `shape(...)` registers on KStepModel.shapes. ADR-0239 adds ChangeRequester,
        // ChangeRequest and ChangeOrder; checked by grep: none of these names exists in the generated AP242 types or
        // other default imports.
        "dev.kstep.shape.*",
        // ADR-0192 adds ParamInfo, ParamProvider and ParamType for `by param(...)`; checked by grep: none of these names
        // exists in the generated AP242 types or any other default import.
        // stepFile { } / KStepModel / KStepModelBuilder, plus inputFile(...) / readInput(...) (ADR-0080; checked by
        // grep: no `inputFile`, `readInput` or `ScriptInput*` exists in the generated AP242 types or other imports).
        "dev.kstep.script.*",
    )
})
