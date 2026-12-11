package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import java.util.IdentityHashMap

/**
 * Which sketch products take part in placement and instance colours (ADR-0144). Opt-in: a sketch product counts as
 * "placed" only if at least one [UsagePlacement] or [UsageStyle] names a usage whose child is exactly that product
 * definition. Without such an entry nothing about the sketch changes (same entities, same ids, same bytes as before
 * ADR-0144).
 */
object PlacedSketches {
    /** The product definitions (identity) of [sketches] targeted by [placements] or [usageStyles], in sketch order. */
    fun definitions(
        sketches: List<SketchAssignment>,
        placements: List<UsagePlacement>,
        usageStyles: List<UsageStyle>,
    ): List<ProductDefinition> {
        if (sketches.isEmpty() || (placements.isEmpty() && usageStyles.isEmpty())) return emptyList()
        val targeted = IdentityHashMap<Any, Boolean>()
        for (p in placements) targeted[p.usage.relatedProductDefinition] = true
        for (s in usageStyles) targeted[s.usage.relatedProductDefinition] = true
        val seen = IdentityHashMap<Any, Boolean>()
        val out = mutableListOf<ProductDefinition>()
        for (sketch in sketches) {
            val pd = sketch.productDefinition
            if (targeted.containsKey(pd) && seen.put(pd, true) == null) out += pd
        }
        return out
    }

    /** Count of placed sketch products of a model's sketches, placements and colours (for planning in the CLI). */
    fun count(
        sketches: List<SketchAssignment>,
        placements: List<UsagePlacement>,
        usageStyles: List<UsageStyle>,
    ): Int = definitions(sketches, placements, usageStyles).size
}
