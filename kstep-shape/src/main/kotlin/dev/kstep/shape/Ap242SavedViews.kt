package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21RawDocument
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.abs
import kotlin.math.sqrt

private val logger = KotlinLogging.logger {}

/** One clipping plane: kept is the half space the normal points into (CAx-IF PMI RP v4.1 §9.4.3). */
data class ClipPlane(
    val origin: DoubleArray,
    val normal: DoubleArray,
) {
    override fun equals(other: Any?): Boolean =
        other is ClipPlane && origin.contentEquals(other.origin) && normal.contentEquals(other.normal)

    override fun hashCode(): Int = 31 * origin.contentHashCode() + normal.contentHashCode()
}

/** What to write; planes are combined by intersection (the default of `camera_model_d3_multi_clipping`). */
class SectionViewSpec(
    val viewName: String,
    val planes: List<ClipPlane>,
    val camera: ViewCamera,
)

/**
 * A fixed parallel camera. [viewDirection] points from the eye to the target, [up] is the upper side of the view
 * window; [windowSize] is the side length of the square window.
 */
class ViewCamera(
    val eye: DoubleArray,
    val viewDirection: DoubleArray,
    val up: DoubleArray,
    val viewPlaneDistance: Double,
    val windowSize: Double,
)

/** A saved view read back; [intersection] is `false` when the clipping uses a combination this version cannot read. */
data class SavedView(
    val name: String,
    val planes: List<ClipPlane>,
    val intersection: Boolean,
)

/** A refusal with a fixed text (never a value of the file or of the input). */
class SectionViewException(
    message: String,
) : RuntimeException(message)

/**
 * Appends and reads AP242 saved views with clipping planes (ADR-0156): `camera_model_d3_multi_clipping`,
 * `draughting_model` and `model_geometric_view`, following the CAx-IF PMI recommended practice v4.1. The writer is a
 * text splice: everything before the insertion point stays byte-identical to the input file.
 */
object Ap242SavedViews {
    const val MAX_PLANES = 6
    const val MAX_NAME = 64

    const val NOT_COPLANAR_FAMILY = "planes are not perpendicular to one common plane (CAx-IF practice)"
    const val NO_GEOMETRY = "the file has no shape representation to show"
    const val SEVERAL_ROOTS = "several top-level shapes in different contexts are not supported"
    const val NOT_MILLIMETRE = "the length unit of the shape is not millimetre"
    const val NO_IDENTITY_PLACEMENT = "the top-level shape has no identity placement to map"
    const val BAD_FILE = "the STEP file has an unexpected structure"
    const val TOO_LARGE = "the model is too large for a saved view"
    const val BAD_NAME = "the view name must be 1 to 64 printable ASCII characters without apostrophe or backslash"
    const val BAD_PLANE_COUNT = "a section view needs 1 to 6 planes"
    const val BAD_NUMBER = "the section view has a number that is not finite or too large"
    const val BAD_NORMAL = "a plane normal is not a unit vector"
    const val BAD_CAMERA = "the camera of the section view is degenerate"

    private const val MAX_ABS = 1e9
    private const val TOLERANCE = 1e-9
    private const val MAX_VIEWS = 1_000
    private const val MAX_ROOT_REPRESENTATIONS = 256
    private const val MAX_CLIPPING_ITEMS = 64

    /** Room for the entities of one view on top of the writer's own read limits, so that a written file reads back. */
    private val READ_LIMITS =
        Part21ReadLimits(
            Part21ReadLimits.OWN_OCCT_OUTPUT.maxSourceLength + 64_000,
            Part21ReadLimits.OWN_OCCT_OUTPUT.maxInstances + 1_000,
        )

    private val SHAPE_REPRESENTATIONS = setOf("ADVANCED_BREP_SHAPE_REPRESENTATION", "SHAPE_REPRESENTATION")

