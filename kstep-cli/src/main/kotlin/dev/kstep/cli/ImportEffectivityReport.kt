package dev.kstep.cli

import dev.kstep.shape.importer.EffectivityReadStatus
import dev.kstep.shape.importer.ImportedEffectivities
import dev.kstep.shape.importer.ImportedEffectivity
import dev.kstep.shape.importer.ImportedEffectivityState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

// The effectivity block of `kstep import` (ADR-0237), text and JSON. All ids were sanitised by the reader. Nothing is
// printed for a file that states no effectivity, so such a report stays as it was.

private const val MAX_IDS_SHOWN = 16

/** The line under a component, or `null` when the file states no effectivity for it. */
internal fun effectivityText(effectivity: ImportedEffectivity?): String? {
    if (effectivity == null) return null
    val text =
        when (effectivity.state) {
            ImportedEffectivityState.READ -> {
                val shown = effectivity.ids.take(MAX_IDS_SHOWN).joinToString(", ")
                val more = effectivity.ids.size - MAX_IDS_SHOWN
                val rest = if (more > 0) " and $more more" else ""
                "effectivity $shown$rest (stated in the file)"
            }
            ImportedEffectivityState.NOT_EVALUATED -> "effectivity not evaluated"
            ImportedEffectivityState.INVALID -> "effectivity invalid"
            ImportedEffectivityState.UNREADABLE -> "effectivity unreadable"
        }
    return "        $text"
}

/** One summary line, only when something was left out. */
internal fun effectivitySummaryText(effectivities: ImportedEffectivities?): String? {
    if (effectivities == null) return null
    if (effectivities.status == EffectivityReadStatus.NOT_READ) {
        return "Effectivities: not read (${effectivities.reason})"
    }
    val omitted =
        listOfNotNull(
            effectivities.notEvaluated.takeIf { it > 0 }?.let { "$it not evaluated" },
            effectivities.unassigned.takeIf { it > 0 }?.let { "$it usage(s) not assigned to a component" },
            effectivities.unrecognised.takeIf { it > 0 }?.let { "$it not recognised" },
            "truncated".takeIf { effectivities.truncated },
        )
    return if (omitted.isEmpty()) null else "Effectivities: ${omitted.joinToString(", ")}"
}

/** `assemblies[].components[].effectivity`. */
internal fun jsonEffectivity(effectivity: ImportedEffectivity): JsonObject =
    buildJsonObject {
        put("state", effectivity.state.name.lowercase(Locale.ROOT))
        put("ids", JsonArray(effectivity.ids.map { JsonPrimitive(it) }))
    }

/** The top-level `effectivities` object, or `null` when the file states nothing (the key is then left out). */
internal fun jsonEffectivities(effectivities: ImportedEffectivities?): JsonObject? {
    if (effectivities == null || effectivities.status == EffectivityReadStatus.NONE) return null
    return buildJsonObject {
        put("status", effectivities.status.name.lowercase(Locale.ROOT))
        effectivities.reason?.let { put("reason", it) }
        put("notEvaluated", effectivities.notEvaluated)
        put("unassigned", effectivities.unassigned)
        put("unrecognised", effectivities.unrecognised)
        put("truncated", effectivities.truncated)
    }
}
