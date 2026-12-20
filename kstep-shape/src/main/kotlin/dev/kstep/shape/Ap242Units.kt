package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Value

/** What [Ap242Units.millimetreUnit] found in a geometric representation context. */
internal sealed interface MillimetreLookup {
    /** The context declares a length unit that is the SI millimetre; [unitId] is that unit instance. */
    data class Millimetre(
        val unitId: Int,
    ) : MillimetreLookup

    /** The id is not a complex geometric representation context, or its unit list is malformed. */
    data object BadContext : MillimetreLookup

    /** The context has no unit assignment or no length unit that is the millimetre. */
    data object NotMillimetre : MillimetreLookup
}

/** Length-unit checks shared by the saved-view writer (ADR-0156) and the PMI writer (ADR-0164). */
internal object Ap242Units {
    fun millimetreUnit(
        byId: Map<Int, Part21EntityInstance>,
        contextId: Int,
    ): MillimetreLookup {
        val context = byId[contextId] as? Part21ComplexInstance ?: return MillimetreLookup.BadContext
        if (context.parts.none {
                it.entityName == "GEOMETRIC_REPRESENTATION_CONTEXT"
            }
        ) {
            return MillimetreLookup.BadContext
        }
        val units =
            context.parts.firstOrNull { it.entityName == "GLOBAL_UNIT_ASSIGNED_CONTEXT" }
                ?: return MillimetreLookup.NotMillimetre
        val list = (units.args.getOrNull(0) as? Part21Value.ListValue)?.items ?: return MillimetreLookup.BadContext
        // lazy on purpose: the first millimetre unit wins, a malformed entry behind it is never looked at
        for (item in list) {
            val unitId = (item as? Part21Value.Ref)?.id ?: return MillimetreLookup.BadContext
            if (isMillimetreUnit(byId, unitId)) return MillimetreLookup.Millimetre(unitId)
        }
        return MillimetreLookup.NotMillimetre
    }

    /** Whether [unitId] is a complex length unit that is the SI millimetre. */
    fun isMillimetreUnit(
        byId: Map<Int, Part21EntityInstance>,
        unitId: Int,
    ): Boolean {
        val unit = byId[unitId] as? Part21ComplexInstance ?: return false
        if (unit.parts.none { it.entityName == "LENGTH_UNIT" }) return false
        val si = unit.parts.firstOrNull { it.entityName == "SI_UNIT" } ?: return false
        return si.args == listOf(Part21Value.Enumeration("MILLI"), Part21Value.Enumeration("METRE"))
    }
}
