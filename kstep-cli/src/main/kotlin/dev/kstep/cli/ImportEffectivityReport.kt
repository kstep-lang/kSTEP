package dev.kstep.cli

import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.importer.EffectivityReadStatus
import dev.kstep.shape.importer.ImportedEffectivities
import dev.kstep.shape.importer.ImportedEffectivity
import dev.kstep.shape.importer.ImportedEffectivityRange
import dev.kstep.shape.importer.ImportedEffectivityState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

// The effectivity block of `kstep import` (ADR-0237), text and JSON. All texts of the file were sanitised by the reader. Nothing is
// printed for a file that states no effectivity, so such a report stays as it was.

private const val MAX_IDS_SHOWN = 16

/** The line under a component, or `null` when the file states no effectivity for it. */
internal fun effectivityText(effectivity: ImportedEffectivity?): String? {
    if (effectivity == null) return null
    val text =
        when (effectivity.state) {
            ImportedEffectivityState.READ -> {
                // names first, then the restrictions; one limit for both
                val entries = effectivity.ids + effectivity.ranges.map { "${it.id} (${restriction(it)})" }
                val shown = entries.take(MAX_IDS_SHOWN).joinToString(", ")
                val more = entries.size - MAX_IDS_SHOWN
                val rest = if (more > 0) " and $more more" else ""
                "effectivity $shown$rest (stated in the file)"
            }
            ImportedEffectivityState.NOT_EVALUATED -> "effectivity not evaluated"
            ImportedEffectivityState.INVALID -> "effectivity invalid"
            ImportedEffectivityState.UNREADABLE -> "effectivity unreadable"
        }
    return "        $text"
}

// as stated, not evaluated
private fun restriction(entry: ImportedEffectivityRange): String =
    when (val range = entry.range) {
        is EffectivityRange.Dates ->
            listOfNotNull(range.from?.let { "from $it" }, range.until?.let { "until $it" }).joinToString(" ")
        is EffectivityRange.SerialNumbers ->
            range.to?.let { "serial numbers ${range.from} to $it" } ?: "serial numbers from ${range.from}"
        is EffectivityRange.Lot ->
            "lot ${range.lotId}, ${range.size}" + entry.lotUnit?.let { " $it" }.orEmpty()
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
        // only when there is a restriction, so a report of names alone stays as it was
        if (effectivity.ranges.isNotEmpty()) put("ranges", JsonArray(effectivity.ranges.map { jsonRange(it) }))
    }

// a value the file does not state has no key
private fun jsonRange(entry: ImportedEffectivityRange): JsonObject =
    buildJsonObject {
        put("id", entry.id)
        when (val range = entry.range) {
            is EffectivityRange.Dates -> {
                put("kind", "dates")
                range.from?.let { put("from", it.toString()) }
                range.until?.let { put("until", it.toString()) }
            }
            is EffectivityRange.SerialNumbers -> {
                put("kind", "serial")
                put("from", range.from)
                range.to?.let { put("to", it) }
            }
            is EffectivityRange.Lot -> {
                put("kind", "lot")
                put("lot", range.lotId)
                put("size", range.size)
                entry.lotUnit?.let { put("unit", it) }
            }
        }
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
