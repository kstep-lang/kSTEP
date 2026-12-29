package dev.kstep.cli

import dev.kstep.shape.importer.ConfigurationReadStatus
import dev.kstep.shape.importer.ImportedConfigurationItem
import dev.kstep.shape.importer.ImportedConfigurations
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

// The configuration block of `kstep import` (ADR-0238), text and JSON. All texts were sanitised by the reader. Nothing is
// printed for a file that states no configuration, so such a report stays as it was.

private const val MAX_ITEMS_SHOWN = 32
private const val MAX_DESIGNS_SHOWN = 16

/** Designs of all items in the JSON report, so that a hostile file cannot exceed the worker output limit. */
internal const val MAX_JSON_DESIGNS = 5_000

/** The block `Configurations (stated in the file):`, or `null` when the file states nothing. */
internal fun configurationText(configurations: ImportedConfigurations?): String? {
    if (configurations == null || configurations.status == ConfigurationReadStatus.NONE) return null
    if (configurations.status == ConfigurationReadStatus.NOT_READ) {
        return "Configurations: not read (${configurations.reason})"
    }
    val lines = ArrayList<String>()
    lines += "Configurations (stated in the file):"
    for (item in configurations.items.take(MAX_ITEMS_SHOWN)) lines += itemLines(item)
    val moreItems = configurations.items.size - MAX_ITEMS_SHOWN
    if (moreItems > 0) lines += "  and $moreItems more"
    val omitted =
        listOfNotNull(
            configurations.notEvaluated.takeIf { it > 0 }?.let { "$it not evaluated" },
            configurations.unrecognised.takeIf { it > 0 }?.let { "$it not recognised" },
            "truncated".takeIf { configurations.truncated },
        )
    if (omitted.isNotEmpty()) lines += "  omitted: ${omitted.joinToString(", ")}"
    return lines.joinToString("\n")
}

private fun itemLines(item: ImportedConfigurationItem): List<String> {
    val concept =
        item.concept?.let { c ->
            val segment = c.marketSegment?.let { ", market segment $it" }.orEmpty()
            "concept ${c.name} [${c.id}]$segment"
        } ?: "concept not stated"
    val lines = ArrayList<String>()
    lines += "  ${item.name} [${item.id}]  $concept"
    for (design in item.designs.take(MAX_DESIGNS_SHOWN)) {
        val revision = design.revision?.let { "revision $it" } ?: "no revision stated"
        lines += "    design ${design.productId}  $revision"
    }
    val more = item.designs.size - MAX_DESIGNS_SHOWN
    if (more > 0) lines += "    and $more more"
    return lines
}

/** The top-level `configurations` object, or `null` when the file states nothing (the key is then left out). */
internal fun jsonConfigurations(configurations: ImportedConfigurations?): JsonObject? {
    if (configurations == null || configurations.status == ConfigurationReadStatus.NONE) return null
    var budget = MAX_JSON_DESIGNS
    var cut = false
    val items =
        buildJsonArray {
            for (item in configurations.items) {
                val designs = item.designs.take(budget)
                budget -= designs.size
                if (designs.size < item.designs.size) cut = true
                add(
                    buildJsonObject {
                        put("id", item.id)
                        put("name", item.name)
                        item.description?.let { put("description", it) }
                        item.purpose?.let { put("purpose", it) }
                        item.concept?.let { concept ->
                            putJsonObject("concept") {
                                put("id", concept.id)
                                put("name", concept.name)
                                concept.description?.let { put("description", it) }
                                concept.marketSegment?.let { put("marketSegment", it) }
                            }
                        }
                        put(
                            "designs",
                            buildJsonArray {
                                for (design in designs) {
                                    add(
                                        buildJsonObject {
                                            put("productId", design.productId)
                                            design.revision?.let { put("revision", it) }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }
    return buildJsonObject {
        put("status", configurations.status.name.lowercase(Locale.ROOT))
        configurations.reason?.let { put("reason", it) }
        put("items", items)
        put("notEvaluated", configurations.notEvaluated)
        put("unrecognised", configurations.unrecognised)
        put("truncated", configurations.truncated || cut)
    }
}
