package dev.kstep.shape.pmi

import dev.kstep.shape.Ap242Units
import dev.kstep.shape.MillimetreLookup
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21RawDocument
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** One PMI item read back from a file (ADR-0164). Face ids are entity numbers of `ADVANCED_FACE` instances. */
sealed interface PmiRead {
    data class Datum(
        val label: String,
        val faceId: Int,
    ) : PmiRead

    data class LinearDistance(
        val fromFaceId: Int,
        val toFaceId: Int,
        val nominal: Double,
        val lower: Double,
        val upper: Double,
    ) : PmiRead

    /** A size (wave 6c); [faceIds] are ascending (a width is symmetric, so the order is not kept). */
    data class Size(
        val kind: PmiSizeKind,
        val faceIds: List<Int>,
        val nominal: Double,
        val lower: Double,
        val upper: Double,
    ) : PmiRead

    /** A form tolerance without datum (wave 6d); [zone] is the width of the tolerance zone. */
    data class FormTolerance(
        val kind: PmiFormKind,
        val faceId: Int,
        val zone: Double,
    ) : PmiRead

    /** A tolerance with a datum system (wave 6e); [datums] are the labels in precedence order. */
    data class DatumTolerance(
        val kind: PmiDatumToleranceKind,
        val faceId: Int,
        val zone: Double,
        val datums: List<String>,
    ) : PmiRead
}

/** Entity numbers the writer needs from the part it annotates. */
internal class PmiContext(
    val pdsId: Int,
    val shapeRepresentationId: Int,
    val geometricContextId: Int,
    val lengthUnitId: Int,
    /** face index -> id of its `ADVANCED_FACE` in the final file */
    val faceEntityIds: Map<Int, Int>,
)

/**
 * Writes and reads semantic AP242 PMI (ADR-0164, waves 6a to 6e): datums on planar faces, the linear distance between
 * two parallel planar faces and diameter, radius and width with a plus/minus tolerance, and the form tolerances
 * flatness, cylindricity and straightness, and parallelism, perpendicularity and position with a datum system. The
 * entity layout follows the CAx-IF PMI recommended practice as
 * far as it is documented in ADR-0164; the points marked "to be confirmed" there are not checked against the standard.
 */
object Ap242Pmi {
    private const val DIRECTION_TOLERANCE = 1e-7
    private const val DISTANCE_TOLERANCE = 1e-6
    private const val MAX_READ_ITEMS = 100_000

    internal const val LINEAR_DISTANCE_NAME = "linear distance"

    private val READ_LIMITS =
        Part21ReadLimits(
            Part21ReadLimits.OWN_OCCT_OUTPUT.maxSourceLength * 4,
            Part21ReadLimits.OWN_OCCT_OUTPUT.maxInstances * 4,
        )

    /** The PMI instances of one part, numbered from [startId] upwards. */
    internal fun build(
        pmi: PartPmi,
        ctx: PmiContext,
        startId: Int,
    ): List<Part21EntityInstance> =
        build(pmi.datums, pmi.distances, pmi.sizes, pmi.forms, pmi.datumTolerances, ctx, startId)

    /** [build] from the plain items, so it can be exercised without a shape. */
    internal fun build(
        datums: List<PmiDatum>,
        distances: List<PmiLinearDistance>,
        ctx: PmiContext,
        startId: Int,
    ): List<Part21EntityInstance> = build(datums, distances, emptyList(), ctx, startId)

    /** [build] with sizes (ADR-0164 wave 6c). */
    internal fun build(
        datums: List<PmiDatum>,
        distances: List<PmiLinearDistance>,
        sizes: List<PmiSize>,
        ctx: PmiContext,
        startId: Int,
    ): List<Part21EntityInstance> = build(datums, distances, sizes, emptyList(), ctx, startId)

    /** [build] with sizes and form tolerances (ADR-0164 wave 6d). */
    internal fun build(
        datums: List<PmiDatum>,
        distances: List<PmiLinearDistance>,
        sizes: List<PmiSize>,
        forms: List<PmiFormTolerance>,
        ctx: PmiContext,
        startId: Int,
    ): List<Part21EntityInstance> = build(datums, distances, sizes, forms, emptyList(), ctx, startId)

