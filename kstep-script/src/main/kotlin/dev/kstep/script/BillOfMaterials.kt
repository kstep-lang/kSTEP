package dev.kstep.script

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.generated.ap242v1.ProductDefinitionOccurrence
import dev.kstep.generated.ap242v1.ProductDefinitionOrReference
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.IdentityHashMap

// The bill of materials of a model (ADR-0212): a pure computation over the product structure, without OCCT and without
// input or output. Entities are compared by identity (they are data classes, two equal instances are two things), and
// every order comes from a list, never from an identity map.

/** Whether a line has components of its own. Experimental until 1.0. */
enum class BomKind(
    val id: String,
) {
    ASSEMBLY("assembly"),
    PART("part"),
}

/** The mass of one line of a [BillOfMaterials]. Experimental until 1.0. */
sealed interface BomMass {
    /** [eachKg] is the mass of one piece, [totalKg] of all pieces in the top assembly; both rounded to 6 digits. */
    data class Known(
        val eachKg: Double,
        val totalKg: Double,
    ) : BomMass

    /** An assembly with at least one missing mass; [knownTotalKg] is the sum of the known ones, `null` when none. */
    data class Incomplete(
        val knownTotalKg: Double?,
    ) : BomMass

    /** No mass: [reason] is a [MassReason.id] or `no_part_block`. */
    data class Missing(
        val reason: String,
    ) : BomMass

    /** The mass equals a number of a values file (ADR-0205). */
    data object Withheld : BomMass
}

/**
 * One line of an assembly. [position] is `0` for the top assembly, then `1`, `2`, `2.1`; [quantity] counts the pieces
 * in the direct parent, [totalQuantity] in the top assembly. Experimental until 1.0.
 */
data class BomLine(
    val position: String,
    val level: Int,
    val kind: BomKind,
    /** `null` when the part number is blank. Ids are never cleaned (ADR-0205). */
    val partNumber: String?,
    val name: String?,
    val quantity: Long,
    val totalQuantity: Long,
    val material: String?,
    val mass: BomMass,
    /** An assembly that also has a body of its own, whose mass is part of its mass. */
    val includesOwnBody: Boolean,
    /** `null` when the part is not marked as bought (ADR-0213). */
    val purchased: PurchaseInfo? = null,
    /** The declared revision id (ADR-0234), `null` when none was declared. */
    val revision: String? = null,
)

/** All pieces of one single part (no components) in one top assembly. Experimental until 1.0. */
data class BomTotal(
    val partNumber: String?,
    val name: String?,
    val totalQuantity: Long,
    val material: String?,
    val mass: BomMass,
    /** `null` when the part is not marked as bought (ADR-0213). */
    val purchased: PurchaseInfo? = null,
    /** The declared revision id (ADR-0234), `null` when none was declared. */
    val revision: String? = null,
)

/** One top assembly: its own line, the lines below it in pre-order and the totals of its parts. Experimental until 1.0. */
data class BomAssembly(
    val root: BomLine,
    val items: List<BomLine>,
    val totals: List<BomTotal>,
    /** Different products in this assembly whose mass is missing or withheld. */
    val partsWithoutMass: Int,
)

/** A registered part that no assembly uses. Experimental until 1.0. */
data class BomPartRef(
    val partNumber: String?,
    val name: String?,
)

/** The result of [billOfMaterials]. Experimental until 1.0. */
data class BillOfMaterials(
    val assemblies: List<BomAssembly>,
    val unusedParts: List<BomPartRef>,
)

/** Error codes of the bill of materials (ADR-0212). Experimental until 1.0. */
object KStepBomCodes {
    const val NO_ASSEMBLY = "KSTEP-B-001"
    const val CYCLE = "KSTEP-B-002"
    const val UNUSABLE_USAGE = "KSTEP-B-003"
    const val DUPLICATE_NUMBER = "KSTEP-B-004"
    const val LIMIT = "KSTEP-B-005"
    const val OUTPUT = "KSTEP-B-006"
}

