package dev.kstep.cli

import dev.kstep.preview.ConfigurationItemEntry
import dev.kstep.preview.ConfigurationLimits
import dev.kstep.preview.ConfigurationList
import dev.kstep.preview.ConfigurationOrder
import dev.kstep.preview.ConfigurationPerson
import dev.kstep.preview.ConfigurationRange
import dev.kstep.preview.ConfigurationRef
import dev.kstep.preview.ConfigurationRequest
import dev.kstep.preview.ConfigurationUsage
import dev.kstep.preview.ConfigurationVariant
import dev.kstep.preview.PreviewConfiguration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Limits of the `configurationData` block of the desktop worker (ADR-0240); the desktop reads the same values. */
object DesktopConfigurationLimits {
    const val VERSION: Int = 1
    const val KEY: String = "configurationData"
    const val MAX_BLOCK_BYTES: Int = 256 * 1024
    const val ITEMS: Int = ConfigurationLimits.ITEMS
    const val USAGES: Int = ConfigurationLimits.USAGES
    const val CONFIGURATIONS: Int = ConfigurationLimits.CONFIGURATIONS
    const val REQUESTS: Int = ConfigurationLimits.REQUESTS
    const val ORDERS: Int = ConfigurationLimits.ORDERS
    const val SUBLIST: Int = ConfigurationLimits.SUBLIST
    const val PRODUCT_IDS: Int = ConfigurationLimits.PRODUCT_IDS
    const val TEXT_CHARS: Int = ConfigurationLimits.TEXT_CHARS
    const val MAX_REF: Int = ConfigurationLimits.MAX_REF
}

/**
 * [document] with the key `configurationData`, or unchanged when none was asked for. A block that does not fit (its own
 * limit or the document limit) says only `too_large`; nothing else of the document is touched.
 */
internal fun withConfiguration(
    document: JsonObject,
    configuration: PreviewConfiguration?,
): JsonObject {
    if (configuration == null) return document
    val block =
        when (configuration) {
            PreviewConfiguration.None -> statusBlock("none")
            PreviewConfiguration.Withheld -> statusBlock("withheld")
            PreviewConfiguration.Failed -> statusBlock("failed")
            is PreviewConfiguration.Data -> fitting(document, dataBlock(configuration))
        }
    return JsonObject(document + (DesktopConfigurationLimits.KEY to block))
}

private fun fitting(
    document: JsonObject,
    block: JsonObject,
): JsonObject {
    val size = utf8Size(block)
    if (size > DesktopConfigurationLimits.MAX_BLOCK_BYTES ||
        utf8Size(document) + size > DesktopMotionLimits.MAX_DOCUMENT_BYTES
    ) {
        return statusBlock("too_large")
    }
    return block
}

private fun utf8Size(json: JsonElement): Int = json.toString().toByteArray(Charsets.UTF_8).size

private fun statusBlock(status: String): JsonObject =
    buildJsonObject {
        put("version", DesktopConfigurationLimits.VERSION)
        put("status", status)
    }

private fun dataBlock(data: PreviewConfiguration.Data): JsonObject =
    buildJsonObject {
        put("version", DesktopConfigurationLimits.VERSION)
        put("status", "ok")
        putList("items", data.items, ::itemJson)
        putList("usages", data.usages, ::usageJson)
        putList("configurations", data.configurations, ::variantJson)
        putList("requests", data.requests, ::requestJson)
        putList("orders", data.orders, ::orderJson)
        putJsonArray("productIds") { data.productIds.entries.forEach { add(it) } }
        putJsonObject("sections") {
            putSection("items", data.items)
            putSection("usages", data.usages)
            putSection("configurations", data.configurations)
            putSection("requests", data.requests)
            putSection("orders", data.orders)
            putSection("productIds", data.productIds)
        }
        put("truncated", truncated(data))
    }