    /** [build] with tolerances that refer to a datum system (ADR-0164 wave 6e). */
    internal fun build(
        datums: List<PmiDatum>,
        distances: List<PmiLinearDistance>,
        sizes: List<PmiSize>,
        forms: List<PmiFormTolerance>,
        datumTolerances: List<PmiDatumTolerance>,
        ctx: PmiContext,
        startId: Int,
    ): List<Part21EntityInstance> {
        PmiValidation.check(datums, distances, sizes, forms, datumTolerances)
        val out = Block(startId)
        val rep = ref(ctx.shapeRepresentationId)
        val pds = ref(ctx.pdsId)

        fun faceOf(index: Int): Int =
            ctx.faceEntityIds[index]
                ?: throw PmiException(PmiErrorKind.UNSUPPORTED_FACE, "face $index has no verified STEP entity")

        fun aspectOn(face: Int): Int {
            val aspect = out.add("SHAPE_ASPECT", str(""), str(""), pds, bool(true))
            out.add("GEOMETRIC_ITEM_SPECIFIC_USAGE", str(""), str(""), ref(aspect), rep, list(ref(faceOf(face))))
            return aspect
        }

        // The nominal value, its representation and the plus/minus tolerance of a dimension entity.
        fun dimensionValues(
            dimension: Int,
            nominalMm: Double,
            plusMm: Double,
            minusMm: Double,
        ) {
            val nominal =
                out.addComplex(
                    Part21InstancePart("LENGTH_MEASURE_WITH_UNIT", emptyList()),
                    Part21InstancePart("MEASURE_REPRESENTATION_ITEM", emptyList()),
                    Part21InstancePart("MEASURE_WITH_UNIT", listOf(length(nominalMm), ref(ctx.lengthUnitId))),
                    Part21InstancePart("REPRESENTATION_ITEM", listOf(str("nominal value"))),
                )
            val dimensionRepresentation =
                out.add("SHAPE_DIMENSION_REPRESENTATION", str(""), list(ref(nominal)), ref(ctx.geometricContextId))
            out.add("DIMENSIONAL_CHARACTERISTIC_REPRESENTATION", ref(dimension), ref(dimensionRepresentation))
            val lower = out.add("LENGTH_MEASURE_WITH_UNIT", length(-minusMm), ref(ctx.lengthUnitId))
            val upper = out.add("LENGTH_MEASURE_WITH_UNIT", length(plusMm), ref(ctx.lengthUnitId))
            val value = out.add("TOLERANCE_VALUE", ref(lower), ref(upper))
            out.add("PLUS_MINUS_TOLERANCE", ref(value), ref(dimension))
        }

        val datumIdOf = HashMap<String, Int>()
        for (d in datums) {
            val feature = out.add("DATUM_FEATURE", str(""), str(""), pds, bool(true))
            out.add(
                "GEOMETRIC_ITEM_SPECIFIC_USAGE",
                str(""),
                str(""),
                ref(feature),
                rep,
                list(ref(faceOf(d.faceIndex))),
            )
            val datum = out.add("DATUM", str(""), str(""), pds, bool(false), str(d.label))
            datumIdOf[d.label] = datum
            out.add("SHAPE_ASPECT_RELATIONSHIP", str(""), str(""), ref(feature), ref(datum))
        }
        for (dist in distances) {
            val aspects = listOf(dist.fromFace, dist.toFace).map(::aspectOn)
            val location =
                out.add("DIMENSIONAL_LOCATION", str(LINEAR_DISTANCE_NAME), str(""), ref(aspects[0]), ref(aspects[1]))
            dimensionValues(location, dist.nominalMm, dist.plusMm, dist.minusMm)
        }
        for (size in sizes) {
            val appliesTo =
                if (size.kind == PmiSizeKind.WIDTH) {
                    val components = size.faces.map(::aspectOn)
                    val composite = out.add("COMPOSITE_SHAPE_ASPECT", str(""), str(""), pds, bool(true))
                    components.forEach {
                        out.add(
                            "SHAPE_ASPECT_RELATIONSHIP",
                            str(""),
                            str(""),
                            ref(composite),
                            ref(it),
                        )
                    }
                    composite
                } else {
                    aspectOn(size.faces.single())
                }
            val dimension = out.add("DIMENSIONAL_SIZE", ref(appliesTo), str(size.kind.stepName))
            dimensionValues(dimension, size.nominalMm, size.plusMm, size.minusMm)
        }
        // Behind the sizes, so a file without form tolerances is unchanged.
        for (f in forms) {
            val aspect = aspectOn(f.face)
            val magnitude = out.add("LENGTH_MEASURE_WITH_UNIT", length(f.zoneMm), ref(ctx.lengthUnitId))
            out.add(f.kind.entityName, str(""), str(""), ref(magnitude), ref(aspect))
        }
        // Behind the form tolerances, so a file without datum tolerances is unchanged.
        for (t in datumTolerances) {
            val aspect = aspectOn(t.face)
            val compartments =
                t.datums.map {
                    out.add(
                        "DATUM_REFERENCE_COMPARTMENT",
                        str(""),
                        str(""),
                        pds,
                        bool(false),
                        ref(datumIdOf.getValue(it)),
                        unset(),
                    )
                }
            val system =
                out.add(
                    "DATUM_SYSTEM",
                    str(""),
                    str(""),
                    pds,
                    bool(false),
                    list(*compartments.map(::ref).toTypedArray()),
                )
            val magnitude = out.add("LENGTH_MEASURE_WITH_UNIT", length(t.zoneMm), ref(ctx.lengthUnitId))
            if (t.kind == PmiDatumToleranceKind.POSITION) {
                // Not a subtype of geometric_tolerance_with_datum_reference: an external mapping, parts sorted by name.
                out.addComplex(
                    Part21InstancePart("GEOMETRIC_TOLERANCE", listOf(str(""), str(""), ref(magnitude), ref(aspect))),
                    Part21InstancePart("GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE", listOf(list(ref(system)))),
                    Part21InstancePart(t.kind.entityName, emptyList()),
                )
            } else {
                out.add(t.kind.entityName, str(""), str(""), ref(magnitude), ref(aspect), list(ref(system)))
            }
        }
        return out.instances
    }

