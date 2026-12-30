package dev.kstep.desktop.mcp

import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ConfigurationItemEntry
import dev.kstep.desktop.run.ConfigurationList
import dev.kstep.desktop.run.ConfigurationOrder
import dev.kstep.desktop.run.ConfigurationPerson
import dev.kstep.desktop.run.ConfigurationRange
import dev.kstep.desktop.run.ConfigurationRef
import dev.kstep.desktop.run.ConfigurationRequest
import dev.kstep.desktop.run.ConfigurationUsage
import dev.kstep.desktop.run.ConfigurationVariant
import dev.kstep.desktop.run.LastRun
import dev.kstep.desktop.run.ShownConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `kstep_desktop_get_configuration` (ADR-0240): the declared configuration data the dialog shows, and how current it
 * is. Read only, can hold personal data, needs the user's permission (checked by the registry before the arguments).
 */
internal object McpConfigurationTool {
    const val NAME = "kstep_desktop_get_configuration"

    private const val MAX_PRODUCT_ID = 256

    const val DESCRIPTION =
        "Reads the configuration data the script of the last successful preview run declares: revisions, approvals, " +
            "effectivity, configuration items, change requests and orders. stale and lastRun say whether the data " +
            "is from an older run. Declarations of the script, not a verified approval. Can contain personal data " +
            "(names, person ids, organizations, roles). Read only. Needs the user's permission in Tools > MCP " +
            "Server; it is off after every restart."

    fun definitions(limits: McpToolLimits): List<McpToolDef> =
        listOf(
            McpToolDef(
                name = NAME,
                description = DESCRIPTION,
                args =
                    McpArgSpec(
                        listOf(
                            McpArg.StringArg(
                                "productId",
                                "Only what concerns this product (exact match).",
                                false,
                                1,
                                MAX_PRODUCT_ID,
                            ),
                        ),
                    ),
                configuration = true,
            ) { args, snapshot, version ->
                val body = answer(snapshot.configuration, args.string("productId"), snapshot.revision)
                val size = McpResponseBudget.encodedSize(body, version == McpProtocol.STRUCTURED_VERSION)
                if (size > limits.maxResponseBytes) throw McpToolException(McpToolCodes.TOO_LARGE)
                body
            },
        )

    fun answer(
        shown: ShownConfiguration?,
        productId: String?,
        revision: Long,
    ): JsonObject {
        val lastRun = shown?.lastRun ?: LastRun.NONE
        val data = shown?.data
        val reason =
            when {
                lastRun == LastRun.UNAVAILABLE -> "geometry_unavailable"
                data == null -> "no_successful_run"
                data == ConfigurationData.Unreadable -> "unreadable"
                data == ConfigurationData.Withheld -> "withheld"
                data == ConfigurationData.TooLarge -> "too_large"
                else -> null
            }
        val available = reason == null
        val whole = data as? ConfigurationData.Data
        return buildJsonObject {
            put("snapshotRevision", revision)
            put("available", available)
            put("reason", reason?.let { JsonPrimitive(it) } ?: JsonNull)
            put("source", "script")
            put("verified", false)
            put("stated", if (available) JsonPrimitive(whole != null) else JsonNull)
            put("lastRun", lastRun.id)
            put("stale", shown?.stale ?: false)
            put("textChangedSinceRun", shown?.textChangedSinceRun?.let { JsonPrimitive(it) } ?: JsonNull)
            if (available) lists(whole, productId)
            if (productId != null && !available) {
                put("productMatched", JsonNull)
                put("statedForProduct", JsonNull)
            }
        }
    }

    // [whole] is null when the script declares nothing
    private fun JsonObjectBuilder.lists(
        whole: ConfigurationData.Data?,
        productId: String?,
    ) {
        val view = whole?.let { if (productId == null) Filtered.all(it) else Filtered.of(it, productId) }
        put("items", JsonArray(view?.items.orEmpty().map(::item)))
        put("usages", JsonArray(view?.usages.orEmpty().map(::usage)))
        put("configurations", JsonArray(view?.configurations.orEmpty().map(::variant)))
        put("changeRequests", JsonArray(view?.requests.orEmpty().map(::request)))
        put("changeOrders", JsonArray(view?.orders.orEmpty().map(::order)))
        put(
            "sections",
            buildJsonObject {
                section("items", whole?.items, view?.items)
                section("usages", whole?.usages, view?.usages)
                section("configurations", whole?.configurations, view?.configurations)
                section("changeRequests", whole?.requests, view?.requests)
                section("changeOrders", whole?.orders, view?.orders)
            },
        )
        put("truncated", whole?.truncated ?: false)
        if (productId != null) {
            val found = view?.isEmpty() == false
            // unknown when the data is missing or the list of product ids was cut
            val matched: Boolean? =
                when {
                    whole == null -> null
                    found || productId in whole.productIds.entries -> true
                    whole.productIds.cut -> null
                    else -> false
                }
            val stated: Boolean? =
                when {
                    matched != true -> null
                    found -> true
                    whole?.truncated == true -> null
                    else -> false
                }
            put("productMatched", matched?.let { JsonPrimitive(it) } ?: JsonNull)
            put("statedForProduct", stated?.let { JsonPrimitive(it) } ?: JsonNull)
        }
    }

