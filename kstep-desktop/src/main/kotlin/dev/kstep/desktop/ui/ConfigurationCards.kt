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
import dev.kstep.desktop.run.LastRun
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
        section("Parts and assemblies", partCards(data), partsCutNote(data)),
        section("Change requests", data.requests.entries.map { requestCard(it, data) }, cutNote(data.requests)),
        section("Change orders", data.orders.entries.map(::orderCard), cutNote(data.orders)),
        section("Configuration items", data.configurations.entries.map(::variantCard), cutNote(data.configurations)),
    )

/**
 * The one status line of the dialog: how current the data is, and why there is none. Holds no value of the script.
 * Old data is said to be old first ("Not current.").
 */
internal fun configurationStatusText(shown: ShownConfiguration): String =
    listOfNotNull("Not current.".takeIf { shown.stale }, shown.line, statusSuffix(shown)).joinToString(" ")

private fun statusSuffix(shown: ShownConfiguration): String? {
    val stale = shown.stale
    return when (val data = shown.data) {
        null -> null
        ConfigurationData.None ->
            if (stale) {
                "The last successful run declared no configuration data."
            } else {
                "It declared no configuration data."
            }
        ConfigurationData.Withheld ->
            if (stale) {
                "In the last successful run the script read values from a values file, so its configuration data " +
                    "is withheld."
            } else {
                "The configuration data is withheld because the script read values from a values file."
            }
        ConfigurationData.TooLarge ->
            if (stale) {
                "The configuration data of the last successful run is too large to show."
            } else {
                "The configuration data is too large to show. The preview is not affected."
            }
        ConfigurationData.Unreadable -> unreadableText(shown.lastRun, stale)
        is ConfigurationData.Data -> if (data.truncated) "Not all entries are shown." else null
    }
}

private fun unreadableText(
    lastRun: LastRun,
    stale: Boolean,
): String {
    val what =
        if (stale) {
            "The configuration data of the last successful run could not be read."
        } else {
            "Its configuration data could not be read."
        }
    // while a run is on its way there is nothing to start again
    val advice =
        if (lastRun == LastRun.RUNNING) {
            "If this stays after this run, report it as a bug."
        } else {
            "Run the script again; if this stays, report it as a bug."
        }
    return listOfNotNull(what, advice, "The preview is not affected.".takeIf { !stale }).joinToString(" ")
}

/** How many entries each section has, and which lists are cut. A section without entries and not cut is left out. */
internal fun configurationCounts(data: ConfigurationData.Data): String {
    val parts = partCards(data).size
    val partsNote = partsCutNote(data)
    return listOfNotNull(
        when {
            partsNote != null -> "Parts and assemblies: $parts ${if (parts == 1) "card" else "cards"} ($partsNote)"
            parts > 0 -> "Parts and assemblies: $parts"
            else -> null
        },
        count("Change requests", data.requests),
        count("Change orders", data.orders),
        count("Configuration items", data.configurations),
    ).joinToString(" · ")
}

private fun count(
    heading: String,
    list: ConfigurationList<*>,
): String? =
    cutNote(list)?.let { "$heading: $it" } ?: list.entries.size
        .takeIf { it > 0 }
        ?.let { "$heading: $it" }

private fun partsCutNote(data: ConfigurationData.Data): String? =
    listOfNotNull(
        cutNote(data.items)?.let { "revision records: $it" },
        cutNote(data.usages)?.let { "effectivity records: $it" },
    ).joinToString("; ").ifEmpty { null }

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
    // only a usage shows that something is an assembly
    val assemblies = data.usages.entries.mapTo(HashSet()) { it.assembly.ref }
    return targets.values.map { ref ->
        val item = items[ref.ref]
        val lines = mutableListOf<ConfigurationLine>()
        if (item != null) {
            lines += itemLines(item)
        } else if (data.items.cut) {
            lines += ConfigurationLine(if (ref.revision != null) "Details not shown" else "Revision not shown")
        } else if (ref.revision == null) {
            lines += ConfigurationLine(revisionText(ref))
        }
        val requests = data.requests.entries.filter { r -> r.revisions.entries.any { it.ref == ref.ref } }
        if (requests.isNotEmpty()) {
            lines += ConfigurationLine("Change requests: " + requests.joinToString("; ") { it.id })
        }
        lines += usageLines(data.usages.entries.filter { it.assembly.ref == ref.ref })
        val kind = if (ref.ref in assemblies) "Assembly " else "Part or assembly "
        ConfigurationCard(kind + referenceText(ref), lines)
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
    item.approvalDate?.let { lines += ConfigurationLine("Approval date: $it") }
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
                group.map {
                    ConfigurationLine("Effectivity ${it.effectivityId}: ${rangeText(it.range)}", indented = true)
                }
        }

private fun rangeText(range: ConfigurationRange?): String =
    when (range) {
        null -> "no range stated"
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
    return ConfigurationCard("Change request ${request.id}: ${request.description}", lines)
}

private fun orderCard(order: ConfigurationOrder): ConfigurationCard {
    val requests = order.requests
    val lines =
        if (requests.entries.isEmpty() && !requests.cut) {
            emptyList()
        } else {
            listOf(ConfigurationLine("Requests: " + requests.entries.joinToString("; ") + cutSuffix(requests)))
        }
    return ConfigurationCard("Change order " + order.id + (order.description?.let { ": $it" } ?: ""), lines)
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
    return ConfigurationCard("Configuration item ${variant.id}: ${variant.name}", lines)
}