    /** Reads the PMI of a whole Part 21 text. */
    fun read(part21: String): List<PmiRead> {
        val doc: Part21RawDocument =
            try {
                Part21Reader.readRawDocument(part21, Part21ReadMode.TOLERANT, READ_LIMITS)
            } catch (_: Part21LimitExceededException) {
                throw PmiException(PmiErrorKind.INVALID, "the file is too large to read its PMI")
            } catch (_: RuntimeException) {
                throw PmiException(PmiErrorKind.INVALID, "the STEP file has an unexpected structure")
            }
        return readInstances(doc.instances)
    }

    /**
     * Reads the datums, linear distances, sizes, form tolerances and tolerances with a datum system (waves 6a to 6e)
     * that [instances] describe. Items that do not have the exact shape this
     * wave writes are skipped (never guessed). Iterative, no recursion; bounded by [MAX_READ_ITEMS].
     */
    internal fun readInstances(instances: List<Part21EntityInstance>): List<PmiRead> {
        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        for (i in instances) byId[i.id] = i
        val named = instances.filterIsInstance<Part21SimpleInstance>().groupBy { it.entityName }
        val result = ArrayList<PmiRead>()

        fun refId(v: Part21Value?): Int? = (v as? Part21Value.Ref)?.id

        fun simple(id: Int?): Part21SimpleInstance? = id?.let { byId[it] as? Part21SimpleInstance }

        // aspect id -> the ADVANCED_FACE its GEOMETRIC_ITEM_SPECIFIC_USAGE points at (exactly one item)
        val faceOfAspect = HashMap<Int, Int>()
        for (g in named["GEOMETRIC_ITEM_SPECIFIC_USAGE"].orEmpty()) {
            if (g.args.size != 5) continue
            val aspect = refId(g.args[2]) ?: continue
            val items = (g.args[4] as? Part21Value.ListValue)?.items ?: continue
            val face = items.singleOrNull()?.let(::refId) ?: continue
            if (simple(face)?.entityName != "ADVANCED_FACE") continue
            faceOfAspect[aspect] = face
        }

        for (rel in named["SHAPE_ASPECT_RELATIONSHIP"].orEmpty()) {
            if (rel.args.size != 4) continue
            val a = simple(refId(rel.args[2])) ?: continue
            val b = simple(refId(rel.args[3])) ?: continue
            val (feature, datum) =
                when {
                    a.entityName == "DATUM_FEATURE" && b.entityName == "DATUM" -> a to b
                    a.entityName == "DATUM" && b.entityName == "DATUM_FEATURE" -> b to a
                    else -> continue
                }
            val label = (datum.args.getOrNull(4) as? Part21Value.Str)?.text ?: continue
            val face = faceOfAspect[feature.id] ?: continue
            result += PmiRead.Datum(label, face)
            if (result.size > MAX_READ_ITEMS) break
        }

        // composite aspect id -> the aspects related to it (bounded: more than two components are never read)
        val componentsOf = HashMap<Int, MutableList<Int>>()
        for (rel in named["SHAPE_ASPECT_RELATIONSHIP"].orEmpty()) {
            if (rel.args.size != 4) continue
            val composite = simple(refId(rel.args[2]))?.takeIf { it.entityName == "COMPOSITE_SHAPE_ASPECT" } ?: continue
            val component = refId(rel.args[3]) ?: continue
            val list = componentsOf.getOrPut(composite.id) { ArrayList(2) }
            if (list.size <= 2) list += component
        }

        for (loc in named["DIMENSIONAL_LOCATION"].orEmpty()) {
            if (result.size > MAX_READ_ITEMS) break
            if (loc.args.size != 4 || (loc.args[0] as? Part21Value.Str)?.text != LINEAR_DISTANCE_NAME) continue
            val from = faceOfAspect[refId(loc.args[2]) ?: continue] ?: continue
            val to = faceOfAspect[refId(loc.args[3]) ?: continue] ?: continue
            val nominal = nominalOf(byId, named, loc.id) ?: continue
            val (lower, upper) = toleranceOf(byId, named, loc.id) ?: continue
            result += PmiRead.LinearDistance(from, to, nominal, lower, upper)
        }

        for (size in named["DIMENSIONAL_SIZE"].orEmpty()) {
            if (result.size > MAX_READ_ITEMS) break
            if (size.args.size != 2) continue
            val name = (size.args[1] as? Part21Value.Str)?.text ?: continue
            val kind = PmiSizeKind.entries.firstOrNull { it.stepName == name } ?: continue
            val appliesTo = refId(size.args[0]) ?: continue
            val faces =
                if (kind == PmiSizeKind.WIDTH) {
                    val parts = componentsOf[appliesTo] ?: continue
                    if (parts.size != 2) continue
                    val mapped = parts.mapNotNull { faceOfAspect[it] }
                    if (mapped.size != 2) continue
                    mapped
                } else {
                    listOf(faceOfAspect[appliesTo] ?: continue)
                }
            val nominal = nominalOf(byId, named, size.id) ?: continue
            val (lower, upper) = toleranceOf(byId, named, size.id) ?: continue
            result += PmiRead.Size(kind, faces.sorted(), nominal, lower, upper)
        }

        for (kind in PmiFormKind.entries) {
            for (tolerance in named[kind.entityName].orEmpty()) {
                if (result.size > MAX_READ_ITEMS) break
                if (tolerance.args.size != 4) continue
                val face = faceOfAspect[refId(tolerance.args[3]) ?: continue] ?: continue
                val zone = measure(byId, refId(tolerance.args[2]))?.takeIf { it > 0.0 } ?: continue
                result += PmiRead.FormTolerance(kind, face, zone)
            }
        }

        // One tolerance from its parts; anything that is not exactly as written is skipped.
        fun addDatumTolerance(
            kind: PmiDatumToleranceKind,
            magnitude: Part21Value,
            aspect: Part21Value,
            systems: Part21Value,
        ) {
            val face = faceOfAspect[refId(aspect) ?: return] ?: return
            val zone = measure(byId, refId(magnitude))?.takeIf { it > 0.0 } ?: return
            val labels = datumLabelsOf(byId, systems) ?: return
            result += PmiRead.DatumTolerance(kind, face, zone, labels)
        }

        for (kind in listOf(PmiDatumToleranceKind.PARALLELISM, PmiDatumToleranceKind.PERPENDICULARITY)) {
            for (tolerance in named[kind.entityName].orEmpty()) {
                if (result.size > MAX_READ_ITEMS) break
                if (tolerance.args.size != 5) continue
                addDatumTolerance(kind, tolerance.args[2], tolerance.args[3], tolerance.args[4])
            }
        }
        for (complex in instances.filterIsInstance<Part21ComplexInstance>()) {
            if (result.size > MAX_READ_ITEMS) break
            if (complex.parts.size != 3) continue
            val parts = complex.parts.associateBy { it.entityName }
            val base = parts["GEOMETRIC_TOLERANCE"]?.args?.takeIf { it.size == 4 } ?: continue
            val systems =
                parts["GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE"]?.args?.singleOrNull() ?: continue
            if (parts[PmiDatumToleranceKind.POSITION.entityName]?.args?.isEmpty() != true) continue
            addDatumTolerance(PmiDatumToleranceKind.POSITION, base[2], base[3], systems)
        }
        return result
    }

