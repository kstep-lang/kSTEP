package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.time.LocalDate

/**
 * Writes the effectivities of assembly usages (ADR-0237). No OCCT here. A name only is the simple
 * `PRODUCT_DEFINITION_EFFECTIVITY(id, usage)`; with a range it is a complex instance with the parts in alphabetical
 * order, each with its own attributes:
 *
 * ```
 * (DATED_EFFECTIVITY(end|$, start|$) EFFECTIVITY('id') PRODUCT_DEFINITION_EFFECTIVITY(#usage))
 * (EFFECTIVITY('id') PRODUCT_DEFINITION_EFFECTIVITY(#usage) SERIAL_NUMBERED_EFFECTIVITY('from', 'to'|$))
 * (EFFECTIVITY('id') LOT_EFFECTIVITY('lot', #measure) PRODUCT_DEFINITION_EFFECTIVITY(#usage))
 * ```
 *
 * The end date comes before the start date, and a `CALENDAR_DATE` is year, DAY, month. The argument order of the name
 * follows the OCCT class of the same name; all of it was checked against the AP242 schema.
 */
internal object Ap242UsageEffectivity {
    const val ENTITY = "PRODUCT_DEFINITION_EFFECTIVITY"
    private const val EFFECTIVITY = "EFFECTIVITY"

    /** The schema asks for a unit name of a count; there is no usual name for "piece". */
    private const val LOT_UNIT = "each"
    private const val EXPONENT_COUNT = 7

    private val FORBIDDEN_IN_ID =
        setOf(
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
        )

    /**
     * To be called before the first OCCT call. No id and no value appears in a message.
     *
     * @throws ShapeExportException if an id or a text of a range is blank, too long or holds characters that cannot be
     *   written, a range is not valid, an id repeats at one usage (by identity), a usage has more than
     *   [UsageEffectivity.MAX_PER_USAGE] ids or all together have more than [UsageEffectivity.MAX_TOTAL].
     */
    fun check(effectivities: List<UsageEffectivity>) {
        if (effectivities.size > UsageEffectivity.MAX_TOTAL) {
            throw ShapeExportException("more than ${UsageEffectivity.MAX_TOTAL} effectivities")
        }
        val idsOf = java.util.IdentityHashMap<NextAssemblyUsageOccurrence, HashSet<String>>()
        for (e in effectivities) {
            if (!isWritable(e.id)) {
                throw ShapeExportException(
                    "an effectivity id is blank, longer than ${UsageEffectivity.MAX_ID_CHARS} characters or contains " +
                        "control or format characters, line separators or lone surrogates",
                )
            }
            e.range?.let { checkRange(it) }
            val ids = idsOf.getOrPut(e.usage) { HashSet() }
            if (!ids.add(e.id)) throw ShapeExportException("an effectivity id is repeated at one assembly usage")
            if (ids.size > UsageEffectivity.MAX_PER_USAGE) {
                throw ShapeExportException(
                    "an assembly usage has more than ${UsageEffectivity.MAX_PER_USAGE} effectivities",
                )
            }
        }
    }

    private fun checkRange(range: EffectivityRange) {
        val valid =
            when (range) {
                is EffectivityRange.Dates -> validDates(range)
                is EffectivityRange.SerialNumbers ->
                    isWritable(range.from) &&
                        range.to?.let {
                            isWritable(it) && !UsageEffectivity.isDescendingSerialRange(range.from, it)
                        } != false
                is EffectivityRange.Lot ->
                    isWritable(range.lotId) && range.size in 1..UsageEffectivity.MAX_LOT_SIZE
            }
        if (!valid) throw ShapeExportException("an effectivity has a range that cannot be written")
    }

    private fun validDates(range: EffectivityRange.Dates): Boolean {
        val dates = listOfNotNull(range.from, range.until)
        return dates.isNotEmpty() &&
            dates.all { it.year in UsageEffectivity.MIN_YEAR..UsageEffectivity.MAX_YEAR } &&
            !(range.from != null && range.until != null && range.from.isAfter(range.until))
    }

