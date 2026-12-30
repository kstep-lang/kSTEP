package dev.kstep.desktop.ui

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
import dev.kstep.desktop.run.ShownConfiguration

/** One line of a card. No `toString` shows the text: it is partly personal data (ADR-0240). */
internal class ConfigurationLine(
    val text: String,
    val indented: Boolean = false,
) {
    override fun toString(): String = "ConfigurationLine"
}

internal class ConfigurationCard(
    val title: String,
    val lines: List<ConfigurationLine>,
) {
    override fun toString(): String = "ConfigurationCard"
}

/** [note] says that the list was cut. */
internal class ConfigurationSection(
    val heading: String,
    val cards: List<ConfigurationCard>,
    val note: String?,
) {
    override fun toString(): String = "ConfigurationSection"
}

/** The sections of the dialog; a section without cards is left out (ADR-0240). */
internal fun configurationCards(data: ConfigurationData.Data): List<ConfigurationSection> =
    listOfNotNull(
        section("Parts and assemblies", partCards(data), cutNote(data.items)),
        section("Change requests", data.requests.entries.map { requestCard(it, data) }, cutNote(data.requests)),
        section("Change orders", data.orders.entries.map(::orderCard), cutNote(data.orders)),
        section("Configuration items", data.configurations.entries.map(::variantCard), cutNote(data.configurations)),
    )

/** The one status line of the dialog: how current the data is, and why there is none. Holds no value of the script. */
internal fun configurationStatusText(shown: ShownConfiguration): String {
    val suffix =
        when (val data = shown.data) {
            null -> null
            ConfigurationData.None -> "That run declared no configuration data."
            ConfigurationData.Withheld ->
                "The configuration data is withheld because the script read values from a values file."
            ConfigurationData.TooLarge -> "The configuration data is too large to show. The preview is not affected."
            ConfigurationData.Unreadable ->
                "The configuration data of that run could not be read. The preview is not affected."
            is ConfigurationData.Data -> if (data.truncated) "Not all entries are shown." else null
        }
    return listOfNotNull(shown.line, suffix).joinToString(" ")
}

/** "bracket (P1), revision B". */
internal fun referenceText(ref: ConfigurationRef): String =
    partName(ref) + (ref.revision?.let { ", revision $it" } ?: "")

private fun partName(ref: ConfigurationRef): String = "${ref.name} (${ref.productId ?: "no product id"})"

private fun section(
    heading: String,
    cards: List<ConfigurationCard>,
    note: String?,
): ConfigurationSection? = if (cards.isEmpty() && note == null) null else ConfigurationSection(heading, cards, note)

private fun cutNote(list: ConfigurationList<*>): String? =
    if (list.cut) "${list.entries.size} of ${list.total} shown" else null

private fun cutSuffix(list: ConfigurationList<*>): String = cutNote(list)?.let { " ($it)" } ?: ""

private fun refs(list: ConfigurationList<ConfigurationRef>): String =
    list.entries.joinToString("; ", transform = ::referenceText) + cutSuffix(list)

/** One card per formation with data of its own or with effectivity as an assembly; bare references get none. */
private fun partCards(data: ConfigurationData.Data): List<ConfigurationCard> {
    val items = LinkedHashMap<Int, ConfigurationItemEntry>()
    data.items.entries.forEach { items.putIfAbsent(it.target.ref, it) }
    val targets = LinkedHashMap<Int, ConfigurationRef>()
    items.values.forEach { targets[it.target.ref] = it.target }
    data.usages.entries.forEach { targets.putIfAbsent(it.assembly.ref, it.assembly) }
    return targets.values.map { ref ->
        val item = items[ref.ref]
        val lines = mutableListOf<ConfigurationLine>()
        if (item != null) {
            lines += itemLines(item)
        } else if (!data.items.cut) {
            lines += ConfigurationLine(revisionText(ref))
        } else if (ref.revision != null) {
            lines += ConfigurationLine(revisionText(ref))
            lines += ConfigurationLine("Details not shown")
        } else {
            lines += ConfigurationLine("Revision not shown")
        }
        val requests = data.requests.entries.filter { r -> r.revisions.entries.any { it.ref == ref.ref } }
        if (requests.isNotEmpty()) {
            lines += ConfigurationLine("Change requests: " + requests.joinToString("; ") { it.id })
        }
        lines += usageLines(data.usages.entries.filter { it.assembly.ref == ref.ref })
        ConfigurationCard(partName(ref), lines)
    }
}

private fun revisionText(ref: ConfigurationRef): String = ref.revision?.let { "Revision $it" } ?: "No revision declared"