    // The datum labels, in order, of the one DATUM_SYSTEM in [systems], or null if it is not exactly as written here.
    private fun datumLabelsOf(
        byId: Map<Int, Part21EntityInstance>,
        systems: Part21Value,
    ): List<String>? {
        fun simple(
            value: Part21Value?,
            name: String,
            size: Int,
        ): Part21SimpleInstance? =
            (byId[(value as? Part21Value.Ref)?.id] as? Part21SimpleInstance)
                ?.takeIf { it.entityName == name && it.args.size == size }

        val refs = (systems as? Part21Value.ListValue)?.items ?: return null
        val system = simple(refs.singleOrNull(), "DATUM_SYSTEM", 5) ?: return null
        val items = (system.args[4] as? Part21Value.ListValue)?.items ?: return null
        if (items.size !in 1..PmiValidation.MAX_DATUMS_PER_SYSTEM) return null
        val labels = ArrayList<String>(items.size)
        for (item in items) {
            val compartment = simple(item, "DATUM_REFERENCE_COMPARTMENT", 6) ?: return null
            // modifiers are not read; a compartment that carries any is never taken as one without
            if (compartment.args[5] != Part21Value.Unset) return null
            val datum = simple(compartment.args[4], "DATUM", 5) ?: return null
            labels += (datum.args[4] as? Part21Value.Str)?.text ?: return null
        }
        return labels.takeIf { it.distinct().size == it.size }
    }

