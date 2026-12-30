package dev.kstep.desktop.run

import dev.kstep.cli.DesktopConfigurationLimits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate

/**
 * Reads the `configurationData` block of the render worker (ADR-0240). The JSON is hostile input (a script made it):
 * fail closed, the block is accepted as a whole or not at all, sizes and list lengths are checked before the content,
 * never throws. Texts with control, format, private use, surrogate or line separator characters are refused.
 */
internal object ConfigurationDataParser {
    private const val DATE_CHARS = 10
    private val datePattern = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val statuses = setOf("not_yet_approved", "approved", "disapproved", "withdrawn")
    private val statusOnly = setOf("version", "status")
    private val sectionNames = listOf("items", "usages", "configurations", "requests", "orders", "productIds")
    private val refKeys = setOf("ref", "name")
    private val refOptional = setOf("productId", "revision")

    private class Invalid : RuntimeException()

    fun of(lastLine: String): ConfigurationData =
        try {
            parse(Json.parseToJsonElement(lastLine) as? JsonObject ?: return ConfigurationData.Unreadable)
        } catch (_: RuntimeException) {
            ConfigurationData.Unreadable
        } catch (_: StackOverflowError) {
            ConfigurationData.Unreadable
        }

    fun parse(document: JsonObject): ConfigurationData =
        try {
            block(obj(document[DesktopConfigurationLimits.KEY]))
        } catch (_: RuntimeException) {
            ConfigurationData.Unreadable
        } catch (_: StackOverflowError) {
            ConfigurationData.Unreadable
        }

    private fun block(block: JsonObject): ConfigurationData {
        check(int(block["version"]) == DesktopConfigurationLimits.VERSION)
        return when (string(block["status"])) {
            "ok" -> data(block)
            "none" -> ConfigurationData.None.also { check(block.keys == statusOnly) }
            "withheld" -> ConfigurationData.Withheld.also { check(block.keys == statusOnly) }
            "too_large" -> ConfigurationData.TooLarge.also { check(block.keys == statusOnly) }
            else -> ConfigurationData.Unreadable
        }
    }

    private fun data(block: JsonObject): ConfigurationData.Data {
        exact(block, statusOnly + sectionNames + "sections" + "truncated")
        // sizes before anything is read
        check(
            block.toString().toByteArray(Charsets.UTF_8).size <= DesktopConfigurationLimits.MAX_BLOCK_BYTES,
        )
        val items = list(block["items"], DesktopConfigurationLimits.ITEMS)
        val usages = list(block["usages"], DesktopConfigurationLimits.USAGES)
        val variants = list(block["configurations"], DesktopConfigurationLimits.CONFIGURATIONS)
        val requests = list(block["requests"], DesktopConfigurationLimits.REQUESTS)
        val orders = list(block["orders"], DesktopConfigurationLimits.ORDERS)
        val productIds = list(block["productIds"], DesktopConfigurationLimits.PRODUCT_IDS)

        val sections = obj(block["sections"])
        exact(sections, sectionNames.toSet())
        val returned = listOf(items, usages, variants, requests, orders, productIds).map { it.size }
        val totals =
            sectionNames.mapIndexed { i, name ->
                val section = obj(sections[name])
                exact(section, setOf("total", "returned"))
                check(int(section["returned"]) == returned[i])
                int(section["total"]).also { check(it >= returned[i]) }
            }

        val parsed =
            ConfigurationData.Data(
                items = ConfigurationList(items.map { item(obj(it)) }, totals[0]),
                usages = ConfigurationList(usages.map { usage(obj(it)) }, totals[1]),
                configurations = ConfigurationList(variants.map { variant(obj(it)) }, totals[2]),
                requests = ConfigurationList(requests.map { request(obj(it)) }, totals[3]),
                orders = ConfigurationList(orders.map { order(obj(it)) }, totals[4]),
                productIds = ConfigurationList(productIds.map { text(it) }, totals[5]),
                truncated = bool(block["truncated"]),
            )
        val cut =
            listOf(
                parsed.items,
                parsed.usages,
                parsed.configurations,
                parsed.requests,
                parsed.orders,
                parsed.productIds,
            ).any { it.cut } ||
                parsed.items.entries.any { it.earlier.cut } ||
                parsed.configurations.entries.any { it.designs.cut } ||
                parsed.requests.entries.any { it.revisions.cut } ||
                parsed.orders.entries.any { it.requests.cut }
        check(parsed.truncated == cut)
        return parsed
    }

    private fun item(json: JsonObject): ConfigurationItemEntry {
        keys(
            json,
            refKeys + "earlier" + "earlierTotal",
            refOptional + "description" + "status" + "approver" + "approvalDate",
        )
        val earlier =
            sublist(json["earlier"], json["earlierTotal"]) {
                val entry = obj(it)
                keys(entry, setOf("id"), setOf("description"))
                ConfigurationEarlier(text(entry["id"]), entry["description"]?.let(::text))
            }
        return ConfigurationItemEntry(
            target = refFields(json),
            description = json["description"]?.let(::text),
            status = json["status"]?.let { element -> string(element).also { check(it in statuses) } },
            approver = json["approver"]?.let { person(obj(it), withRole = true) },
            approvalDate = json["approvalDate"]?.let(::date),
            earlier = earlier,
        )
    }

    private fun usage(json: JsonObject): ConfigurationUsage {
        keys(json, setOf("assembly", "child", "id"), setOf("usageId", "range"))
        return ConfigurationUsage(
            usageId = json["usageId"]?.let(::text),
            assembly = ref(obj(json["assembly"])),
            child = ref(obj(json["child"])),
            effectivityId = text(json["id"]),
            range = json["range"]?.let { range(obj(it)) },
        )
    }

