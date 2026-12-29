package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Writes the named effectivities of assembly usages as `PRODUCT_DEFINITION_EFFECTIVITY(id, usage)` (ADR-0237). No OCCT
 * here. The argument order follows the OCCT class of the same name; no AP242 schema text is available locally.
 */
internal object Ap242UsageEffectivity {
    const val ENTITY = "PRODUCT_DEFINITION_EFFECTIVITY"

    private val FORBIDDEN_IN_ID =
        setOf(
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
        )

    /**
     * To be called before the first OCCT call. No id appears in a message.
     *
     * @throws ShapeExportException if an id is blank, too long or holds characters that cannot be written, an id repeats
     *   at one usage (by identity), a usage has more than [UsageEffectivity.MAX_PER_USAGE] ids or all together have more
     *   than [UsageEffectivity.MAX_TOTAL].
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
            val ids = idsOf.getOrPut(e.usage) { HashSet() }
            if (!ids.add(e.id)) throw ShapeExportException("an effectivity id is repeated at one assembly usage")
            if (ids.size > UsageEffectivity.MAX_PER_USAGE) {
                throw ShapeExportException(
                    "an assembly usage has more than ${UsageEffectivity.MAX_PER_USAGE} effectivities",
                )
            }
        }
    }

    private fun isWritable(id: String): Boolean =
        id.isNotBlank() &&
            id.length <= UsageEffectivity.MAX_ID_CHARS &&
            id.codePoints().noneMatch { Character.getType(it) in FORBIDDEN_IN_ID }

    /** One instance per entry, in the order of the list, ids from [startId]; empty for no effectivities. */
    fun build(
        effectivities: List<UsageEffectivity>,
        startId: Int,
        usageId: (NextAssemblyUsageOccurrence) -> Int,
    ): List<Part21SimpleInstance> {
        var next: Int? = startId
        return effectivities.map { e ->
            val id = next ?: throw ShapeExportException("effectivity-entity id allocation overflowed a 32-bit Int")
            next = if (id == Int.MAX_VALUE) null else id + 1
            Part21SimpleInstance(id, ENTITY, listOf(Part21Value.Str(e.id), Part21Value.Ref(usageId(e.usage))))
        }
    }
}