    /** Appends one saved view; returns the new file text. The text before the insertion point is unchanged. */
    fun append(
        part21: String,
        spec: SectionViewSpec,
    ): String {
        validate(spec)
        val document = parse(part21, Part21ReadLimits.OWN_OCCT_OUTPUT)
        val index = Index(document)
        val roots = rootRepresentations(index)
        val contexts = roots.map { reference(simple(index, it).args.getOrNull(2)) }.distinct()
        if (contexts.size != 1) throw SectionViewException(SEVERAL_ROOTS)
        val context = contexts.single()
        requireMillimetre(index, context)
        val origins = roots.map { identityPlacement(index, simple(index, it)) }

        val maxId = document.instances.maxOfOrNull { it.id } ?: throw SectionViewException(BAD_FILE)
        val out = Statements(maxId)
        val mapped = mutableListOf<Int>()
        for ((rep, origin) in roots.zip(origins)) {
            val map = out.add("REPRESENTATION_MAP", ref(origin), ref(rep))
            mapped += out.add("MAPPED_ITEM", str(""), ref(map), ref(origin))
        }
        val nullStyle = Part21Value.Typed("NULL_STYLE", listOf(Part21Value.Enumeration("NULL")))
        val styleAssignment = out.add("PRESENTATION_STYLE_ASSIGNMENT", list(nullStyle))
        val styled = mapped.map { out.add("STYLED_ITEM", str(""), list(ref(styleAssignment)), ref(it)) }

        val planes =
            spec.planes.mapIndexed { i, plane ->
                val placement = out.placement(plane.origin, plane.normal, referenceDirection(plane.normal))
                out.add("PLANE", str("${spec.viewName} plane ${i + 1}"), ref(placement))
            }
        val camera = spec.camera
        val z = normalize(camera.viewDirection)
        // x = up x z gives y = z x x = up, so the window is upright
        val x = normalize(cross(camera.up, z))
        val referenceSystem = out.placement(camera.eye, z, x)
        val projectionPoint = out.point(doubleArrayOf(0.0, 0.0, 0.0))
        val w = camera.windowSize
        val d = camera.viewPlaneDistance
        // the window sits on the view plane (view_volume WR1 and WR2), centred on (0, 0)
        val windowPlacement =
            out.placement(doubleArrayOf(-w / 2, -w / 2, d), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(1.0, 0.0, 0.0))
        val box = out.add("PLANAR_BOX", str(""), num(w), num(w), ref(windowPlacement))
        val volume =
            out.add(
                "VIEW_VOLUME",
                Part21Value.Enumeration("PARALLEL"),
                ref(projectionPoint),
                num(d),
                num(0.0),
                bool(false),
                num(2 * d),
                bool(false),
                bool(false),
                ref(box),
            )
        val cameraId =
            out.add(
                "CAMERA_MODEL_D3_MULTI_CLIPPING",
                str(spec.viewName),
                ref(referenceSystem),
                ref(volume),
                Part21Value.ListValue(planes.map(::ref)),
            )

        val shown = styled.map(::ref) + mapped.map(::ref)
        val viewModel =
            out.add(
                "DRAUGHTING_MODEL",
                str(spec.viewName),
                Part21Value.ListValue(shown + ref(cameraId)),
                ref(context),
            )
        val globalModel =
            globalDraughtingModel(index, context)
                ?: out.add("DRAUGHTING_MODEL", str(""), Part21Value.ListValue(shown), ref(context))
        out.add(
            "MECHANICAL_DESIGN_AND_DRAUGHTING_RELATIONSHIP",
            str(""),
            str(""),
            ref(viewModel),
            ref(globalModel),
        )
        out.add("MODEL_GEOMETRIC_VIEW", str(spec.viewName), Part21Value.Unset, ref(cameraId), ref(viewModel))

        logger.debug { "appended a saved view with ${spec.planes.size} plane(s)" }
        return splice(part21, out.render())
    }

    /** All saved views of the file (`model_geometric_view` -> `draughting_model` + camera). Broken entries are skipped. */
    fun read(part21: String): List<SavedView> {
        val index = Index(parse(part21, READ_LIMITS))
        return index.named("MODEL_GEOMETRIC_VIEW").take(MAX_VIEWS).mapNotNull { view ->
            try {
                readView(index, view)
            } catch (_: SectionViewException) {
                null
            }
        }
    }

    /** true when every normal is perpendicular to one common direction (at most two independent normal directions). */
    fun perpendicularToCommonPlane(planes: List<ClipPlane>): Boolean {
        val normals = planes.map { normalize(it.normal) }
        val first = normals.firstOrNull() ?: return true
        val common =
            normals
                .asSequence()
                .map { cross(first, it) }
                .firstOrNull { length(it) > TOLERANCE }
                ?.let(::normalize)
                ?: return true
        return normals.all { abs(dot(it, common)) <= TOLERANCE }
    }

    // ---- input --------------------------------------------------------------------------------------------------

