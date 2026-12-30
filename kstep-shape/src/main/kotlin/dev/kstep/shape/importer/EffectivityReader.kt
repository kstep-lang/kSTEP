package dev.kstep.shape.importer

import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.UsageEffectivity
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Optional
import kotlin.math.floor

/** The effectivities of a file, by assembly-usage instance id (for the writer) and by component name (for the importer). */
internal class EffectivityRead(
    val byUsage: Map<Int, ImportedEffectivity>,
    private val usageNames: Map<Int, String?>,
    private val nameCounts: Map<String, Int>,
    val summary: ImportedEffectivities,
) {
    /**
     * Matches usages to components by name: only where the name occurs exactly once among the usages of the file and
     * exactly once among [componentNames]. Everything else is counted as unassigned.
     */
    fun assign(componentNames: List<String>): Pair<Map<String, ImportedEffectivity>, ImportedEffectivities> {
        if (byUsage.isEmpty()) return emptyMap<String, ImportedEffectivity>() to summary
        val componentCounts = HashMap<String, Int>()
        for (name in componentNames) componentCounts.merge(name, 1, Int::plus)
        val assigned = HashMap<String, ImportedEffectivity>()
        var unassigned = 0
        for ((usage, effectivity) in byUsage) {
            val name = usageNames[usage]
            if (!name.isNullOrEmpty() && nameCounts[name] == 1 && componentCounts[name] == 1) {
                assigned[name] = effectivity
            } else {
                unassigned++
            }
        }
        return assigned to
            ImportedEffectivities(
                summary.status,
                summary.notEvaluated,
                unassigned,
                summary.unrecognised,
                summary.truncated,
                summary.reason,
            )
    }
}

/**
 * Reads effectivities of assembly usages (ADR-0237). The simple `PRODUCT_DEFINITION_EFFECTIVITY(id, usage)` gives a
 * name. A complex instance of exactly `EFFECTIVITY`, `PRODUCT_DEFINITION_EFFECTIVITY` and one of the dated, serial
 * numbered or lot kind gives a range. Every other entity whose name is `EFFECTIVITY`, ends in `_EFFECTIVITY` or ends
 * in `EFFECTIVITY_ASSIGNMENT` (ADR-0239) is only counted, and marks the usages it refers to as not evaluated. An
 * assignment also marks the usages in a list (one level) and the usage that its assigned
 * `PRODUCT_DEFINITION_EFFECTIVITY` names. `EFFECTIVITY_RELATIONSHIP` and the `*_EFFECTIVITY_CONTEXT_ASSIGNMENT`
 * entities are not looked at.
 * Pure, linear in the size of the file, no recursion; texts are shortened before they are copied. No text of the file
 * appears in any reason.
 */
internal object EffectivityReader {
    const val MAX_EFFECTIVITIES = 30_000
    const val MAX_PER_USAGE = 256
    const val MAX_ID_CHARS = 64
    private const val CHECKPOINT_MASK = 0xFF
    private const val RESTRICTED_PARTS = 3
    private const val CALENDAR_ARGS = 3
    private const val USAGE = "NEXT_ASSEMBLY_USAGE_OCCURRENCE"
    private const val RELATIONSHIP = "PRODUCT_DEFINITION_RELATIONSHIP"
    private const val NAMED = "PRODUCT_DEFINITION_EFFECTIVITY"
    private const val PLAIN = "EFFECTIVITY"
    private const val ASSIGNMENT_SUFFIX = "EFFECTIVITY_ASSIGNMENT"
    private const val DATED = "DATED_EFFECTIVITY"
    private const val SERIAL = "SERIAL_NUMBERED_EFFECTIVITY"
    private const val LOT = "LOT_EFFECTIVITY"
    private const val CALENDAR = "CALENDAR_DATE"
    private const val MEASURE = "MEASURE_WITH_UNIT"
    private const val COUNT_UNIT = "CONTEXT_DEPENDENT_UNIT"
    private const val COUNT = "COUNT_MEASURE"
    private const val MAX_DATE_CHARS = 10
    private const val MAX_SIZE_CHARS = 32

    // dates of a kind that exists but is not read
    private val OTHER_DATES =
        setOf(
            "DATE",
            "DATE_AND_TIME",
            "ORDINAL_DATE",
            "WEEK_OF_YEAR_AND_DAY_DATE",
            "YEAR_MONTH",
            "EVENT_OCCURRENCE",
            "RELATIVE_EVENT_OCCURRENCE",
        )

