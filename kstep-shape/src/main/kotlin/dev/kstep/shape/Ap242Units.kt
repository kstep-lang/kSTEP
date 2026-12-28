package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import kotlin.math.PI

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

    /**
     * Millimetres per unit, or `null` if it cannot be resolved. An SI metre with any SI prefix, or a conversion based
     * unit on such a metre (one level, so no cycle is possible). The cost is constant: instances with more than a
     * handful of parts and overlong number lexemes are not resolved, as they can be shared by very many callers.
     */
    fun lengthFactorToMm(
        byId: Map<Int, Part21EntityInstance>,
        unitId: Int,
    ): Double? {
        val unit = byId[unitId] as? Part21ComplexInstance ?: return null
        if (boundedParts(unit)?.none { it.entityName == "LENGTH_UNIT" } != false) return null
        siMetreFactor(unit)?.let { return it }
        val conversion = unit.parts.firstOrNull { it.entityName == "CONVERSION_BASED_UNIT" } ?: return null
        val measureId = (conversion.args.getOrNull(1) as? Part21Value.Ref)?.id ?: return null
        val args =
            when (val measure = byId[measureId]) {
                is Part21SimpleInstance -> measure.args
                is Part21ComplexInstance ->
                    boundedParts(measure)?.firstOrNull { it.entityName == "MEASURE_WITH_UNIT" }?.args ?: return null
                null -> return null
            }
        val typed = args.getOrNull(0) as? Part21Value.Typed ?: return null
        if (typed.keyword != "LENGTH_MEASURE" && typed.keyword != "POSITIVE_LENGTH_MEASURE") return null
        val value = (typed.args.singleOrNull() as? Part21Value.Num)?.let(::number) ?: return null
        val baseId = (args.getOrNull(1) as? Part21Value.Ref)?.id ?: return null
        val base = byId[baseId] as? Part21ComplexInstance ?: return null
        if (boundedParts(base)?.none { it.entityName == "LENGTH_UNIT" } != false) return null
        val factor = value * (siMetreFactor(base) ?: return null)
        return factor.takeIf { it.isFinite() && it > 0.0 }
    }

    /** Same for the single length unit of a representation context; `null` for none, several or an unresolved one. */
    fun contextLengthFactorToMm(
        byId: Map<Int, Part21EntityInstance>,
        contextId: Int,
    ): Double? = singleContextUnit(byId, contextId, "LENGTH_UNIT")?.let { lengthFactorToMm(byId, it) }

    /**
     * Degrees per plane angle unit of a representation context; `null` for none, several or an unresolved one. An SI
     * radian without prefix, or a conversion based unit on such a radian (one level).
     */
    fun contextAngleFactorToDegrees(
        byId: Map<Int, Part21EntityInstance>,
        contextId: Int,
    ): Double? = singleContextUnit(byId, contextId, "PLANE_ANGLE_UNIT")?.let { angleFactorToDegrees(byId, it) }

    // The one unit of the context that has a part named [marker]; null for none, several or a malformed list.
    private fun singleContextUnit(
        byId: Map<Int, Part21EntityInstance>,
        contextId: Int,
        marker: String,
    ): Int? {
        val context = byId[contextId] as? Part21ComplexInstance ?: return null
        val units =
            boundedParts(context)?.firstOrNull { it.entityName == "GLOBAL_UNIT_ASSIGNED_CONTEXT" } ?: return null
        val list = (units.args.getOrNull(0) as? Part21Value.ListValue)?.items ?: return null
        // a context names a handful of units; a long list is not walked (it can be shared by many properties)
        if (list.size > MAX_CONTEXT_UNITS) return null
        var found: Int? = null
        for (item in list) {
            val unitId = (item as? Part21Value.Ref)?.id ?: return null
            val unit = byId[unitId] as? Part21ComplexInstance ?: return null
            val parts = boundedParts(unit) ?: return null
            if (parts.none { it.entityName == marker }) continue
            if (found != null) return null
            found = unitId
        }
        return found
    }

    private fun angleFactorToDegrees(
        byId: Map<Int, Part21EntityInstance>,
        unitId: Int,
    ): Double? {
        val unit = byId[unitId] as? Part21ComplexInstance ?: return null
        if (boundedParts(unit)?.none { it.entityName == "PLANE_ANGLE_UNIT" } != false) return null
        if (isSiRadian(unit)) return DEGREES_PER_RADIAN
        val conversion = unit.parts.firstOrNull { it.entityName == "CONVERSION_BASED_UNIT" } ?: return null
        val measureId = (conversion.args.getOrNull(1) as? Part21Value.Ref)?.id ?: return null
        val args =
            when (val measure = byId[measureId]) {
                is Part21SimpleInstance -> measure.args
                is Part21ComplexInstance ->
                    boundedParts(measure)?.firstOrNull { it.entityName == "MEASURE_WITH_UNIT" }?.args ?: return null
                null -> return null
            }
        val typed = args.getOrNull(0) as? Part21Value.Typed ?: return null
        if (typed.keyword != "PLANE_ANGLE_MEASURE" && typed.keyword != "POSITIVE_PLANE_ANGLE_MEASURE") return null
        val value = (typed.args.singleOrNull() as? Part21Value.Num)?.let(::number) ?: return null
        val baseId = (args.getOrNull(1) as? Part21Value.Ref)?.id ?: return null
        val base = byId[baseId] as? Part21ComplexInstance ?: return null
        if (boundedParts(base)?.none { it.entityName == "PLANE_ANGLE_UNIT" } != false) return null
        if (!isSiRadian(base)) return null
        val factor = value * DEGREES_PER_RADIAN
        return factor.takeIf { it.isFinite() && it > 0.0 }
    }

    private fun isSiRadian(unit: Part21ComplexInstance): Boolean =
        unit.parts.firstOrNull { it.entityName == "SI_UNIT" }?.args ==
            listOf(Part21Value.Unset, Part21Value.Enumeration("RADIAN"))

    /** The parts of [instance], or `null` if there are too many for a unit, measure or context. */
    fun boundedParts(instance: Part21ComplexInstance): List<Part21InstancePart>? =
        instance.parts.takeIf { it.size <= MAX_PARTS }

    /** The value of a number, or `null` if its lexeme is overlong (it would be parsed again for every caller). */
    fun number(value: Part21Value.Num): Double? =
        value.lexeme.takeIf { it.length <= MAX_NUMBER_LENGTH }?.toDoubleOrNull()

    private fun siMetreFactor(unit: Part21ComplexInstance): Double? {
        val si = unit.parts.firstOrNull { it.entityName == "SI_UNIT" } ?: return null
        if (si.args.size != 2 || si.args[1] != Part21Value.Enumeration("METRE")) return null
        return when (val prefix = si.args[0]) {
            Part21Value.Unset -> MILLIMETRES_PER_METRE
            is Part21Value.Enumeration -> SI_PREFIX_TO_MM[prefix.name]
            else -> null
        }
    }

    private const val MAX_CONTEXT_UNITS = 16
    private const val MAX_PARTS = 16
    private const val MAX_NUMBER_LENGTH = 64
    private const val MILLIMETRES_PER_METRE = 1000.0
    private const val DEGREES_PER_RADIAN = 180.0 / PI

    // millimetres per prefixed metre, written out so that the millimetre is exactly 1.0
    private val SI_PREFIX_TO_MM =
        mapOf(
            "EXA" to 1e21,
            "PETA" to 1e18,
            "TERA" to 1e15,
            "GIGA" to 1e12,
            "MEGA" to 1e9,
            "KILO" to 1e6,
            "HECTO" to 1e5,
            "DECA" to 1e4,
            "DECI" to 100.0,
            "CENTI" to 10.0,
            "MILLI" to 1.0,
            "MICRO" to 1e-3,
            "NANO" to 1e-6,
            "PICO" to 1e-9,
            "FEMTO" to 1e-12,
            "ATTO" to 1e-15,
        )
}