    private fun validate(spec: SectionViewSpec) {
        val name = spec.viewName
        if (name.isEmpty() ||
            name.length > MAX_NAME ||
            name.any { it.code < 0x20 || it.code > 0x7E || it == '\'' || it == '\\' }
        ) {
            throw SectionViewException(BAD_NAME)
        }
        if (spec.planes.isEmpty() || spec.planes.size > MAX_PLANES) throw SectionViewException(BAD_PLANE_COUNT)
        val camera = spec.camera
        val vectors =
            spec.planes.flatMap { listOf(it.origin, it.normal) } + listOf(camera.eye, camera.viewDirection, camera.up)
        if (vectors.any { it.size != 3 || !it.all(::inRange) }) throw SectionViewException(BAD_NUMBER)
        if (!inRange(camera.viewPlaneDistance) || !inRange(camera.windowSize)) {
            throw SectionViewException(BAD_NUMBER)
        }
        if (spec.planes.any { abs(length(it.normal) - 1.0) > TOLERANCE }) throw SectionViewException(BAD_NORMAL)
        if (camera.viewPlaneDistance <= 0.0 ||
            camera.windowSize <= 0.0 ||
            length(cross(camera.up, camera.viewDirection)) <= TOLERANCE
        ) {
            throw SectionViewException(BAD_CAMERA)
        }
        if (!perpendicularToCommonPlane(spec.planes)) throw SectionViewException(NOT_COPLANAR_FAMILY)
    }

    private fun inRange(v: Double) = v.isFinite() && abs(v) <= MAX_ABS