    private fun range(json: JsonObject): ConfigurationRange =
        when (string(json["kind"])) {
            "dates" -> {
                keys(json, setOf("kind"), setOf("from", "until"))
                check("from" in json || "until" in json)
                ConfigurationRange.Dates(json["from"]?.let(::date), json["until"]?.let(::date))
            }
            "serial" -> {
                keys(json, setOf("kind", "from"), setOf("to"))
                ConfigurationRange.Serial(text(json["from"]), json["to"]?.let(::text))
            }
            "lot" -> {
                exact(json, setOf("kind", "lot", "size"))
                ConfigurationRange.Lot(text(json["lot"]), int(json["size"]).also { check(it >= 1) })
            }
            else -> throw Invalid()
        }

    private fun variant(json: JsonObject): ConfigurationVariant {
        keys(json, setOf("id", "name", "concept", "designs", "designsTotal"), setOf("description", "purpose"))
        val concept = obj(json["concept"])
        keys(concept, setOf("id", "name", "marketSegment"), setOf("description"))
        return ConfigurationVariant(
            id = text(json["id"]),
            name = text(json["name"]),
            description = json["description"]?.let(::text),
            purpose = json["purpose"]?.let(::text),
            conceptId = text(concept["id"]),
            conceptName = text(concept["name"]),
            conceptDescription = concept["description"]?.let(::text),
            marketSegment = text(concept["marketSegment"]),
            designs = sublist(json["designs"], json["designsTotal"]) { ref(obj(it)) },
        )
    }

    private fun request(json: JsonObject): ConfigurationRequest {
        keys(json, setOf("id", "description", "revisions", "revisionsTotal"), setOf("requester"))
        return ConfigurationRequest(
            id = text(json["id"]),
            description = text(json["description"]),
            requester = json["requester"]?.let { person(obj(it), withRole = false) },
            revisions = sublist(json["revisions"], json["revisionsTotal"]) { ref(obj(it)) },
        )
    }

    private fun order(json: JsonObject): ConfigurationOrder {
        keys(json, setOf("id", "requests", "requestsTotal"), setOf("description"))
        return ConfigurationOrder(
            id = text(json["id"]),
            description = json["description"]?.let(::text),
            requests = sublist(json["requests"], json["requestsTotal"], ::text),
        )
    }

    private fun person(
        json: JsonObject,
        withRole: Boolean,
    ): ConfigurationPerson {
        val required = setOf("personId", "organization")
        keys(
            json,
            if (withRole) required + "role" else required,
            setOf("lastName", "firstName"),
        )
        return ConfigurationPerson(
            personId = text(json["personId"]),
            lastName = json["lastName"]?.let(::text),
            firstName = json["firstName"]?.let(::text),
            organization = text(json["organization"]),
            role = json["role"]?.let(::text),
        )
    }

    private fun ref(json: JsonObject): ConfigurationRef {
        keys(json, refKeys, refOptional)
        return refFields(json)
    }

    private fun refFields(json: JsonObject): ConfigurationRef {
        val number = int(json["ref"])
        check(number in 0..DesktopConfigurationLimits.MAX_REF)
        return ConfigurationRef(
            ref = number,
            productId = json["productId"]?.let(::text),
            name = text(json["name"]),
            revision = json["revision"]?.let(::text),
        )
    }

    private fun <T> sublist(
        element: JsonElement?,
        total: JsonElement?,
        entry: (JsonElement) -> T,
    ): ConfigurationList<T> {
        val array = list(element, DesktopConfigurationLimits.SUBLIST)
        val count = int(total)
        check(count >= array.size)
        return ConfigurationList(array.map(entry), count)
    }

    private fun exact(
        json: JsonObject,
        keys: Set<String>,
    ) = check(json.keys == keys)

    private fun keys(
        json: JsonObject,
        required: Set<String>,
        optional: Set<String>,
    ) {
        check(json.keys.containsAll(required))
        check(json.keys.all { it in required || it in optional })
    }

    private fun text(element: JsonElement?): String {
        val value = string(element)
        check(value.length <= DesktopConfigurationLimits.TEXT_CHARS)
        var i = 0
        while (i < value.length) {
            val codePoint = value.codePointAt(i)
            val type = Character.getType(codePoint).toByte()
            check(
                type != Character.CONTROL &&
                    type != Character.FORMAT &&
                    type != Character.PRIVATE_USE &&
                    type != Character.SURROGATE &&
                    type != Character.LINE_SEPARATOR &&
                    type != Character.PARAGRAPH_SEPARATOR,
            )
            i += Character.charCount(codePoint)
        }
        return value
    }

    private fun date(element: JsonElement): String {
        val value = string(element)
        check(value.length == DATE_CHARS && datePattern.matches(value))
        LocalDate.parse(value)
        return value
    }

    private fun check(condition: Boolean) {
        if (!condition) throw Invalid()
    }

    private fun obj(element: JsonElement?): JsonObject = element as? JsonObject ?: throw Invalid()

    private fun list(
        element: JsonElement?,
        max: Int,
    ): JsonArray {
        val array = element as? JsonArray ?: throw Invalid()
        check(array.size <= max)
        return array
    }

    private fun string(element: JsonElement?): String {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(p.isString)
        return p.content
    }

    private fun int(element: JsonElement?): Int {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(!p.isString)
        return p.intOrNull ?: throw Invalid()
    }

    private fun bool(element: JsonElement?): Boolean {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(!p.isString)
        return p.booleanOrNull ?: throw Invalid()
    }
}