    private fun isWritable(id: String): Boolean =
        id.isNotBlank() &&
            id.length <= UsageEffectivity.MAX_ID_CHARS &&
            id.codePoints().noneMatch { Character.getType(it) in FORBIDDEN_IN_ID }

    /**
     * Per entry, in the order of the list, the effectivity instance; in front of the first one that needs them its dates,
     * measure, unit and exponents, shared within the block. Ids from [startId]; empty for no effectivities.
     */
    fun build(
        effectivities: List<UsageEffectivity>,
        startId: Int,
        usageId: (NextAssemblyUsageOccurrence) -> Int,
    ): List<Part21EntityInstance> {
        val block = Block(startId)
        for (e in effectivities) block.add(e, usageId(e.usage))
        return block.instances
    }

    private class Block(
        startId: Int,
    ) {
        val instances = ArrayList<Part21EntityInstance>()
        private var next: Int? = startId
        private val dates = HashMap<LocalDate, Part21Value.Ref>()
        private val measures = HashMap<Int, Part21Value.Ref>()
        private var unit: Part21Value.Ref? = null

        private fun nextId(): Int {
            val id = next ?: throw ShapeExportException("effectivity-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            return id
        }

        private fun simple(
            entity: String,
            vararg args: Part21Value,
        ): Part21Value.Ref {
            val id = nextId()
            instances += Part21SimpleInstance(id, entity, args.toList())
            return Part21Value.Ref(id)
        }

        fun add(
            e: UsageEffectivity,
            usage: Int,
        ) {
            val name = Part21InstancePart(EFFECTIVITY, listOf(Part21Value.Str(e.id)))
            val target = Part21InstancePart(ENTITY, listOf(Part21Value.Ref(usage)))
            val parts =
                when (val range = e.range) {
                    null -> {
                        simple(ENTITY, Part21Value.Str(e.id), Part21Value.Ref(usage))
                        return
                    }
                    is EffectivityRange.Dates -> {
                        val end = range.until?.let { date(it) } ?: Part21Value.Unset
                        val start = range.from?.let { date(it) } ?: Part21Value.Unset
                        listOf(Part21InstancePart("DATED_EFFECTIVITY", listOf(end, start)), name, target)
                    }
                    is EffectivityRange.SerialNumbers -> {
                        val to = range.to?.let { Part21Value.Str(it) } ?: Part21Value.Unset
                        val serial = listOf(Part21Value.Str(range.from), to)
                        listOf(name, target, Part21InstancePart("SERIAL_NUMBERED_EFFECTIVITY", serial))
                    }
                    is EffectivityRange.Lot -> {
                        val lot = listOf(Part21Value.Str(range.lotId), measure(range.size))
                        listOf(name, Part21InstancePart("LOT_EFFECTIVITY", lot), target)
                    }
                }
            instances += Part21ComplexInstance(nextId(), parts)
        }

        // the order of the attributes is year, DAY, month
        private fun date(date: LocalDate): Part21Value.Ref =
            dates.getOrPut(date) {
                simple(
                    "CALENDAR_DATE",
                    Part21Value.Num(date.year.toString()),
                    Part21Value.Num(date.dayOfMonth.toString()),
                    Part21Value.Num(date.monthValue.toString()),
                )
            }

        private fun measure(size: Int): Part21Value.Ref =
            measures.getOrPut(size) {
                val of = unit ?: unit().also { unit = it }
                val count = Part21Value.Typed("COUNT_MEASURE", listOf(Part21Value.Num("$size.")))
                simple("MEASURE_WITH_UNIT", count, of)
            }

        private fun unit(): Part21Value.Ref {
            val zeros = Array<Part21Value>(EXPONENT_COUNT) { Part21Value.Num("0.") }
            val exponents = simple("DIMENSIONAL_EXPONENTS", *zeros)
            return simple("CONTEXT_DEPENDENT_UNIT", exponents, Part21Value.Str(LOT_UNIT))
        }
    }
}