    private fun parse(
        text: String,
        limits: Part21ReadLimits,
    ): Part21RawDocument =
        try {
            Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT, limits)
        } catch (_: Part21LimitExceededException) {
            throw SectionViewException(TOO_LARGE)
        } catch (_: RuntimeException) {
            throw SectionViewException(BAD_FILE)
        }

    // ---- the existing file --------------------------------------------------------------------------------------

    private class Index(
        document: Part21RawDocument,
    ) {
        val byId: Map<Int, Part21EntityInstance> = document.instances.associateBy { it.id }
        private val byName: Map<String, List<Part21SimpleInstance>> =
            document.instances.filterIsInstance<Part21SimpleInstance>().groupBy { it.entityName }

        fun named(name: String): List<Part21SimpleInstance> = byName[name].orEmpty()
    }

    private fun simple(
        index: Index,
        id: Int,
    ): Part21SimpleInstance = index.byId[id] as? Part21SimpleInstance ?: throw SectionViewException(BAD_FILE)

    private fun named(
        index: Index,
        id: Int,
        name: String,
        arguments: Int,
    ): Part21SimpleInstance {
        val instance = simple(index, id)
        if (instance.entityName != name || instance.args.size != arguments) throw SectionViewException(BAD_FILE)
        return instance
    }

    private fun reference(value: Part21Value?): Int =
        (value as? Part21Value.Ref)?.id ?: throw SectionViewException(BAD_FILE)

    private fun references(value: Part21Value?): List<Int> =
        (value as? Part21Value.ListValue)?.items?.map(::reference) ?: throw SectionViewException(BAD_FILE)

    /** The shape representations of the product definitions that are not a child of an assembly usage. */
    private fun rootRepresentations(index: Index): List<Int> {
        val children =
            index
                .named("NEXT_ASSEMBLY_USAGE_OCCURRENCE")
                .mapNotNull { (it.args.getOrNull(4) as? Part21Value.Ref)?.id }
                .toSet()
        val roots = LinkedHashSet<Int>()
        for (binding in index.named("SHAPE_DEFINITION_REPRESENTATION")) {
            val shapeId = (binding.args.getOrNull(0) as? Part21Value.Ref)?.id ?: continue
            val repId = (binding.args.getOrNull(1) as? Part21Value.Ref)?.id ?: continue
            val shape = index.byId[shapeId] as? Part21SimpleInstance ?: continue
            if (shape.entityName != "PRODUCT_DEFINITION_SHAPE") continue
            val definition = (shape.args.getOrNull(2) as? Part21Value.Ref)?.id ?: continue
            val definitionName = (index.byId[definition] as? Part21SimpleInstance)?.entityName
            if (definitionName?.startsWith("PRODUCT_DEFINITION") != true || definition in children) continue
            val rep = index.byId[repId] as? Part21SimpleInstance ?: continue
            if (rep.entityName in SHAPE_REPRESENTATIONS) roots += repId
        }
        if (roots.isEmpty()) throw SectionViewException(NO_GEOMETRY)
        if (roots.size > MAX_ROOT_REPRESENTATIONS) throw SectionViewException(TOO_LARGE)
        return roots.toList()
    }

    private fun requireMillimetre(
        index: Index,
        contextId: Int,
    ) {
        val context = index.byId[contextId] as? Part21ComplexInstance ?: throw SectionViewException(BAD_FILE)
        if (context.parts.none { it.entityName == "GEOMETRIC_REPRESENTATION_CONTEXT" }) {
            throw SectionViewException(BAD_FILE)
        }
        val units =
            context.parts.firstOrNull { it.entityName == "GLOBAL_UNIT_ASSIGNED_CONTEXT" }
                ?: throw SectionViewException(NOT_MILLIMETRE)
        val millimetre =
            references(units.args.getOrNull(0)).any { unitId ->
                val unit = index.byId[unitId] as? Part21ComplexInstance ?: return@any false
                if (unit.parts.none { it.entityName == "LENGTH_UNIT" }) return@any false
                val si = unit.parts.firstOrNull { it.entityName == "SI_UNIT" } ?: return@any false
                si.args == listOf(Part21Value.Enumeration("MILLI"), Part21Value.Enumeration("METRE"))
            }
        if (!millimetre) throw SectionViewException(NOT_MILLIMETRE)
    }

    /** An `AXIS2_PLACEMENT_3D` among the items of [representation] at the origin with the standard axes. */
    private fun identityPlacement(
        index: Index,
        representation: Part21SimpleInstance,
    ): Int =
        references(representation.args.getOrNull(1)).firstOrNull { isIdentity(index, it) }
            ?: throw SectionViewException(NO_IDENTITY_PLACEMENT)

    private fun isIdentity(
        index: Index,
        id: Int,
    ): Boolean {
        val placement = index.byId[id] as? Part21SimpleInstance ?: return false
        if (placement.entityName != "AXIS2_PLACEMENT_3D" || placement.args.size != 4) return false
        return try {
            near(triple(index, placement.args[1], "CARTESIAN_POINT"), 0.0, 0.0, 0.0) &&
                (
                    placement.args[2] == Part21Value.Unset ||
                        near(normalize(triple(index, placement.args[2], "DIRECTION")), 0.0, 0.0, 1.0)
                ) &&
                (
                    placement.args[3] == Part21Value.Unset ||
                        near(normalize(triple(index, placement.args[3], "DIRECTION")), 1.0, 0.0, 0.0)
                )
        } catch (_: SectionViewException) {
            false
        }
    }

    private fun near(
        v: DoubleArray,
        x: Double,
        y: Double,
        z: Double,
    ) = abs(v[0] - x) <= TOLERANCE && abs(v[1] - y) <= TOLERANCE && abs(v[2] - z) <= TOLERANCE

    private fun triple(
        index: Index,
        value: Part21Value,
        entityName: String,
    ): DoubleArray {
        val instance = named(index, reference(value), entityName, 2)
        val items = (instance.args[1] as? Part21Value.ListValue)?.items
        if (items == null || items.size != 3) throw SectionViewException(BAD_FILE)
        return DoubleArray(3) { i ->
            val number = (items[i] as? Part21Value.Num)?.lexeme?.toDoubleOrNull()
            if (number == null || !number.isFinite()) throw SectionViewException(BAD_FILE)
            number
        }
    }

    private fun globalDraughtingModel(
        index: Index,
        context: Int,
    ): Int? =
        index
            .named("DRAUGHTING_MODEL")
            .firstOrNull {
                it.args.size == 3 &&
                    it.args[0] == Part21Value.Str("") &&
                    it.args[2] == Part21Value.Ref(context)
            }?.id

    // ---- reading ------------------------------------------------------------------------------------------------

    private fun readView(
        index: Index,
        view: Part21SimpleInstance,
    ): SavedView {
        if (view.args.size != 4) throw SectionViewException(BAD_FILE)
        val camera = simple(index, reference(view.args[2]))
        val clipping = camera.entityName == "CAMERA_MODEL_D3_MULTI_CLIPPING"
        if (!clipping && camera.entityName != "CAMERA_MODEL_D3") throw SectionViewException(BAD_FILE)
        if (camera.args.size != if (clipping) 4 else 3) throw SectionViewException(BAD_FILE)
        if (simple(index, reference(view.args[3])).entityName != "DRAUGHTING_MODEL") {
            throw SectionViewException(BAD_FILE)
        }
        val name =
            (view.args[0] as? Part21Value.Str)?.text?.takeIf { it.isNotEmpty() }
                ?: (camera.args[0] as? Part21Value.Str)?.text.orEmpty()
        val planes = mutableListOf<ClipPlane>()
        var intersection = true
        if (clipping) {
            val items = references(camera.args[3])
            if (items.isEmpty() || items.size > MAX_CLIPPING_ITEMS) throw SectionViewException(BAD_FILE)
            for (id in items) {
                val item = simple(index, id)
                when (item.entityName) {
                    "PLANE" -> planes += readPlane(index, item)
                    // nested combinations are recognised but not read; no recursion, so no cycle can matter
                    "CAMERA_MODEL_D3_MULTI_CLIPPING_INTERSECTION",
                    "CAMERA_MODEL_D3_MULTI_CLIPPING_UNION",
                    -> intersection = false
                    else -> throw SectionViewException(BAD_FILE)
                }
            }
        }
        return SavedView(name, planes, intersection)
    }

    private fun readPlane(
        index: Index,
        plane: Part21SimpleInstance,
    ): ClipPlane {
        if (plane.args.size != 2) throw SectionViewException(BAD_FILE)
        val placement = named(index, reference(plane.args[1]), "AXIS2_PLACEMENT_3D", 4)
        val origin = triple(index, placement.args[1], "CARTESIAN_POINT")
        val axis =
            if (placement.args[2] == Part21Value.Unset) {
                doubleArrayOf(0.0, 0.0, 1.0)
            } else {
                triple(index, placement.args[2], "DIRECTION")
            }
        if (length(axis) <= TOLERANCE) throw SectionViewException(BAD_FILE)
        return ClipPlane(origin, normalize(axis))
    }

    // ---- writing ------------------------------------------------------------------------------------------------

    /** The new instances, numbered after [maxId] (ids in a file are not monotonic, so it is the maximum of all). */
    private class Statements(
        maxId: Int,
    ) {
        private var last = maxId
        private val instances = mutableListOf<Part21SimpleInstance>()

        fun add(
            name: String,
            vararg args: Part21Value,
        ): Int {
            if (last == Int.MAX_VALUE) throw SectionViewException(TOO_LARGE)
            last += 1
            instances += Part21SimpleInstance(last, name, args.toList())
            return last
        }

        fun point(p: DoubleArray): Int = add("CARTESIAN_POINT", str(""), triple(p))

        private fun direction(d: DoubleArray): Int = add("DIRECTION", str(""), triple(d))

        fun placement(
            origin: DoubleArray,
            axis: DoubleArray,
            reference: DoubleArray,
        ): Int {
            val p = point(origin)
            val a = direction(axis)
            val r = direction(reference)
            return add("AXIS2_PLACEMENT_3D", str(""), ref(p), ref(a), ref(r))
        }

        private fun triple(v: DoubleArray) = Part21Value.ListValue(v.map(::num))

        /** The statements as text, through the one Part 21 renderer; only its DATA lines are used. */
        fun render(): String {
            val text = Part21Document(Part21Header("view", "view", listOf("view")), instances).render()
            return text.substring(text.indexOf(DATA_LINE) + DATA_LINE.length, text.lastIndexOf("ENDSEC;\n"))
        }

        private companion object {
            const val DATA_LINE = "\nDATA;\n"
        }
    }

    private fun splice(
        text: String,
        statements: String,
    ): String {
        val end = text.lastIndexOf("END-ISO-10303-21;")
        if (end < 0) throw SectionViewException(BAD_FILE)
        val section = text.lastIndexOf("ENDSEC;", end)
        if (section < 0 || text.substring(section + "ENDSEC;".length, end).isNotBlank()) {
            throw SectionViewException(BAD_FILE)
        }
        val head = text.substring(0, section)
        val separator = if (head.endsWith("\n")) "" else "\n"
        return head + separator + statements + text.substring(section)
    }

    private fun ref(id: Int) = Part21Value.Ref(id)

    private fun str(text: String) = Part21Value.Str(text)

    private fun list(vararg items: Part21Value) = Part21Value.ListValue(items.toList())

    private fun bool(value: Boolean) = Part21Value.Enumeration(if (value) "T" else "F")

    /** `Double.toString` always has a dot and an upper case exponent, and reads back to the same value. */
    private fun num(value: Double) = Part21Value.Num((if (value == 0.0) 0.0 else value).toString())

    // ---- vectors ------------------------------------------------------------------------------------------------

    private fun dot(
        a: DoubleArray,
        b: DoubleArray,
    ) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun length(a: DoubleArray) = sqrt(dot(a, a))

    private fun normalize(a: DoubleArray): DoubleArray {
        val l = length(a)
        if (l == 0.0 || !l.isFinite()) throw SectionViewException(BAD_FILE)
        return DoubleArray(3) { a[it] / l }
    }

    private fun cross(
        a: DoubleArray,
        b: DoubleArray,
    ) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    /** The plane's x axis: the normal crossed with the coordinate axis it is furthest from. */
    private fun referenceDirection(normal: DoubleArray): DoubleArray {
        val smallest = (0 until 3).minBy { abs(normal[it]) }
        val axis = DoubleArray(3) { if (it == smallest) 1.0 else 0.0 }
        return normalize(cross(normal, axis))
    }
}
