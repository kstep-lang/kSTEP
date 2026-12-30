package dev.kstep.preview

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionOccurrence
import dev.kstep.generated.ap242v1.ProductDefinitionOrReference
import dev.kstep.script.DisplayText
import dev.kstep.script.KStepModel
import dev.kstep.script.RevisionInfo
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.UsageEffectivity
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.IdentityHashMap

private val logger = KotlinLogging.logger {}

/**
 * The configuration data a script declares (ADR-0240), for the desktop: only texts, numbers and lists, no model objects.
 * The values are statements of the script, partly personal data; no `toString` here shows any of them.
 */
sealed interface PreviewConfiguration {
    /** The script declares nothing. */
    data object None : PreviewConfiguration

    /** The run read a values file, so nothing derived from the model is shown (ADR-0210, ADR-0222). */
    data object Withheld : PreviewConfiguration

    /** The projection failed; the preview itself is not affected. */
    data object Failed : PreviewConfiguration

    class Data(
        val items: ConfigurationList<ConfigurationItemEntry>,
        val usages: ConfigurationList<ConfigurationUsage>,
        val configurations: ConfigurationList<ConfigurationVariant>,
        val requests: ConfigurationList<ConfigurationRequest>,
        val orders: ConfigurationList<ConfigurationOrder>,
        val productIds: ConfigurationList<String>,
    ) : PreviewConfiguration {
        override fun toString(): String = "PreviewConfiguration.Data"
    }
}

/** At most the first entries of a list; [total] larger than the size of [entries] means it was cut. */
class ConfigurationList<T>(
    val entries: List<T>,
    val total: Int,
) {
    override fun toString(): String = "ConfigurationList"
}

/** A formation (a revision of a part). [ref] is one number per formation; [revision] is `null` when none was declared. */
class ConfigurationRef(
    val ref: Int,
    val productId: String?,
    val name: String,
    val revision: String?,
) {
    override fun toString(): String = "ConfigurationRef"
}

class ConfigurationPerson(
    val personId: String,
    val lastName: String?,
    val firstName: String?,
    val organization: String,
    val role: String?,
) {
    override fun toString(): String = "ConfigurationPerson"
}

class ConfigurationEarlier(
    val id: String,
    val description: String?,
) {
    override fun toString(): String = "ConfigurationEarlier"
}

class ConfigurationItemEntry(
    val target: ConfigurationRef,
    val description: String?,
    val status: String?,
    val approver: ConfigurationPerson?,
    val approvalDate: String?,
    val earlier: ConfigurationList<ConfigurationEarlier>,
) {
    override fun toString(): String = "ConfigurationItemEntry"
}

class ConfigurationUsage(
    val usageId: String?,
    val assembly: ConfigurationRef,
    val child: ConfigurationRef,
    val effectivityId: String,
    val range: ConfigurationRange?,
) {
    override fun toString(): String = "ConfigurationUsage"
}

sealed interface ConfigurationRange {
    class Dates(
        val from: String?,
        val until: String?,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Dates"
    }

    class Serial(
        val from: String,
        val to: String?,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Serial"
    }

    class Lot(
        val lot: String,
        val size: Int,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Lot"
    }
}

/** A configuration item of a product concept with its designs. */
class ConfigurationVariant(
    val id: String,
    val name: String,
    val description: String?,
    val purpose: String?,
    val conceptId: String,
    val conceptName: String,
    val conceptDescription: String?,
    val marketSegment: String,
    val designs: ConfigurationList<ConfigurationRef>,
) {
    override fun toString(): String = "ConfigurationVariant"
}

class ConfigurationRequest(
    val id: String,
    val description: String,
    val requester: ConfigurationPerson?,
    val revisions: ConfigurationList<ConfigurationRef>,
) {
    override fun toString(): String = "ConfigurationRequest"
}

class ConfigurationOrder(
    val id: String,
    val description: String?,
    val requests: ConfigurationList<String>,
) {
    override fun toString(): String = "ConfigurationOrder"
}

/** The limits of the projection (ADR-0240); the desktop reads the same numbers. */
object ConfigurationLimits {
    const val ITEMS: Int = 200
    const val USAGES: Int = 200
    const val CONFIGURATIONS: Int = 100
    const val REQUESTS: Int = 100
    const val ORDERS: Int = 100
    const val SUBLIST: Int = 50
    const val PRODUCT_IDS: Int = 200
    const val TEXT_CHARS: Int = 256
    const val MAX_REF: Int = 99_999
}

private const val MAX_OCCURRENCE_DEPTH = 64
private const val REPLACEMENT = 0xFFFD

