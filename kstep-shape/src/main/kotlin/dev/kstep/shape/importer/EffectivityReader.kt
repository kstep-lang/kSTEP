package dev.kstep.shape.importer

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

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
 * Reads named effectivities of assembly usages (ADR-0237). Only the simple
 * `PRODUCT_DEFINITION_EFFECTIVITY(id, usage)` gives an id; every other entity whose name is `EFFECTIVITY`, ends in
 * `_EFFECTIVITY` or is `EFFECTIVITY_ASSIGNMENT` is only counted, and marks the usages it refers to as not evaluated.
 * Pure, linear in the size of the file, no recursion; texts are shortened before they are copied. No text of the file
 * appears in any reason.
 */
internal object EffectivityReader {
    const val MAX_EFFECTIVITIES = 30_000
    const val MAX_PER_USAGE = 256
    const val MAX_ID_CHARS = 64
    private const val CHECKPOINT_MASK = 0xFF
    private const val USAGE = "NEXT_ASSEMBLY_USAGE_OCCURRENCE"
    private const val RELATIONSHIP = "PRODUCT_DEFINITION_RELATIONSHIP"
    private const val NAMED = "PRODUCT_DEFINITION_EFFECTIVITY"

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

    // what the instances say about one usage; the strongest state wins
    private class Stated {
        var state = ImportedEffectivityState.READ
        val ids = LinkedHashSet<String>()

        fun mark(other: ImportedEffectivityState) {
            if (rank(other) > rank(state)) state = other
            if (state != ImportedEffectivityState.READ) ids.clear()
        }

        fun add(id: String) {
            if (state != ImportedEffectivityState.READ || id in ids) return
            if (ids.size == MAX_PER_USAGE) mark(ImportedEffectivityState.UNREADABLE) else ids.add(id)
        }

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

        fun usageOf(value: Part21Value?): Int? {
            val id = (value as? Part21Value.Ref)?.id ?: return null
            return id.takeIf { byId[it]?.let { found -> isUsage(found, tick) } == true }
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

        // a complex instance may state a date or another restriction: never read it as a name only
        fun complex(instance: Part21ComplexInstance) {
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
            byUsage[usage] = ImportedEffectivity(stated.state, stated.ids.toList())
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
        name == "EFFECTIVITY" || name.endsWith("_EFFECTIVITY") || name == "EFFECTIVITY_ASSIGNMENT"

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