private fun statusWord(status: String?): String =
    when (status) {
        "approved" -> "approved"
        "not_yet_approved" -> "not yet approved"
        "disapproved" -> "disapproved"
        "withdrawn" -> "withdrawn"
        else -> "status not stated"
    }

private fun itemLines(item: ConfigurationItemEntry): List<ConfigurationLine> {
    val lines = mutableListOf(ConfigurationLine("${revisionText(item.target)} · ${statusWord(item.status)}"))
    item.description?.let { lines += ConfigurationLine(it) }
    item.approver?.let {
        val lead = if (item.status == "approved") "Approved by" else "Approver:"
        lines += ConfigurationLine("$lead ${personText(it)}")
    }
    item.approvalDate?.let { lines += ConfigurationLine("Date: $it") }
    val earlier = item.earlier
    if (earlier.entries.any { it.description != null }) {
        lines += ConfigurationLine("Earlier revisions:" + cutSuffix(earlier))
        earlier.entries.forEach { entry ->
            lines += ConfigurationLine(entry.id + (entry.description?.let { ": $it" } ?: ""), indented = true)
        }
    } else if (earlier.entries.isNotEmpty() || earlier.cut) {
        lines +=
            ConfigurationLine("Earlier revisions: " + earlier.entries.joinToString(", ") { it.id } + cutSuffix(earlier))
    }
    return lines
}

/** "Ada Lovelace (id al), ACME, role quality"; without a name "id al, ACME". */
private fun personText(person: ConfigurationPerson): String {
    val name = listOfNotNull(person.firstName, person.lastName).joinToString(" ")
    val who = if (name.isEmpty()) "id ${person.personId}" else "$name (id ${person.personId})"
    return "$who, ${person.organization}" + (person.role?.let { ", role $it" } ?: "")
}

private fun usageLines(usages: List<ConfigurationUsage>): List<ConfigurationLine> =
    usages
        .groupBy { it.child.ref to it.usageId }
        .values
        .flatMap { group ->
            val first = group.first()
            val head = "Uses " + referenceText(first.child) + (first.usageId?.let { ", usage $it" } ?: "")
            listOf(ConfigurationLine(head)) +
                group.map { ConfigurationLine("${it.effectivityId}: ${rangeText(it.range)}", indented = true) }
        }

private fun rangeText(range: ConfigurationRange?): String =
    when (range) {
        null -> "name only, no range stated"
        is ConfigurationRange.Serial ->
            range.to?.let { "serial numbers ${range.from} to $it" } ?: "serial numbers from ${range.from}"
        is ConfigurationRange.Lot -> "lot ${range.lot}, size ${range.size}"
        is ConfigurationRange.Dates ->
            listOfNotNull("dates", range.from?.let { "from $it" }, range.until?.let { "until $it" }).joinToString(" ")
    }

private fun requestCard(
    request: ConfigurationRequest,
    data: ConfigurationData.Data,
): ConfigurationCard {
    val lines = mutableListOf<ConfigurationLine>()
    request.requester?.let { lines += ConfigurationLine("Requester: ${personText(it)}") }
    if (request.revisions.entries.isNotEmpty()) {
        lines += ConfigurationLine("Affects: " + refs(request.revisions))
    }
    // never "no order": the order list or its sub lists may be cut
    val orders = data.orders.entries.filter { request.id in it.requests.entries }
    if (orders.isNotEmpty()) lines += ConfigurationLine("Ordered by " + orders.joinToString("; ") { it.id })
    return ConfigurationCard("${request.id}: ${request.description}", lines)
}

private fun orderCard(order: ConfigurationOrder): ConfigurationCard {
    val requests = order.requests
    val lines =
        if (requests.entries.isEmpty() && !requests.cut) {
            emptyList()
        } else {
            listOf(ConfigurationLine("Requests: " + requests.entries.joinToString("; ") + cutSuffix(requests)))
        }
    return ConfigurationCard(order.id + (order.description?.let { ": $it" } ?: ""), lines)
}

private fun variantCard(variant: ConfigurationVariant): ConfigurationCard {
    val lines =
        mutableListOf(
            ConfigurationLine(
                "Concept ${variant.conceptId}: ${variant.conceptName}, market segment ${variant.marketSegment}",
            ),
        )
    variant.conceptDescription?.let { lines += ConfigurationLine("Concept description: $it") }
    variant.purpose?.let { lines += ConfigurationLine("Purpose: $it") }
    variant.description?.let { lines += ConfigurationLine("Description: $it") }
    if (variant.designs.entries.isNotEmpty()) lines += ConfigurationLine("Designs: " + refs(variant.designs))
    return ConfigurationCard("${variant.id}: ${variant.name}", lines)
}
