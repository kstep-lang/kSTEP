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

/** Result of reading PMI for import (ADR-0164 wave 6f). */
class PmiReadReport(
    val items: List<PmiRead>,
    /** PMI root instances in the file (see `Ap242Pmi.isPmiRoot`). */
    val rootCount: Int,
    /** Root instances that did not yield an item (foreign layout, other unit, unsupported kind, beyond the cap). */
    val unrecognised: Int,
    val truncated: Boolean,
)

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
 * entity layout follows the CAx-IF PMI recommended practice as far as it is documented in ADR-0164; the entity
 * layouts were checked against the AP242 edition 2 DIS2 draft in wave 6g (ADR-0164).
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
        for ((systemIndex, t) in datumTolerances.withIndex()) {
            val aspect = aspectOn(t.face)
            val compartments =
                t.datums.map {
                    out.add(
                        "DATUM_REFERENCE_COMPARTMENT",
                        str(""),
                        // The schema says a compartment has no description: unset, not an empty string (wave 6g).
                        unset(),
                        pds,
                        bool(false),
                        ref(datumIdOf.getValue(it)),
                        unset(),
                    )
                }
            val system =
                out.add(
                    "DATUM_SYSTEM",
                    // A 1-based ordinal: the schema wants the name unique per part (wave 6g).
                    str((systemIndex + 1).toString()),
                    str(""),
                    pds,
                    bool(false),
                    list(*compartments.map(::ref).toTypedArray()),
                )
            val magnitude = out.add("LENGTH_MEASURE_WITH_UNIT", length(t.zoneMm), ref(ctx.lengthUnitId))
            if (t.kind == PmiDatumToleranceKind.POSITION) {
                // position_tolerance is a subtype of geometric_tolerance only, not of the datum-reference entity:
                // a legal complex instance of three parts, sorted by name.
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
    internal fun readInstances(instances: List<Part21EntityInstance>): List<PmiRead> = readDetailed(instances).items

    private val FIXED_ROOT_NAMES =
        setOf(
            "DATUM",
            "DIMENSIONAL_LOCATION",
            "DIMENSIONAL_LOCATION_WITH_PATH",
            "ANGULAR_LOCATION",
            "DIMENSIONAL_SIZE",
            "DIMENSIONAL_SIZE_WITH_PATH",
            "ANGULAR_SIZE",
        )

    // Geometric tolerance entities (AP242 `geometric_tolerance` and its subtypes) that count as PMI roots.
    private val TOLERANCE_ROOT_NAMES =
        setOf(
            "GEOMETRIC_TOLERANCE",
            "FLATNESS_TOLERANCE",
            "CYLINDRICITY_TOLERANCE",
            "STRAIGHTNESS_TOLERANCE",
            "ROUNDNESS_TOLERANCE",
            "PARALLELISM_TOLERANCE",
            "PERPENDICULARITY_TOLERANCE",
            "ANGULARITY_TOLERANCE",
            "CIRCULAR_RUNOUT_TOLERANCE",
            "TOTAL_RUNOUT_TOLERANCE",
            "SYMMETRY_TOLERANCE",
            "COAXIALITY_TOLERANCE",
            "CONCENTRICITY_TOLERANCE",
            "LINE_PROFILE_TOLERANCE",
            "SURFACE_PROFILE_TOLERANCE",
            "POSITION_TOLERANCE",
            "GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE",
            "GEOMETRIC_TOLERANCE_WITH_MODIFIERS",
            "GEOMETRIC_TOLERANCE_WITH_DEFINED_UNIT",
            "GEOMETRIC_TOLERANCE_WITH_DEFINED_AREA_UNIT",
            "GEOMETRIC_TOLERANCE_WITH_MAXIMUM_TOLERANCE",
            "MODIFIED_GEOMETRIC_TOLERANCE",
            "UNEQUALLY_DISPOSED_GEOMETRIC_TOLERANCE",
        )

    /**
     * Whether [instance] is a PMI root for the "recognised against foreign" count of [readDetailed] (ADR-0164 wave 6f):
     * a simple `DATUM`, `DIMENSIONAL_LOCATION`(`_WITH_PATH`), `ANGULAR_LOCATION`, `DIMENSIONAL_SIZE`(`_WITH_PATH`),
     * `ANGULAR_SIZE` or one of the geometric tolerance entities (`GEOMETRIC_TOLERANCE` and its subtypes, see
     * `TOLERANCE_ROOT_NAMES`), or a complex instance with a `GEOMETRIC_TOLERANCE` part. `DATUM_FEATURE`, shape aspects,
     * `DATUM_SYSTEM` and `PLUS_MINUS_TOLERANCE` are not roots.
     */
    internal fun isPmiRoot(instance: Part21EntityInstance): Boolean =
        when (instance) {
            is Part21SimpleInstance ->
                instance.entityName in FIXED_ROOT_NAMES ||
                    instance.entityName in TOLERANCE_ROOT_NAMES
            is Part21ComplexInstance -> instance.parts.any { it.entityName == "GEOMETRIC_TOLERANCE" }
        }

    /**
     * Like [readInstances], with the count of PMI roots that were not read (ADR-0164 wave 6f). [maxItems] caps the items
     * exactly (more are dropped and [PmiReadReport.truncated] is set); [requireMillimetre] drops measures whose unit is
     * not the SI millimetre; [checkpoint] runs every 256 steps of every pass and may throw to abort.
     */
    internal fun readDetailed(
        instances: List<Part21EntityInstance>,
        maxItems: Int = MAX_READ_ITEMS,
        requireMillimetre: Boolean = false,
        checkpoint: () -> Unit = {},
    ): PmiReadReport {
        var ticks = 0

        fun tick() {
            if ((++ticks and 255) == 0) checkpoint()
        }

        val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        val named = HashMap<String, MutableList<Part21SimpleInstance>>()
        val complexes = ArrayList<Part21ComplexInstance>()
        var rootCount = 0
        for (i in instances) {
            tick()
            byId[i.id] = i
            if (isPmiRoot(i)) rootCount++
            when (i) {
                is Part21SimpleInstance -> named.getOrPut(i.entityName) { ArrayList() } += i
                is Part21ComplexInstance -> complexes += i
            }
        }
        val result = ArrayList<PmiRead>()
        val recognisedRoots = HashSet<Int>()
        var truncated = false

        // Items beyond the cap are cut: they are neither read nor "unrecognised" (they were valid), see [truncated].
        val cutRoots = HashSet<Int>()

        fun add(
            root: Int,
            item: PmiRead,
        ) {
            if (result.size >= maxItems) {
                truncated = true
                cutRoots += root
                return
            }
            result += item
            recognisedRoots += root
        }

        fun refId(v: Part21Value?): Int? = (v as? Part21Value.Ref)?.id

        fun simple(id: Int?): Part21SimpleInstance? = id?.let { byId[it] as? Part21SimpleInstance }

        // Each dimension has at most one nominal value and one tolerance (the first one wins), found by one lookup.
        val dcrByDimension = HashMap<Int, Part21SimpleInstance>()
        for (dcr in named["DIMENSIONAL_CHARACTERISTIC_REPRESENTATION"].orEmpty()) {
            tick()
            refId(dcr.args.getOrNull(0))?.let { dcrByDimension.putIfAbsent(it, dcr) }
        }
        val pmtByDimension = HashMap<Int, Part21SimpleInstance>()
        for (pm in named["PLUS_MINUS_TOLERANCE"].orEmpty()) {
            tick()
            refId(pm.args.getOrNull(1))?.let { pmtByDimension.putIfAbsent(it, pm) }
        }

        // aspect id -> the ADVANCED_FACE its GEOMETRIC_ITEM_SPECIFIC_USAGE points at (exactly one item)
        val faceOfAspect = HashMap<Int, Int>()
        for (g in named["GEOMETRIC_ITEM_SPECIFIC_USAGE"].orEmpty()) {
            tick()
            if (g.args.size != 5) continue
            val aspect = refId(g.args[2]) ?: continue
            // The written form is a one-item list; the AP242 edition 2 draft declares a bare reference (wave 6g).
            val face =
                when (val item = g.args[4]) {
                    is Part21Value.ListValue -> item.items.singleOrNull()?.let(::refId)
                    else -> refId(item)
                } ?: continue
            if (simple(face)?.entityName != "ADVANCED_FACE") continue
            faceOfAspect[aspect] = face
        }

        for (rel in named["SHAPE_ASPECT_RELATIONSHIP"].orEmpty()) {
            tick()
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
            add(datum.id, PmiRead.Datum(label, face))
        }

        // composite aspect id -> the aspects related to it (bounded: more than two components are never read)
        val componentsOf = HashMap<Int, MutableList<Int>>()
        for (rel in named["SHAPE_ASPECT_RELATIONSHIP"].orEmpty()) {
            tick()
            if (rel.args.size != 4) continue
            val composite = simple(refId(rel.args[2]))?.takeIf { it.entityName == "COMPOSITE_SHAPE_ASPECT" } ?: continue
            val component = refId(rel.args[3]) ?: continue
            val list = componentsOf.getOrPut(composite.id) { ArrayList(2) }
            if (list.size <= 2) list += component
        }

        for (loc in named["DIMENSIONAL_LOCATION"].orEmpty()) {
            tick()
            if (loc.args.size != 4 || (loc.args[0] as? Part21Value.Str)?.text != LINEAR_DISTANCE_NAME) continue
            val from = faceOfAspect[refId(loc.args[2]) ?: continue] ?: continue
            val to = faceOfAspect[refId(loc.args[3]) ?: continue] ?: continue
            val nominal = nominalOf(byId, dcrByDimension, loc.id, requireMillimetre) ?: continue
            val (lower, upper) = toleranceOf(byId, pmtByDimension, loc.id, requireMillimetre) ?: continue
            add(loc.id, PmiRead.LinearDistance(from, to, nominal, lower, upper))
        }

        for (size in named["DIMENSIONAL_SIZE"].orEmpty()) {
            tick()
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
            val nominal = nominalOf(byId, dcrByDimension, size.id, requireMillimetre) ?: continue
            val (lower, upper) = toleranceOf(byId, pmtByDimension, size.id, requireMillimetre) ?: continue
            add(size.id, PmiRead.Size(kind, faces.sorted(), nominal, lower, upper))
        }

        for (kind in PmiFormKind.entries) {
            for (tolerance in named[kind.entityName].orEmpty()) {
                tick()
                if (tolerance.args.size != 4) continue
                val face = faceOfAspect[refId(tolerance.args[3]) ?: continue] ?: continue
                val zone =
                    measure(byId, refId(tolerance.args[2]), requireMillimetre)?.takeIf { it > 0.0 } ?: continue
                add(tolerance.id, PmiRead.FormTolerance(kind, face, zone))
            }
        }

        // One tolerance from its parts; anything that is not exactly as written is skipped.
        fun addDatumTolerance(
            root: Int,
            kind: PmiDatumToleranceKind,
            magnitude: Part21Value,
            aspect: Part21Value,
            systems: Part21Value,
        ) {
            val face = faceOfAspect[refId(aspect) ?: return] ?: return
            val zone = measure(byId, refId(magnitude), requireMillimetre)?.takeIf { it > 0.0 } ?: return
            val labels = datumLabelsOf(byId, systems) ?: return
            add(root, PmiRead.DatumTolerance(kind, face, zone, labels))
        }

        for (kind in listOf(PmiDatumToleranceKind.PARALLELISM, PmiDatumToleranceKind.PERPENDICULARITY)) {
            for (tolerance in named[kind.entityName].orEmpty()) {
                tick()
                if (tolerance.args.size != 5) continue
                addDatumTolerance(tolerance.id, kind, tolerance.args[2], tolerance.args[3], tolerance.args[4])
            }
        }
        for (complex in complexes) {
            tick()
            if (complex.parts.size != 3) continue
            val parts = complex.parts.associateBy { it.entityName }
            val base = parts["GEOMETRIC_TOLERANCE"]?.args?.takeIf { it.size == 4 } ?: continue
            val systems =
                parts["GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE"]?.args?.singleOrNull() ?: continue
            if (parts[PmiDatumToleranceKind.POSITION.entityName]?.args?.isEmpty() != true) continue
            addDatumTolerance(complex.id, PmiDatumToleranceKind.POSITION, base[2], base[3], systems)
        }
        return PmiReadReport(
            result,
            rootCount,
            (rootCount - recognisedRoots.size - cutRoots.size).coerceAtLeast(0),
            truncated,
        )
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
        requireMillimetre: Boolean = false,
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
        if (requireMillimetre) {
            val unit = (args.getOrNull(1) as? Part21Value.Ref)?.id ?: return null
            if (!Ap242Units.isMillimetreUnit(byId, unit)) return null
        }
        return (typed.args.singleOrNull() as? Part21Value.Num)?.lexeme?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun nominalOf(
        byId: Map<Int, Part21EntityInstance>,
        dcrByDimension: Map<Int, Part21SimpleInstance>,
        dimensionId: Int,
        requireMillimetre: Boolean,
    ): Double? {
        val dcr = dcrByDimension[dimensionId] ?: return null
        val sdr = byId[(dcr.args.getOrNull(1) as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (sdr.entityName != "SHAPE_DIMENSION_REPRESENTATION") return null
        val items = (sdr.args.getOrNull(1) as? Part21Value.ListValue)?.items ?: return null
        return measure(byId, (items.singleOrNull() as? Part21Value.Ref)?.id, requireMillimetre)
    }

    private fun toleranceOf(
        byId: Map<Int, Part21EntityInstance>,
        pmtByDimension: Map<Int, Part21SimpleInstance>,
        dimensionId: Int,
        requireMillimetre: Boolean,
    ): Pair<Double, Double>? {
        val pm = pmtByDimension[dimensionId] ?: return null
        val value = byId[(pm.args.getOrNull(0) as? Part21Value.Ref)?.id] as? Part21SimpleInstance ?: return null
        if (value.entityName != "TOLERANCE_VALUE") return null
        val lower = measure(byId, (value.args.getOrNull(0) as? Part21Value.Ref)?.id, requireMillimetre) ?: return null
        val upper = measure(byId, (value.args.getOrNull(1) as? Part21Value.Ref)?.id, requireMillimetre) ?: return null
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