    private fun JsonObjectBuilder.section(
        name: String,
        list: ConfigurationList<*>?,
        returned: List<*>?,
    ) {
        put(
            name,
            buildJsonObject {
                put("total", list?.total ?: 0)
                put("returned", returned?.size ?: 0)
            },
        )
    }

    private class Filtered(
        val items: List<ConfigurationItemEntry>,
        val usages: List<ConfigurationUsage>,
        val configurations: List<ConfigurationVariant>,
        val requests: List<ConfigurationRequest>,
        val orders: List<ConfigurationOrder>,
    ) {
        fun isEmpty(): Boolean =
            items.isEmpty() &&
                usages.isEmpty() &&
                configurations.isEmpty() &&
                requests.isEmpty() &&
                orders.isEmpty()

        companion object {
            fun all(data: ConfigurationData.Data) =
                Filtered(
                    data.items.entries,
                    data.usages.entries,
                    data.configurations.entries,
                    data.requests.entries,
                    data.orders.entries,
                )

            fun of(
                data: ConfigurationData.Data,
                id: String,
            ): Filtered {
                val requests = data.requests.entries.filter { r -> r.revisions.entries.any { it.productId == id } }
                val requestIds = requests.mapTo(HashSet()) { it.id }
                return Filtered(
                    data.items.entries.filter { it.target.productId == id },
                    data.usages.entries.filter { it.assembly.productId == id || it.child.productId == id },
                    data.configurations.entries.filter { c -> c.designs.entries.any { it.productId == id } },
                    requests,
                    data.orders.entries.filter { o -> o.requests.entries.any { it in requestIds } },
                )
            }
        }
    }

    private fun JsonObjectBuilder.optional(
        key: String,
        value: String?,
    ) {
        if (value != null) put(key, value)
    }

    private fun JsonObjectBuilder.reference(ref: ConfigurationRef) {
        optional("productId", ref.productId)
        put("name", ref.name)
        optional("revision", ref.revision)
    }

    private fun references(list: ConfigurationList<ConfigurationRef>): JsonArray =
        JsonArray(list.entries.map { ref -> buildJsonObject { reference(ref) } })

    private fun person(person: ConfigurationPerson): JsonObject =
        buildJsonObject {
            put("personId", person.personId)
            optional("lastName", person.lastName)
            optional("firstName", person.firstName)
            put("organization", person.organization)
            optional("role", person.role)
        }

    private fun item(item: ConfigurationItemEntry): JsonObject =
        buildJsonObject {
            reference(item.target)
            optional("description", item.description)
            optional("status", item.status)
            item.approver?.let { put("approver", person(it)) }
            optional("approvalDate", item.approvalDate)
            put(
                "earlier",
                JsonArray(
                    item.earlier.entries.map {
                        buildJsonObject {
                            put("id", it.id)
                            optional("description", it.description)
                        }
                    },
                ),
            )
            put("earlierTotal", item.earlier.total)
        }

    private fun usage(usage: ConfigurationUsage): JsonObject =
        buildJsonObject {
            optional("usageId", usage.usageId)
            optional("assemblyProductId", usage.assembly.productId)
            put("assemblyName", usage.assembly.name)
            optional("assemblyRevision", usage.assembly.revision)
            optional("childProductId", usage.child.productId)
            put("childName", usage.child.name)
            optional("childRevision", usage.child.revision)
            put("id", usage.effectivityId)
            usage.range?.let { put("range", range(it)) }
        }

    private fun range(range: ConfigurationRange): JsonObject =
        buildJsonObject {
            when (range) {
                is ConfigurationRange.Dates -> {
                    put("kind", "dates")
                    optional("from", range.from)
                    optional("until", range.until)
                }
                is ConfigurationRange.Serial -> {
                    put("kind", "serial")
                    put("from", range.from)
                    optional("to", range.to)
                }
                is ConfigurationRange.Lot -> {
                    put("kind", "lot")
                    put("lot", range.lot)
                    put("size", range.size)
                }
            }
        }

    private fun variant(variant: ConfigurationVariant): JsonObject =
        buildJsonObject {
            put("id", variant.id)
            put("name", variant.name)
            optional("description", variant.description)
            optional("purpose", variant.purpose)
            put(
                "concept",
                buildJsonObject {
                    put("id", variant.conceptId)
                    put("name", variant.conceptName)
                    optional("description", variant.conceptDescription)
                    put("marketSegment", variant.marketSegment)
                },
            )
            put("designs", references(variant.designs))
            put("designsTotal", variant.designs.total)
        }

    private fun request(request: ConfigurationRequest): JsonObject =
        buildJsonObject {
            put("id", request.id)
            put("description", request.description)
            request.requester?.let { put("requester", person(it)) }
            put("revisions", references(request.revisions))
            put("revisionsTotal", request.revisions.total)
        }

    private fun order(order: ConfigurationOrder): JsonObject =
        buildJsonObject {
            put("id", order.id)
            optional("description", order.description)
            put("requests", JsonArray(order.requests.entries.map { JsonPrimitive(it) }))
            put("requestsTotal", order.requests.total)
        }
}
