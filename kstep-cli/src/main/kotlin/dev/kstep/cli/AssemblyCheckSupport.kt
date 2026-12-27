package dev.kstep.cli

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.script.KStepModel
import dev.kstep.shape.AssemblyInstanceExpander
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.InterferenceLimitException
import dev.kstep.shape.PlacedInstance
import dev.kstep.shape.ShapeAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.UncheckedPart
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.PrintStream
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit

// What the workers of `kstep interference` (ADR-0216) and `kstep motion` (ADR-0219) share.

private const val MAX_MESSAGE_CHARS = 2_000
private const val MAX_DETAIL_CHARS = 500
private const val MAX_DETAILS = 5

/** New pairs are only started this long after the worker started; the rest is reported as not checked. */
internal val CHECK_TIME_BUDGET_NANOS: Long = TimeUnit.SECONDS.toNanos(90)

private val ABSOLUTE_PATH = Regex("""(?<![\w.<])(?:[A-Za-z]:[\\/]|/)[^\s,;:'"()=]+""")

/** A failure that ends the check without a report. */
internal class AssemblyCheckFailure(
    val code: String?,
    val problem: String,
    val details: List<String> = emptyList(),
) : RuntimeException(problem)

internal fun withoutPaths(text: String): String = ABSOLUTE_PATH.replace(text, "<path>")

internal fun writeErrorStatus(
    out: PrintStream,
    command: String,
    code: String?,
    message: String,
    details: List<String> = emptyList(),
) = writeStatus(
    out,
    buildJsonObject {
        put("command", command)
        put("status", "error")
        put("code", code)
        put("message", message.take(MAX_MESSAGE_CHARS))
        put("details", JsonArray(details.take(MAX_DETAILS).map { JsonPrimitive(it.take(MAX_DETAIL_CHARS)) }))
    },
)

// With a leading line break so that what a script printed before cannot join the line.
internal fun writeStatus(
    out: PrintStream,
    line: JsonObject,
) {
    out.print("\n" + asciiJson(line.toString()) + "\n")
    out.flush()
}

/** One shape per product definition; a definition with two or with a sketch too is unusable. */
internal fun shapesByDefinition(model: KStepModel): IdentityHashMap<ProductDefinition, ShapeAssignment> {
    val shapeOf = IdentityHashMap<ProductDefinition, ShapeAssignment>()
    for (assignment in model.shapes) {
        if (shapeOf.put(assignment.productDefinition, assignment) != null) {
            throw AssemblyCheckFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "more than one shape is bound to product definition '${assignment.productDefinition.id}'; " +
                    "combine several bodies with OcctKernel.compound(...) (ADR-0036)",
            )
        }
    }
    // As the export does: with both on one definition it is unclear what a placement moves.
    for (sketch in model.sketches) {
        if (shapeOf.containsKey(sketch.productDefinition)) {
            throw AssemblyCheckFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "product definition '${sketch.productDefinition.id}' is bound to both a shape and a sketch",
            )
        }
    }
    return shapeOf
}

internal fun expandedInstances(model: KStepModel): List<PlacedInstance> {
    val expansion =
        try {
            AssemblyInterference.rejectUsageCycles(model.roots)
            val shaped = model.shapes.map { it.productDefinition }
            AssemblyInstanceExpander.expand(
                model.roots,
                shaped,
                // sketch products have no body (ADR-0144): their placements are not an error here
                AssemblyInterference.bodyPlacements(
                    model.roots,
                    shaped,
                    model.sketches.map { it.productDefinition },
                    model.placements,
                ),
            )
        } catch (e: ShapeExportException) {
            throw AssemblyCheckFailure(
                KStepInterferenceCodes.UNUSABLE_STRUCTURE,
                "the assembly structure cannot be used: ${withoutPaths(printableReport(e.message.orEmpty(), false))}",
            )
        }
    if (expansion.instances.isEmpty()) {
        throw AssemblyCheckFailure(KStepInterferenceCodes.NO_ASSEMBLY, "there is no assembly with placed bodies")
    }
    if (expansion.rootCount > 1) {
        throw AssemblyCheckFailure(
            KStepInterferenceCodes.SEVERAL_TOP_ASSEMBLIES,
            "there are ${expansion.rootCount} top assemblies; they have no common coordinate system",
        )
    }
    if (expansion.instances.size > AssemblyInterference.MAX_INSTANCES) {
        throw InterferenceLimitException(
            "more than ${AssemblyInterference.MAX_INSTANCES} instances (${expansion.instances.size})",
        )
    }
    return expansion.instances
}

// One measurement per definition; a definition without a usable solid is reported once and left out.
internal fun usableDefinitions(
    instances: List<PlacedInstance>,
    shapeOf: Map<ProductDefinition, ShapeAssignment>,
    unchecked: MutableList<UncheckedPart>,
): IdentityHashMap<ProductDefinition, Boolean> {
    val usable = IdentityHashMap<ProductDefinition, Boolean>()
    for (instance in instances) {
        val definition = instance.productDefinition
        if (usable.containsKey(definition)) continue
        val problem =
            try {
                val measurement = shapeOf.getValue(definition).shape.measurement
                when {
                    measurement.solidCount == 0 -> "no_solid"
                    !measurement.valid || !(measurement.volume > 0.0) -> "invalid_shape"
                    else -> null
                }
            } catch (_: IllegalStateException) {
                "invalid_shape"
            }
        usable[definition] = problem == null
        if (problem != null) unchecked += uncheckedInstance(instance, problem)
    }
    return usable
}

internal fun addNotInAssembly(
    model: KStepModel,
    instances: List<PlacedInstance>,
    unchecked: MutableList<UncheckedPart>,
) {
    val used = IdentityHashMap<ProductDefinition, Boolean>()
    instances.forEach { used[it.productDefinition] = true }
    for (assignment in model.shapes) {
        val definition = assignment.productDefinition
        if (!used.containsKey(definition)) {
            unchecked += UncheckedPart(definition.id, definition.formation.ofProduct.id, "not_in_assembly")
        }
    }
}

internal fun pathText(instance: PlacedInstance): String = instance.path.joinToString("/").ifEmpty { "root" }

internal fun uncheckedInstance(
    instance: PlacedInstance,
    reason: String,
) = UncheckedPart(pathText(instance), instance.productDefinition.formation.ofProduct.id, reason)