    fun notRead(reason: String): EffectivityRead =
        EffectivityRead(
            emptyMap(),
            emptyMap(),
            emptyMap(),
            ImportedEffectivities(EffectivityReadStatus.NOT_READ, 0, 0, 0, truncated = false, reason = reason),
        )

    /** Throws only [StepImporter.LimitExceeded] from [deadline]; any other failure gives `NOT_READ`. */
    fun examine(
        instances: List<Part21EntityInstance>,
        deadline: ImportDeadline?,
    ): EffectivityRead = read(instances) { deadline?.check() }

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): EffectivityRead =
        try {
            readAll(instances, checkpoint)
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            notRead("the effectivities of the file could not be read")
        }

    // what one part of a complex instance states
    private sealed interface Value<out T> {
        class Ok<T>(
            val value: T,
        ) : Value<T>

        class No(
            val state: ImportedEffectivityState,
        ) : Value<Nothing>
    }

    private val INVALID = Value.No(ImportedEffectivityState.INVALID)
    private val NOT_EVALUATED = Value.No(ImportedEffectivityState.NOT_EVALUATED)

    private class Restriction(
        val range: EffectivityRange,
        val lotUnit: String? = null,
    )

    // what the instances say about one usage; the strongest state wins
    private class Stated {
        var state = ImportedEffectivityState.READ
        val ids = LinkedHashSet<String>()
        val ranges = LinkedHashMap<String, ImportedEffectivityRange>()

        fun mark(other: ImportedEffectivityState) {
            if (rank(other) > rank(state)) state = other
            if (state != ImportedEffectivityState.READ) {
                ids.clear()
                ranges.clear()
            }
        }

        // one id states one thing: a name against a range, or two different ranges, contradict each other
        fun add(id: String) {
            if (state != ImportedEffectivityState.READ || id in ids) return
            if (id in ranges) return mark(ImportedEffectivityState.INVALID)
            if (full()) mark(ImportedEffectivityState.UNREADABLE) else ids.add(id)
        }

        fun add(entry: ImportedEffectivityRange) {
            if (state != ImportedEffectivityState.READ) return
            if (entry.id in ids) return mark(ImportedEffectivityState.INVALID)
            val known = ranges[entry.id]
            if (known != null) {
                if (known.range != entry.range || known.lotUnit != entry.lotUnit) {
                    mark(ImportedEffectivityState.INVALID)
                }
                return
            }
            if (full()) mark(ImportedEffectivityState.UNREADABLE) else ranges[entry.id] = entry
        }

        private fun full(): Boolean = ids.size + ranges.size == MAX_PER_USAGE

        private fun rank(s: ImportedEffectivityState): Int =
            when (s) {
                ImportedEffectivityState.READ -> 0
                ImportedEffectivityState.NOT_EVALUATED -> 1
                ImportedEffectivityState.INVALID -> 2
                ImportedEffectivityState.UNREADABLE -> 3
            }
    }

    private class Collected(
        private val byId: Map<Int, Part21EntityInstance>,
        private val tick: () -> Unit,
    ) {
        val usages = LinkedHashMap<Int, Stated>()
        var notEvaluated = 0
        var unrecognised = 0

        // both per instance id: one instance may be referred to very often
        private val isUsageById = HashMap<Int, Boolean>()
        private val usageOfEffectivity = HashMap<Int, Int?>()

        fun usageOf(value: Part21Value?): Int? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            return id.takeIf { isUsageById.getOrPut(id) { byId[id]?.let { found -> isUsage(found, tick) } == true } }
        }

        fun stated(usage: Int): Stated = usages.getOrPut(usage) { Stated() }

        fun markAll(
            args: List<Part21Value>,
            state: ImportedEffectivityState,
        ) {
            for (arg in args) {
                tick()
                usageOf(arg)?.let { stated(it).mark(state) }
            }
        }

        fun simple(instance: Part21SimpleInstance) {
            if (instance.entityName == NAMED) {
                named(instance.args)
            } else if (instance.entityName.endsWith(ASSIGNMENT_SUFFIX)) {
                notEvaluated++
                assignment(instance.args)
            } else {
                // any other kind, also CONFIGURATION_EFFECTIVITY: counted, its usages are not evaluated
                notEvaluated++
                markAll(instance.args, ImportedEffectivityState.NOT_EVALUATED)
            }
        }

        private fun named(args: List<Part21Value>) {
            val second = args.getOrNull(1)
            val usage = usageOf(second)
            if (usage == null) {
                val other = (second as? Part21Value.Ref)?.let { byId[it.id] }
                if (other != null && args.size == 2) {
                    notEvaluated++
                } else {
                    unrecognised++
                    markAll(args, ImportedEffectivityState.INVALID)
                }
                return
            }
            val id =
                (args[0] as? Part21Value.Str)
                    ?.takeIf { args.size == 2 }
                    ?.let { shown(it.text) }
                    ?.takeIf { it.isNotEmpty() }
            if (id == null) {
                unrecognised++
                stated(usage).mark(ImportedEffectivityState.INVALID)
            } else {
                stated(usage).add(id)
            }
        }

        // ADR-0239: the items of an assignment are a list, and it names the effectivity that may name a usage
        private fun assignment(args: List<Part21Value>) {
            for (arg in args) {
                tick()
                if (arg is Part21Value.ListValue) {
                    markAll(arg.items, ImportedEffectivityState.NOT_EVALUATED)
                } else {
                    val usage = usageOf(arg) ?: assignedUsage(arg) ?: continue
                    stated(usage).mark(ImportedEffectivityState.NOT_EVALUATED)
                }
            }
        }

        private fun assignedUsage(value: Part21Value): Int? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            if (usageOfEffectivity.containsKey(id)) return usageOfEffectivity[id]
            val usage =
                when (val found = byId[id]) {
                    is Part21SimpleInstance ->
                        usageOf(found.args.getOrNull(1)).takeIf { found.entityName == NAMED }
                    is Part21ComplexInstance ->
                        usageOf(
                            found.parts
                                .firstOrNull {
                                    tick()
                                    it.entityName == NAMED
                                }?.args
                                ?.firstOrNull(),
                        )
                    null -> null
                }
            usageOfEffectivity[id] = usage
            return usage
        }

        // a complex instance states a restriction: never read it as a name only
        fun complex(instance: Part21ComplexInstance) {
            val isAssignment =
                instance.parts.any {
                    tick()
                    it.entityName.endsWith(ASSIGNMENT_SUFFIX)
                }
            if (isAssignment) {
                notEvaluated++
                for (part in instance.parts) {
                    tick()
                    assignment(part.args)
                }
            } else if (!restricted(instance)) {
                other(instance)
            }
        }

        // false: not one of the three combinations that are read
        private fun restricted(instance: Part21ComplexInstance): Boolean {
            if (instance.parts.size != RESTRICTED_PARTS) return false
            val byName = HashMap<String, List<Part21Value>>()
            for (part in instance.parts) {
                tick()
                byName[part.entityName] = part.args
            }
            val name = byName[PLAIN] ?: return false
            val target = byName[NAMED] ?: return false
            val kind = listOf(DATED, SERIAL, LOT).singleOrNull { it in byName } ?: return false
            if (byName.size != RESTRICTED_PARTS) return false

            val second = target.singleOrNull()
            val usage = usageOf(second)
            if (usage == null) {
                if ((second as? Part21Value.Ref)?.let { byId[it.id] } != null) {
                    notEvaluated++
                } else {
                    // a wrong argument count may still name a usage: never leave it readable
                    unrecognised++
                    markAll(target, ImportedEffectivityState.INVALID)
                }
                return true
            }
            val id =
                (name.singleOrNull() as? Part21Value.Str)?.let { shown(it.text) }?.takeIf { it.isNotEmpty() }
            val args = byName.getValue(kind)
            val value: Value<Restriction> =
                when {
                    id == null || args.size != 2 -> INVALID
                    kind == DATED -> dated(args)
                    kind == SERIAL -> serial(args)
                    else -> lot(args)
                }
            when (value) {
                is Value.Ok ->
                    stated(usage).add(
                        ImportedEffectivityRange(id.orEmpty(), value.value.range, value.value.lotUnit),
                    )
                is Value.No -> {
                    if (value.state == ImportedEffectivityState.INVALID) unrecognised++ else notEvaluated++
                    stated(usage).mark(value.state)
                }
            }
            return true
        }

        // the end date comes first
        private fun dated(args: List<Part21Value>): Value<Restriction> {
            val end = date(args[0])
            val start = date(args[1])
            val failed = listOf(end, start).filterIsInstance<Value.No>()
            if (failed.isNotEmpty()) {
                val invalid = failed.any { it.state == ImportedEffectivityState.INVALID }
                return if (invalid) INVALID else NOT_EVALUATED
            }
            val from = (start as Value.Ok).value.orElse(null)
            val until = (end as Value.Ok).value.orElse(null)
            if (from == null && until == null) return INVALID
            if (from != null && until != null && from.isAfter(until)) return INVALID
            return Value.Ok(Restriction(EffectivityRange.Dates(from, until)))
        }

        private fun date(value: Part21Value): Value<Optional<LocalDate>> {
            if (value == Part21Value.Unset) return Value.Ok(Optional.empty())
            val id = (value as? Part21Value.Ref)?.id ?: return INVALID
            return when (val found = byId[id]) {
                null -> INVALID
                is Part21ComplexInstance ->
                    if (found.parts.any {
                            tick()
                            it.entityName in OTHER_DATES || it.entityName == CALENDAR
                        }
                    ) {
                        NOT_EVALUATED
                    } else {
                        INVALID
                    }
                is Part21SimpleInstance ->
                    when (found.entityName) {
                        CALENDAR -> calendar(found.args)?.let { Value.Ok(Optional.of(it)) } ?: INVALID
                        in OTHER_DATES -> NOT_EVALUATED
                        else -> INVALID
                    }
            }
        }

        // year, DAY, month
        private fun calendar(args: List<Part21Value>): LocalDate? {
            if (args.size != CALENDAR_ARGS) return null
            val year = digits(args[0]) ?: return null
            val day = digits(args[1]) ?: return null
            val month = digits(args[2]) ?: return null
            if (year < UsageEffectivity.MIN_YEAR || year > UsageEffectivity.MAX_YEAR) return null
            return try {
                LocalDate.of(year, month, day)
            } catch (e: DateTimeException) {
                null
            }
        }

        // the length is checked before the lexeme is looked at; only ASCII digits
        private fun digits(value: Part21Value): Int? {
            val lexeme = (value as? Part21Value.Num)?.lexeme ?: return null
            if (lexeme.length > MAX_DATE_CHARS || !lexeme.all { it in '0'..'9' }) return null
            return lexeme.toIntOrNull()
        }

        private fun serial(args: List<Part21Value>): Value<Restriction> {
            val from = text(args[0]) ?: return INVALID
            val to = if (args[1] == Part21Value.Unset) null else text(args[1]) ?: return INVALID
            return Value.Ok(Restriction(EffectivityRange.SerialNumbers(from, to)))
        }

        private fun text(value: Part21Value): String? =
            (value as? Part21Value.Str)?.let { shown(it.text) }?.takeIf { it.isNotEmpty() }

        // only a count in a simple context dependent unit is read
        private fun lot(args: List<Part21Value>): Value<Restriction> {
            val lotId = text(args[0]) ?: return INVALID
            val measure = (args[1] as? Part21Value.Ref)?.let { byId[it.id] } ?: return INVALID
            if (measure !is Part21SimpleInstance) return NOT_EVALUATED
            if (measure.entityName != MEASURE) {
                return if (measure.entityName.endsWith("_$MEASURE")) NOT_EVALUATED else INVALID
            }
            if (measure.args.size != 2) return INVALID
            val typed = measure.args[0] as? Part21Value.Typed ?: return INVALID
            if (typed.keyword != COUNT) return NOT_EVALUATED
            val unit = (measure.args[1] as? Part21Value.Ref)?.let { byId[it.id] } ?: return INVALID
            if (unit !is Part21SimpleInstance || unit.entityName != COUNT_UNIT) return NOT_EVALUATED
            val unitName = unit.args.getOrNull(1) as? Part21Value.Str
            if (unit.args.size != 2 || unitName == null) return INVALID
            val size = size(typed.args.singleOrNull()) ?: return INVALID
            val range = EffectivityRange.Lot(lotId, size)
            return Value.Ok(Restriction(range, shown(unitName.text).takeIf { it.isNotEmpty() }))
        }

        // a whole number from 1 to the limit; never converted to a big number
        private fun size(value: Part21Value?): Int? {
            val lexeme = (value as? Part21Value.Num)?.lexeme ?: return null
            if (lexeme.length > MAX_SIZE_CHARS) return null
            val number = lexeme.toDoubleOrNull() ?: return null
            val whole = number.isFinite() && number == floor(number)
            return number.toInt().takeIf { whole && number >= 1 && number <= UsageEffectivity.MAX_LOT_SIZE }
        }

        private fun other(instance: Part21ComplexInstance) {
            notEvaluated++
            // each part holds its own attributes only; in a PRODUCT_DEFINITION_EFFECTIVITY part the usage comes first
            for (part in instance.parts) {
                tick()
                markAll(part.args, ImportedEffectivityState.NOT_EVALUATED)
            }
        }
    }

    private fun readAll(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit,
    ): EffectivityRead {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }
        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        for (i in instances) {
            tick()
            byId[i.id] = i
        }

        val collected = Collected(byId, tick)
        var candidates = 0
        var truncated = false
        for (instance in instances) {
            tick()
            if (!isCandidate(instance, tick)) continue
            if (++candidates > MAX_EFFECTIVITIES) {
                truncated = true
                break
            }
            when (instance) {
                is Part21SimpleInstance -> collected.simple(instance)
                is Part21ComplexInstance -> collected.complex(instance)
            }
        }
        // an instance that was not read could contradict any of those seen
        if (truncated) collected.usages.values.forEach { it.mark(ImportedEffectivityState.UNREADABLE) }

        val usageNames = HashMap<Int, String?>()
        val nameCounts = HashMap<String, Int>()
        if (collected.usages.isNotEmpty()) {
            for (instance in instances) {
                tick()
                if (!isUsage(instance, tick)) continue
                val name = usageName(instance, tick)
                if (name != null) nameCounts.merge(name, 1, Int::plus)
                if (instance.id in collected.usages) usageNames[instance.id] = name
            }
        }

        val byUsage = LinkedHashMap<Int, ImportedEffectivity>(collected.usages.size * 2)
        for ((usage, stated) in collected.usages) {
            tick()
            byUsage[usage] = ImportedEffectivity(stated.state, stated.ids.toList(), stated.ranges.values.toList())
        }
        val status = if (candidates == 0) EffectivityReadStatus.NONE else EffectivityReadStatus.READ
        return EffectivityRead(
            byUsage,
            usageNames,
            nameCounts,
            ImportedEffectivities(status, collected.notEvaluated, 0, collected.unrecognised, truncated, reason = null),
        )
    }

    private fun isEffectivityName(name: String): Boolean =
        name == PLAIN || name.endsWith("_EFFECTIVITY") || name.endsWith(ASSIGNMENT_SUFFIX)

    private fun isCandidate(
        instance: Part21EntityInstance,
        tick: () -> Unit,
    ): Boolean =
        when (instance) {
            is Part21SimpleInstance -> isEffectivityName(instance.entityName)
            is Part21ComplexInstance ->
                instance.parts.any {
                    tick()
                    isEffectivityName(it.entityName)
                }
        }

    private fun isUsage(
        instance: Part21EntityInstance,
        tick: () -> Unit,
    ): Boolean =
        when (instance) {
            is Part21SimpleInstance -> instance.entityName == USAGE
            is Part21ComplexInstance ->
                instance.parts.any {
                    tick()
                    it.entityName == USAGE
                }
        }

    // the name is the second attribute of PRODUCT_DEFINITION_RELATIONSHIP; the string is not copied
    private fun usageName(
        instance: Part21EntityInstance,
        tick: () -> Unit,
    ): String? {
        val args =
            when (instance) {
                is Part21SimpleInstance -> instance.args
                is Part21ComplexInstance ->
                    instance.parts
                        .firstOrNull {
                            tick()
                            it.entityName == RELATIONSHIP
                        }?.args
            }
        return (args?.getOrNull(1) as? Part21Value.Str)?.text
    }

    // the copy is bounded: one long text may be read very often
    private fun shown(raw: String): String {
        val cleaned = StepInputValidation.sanitize(raw.take(MAX_ID_CHARS))
        return if (cleaned.isNotEmpty() && cleaned.last().isHighSurrogate()) cleaned.dropLast(1) else cleaned
    }
}