    private fun measure(
        byId: Map<Int, Part21EntityInstance>,
        id: Int?,
    ): Double? {
        val args =
            when (val instance = id?.let { byId[it] }) {
                is Part21SimpleInstance ->
                    if (instance.entityName == "LENGTH_MEASURE_WITH_UNIT") instance.args else null
                is Part21ComplexInstance ->
                    if (instance.parts.any { it.entityName == "LENGTH_MEASURE_WITH_UNIT" }) {
                        instance.parts.firstOrNull { it.entityName == "MEASURE_WITH_UNIT" }?.args
                    } else {
                        null
                    }
                null -> null
            } ?: return null
        val typed = args.getOrNull(0) as? Part21Value.Typed ?: return null
        if (typed.keyword != "LENGTH_MEASURE") return null
        return (typed.args.singleOrNull() as? Part21Value.Num)?.lexeme?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun nominalOf(
        byId: Map<Int, Part21EntityInstance>,
        named: Map<String, List<Part21SimpleInstance>>,
        dimensionId: Int,
    ): Double? {
        val dcr =
            named["DIMENSIONAL_CHARACTERISTIC_REPRESENTATION"].orEmpty().firstOrNull {
                (it.args.getOrNull(0) as? Part21Value.Ref)?.id == dimensionId
            } ?: return null
        val sdr = byId[(dcr.args.getOrNull(1) as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (sdr.entityName != "SHAPE_DIMENSION_REPRESENTATION") return null
        val items = (sdr.args.getOrNull(1) as? Part21Value.ListValue)?.items ?: return null
        return measure(byId, (items.singleOrNull() as? Part21Value.Ref)?.id)
    }

    private fun toleranceOf(
        byId: Map<Int, Part21EntityInstance>,
        named: Map<String, List<Part21SimpleInstance>>,
        dimensionId: Int,
    ): Pair<Double, Double>? {
        val pm =
            named["PLUS_MINUS_TOLERANCE"].orEmpty().firstOrNull {
                (it.args.getOrNull(1) as? Part21Value.Ref)?.id == dimensionId
            } ?: return null
        val value = byId[(pm.args.getOrNull(0) as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (value.entityName != "TOLERANCE_VALUE") return null
        val lower = measure(byId, (value.args.getOrNull(0) as? Part21Value.Ref)?.id) ?: return null
        val upper = measure(byId, (value.args.getOrNull(1) as? Part21Value.Ref)?.id) ?: return null
        return lower to upper
    }

    /** The millimetre unit instance of [contextId], or a refusal: this wave writes millimetres only (ADR-0164 D6). */
    internal fun millimetreUnitId(
        byId: Map<Int, Part21EntityInstance>,
        contextId: Int,
    ): Int =
        when (val found = Ap242Units.millimetreUnit(byId, contextId)) {
            is MillimetreLookup.Millimetre -> found.unitId
            MillimetreLookup.BadContext ->
                throw PmiException(
                    PmiErrorKind.UNSUPPORTED_FACE,
                    "the representation context of the part is unexpected",
                )
            MillimetreLookup.NotMillimetre ->
                throw PmiException(PmiErrorKind.INVALID, "PMI is written for millimetre models only")
        }

    /**
     * ADR-0164 D3: checks that [faceId] really is the face [probe] describes. It must be an `ADVANCED_FACE` of the part
     * ([partIds] = ids of the part's geometry). A [PlaneProbe] needs a `PLANE` whose axis is parallel to the probe normal with
     * the probe point in that plane; a [CylinderProbe] (wave 6c) needs a `CYLINDRICAL_SURFACE` with the same axis line
     * (either direction) and the same radius. Anything else is refused, never guessed.
     */
    internal fun checkFaceMapping(
        byId: Map<Int, Part21EntityInstance>,
        partIds: Set<Int>,
        faceIndex: Int,
        faceId: Int,
        probe: FaceProbe,
    ) {
        fun refuse(): Nothing =
            throw PmiException(
                PmiErrorKind.UNSUPPORTED_FACE,
                "face $faceIndex could not be verified against the STEP entity written for it (ADR-0164 D3)",
            )
        if (faceId !in partIds) refuse()
        val face = byId[faceId] as? Part21SimpleInstance ?: refuse()
        if (face.entityName != "ADVANCED_FACE" || face.args.size != 4) refuse()
        val surface = byId[(face.args[2] as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: refuse()
        when (probe) {
            is PlaneProbe -> {
                if (surface.entityName != "PLANE" || surface.args.size != 2) refuse()
                val (location, a) = placement(byId, surface.args[1]) ?: refuse()
                val n = unit(probe.normal) ?: refuse()
                if (norm(cross(a, n)) > DIRECTION_TOLERANCE) refuse()
                val scale = max(1.0, max(probe.point.maxOf { abs(it) }, location.maxOf { abs(it) }))
                val offset = (0 until 3).sumOf { (probe.point[it] - location[it]) * a[it] }
                if (abs(offset) > DISTANCE_TOLERANCE * scale) refuse()
            }
            is CylinderProbe -> {
                if (surface.entityName != "CYLINDRICAL_SURFACE" || surface.args.size != 3) refuse()
                val (location, a) = placement(byId, surface.args[1]) ?: refuse()
                val radius =
                    (surface.args[2] as? Part21Value.Num)?.lexeme?.toDoubleOrNull()?.takeIf {
                        it.isFinite() && it > 0.0
                    }
                        ?: refuse()
                val n = unit(probe.axis) ?: refuse()
                if (norm(cross(a, n)) > DIRECTION_TOLERANCE) refuse()
                // distance of the probe point from the axis line of the STEP surface (its location along it is arbitrary)
                val d = DoubleArray(3) { probe.axisPoint[it] - location[it] }
                val along = d[0] * a[0] + d[1] * a[1] + d[2] * a[2]
                val perpendicular = DoubleArray(3) { d[it] - along * a[it] }
                val scale = max(1.0, max(probe.axisPoint.maxOf { abs(it) }, location.maxOf { abs(it) }))
                if (norm(perpendicular) > DISTANCE_TOLERANCE * scale) refuse()
                if (abs(radius - probe.radius) > DISTANCE_TOLERANCE * max(1.0, probe.radius)) refuse()
            }
        }
    }

    // The location and the unit axis of an AXIS2_PLACEMENT_3D (an unset axis is Z), or null if it is not that.
    private fun placement(
        byId: Map<Int, Part21EntityInstance>,
        value: Part21Value,
    ): Pair<DoubleArray, DoubleArray>? {
        val placement = byId[(value as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (placement.entityName != "AXIS2_PLACEMENT_3D" || placement.args.size != 4) return null
        val location = vector(byId, placement.args[1], "CARTESIAN_POINT") ?: return null
        val axis =
            if (placement.args[2] == Part21Value.Unset) {
                doubleArrayOf(0.0, 0.0, 1.0)
            } else {
                vector(byId, placement.args[2], "DIRECTION") ?: return null
            }
        return location to (unit(axis) ?: return null)
    }

    private fun unit(v: DoubleArray): DoubleArray? {
        val length = norm(v)
        if (!length.isFinite() || length <= 0.0) return null
        return DoubleArray(3) { v[it] / length }
    }

    private fun vector(
        byId: Map<Int, Part21EntityInstance>,
        value: Part21Value,
        entity: String,
    ): DoubleArray? {
        val instance = byId[(value as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (instance.entityName != entity || instance.args.size != 2) return null
        val items = (instance.args[1] as? Part21Value.ListValue)?.items ?: return null
        if (items.size != 3) return null
        val result = DoubleArray(3)
        for (i in 0 until 3) {
            result[i] =
                (items[i] as? Part21Value.Num)?.lexeme?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        }
        return result
    }

    private fun norm(v: DoubleArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

    private fun cross(
        a: DoubleArray,
        b: DoubleArray,
    ) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    // ---- instance building ---------------------------------------------------------------------------------------

    private class Block(
        startId: Int,
    ) {
        private var next = startId
        val instances = mutableListOf<Part21EntityInstance>()

        private fun take(): Int {
            if (next < 1 || next == Int.MAX_VALUE) throw PmiException(PmiErrorKind.INVALID, "the PMI ids overflow")
            return next++
        }

        fun add(
            name: String,
            vararg args: Part21Value,
        ): Int {
            val id = take()
            instances += Part21SimpleInstance(id, name, args.toList())
            return id
        }

        fun addComplex(vararg parts: Part21InstancePart): Int {
            val id = take()
            instances += Part21ComplexInstance(id, parts.toList())
            return id
        }
    }

    private fun ref(id: Int) = Part21Value.Ref(id)

    private fun str(text: String) = Part21Value.Str(text)

    private fun list(vararg items: Part21Value) = Part21Value.ListValue(items.toList())

    private fun unset(): Part21Value = Part21Value.Unset

    private fun bool(value: Boolean) = Part21Value.Enumeration(if (value) "T" else "F")

    private fun length(value: Double): Part21Value =
        Part21Value.Typed("LENGTH_MEASURE", listOf(Part21Value.Num((if (value == 0.0) 0.0 else value).toString())))
}