/** A bill of materials that cannot be built; [message] does not repeat the [code]. Experimental until 1.0. */
class BomException(
    val code: String,
    message: String,
) : RuntimeException(message)

internal object BomLimits {
    const val MAX_USAGES = 16384
    const val MAX_LINES = 4096
    const val MAX_DEPTH = 64
    const val MAX_QUANTITY = 1_000_000_000L
}

private const val NO_PART_BLOCK = "no_part_block"
private const val SHOWN_NUMBER = 64
private val ROUNDING = MathContext(6, RoundingMode.HALF_UP)

/**
 * The parts list of the assemblies of [model] (ADR-0212). Experimental until 1.0. Throws [BomException] when the
 * product structure cannot be listed; it never guesses a quantity and never cuts a list.
 */
fun billOfMaterials(model: KStepModel): BillOfMaterials = BomComputation(model).compute()

/**
 * The definitions of the top assemblies of [model], in the order of the parts list (ADR-0234): no parent and at least
 * one component. Experimental until 1.0. Throws [BomException] like [billOfMaterials] for a structure it cannot walk.
 */
fun topAssemblyDefinitions(model: KStepModel): List<ProductDefinition> = BomComputation(model).topDefinitions()

private class Component(
    val node: Node,
    var quantity: Long = 0,
)

/** One product definition in the usage graph. */
private class Node(
    val definition: ProductDefinition,
) {
    val components = ArrayList<Component>()
    val byChild = IdentityHashMap<ProductDefinition, Component>()
    var parents = 0
}

/** One place in the expanded tree. */
private class Place(
    val node: Node,
    val level: Int,
    val position: String,
    val quantity: Long,
    val totalQuantity: Long,
)

/** The mass of one piece of a product definition; [known] is `null` when nothing of it is known. */
private class UnitMass(
    val known: BigDecimal?,
    val complete: Boolean,
    /** Why the own body has no mass, `null` when it has one or there is no own body. */
    val ownReason: String?,
    val outOfRange: Boolean,
    val withheld: Boolean,
)

private class Expansion(
    val top: Node,
    val places: List<Place>,
    /** The single parts in the order of their first place, with their number of pieces. */
    val parts: List<Pair<Node, Long>>,
)