private fun truncated(data: PreviewConfiguration.Data): Boolean {
    val lists =
        listOf(data.items, data.usages, data.configurations, data.requests, data.orders, data.productIds) +
            data.items.entries.map { it.earlier } +
            data.configurations.entries.map { it.designs } +
            data.requests.entries.map { it.revisions } +
            data.orders.entries.map { it.requests }
    return lists.any { it.total > it.entries.size }
}

private fun <T> JsonObjectBuilder.putList(
    key: String,
    list: ConfigurationList<T>,
    entry: (T) -> JsonObject,
) {
    put(key, buildJsonArray { list.entries.forEach { add(entry(it)) } })
}

private fun JsonObjectBuilder.putSection(
    key: String,
    list: ConfigurationList<*>,
) {
    putJsonObject(key) {
        put("total", list.total)
        put("returned", list.entries.size)
    }
}

private fun JsonObjectBuilder.putText(
    key: String,
    value: String?,
) {
    if (value != null) put(key, value)
}

private fun JsonObjectBuilder.putRef(ref: ConfigurationRef) {
    put("ref", ref.ref)
    putText("productId", ref.productId)
    put("name", ref.name)
    putText("revision", ref.revision)
}

private fun refJson(ref: ConfigurationRef): JsonObject = buildJsonObject { putRef(ref) }

private fun itemJson(item: ConfigurationItemEntry): JsonObject =
    buildJsonObject {
        putRef(item.target)
        putText("description", item.description)
        putText("status", item.status)
        item.approver?.let { put("approver", personJson(it)) }
        putText("approvalDate", item.approvalDate)
        putJsonArray("earlier") {
            for (earlier in item.earlier.entries) {
                addJsonObject {
                    put("id", earlier.id)
                    putText("description", earlier.description)
                }
            }
        }
        put("earlierTotal", item.earlier.total)
    }

private fun personJson(person: ConfigurationPerson): JsonObject =
    buildJsonObject {
        put("personId", person.personId)
        putText("lastName", person.lastName)
        putText("firstName", person.firstName)
        put("organization", person.organization)
        putText("role", person.role)
    }

private fun usageJson(usage: ConfigurationUsage): JsonObject =
    buildJsonObject {
        putText("usageId", usage.usageId)
        put("assembly", refJson(usage.assembly))
        put("child", refJson(usage.child))
        put("id", usage.effectivityId)
        usage.range?.let { range ->
            putJsonObject("range") {
                when (range) {
                    is ConfigurationRange.Dates -> {
                        put("kind", "dates")
                        putText("from", range.from)
                        putText("until", range.until)
                    }
                    is ConfigurationRange.Serial -> {
                        put("kind", "serial")
                        put("from", range.from)
                        putText("to", range.to)
                    }
                    is ConfigurationRange.Lot -> {
                        put("kind", "lot")
                        put("lot", range.lot)
                        put("size", range.size)
                    }
                }
            }
        }
    }

private fun variantJson(variant: ConfigurationVariant): JsonObject =
    buildJsonObject {
        put("id", variant.id)
        put("name", variant.name)
        putText("description", variant.description)
        putText("purpose", variant.purpose)
        putJsonObject("concept") {
            put("id", variant.conceptId)
            put("name", variant.conceptName)
            putText("description", variant.conceptDescription)
            put("marketSegment", variant.marketSegment)
        }
        putList("designs", variant.designs, ::refJson)
        put("designsTotal", variant.designs.total)
    }

private fun requestJson(request: ConfigurationRequest): JsonObject =
    buildJsonObject {
        put("id", request.id)
        put("description", request.description)
        request.requester?.let { put("requester", personJson(it)) }
        putList("revisions", request.revisions, ::refJson)
        put("revisionsTotal", request.revisions.total)
    }

private fun orderJson(order: ConfigurationOrder): JsonObject =
    buildJsonObject {
        put("id", order.id)
        putText("description", order.description)
        putJsonArray("requests") { order.requests.entries.forEach { add(it) } }
        put("requestsTotal", order.requests.total)
    }