internal fun projectConfiguration(model: KStepModel): PreviewConfiguration =
    try {
        when {
            !declaresSomething(model) -> PreviewConfiguration.None
            model.display.withholds -> PreviewConfiguration.Withheld
            else -> Projection(model).data()
        }
    } catch (e: RuntimeException) {
        // no message: it could hold values of the script
        logger.warn { "the configuration data of the preview was not prepared (${e::class.simpleName})" }
        PreviewConfiguration.Failed
    }

private fun declaresSomething(model: KStepModel): Boolean =
    model.revisions.isNotEmpty() ||
        model.revisionStatuses.isNotEmpty() ||
        model.revisionSequences.isNotEmpty() ||
        model.usageEffectivities.isNotEmpty() ||
        model.configurations.isNotEmpty() ||
        model.changeRequests.isNotEmpty() ||
        model.changeOrders.isNotEmpty()

private class Projection(
    private val model: KStepModel,
) {
    private val display: DisplayText = model.display

    // over the whole model before anything is cut: a reference to a cut item keeps its revision
    private val revisionOf = IdentityHashMap<Any, String>()
    private val refs = IdentityHashMap<Any, Int>()

    init {
        for (declared in model.revisions) revisionOf.putIfAbsent(declared.productDefinition.formation, declared.info.id)
    }

    fun data(): PreviewConfiguration.Data =
        PreviewConfiguration.Data(
            items = items(),
            usages = cut(model.usageEffectivities, ConfigurationLimits.USAGES, ::usage),
            configurations =
                cut(model.configurations, ConfigurationLimits.CONFIGURATIONS) { item ->
                    ConfigurationVariant(
                        id = text(item.id),
                        name = text(item.name),
                        description = item.description?.let(::text),
                        purpose = item.purpose?.let(::text),
                        conceptId = text(item.concept.id),
                        conceptName = text(item.concept.name),
                        conceptDescription = item.concept.description?.let(::text),
                        marketSegment = text(item.concept.marketSegment),
                        designs = cut(item.designs, ConfigurationLimits.SUBLIST, ::ref),
                    )
                },
            requests =
                cut(model.changeRequests, ConfigurationLimits.REQUESTS) { request ->
                    ConfigurationRequest(
                        id = text(request.id),
                        description = text(request.description),
                        requester =
                            request.requester?.let {
                                ConfigurationPerson(
                                    text(it.personId),
                                    it.lastName?.let(::text),
                                    it.firstName?.let(::text),
                                    text(it.organization),
                                    null,
                                )
                            },
                        revisions = cut(request.revisions, ConfigurationLimits.SUBLIST, ::ref),
                    )
                },
            orders =
                cut(model.changeOrders, ConfigurationLimits.ORDERS) { order ->
                    ConfigurationOrder(
                        id = text(order.id),
                        description = order.description?.let(::text),
                        requests = cut(order.requests, ConfigurationLimits.SUBLIST) { text(it.id) },
                    )
                },
            productIds = productIds(),
        )

    private fun <S, T> cut(
        source: List<S>,
        limit: Int,
        convert: (S) -> T,
    ): ConfigurationList<T> = ConfigurationList(source.take(limit).map(convert), source.size)

    private class Declared {
        var definition: ProductDefinition? = null
        var info: RevisionInfo? = null
        var status: String? = null
        var approver: RevisionApprover? = null
        var date: String? = null
        var earlier: List<EarlierRevision>? = null
    }

    private fun items(): ConfigurationList<ConfigurationItemEntry> {
        val byFormation = IdentityHashMap<Any, Declared>()
        val order = ArrayList<Declared>()

        fun of(definition: ProductDefinition): Declared =
            byFormation.getOrPut(definition.formation) {
                Declared().also {
                    it.definition = definition
                    order += it
                }
            }
        for (declared in model.revisions) {
            val entry = of(declared.productDefinition)
            if (entry.info == null) entry.info = declared.info
        }
        for (assignment in model.revisionStatuses) {
            val entry = of(assignment.productDefinition)
            if (entry.status != null) continue
            entry.status = assignment.status.stepText
            entry.approver = assignment.approver
            entry.date = assignment.approvalDate?.toString()
        }
        for (sequence in model.revisionSequences) {
            val entry = of(sequence.productDefinition)
            if (entry.earlier == null) entry.earlier = sequence.earlier
        }
        return cut(order, ConfigurationLimits.ITEMS) { entry ->
            val info = entry.info
            ConfigurationItemEntry(
                target = ref(checkNotNull(entry.definition)),
                description = info?.description?.let(::text),
                status = entry.status ?: info?.status?.stepText,
                approver = (entry.approver ?: info?.approver)?.let(::person),
                approvalDate = entry.date ?: info?.approvalDate?.toString(),
                earlier =
                    cut(entry.earlier ?: info?.earlier.orEmpty(), ConfigurationLimits.SUBLIST) {
                        ConfigurationEarlier(text(it.id), it.description?.let(::text))
                    },
            )
        }
    }

    private fun person(approver: RevisionApprover): ConfigurationPerson =
        ConfigurationPerson(
            text(approver.personId),
            approver.lastName?.let(::text),
            approver.firstName?.let(::text),
            text(approver.organization),
            text(approver.role),
        )

    private fun usage(effectivity: UsageEffectivity): ConfigurationUsage {
        val usage = effectivity.usage
        return ConfigurationUsage(
            usageId = usage.id.takeIf { it.isNotEmpty() }?.let(::text),
            assembly = end(usage.relatingProductDefinition),
            child = end(usage.relatedProductDefinition),
            effectivityId = text(effectivity.id),
            range =
                when (val range = effectivity.range) {
                    null -> null
                    is EffectivityRange.Dates ->
                        ConfigurationRange.Dates(range.from?.toString(), range.until?.toString())
                    is EffectivityRange.SerialNumbers ->
                        ConfigurationRange.Serial(text(range.from), range.to?.let(::text))
                    is EffectivityRange.Lot -> ConfigurationRange.Lot(text(range.lotId), range.size)
                },
        )
    }

    private fun end(of: ProductDefinitionOrReference): ConfigurationRef =
        definitionOf(of)?.let(::ref) ?: ConfigurationRef(number(of), null, "(unknown component)", null)

    private fun definitionOf(of: ProductDefinitionOrReference): ProductDefinition? {
        var current: ProductDefinitionOrReference? = of
        repeat(MAX_OCCURRENCE_DEPTH) {
            when (val node = current) {
                is ProductDefinition -> return node
                is ProductDefinitionOccurrence -> current = node.definition
                else -> return null
            }
        }
        return null
    }

    private fun number(key: Any): Int =
        refs.getOrPut(key) {
            val next = refs.size
            check(next <= ConfigurationLimits.MAX_REF) { "too many references" }
            next
        }

    private fun ref(definition: ProductDefinition): ConfigurationRef {
        val formation = definition.formation
        val product = formation.ofProduct
        return ConfigurationRef(
            ref = number(formation),
            productId = product.id.takeIf { it.isNotEmpty() }?.let(::text),
            name = text(product.name.ifEmpty { product.id }.ifEmpty { definition.id }),
            revision = revisionOf[formation]?.let(::text),
        )
    }

    private fun productIds(): ConfigurationList<String> {
        val ids = LinkedHashSet<String>()

        fun add(definition: ProductDefinition?) {
            val id = definition?.formation?.ofProduct?.id
            if (!id.isNullOrEmpty()) ids += id
        }

        fun usageEnds(
            relating: ProductDefinitionOrReference,
            related: ProductDefinitionOrReference,
        ) {
            add(definitionOf(relating))
            add(definitionOf(related))
        }
        for (root in model.roots) {
            when (root) {
                is ProductDefinition -> add(root)
                is dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence ->
                    usageEnds(root.relatingProductDefinition, root.relatedProductDefinition)
            }
        }
        model.shapes.forEach { add(it.productDefinition) }
        model.sketches.forEach { add(it.productDefinition) }
        model.revisions.forEach { add(it.productDefinition) }
        model.revisionStatuses.forEach { add(it.productDefinition) }
        model.revisionSequences.forEach { add(it.productDefinition) }
        model.usageEffectivities.forEach {
            usageEnds(
                it.usage.relatingProductDefinition,
                it.usage.relatedProductDefinition,
            )
        }
        model.configurations.forEach { item -> item.designs.forEach(::add) }
        model.changeRequests.forEach { request -> request.revisions.forEach(::add) }
        // cleaning can make two ids equal
        val cleaned = ids.mapTo(LinkedHashSet(), ::text)
        return ConfigurationList(cleaned.take(ConfigurationLimits.PRODUCT_IDS), cleaned.size)
    }

    private fun text(raw: String): String = shown(display.clean(raw))
}

/** Control, format, private use, surrogate, line and paragraph separator characters become U+FFFD; at most 256 chars. */
private fun shown(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        val type = Character.getType(codePoint).toByte()
        val replaced =
            if (type == Character.CONTROL ||
                type == Character.FORMAT ||
                type == Character.PRIVATE_USE ||
                type == Character.SURROGATE ||
                type == Character.LINE_SEPARATOR ||
                type == Character.PARAGRAPH_SEPARATOR
            ) {
                REPLACEMENT
            } else {
                codePoint
            }
        // a surrogate pair is never cut in half
        if (out.length + Character.charCount(replaced) > ConfigurationLimits.TEXT_CHARS) break
        out.appendCodePoint(replaced)
        i += Character.charCount(codePoint)
    }
    return out.toString()
}