private class BomComputation(
    private val model: KStepModel,
) {
    private val display = model.display
    private val summaries: Map<String, PartSummary> = model.parts.associateBy { it.id }
    private val bodies =
        IdentityHashMap<ProductDefinition, Boolean>().apply {
            model.shapes.forEach { put(it.productDefinition, true) }
        }
    private val nodes = IdentityHashMap<ProductDefinition, Node>()
    private val nodeList = ArrayList<Node>()
    private var lineCount = 0

    // By formation identity, built once (ADR-0234): no search per line.
    private val revisions =
        IdentityHashMap<ProductDefinitionFormation, DeclaredRevision>().apply {
            model.revisions.forEach { put(it.productDefinition.formation, it) }
        }

    /** The usage graph, checked: the registered definitions and the nodes, parents before their components. */
    private class Graph(
        val registered: List<ProductDefinition>,
        val order: List<Node>,
    )

    private fun graph(): Graph {
        val usages = usages()
        val links = usages.map { resolveParent(it) to resolveChild(it) }
        if (links.isEmpty()) {
            throw BomException(KStepBomCodes.NO_ASSEMBLY, "the script declares no assembly usage, there is no assembly")
        }
        val registered = registeredDefinitions()
        requireUniqueNumbers(registered + links.flatMap { listOf(it.first, it.second) })
        links.forEach { (parent, child) -> connect(parent, child) }
        return Graph(registered, topologicalOrder())
    }

    private fun tops(): List<Node> = nodeList.filter { it.parents == 0 && it.components.isNotEmpty() }

    fun topDefinitions(): List<ProductDefinition> {
        graph()
        return tops().map { it.definition }
    }

    fun compute(): BillOfMaterials {
        val graph = graph()
        val registered = graph.registered
        val order = graph.order
        val expansions = tops().map { expand(it) }
        val masses = unitMasses(order, expansions)
        return BillOfMaterials(
            expansions.map { assembly(it, masses) },
            registered.distinctByIdentity().filter { it !in nodes.keys }.map { BomPartRef(number(it), name(it)) },
        )
    }

    private fun usages(): List<NextAssemblyUsageOccurrence> {
        val usages = model.roots.filterIsInstance<NextAssemblyUsageOccurrence>().distinctByIdentity()
        if (usages.size > BomLimits.MAX_USAGES) {
            throw limit("more than ${BomLimits.MAX_USAGES} assembly usages")
        }
        val known = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        usages.forEach { known[it] = true }
        val referenced = model.placements.map { it.usage } + model.usageStyles.map { it.usage }
        referenced.firstOrNull { it !in known.keys }?.let {
            throw unusable(it, "is placed or styled but not registered with root(...)")
        }
        return usages
    }

    private fun resolveParent(usage: NextAssemblyUsageOccurrence): ProductDefinition {
        val parent =
            usage.relatingProductDefinition as? ProductDefinition
                ?: throw unusable(usage, "has an occurrence as parent, which is not supported")
        // Else it would be unclear what is ordered, and the bought part would be missing in the totals (ADR-0213).
        if (purchased(parent) != null) {
            throw unusable(usage, "puts a component into a purchased part, which is not supported")
        }
        return parent
    }

    private fun resolveChild(usage: NextAssemblyUsageOccurrence): ProductDefinition {
        var end: ProductDefinitionOrReference = usage.relatedProductDefinition
        repeat(BomLimits.MAX_DEPTH) {
            when (val current = end) {
                is ProductDefinition -> return current
                is ProductDefinitionOccurrence ->
                    end = current.definition ?: throw unusable(usage, "names an occurrence without a definition")
                else -> throw unusable(usage, "has a component of an unsupported kind")
            }
        }
        return end as? ProductDefinition ?: throw unusable(usage, "has a chain of occurrences that is too long")
    }

    private fun unusable(
        usage: NextAssemblyUsageOccurrence,
        problem: String,
    ) = BomException(KStepBomCodes.UNUSABLE_USAGE, "assembly usage '${shownId(usage.id)}' $problem")

    private fun registeredDefinitions(): List<ProductDefinition> =
        model.roots.filterIsInstance<ProductDefinition>() +
            model.shapes.map { it.productDefinition } +
            model.sketches.map { it.productDefinition }

    private fun requireUniqueNumbers(definitions: List<ProductDefinition>) {
        val seen = HashMap<String, ProductDefinition>()
        for (definition in definitions) {
            val number = number(definition) ?: continue
            val first = seen.putIfAbsent(number, definition)
            if (first != null && first !== definition) {
                throw BomException(
                    KStepBomCodes.DUPLICATE_NUMBER,
                    "part number '${shownId(number)}' is used by two product definitions",
                )
            }
        }
    }

    private fun node(definition: ProductDefinition): Node =
        nodes[definition] ?: Node(definition).also {
            nodes[definition] = it
            nodeList += it
        }

    private fun connect(
        parent: ProductDefinition,
        child: ProductDefinition,
    ) {
        val above = node(parent)
        val below = node(child)
        val component =
            above.byChild[child] ?: Component(below).also {
                above.byChild[child] = it
                above.components += it
                below.parents++
            }
        component.quantity++
    }

    /** Kahn with the longest path, before anything recurses: parents before their components. */
    private fun topologicalOrder(): List<Node> {
        val open = IdentityHashMap<Node, Int>()
        val depth = IdentityHashMap<Node, Int>()
        nodeList.forEach { open[it] = it.parents }
        val order = ArrayList<Node>(nodeList.filter { it.parents == 0 })
        var next = 0
        var deepest = 0
        while (next < order.size) {
            val node = order[next++]
            val below = (depth[node] ?: 0) + 1
            for (component in node.components) {
                val child = component.node
                depth[child] = maxOf(depth[child] ?: 0, below)
                deepest = maxOf(deepest, below)
                val left = open.getValue(child) - 1
                open[child] = left
                if (left == 0) order += child
            }
        }
        if (order.size < nodeList.size) {
            throw BomException(KStepBomCodes.CYCLE, "the assembly structure contains a cycle")
        }
        if (deepest > BomLimits.MAX_DEPTH) throw limit("more than ${BomLimits.MAX_DEPTH} assembly levels")
        return order
    }

    private fun expand(top: Node): Expansion {
        val places = ArrayList<Place>()
        val partOrder = ArrayList<Node>()
        val pieces = IdentityHashMap<Node, Long>()

        fun add(place: Place) {
            if (++lineCount > BomLimits.MAX_LINES) throw limit("more than ${BomLimits.MAX_LINES} lines")
            places += place
            val node = place.node
            if (node.components.isEmpty()) {
                val before = pieces[node]
                if (before == null) partOrder += node
                pieces[node] = bounded((before ?: 0) + place.totalQuantity)
            }
            node.components.forEachIndexed { index, component ->
                val position = if (place.level == 0) "${index + 1}" else "${place.position}.${index + 1}"
                val total = bounded(Math.multiplyExact(place.totalQuantity, component.quantity))
                add(Place(component.node, place.level + 1, position, component.quantity, total))
            }
        }
        add(Place(top, 0, "0", 1, 1))
        return Expansion(top, places, partOrder.map { it to pieces.getValue(it) })
    }

    // Both factors are at most MAX_QUANTITY here, so the multiplication cannot overflow before this check.
    private fun bounded(quantity: Long): Long {
        if (quantity > BomLimits.MAX_QUANTITY) throw limit("a quantity above ${BomLimits.MAX_QUANTITY}")
        return quantity
    }

    /**
     * The mass per piece of every definition, components first. A definition is withheld as a whole when any number it
     * could be shown with is a number of a values file; a withheld mass enters no sum, else the difference would give it
     * away (ADR-0205).
     */
    private fun unitMasses(
        order: List<Node>,
        expansions: List<Expansion>,
    ): Map<Node, UnitMass> {
        val quantities = IdentityHashMap<Node, MutableSet<Long>>()
        expansions.forEach { expansion ->
            expansion.places.forEach {
                // Also the pieces per parent: a sum of a parent minus its other components would show that product.
                val shown = quantities.getOrPut(it.node) { HashSet() }
                shown.add(it.totalQuantity)
                shown.add(it.quantity)
            }
            expansion.parts.forEach { (node, pieces) -> quantities.getOrPut(node) { HashSet() }.add(pieces) }
        }
        val masses = IdentityHashMap<Node, UnitMass>()
        for (node in order.asReversed()) {
            masses[node] = unitMass(node, masses, quantities[node].orEmpty())
        }
        return masses
    }

    private fun unitMass(
        node: Node,
        masses: Map<Node, UnitMass>,
        quantities: Set<Long>,
    ): UnitMass {
        val summary = number(node.definition)?.let { summaries[it] }
        val leaf = node.components.isEmpty()
        val hasBody = leaf || summary != null || node.definition in bodies.keys
        var own: BigDecimal? = null
        var ownReason: String? = null
        if (hasBody) {
            when (val mass = summary?.mass) {
                is PartMass.Computed ->
                    if (mass.kg.isFinite()) {
                        own = BigDecimal.valueOf(mass.kg)
                    } else {
                        ownReason =
                            MassReason.OUT_OF_RANGE.id
                    }
                is PartMass.NotSpecified -> ownReason = mass.reason.id
                null -> ownReason = NO_PART_BLOCK
            }
        }
        var sum = own
        var complete = ownReason == null
        for (component in node.components) {
            val child = masses.getValue(component.node)
            if (!child.complete || child.withheld) complete = false
            val known = child.known.takeUnless { child.withheld } ?: continue
            sum = (sum ?: BigDecimal.ZERO) + known * BigDecimal.valueOf(component.quantity)
        }
        val outOfRange = sum != null && !rounded(sum).isFinite()
        if (outOfRange) {
            sum = null
            complete = false
        }
        // The own body counts too: the sum minus the shown components would give it away.
        val withheld =
            (own != null && holds(own)) ||
                (sum != null && (holds(sum) || quantities.any { holds(sum * BigDecimal.valueOf(it)) }))
        return UnitMass(sum, complete, ownReason, outOfRange, withheld)
    }

    private fun holds(value: BigDecimal): Boolean = display.holds(value.toDouble()) || display.holds(rounded(value))

    private fun rounded(value: BigDecimal): Double = value.round(ROUNDING).toDouble()

    private fun bomMass(
        node: Node,
        mass: UnitMass,
        quantity: Long,
    ): BomMass {
        if (mass.withheld) return BomMass.Withheld
        val total = mass.known?.let { rounded(it * BigDecimal.valueOf(quantity)) }
        val finite = total?.takeIf { it.isFinite() }
        val overflow = mass.outOfRange || total != finite
        return when {
            mass.complete && finite != null -> BomMass.Known(rounded(mass.known!!), finite)
            node.components.isEmpty() -> BomMass.Missing(mass.ownReason ?: MassReason.OUT_OF_RANGE.id)
            overflow -> BomMass.Missing(MassReason.OUT_OF_RANGE.id)
            else -> BomMass.Incomplete(finite)
        }
    }

    private fun assembly(
        expansion: Expansion,
        masses: Map<Node, UnitMass>,
    ): BomAssembly {
        val lines = expansion.places.map { line(it, masses.getValue(it.node)) }
        val totals =
            expansion.parts.map { (node, pieces) ->
                BomTotal(
                    number(node.definition),
                    name(node.definition),
                    pieces,
                    material(node.definition),
                    bomMass(node, masses.getValue(node), pieces),
                    purchased(node.definition),
                    revision(node.definition),
                )
            }
        val without =
            expansion.places
                .map { it.node }
                .distinctByIdentity()
                .count { masses.getValue(it).let { mass -> mass.ownReason != null || mass.withheld } }
        return BomAssembly(lines.first(), lines.drop(1), totals, without)
    }

    private fun line(
        place: Place,
        mass: UnitMass,
    ): BomLine {
        val node = place.node
        val definition = node.definition
        val assembly = node.components.isNotEmpty()
        return BomLine(
            position = place.position,
            level = place.level,
            kind = if (assembly) BomKind.ASSEMBLY else BomKind.PART,
            partNumber = number(definition),
            name = name(definition),
            quantity = place.quantity,
            totalQuantity = place.totalQuantity,
            material = material(definition),
            mass = bomMass(node, mass, place.totalQuantity),
            includesOwnBody =
                assembly && (definition in bodies.keys || number(definition)?.let { summaries[it] } != null),
            purchased = purchased(definition),
            revision = revision(definition),
        )
    }

    private fun revision(definition: ProductDefinition): String? = revisions[definition.formation]?.info?.id

    private fun number(definition: ProductDefinition): String? =
        definition.formation.ofProduct.id
            .takeIf { it.isNotBlank() }

    private fun name(definition: ProductDefinition): String? =
        definition.formation.ofProduct.name
            .takeIf { it.isNotBlank() }
            ?.let { display.clean(it) }

    private fun material(definition: ProductDefinition): String? =
        number(definition)
            ?.let { summaries[it]?.material?.name }
            ?.takeIf { it.isNotBlank() }
            ?.let { display.clean(it) }

    private fun purchased(definition: ProductDefinition): PurchaseInfo? =
        number(definition)?.let { summaries[it]?.purchased }?.cleaned(display)

    // Ids are reported as written (ADR-0205), but a message is cleaned like every message of a script.
    private fun shownId(id: String): String = display.clean(id).take(SHOWN_NUMBER)

    private fun limit(what: String) = BomException(KStepBomCodes.LIMIT, "the bill of materials would need $what")
}

private fun <T : Any> List<T>.distinctByIdentity(): List<T> {
    val seen = IdentityHashMap<T, Boolean>()
    return filter { seen.put(it, true) == null }
}
