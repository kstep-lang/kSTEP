package dev.kstep.geometry.feature.io

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BsplineKnots
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.PocketBoundary
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.RevolveAxisSpec
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_VALUE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_KIND
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.SelectionTolerance
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Enum <-> stable string tables. Explicit, never `name`/`valueOf`: a renamed constant must not change old files. */
internal class EnumTable<E : Enum<E>>(
    private val what: String,
    entries: List<Pair<String, E>>,
    all: Array<E>,
) {
    private val byName = entries.toMap()
    private val byValue = entries.associate { (k, v) -> v to k }

    init {
        require(byValue.size == all.size) { "$what table must cover every constant" }
    }

    fun encode(value: E): String = byValue.getValue(value)

    fun decode(
        name: String,
        reader: HistoryValueReader,
        key: String,
    ): E = byName[name] ?: reader.fail(INVALID_VALUE, "unknown $what ${quoteInput(name)}", key)
}

internal object Enums {
    val operation =
        EnumTable(
            "boolean operation",
            listOf(
                "UNION" to BooleanOperation.UNION,
                "CUT" to BooleanOperation.CUT,
                "COMMON" to BooleanOperation.COMMON,
            ),
            BooleanOperation.entries.toTypedArray(),
        )
    val shell =
        EnumTable(
            "shell direction",
            listOf("INWARD" to ShellDirection.INWARD, "OUTWARD" to ShellDirection.OUTWARD),
            ShellDirection.entries.toTypedArray(),
        )
    val boundary =
        EnumTable(
            "pocket boundary",
            listOf("INSIDE" to PocketBoundary.INSIDE, "OPEN" to PocketBoundary.OPEN),
            PocketBoundary.entries.toTypedArray(),
        )
    val edgeKind =
        EnumTable(
            "edge kind",
            listOf("LINE" to EdgeKind.LINE, "CIRCLE" to EdgeKind.CIRCLE, "OTHER" to EdgeKind.OTHER),
            EdgeKind.entries.toTypedArray(),
        )
    val faceKind =
        EnumTable(
            "face kind",
            listOf("PLANE" to FaceKind.PLANE, "CYLINDER" to FaceKind.CYLINDER, "OTHER" to FaceKind.OTHER),
            FaceKind.entries.toTypedArray(),
        )
    val role =
        EnumTable(
            "generated role",
            listOf(
                "SIDE" to GeneratedRole.SIDE,
                "START" to GeneratedRole.START,
                "END" to GeneratedRole.END,
                "SECTION" to GeneratedRole.SECTION,
                "BOUNDARY" to GeneratedRole.BOUNDARY,
                "RIM_ENTRY" to GeneratedRole.RIM_ENTRY,
                "RIM_EXIT" to GeneratedRole.RIM_EXIT,
                "CAVITY" to GeneratedRole.CAVITY,
                "FLOOR" to GeneratedRole.FLOOR,
                "OFFSET" to GeneratedRole.OFFSET,
            ),
            GeneratedRole.entries.toTypedArray(),
        )
    val axis =
        EnumTable(
            "revolve axis",
            listOf("X" to RevolveAxis.X, "Y" to RevolveAxis.Y),
            RevolveAxis.entries.toTypedArray(),
        )
}

/** Builds JSON values; every number goes through [num], which refuses non-finite doubles. */
internal object ValueEncoder {
    fun num(value: Double): JsonPrimitive {
        if (!value.isFinite()) {
            throw FeatureHistoryFormatException(NON_FINITE_NUMBER, "", "cannot store a non-finite number")
        }
        return JsonPrimitive(value)
    }

    fun obj(
        kind: String,
        build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject =
        buildJsonObject {
            put("kind", kind)
            build()
        }

    fun optInt(value: Int?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

    fun optDouble(value: Double?): JsonElement = if (value == null) JsonNull else num(value)

    fun point2(p: ProfilePoint): JsonObject =
        buildJsonObject {
            put("x", num(p.x))
            put("y", num(p.y))
        }

    fun point3(p: Point3): JsonObject =
        buildJsonObject {
            put("x", num(p.x))
            put("y", num(p.y))
            put("z", num(p.z))
        }

    fun direction(d: Direction3): JsonObject = point3(Point3(d.x, d.y, d.z))

    fun point3Rows(rows: List<List<Point3>>): JsonArray =
        JsonArray(rows.map { row -> JsonArray(row.map { point3(it) }) })

    fun doubleRows(rows: List<List<Double>>): JsonArray = JsonArray(rows.map { row -> JsonArray(row.map { num(it) }) })

    fun knots(k: BsplineKnots?): JsonElement =
        if (k == null) {
            JsonNull
        } else {
            buildJsonObject {
                put("values", JsonArray(k.values.map { num(it) }))
                put("multiplicities", JsonArray(k.multiplicities.map { JsonPrimitive(it) }))
            }
        }

    fun points(list: List<ProfilePoint>): JsonArray = JsonArray(list.map { point2(it) })

    fun tolerance(t: SelectionTolerance): JsonObject =
        obj("tolerance") {
            put("linear", num(t.linear))
            put("angularRadians", num(t.angularRadians))
        }

    fun segment(s: ProfileSegment): JsonObject =
        when (s) {
            is ProfileSegment.Line ->
                obj("line") {
                    put("start", point2(s.start))
                    put("end", point2(s.end))
                }
            is ProfileSegment.Arc ->
                obj("arc") {
                    put("start", point2(s.start))
                    put("mid", point2(s.mid))
                    put("end", point2(s.end))
                }
            is ProfileSegment.Circle ->
                obj("circle") {
                    put("center", point2(s.center))
                    put("radius", num(s.radius))
                }
        }

    fun loop(l: ProfileLoop): JsonObject = obj("loop") { put("segments", JsonArray(l.segments.map { segment(it) })) }

    fun region(r: ProfileRegion): JsonObject =
        obj("region") {
            put("outer", loop(r.outer))
            put("holes", JsonArray(r.holes.map { loop(it) }))
        }

    fun regions(list: List<ProfileRegion>): JsonArray = JsonArray(list.map { region(it) })

    fun loftSection(s: LoftSection): JsonObject =
        obj("loft-section") {
            put("loop", loop(s.loop))
            put("z", num(s.z))
        }

    fun axis(a: RevolveAxisSpec): JsonObject =
        when (a) {
            is RevolveAxis -> obj("revolve-axis") { put("axis", Enums.axis.encode(a)) }
            is RevolveAxisLine ->
                obj("revolve-axis-line") {
                    put("originX", num(a.originX))
                    put("originY", num(a.originY))
                    put("dirX", num(a.dirX))
                    put("dirY", num(a.dirY))
                }
        }

    fun sweepPath(p: SweepPath): JsonObject =
        obj("sweep-path") {
            put("start", point3(p.start))
            put(
                "segments",
                JsonArray(
                    p.segments.map { seg ->
                        when (seg) {
                            is PathSegment.Line -> obj("line") { put("end", point3(seg.end)) }
                            is PathSegment.Arc ->
                                obj("arc") {
                                    put("mid", point3(seg.mid))
                                    put("end", point3(seg.end))
                                }
                        }
                    },
                ),
            )
        }

    fun pocketProfile(p: PocketProfile): JsonObject =
        when (p) {
            is PocketProfile.Rectangle ->
                obj("pocket-rectangle") {
                    put("width", num(p.width))
                    put("length", num(p.length))
                    put("u", num(p.u))
                    put("v", num(p.v))
                    put("rotationDegrees", num(p.rotationDegrees))
                }
            is PocketProfile.Circle ->
                obj("pocket-circle") {
                    put("diameter", num(p.diameter))
                    put("u", num(p.u))
                    put("v", num(p.v))
                }
            is PocketProfile.Polygon -> obj("pocket-polygon") { put("points", points(p.points)) }
        }

    fun pocketDepth(d: PocketDepth): JsonObject =
        when (d) {
            is PocketDepth.Blind -> obj("blind") { put("depth", num(d.depth)) }
            PocketDepth.Through -> obj("through") {}
        }

    fun neutralPlane(n: NeutralPlane): JsonObject =
        obj("neutral-plane") {
            put("origin", point3(n.origin))
            put("pullDirection", direction(n.pullDirection))
        }
}

/** Reads the values [ValueEncoder] writes, strictly. */
internal object ValueDecoder {
    fun kind(
        o: JsonObject,
        r: HistoryValueReader,
    ): String = r.string(o, "kind")

    fun point2(
        o: JsonObject,
        r: HistoryValueReader,
    ): ProfilePoint {
        r.requireOnlyKeys(o, "x", "y")
        return ProfilePoint(r.double(o, "x"), r.double(o, "y"))
    }

    fun point3(
        o: JsonObject,
        r: HistoryValueReader,
    ): Point3 {
        r.requireOnlyKeys(o, "x", "y", "z")
        return Point3(r.double(o, "x"), r.double(o, "y"), r.double(o, "z"))
    }

    fun direction(
        o: JsonObject,
        r: HistoryValueReader,
    ): Direction3 {
        val p = point3(o, r)
        return r.guard { Direction3(p.x, p.y, p.z) }
    }

    fun point2(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): ProfilePoint = point2(r.obj(parent, key), r.at(key))

    fun point3(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): Point3 = point3(r.obj(parent, key), r.at(key))

    fun direction(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): Direction3 = direction(r.obj(parent, key), r.at(key))

    fun points(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): List<ProfilePoint> {
        val child = r.at(key)
        return r.array(parent, key).mapIndexed { i, e ->
            val o =
                e as? JsonObject
                    ?: child.fail(FeatureHistoryFormatErrorKind.WRONG_TYPE, "must be an object", i.toString())
            point2(o, child.at(i))
        }
    }

    fun tolerance(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): SelectionTolerance {
        val o = r.obj(parent, key)
        val c = r.at(key)
        expectKind(o, c, "tolerance")
        c.requireOnlyKeys(o, "linear", "angularRadians")
        val linear = c.double(o, "linear")
        val angular = c.double(o, "angularRadians")
        return c.guard { SelectionTolerance(linear, angular) }
    }

    /** Checks that [o] is an object of kind [expected]. */
    fun expectKind(
        o: JsonObject,
        r: HistoryValueReader,
        expected: String,
    ) {
        val kind = kind(o, r)
        if (kind != expected) r.fail(UNKNOWN_KIND, "expected kind '$expected', got ${quoteInput(kind)}", "kind")
    }

    fun segment(
        o: JsonObject,
        r: HistoryValueReader,
    ): ProfileSegment =
        when (val k = kind(o, r)) {
            "line" -> {
                r.requireOnlyKeys(o, "start", "end")
                ProfileSegment.Line(point2(o, "start", r), point2(o, "end", r))
            }
            "arc" -> {
                r.requireOnlyKeys(o, "start", "mid", "end")
                ProfileSegment.Arc(point2(o, "start", r), point2(o, "mid", r), point2(o, "end", r))
            }
            "circle" -> {
                r.requireOnlyKeys(o, "center", "radius")
                ProfileSegment.Circle(point2(o, "center", r), r.double(o, "radius"))
            }
            else -> r.fail(UNKNOWN_KIND, "unknown profile segment kind ${quoteInput(k)}", "kind")
        }

    fun loop(
        o: JsonObject,
        r: HistoryValueReader,
    ): ProfileLoop {
        expectKind(o, r, "loop")
        r.requireOnlyKeys(o, "segments")
        return ProfileLoop(r.objects(o, "segments", ::segment))
    }

    fun loop(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): ProfileLoop = loop(r.obj(parent, key), r.at(key))

    fun region(
        o: JsonObject,
        r: HistoryValueReader,
    ): ProfileRegion {
        expectKind(o, r, "region")
        r.requireOnlyKeys(o, "outer", "holes")
        return ProfileRegion(loop(o, "outer", r), r.objects(o, "holes", ::loop))
    }

    fun region(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): ProfileRegion = region(r.obj(parent, key), r.at(key))

    fun regions(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): List<ProfileRegion> = r.objects(parent, key, ::region)

    fun loftSection(
        o: JsonObject,
        r: HistoryValueReader,
    ): LoftSection {
        expectKind(o, r, "loft-section")
        r.requireOnlyKeys(o, "loop", "z")
        return LoftSection(loop(o, "loop", r), r.double(o, "z"))
    }

    fun revolveAxis(
        o: JsonObject,
        r: HistoryValueReader,
    ): RevolveAxisSpec =
        when (val k = kind(o, r)) {
            "revolve-axis" -> {
                r.requireOnlyKeys(o, "axis")
                Enums.axis.decode(r.string(o, "axis"), r, "axis")
            }
            "revolve-axis-line" -> {
                r.requireOnlyKeys(o, "originX", "originY", "dirX", "dirY")
                RevolveAxisLine(
                    r.double(o, "originX"),
                    r.double(o, "originY"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                )
            }
            else -> r.fail(UNKNOWN_KIND, "unknown revolve axis kind ${quoteInput(k)}", "kind")
        }

    fun revolveAxis(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): RevolveAxisSpec = revolveAxis(r.obj(parent, key), r.at(key))

    fun sweepPath(
        o: JsonObject,
        r: HistoryValueReader,
    ): SweepPath {
        expectKind(o, r, "sweep-path")
        r.requireOnlyKeys(o, "start", "segments")
        val segments =
            r.objects(o, "segments") { s, sr ->
                when (val k = kind(s, sr)) {
                    "line" -> {
                        sr.requireOnlyKeys(s, "end")
                        PathSegment.Line(point3(s, "end", sr))
                    }
                    "arc" -> {
                        sr.requireOnlyKeys(s, "mid", "end")
                        PathSegment.Arc(point3(s, "mid", sr), point3(s, "end", sr))
                    }
                    else -> sr.fail(UNKNOWN_KIND, "unknown path segment kind ${quoteInput(k)}", "kind")
                }
            }
        return SweepPath(point3(o, "start", r), segments)
    }

    fun sweepPath(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): SweepPath = sweepPath(r.obj(parent, key), r.at(key))

    fun pocketProfile(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): PocketProfile {
        val o = r.obj(parent, key)
        val c = r.at(key)
        return when (val k = kind(o, c)) {
            "pocket-rectangle" -> {
                c.requireOnlyKeys(o, "width", "length", "u", "v", "rotationDegrees")
                PocketProfile.Rectangle(
                    c.double(o, "width"),
                    c.double(o, "length"),
                    c.double(o, "u"),
                    c.double(o, "v"),
                    c.double(o, "rotationDegrees"),
                )
            }
            "pocket-circle" -> {
                c.requireOnlyKeys(o, "diameter", "u", "v")
                PocketProfile.Circle(c.double(o, "diameter"), c.double(o, "u"), c.double(o, "v"))
            }
            "pocket-polygon" -> {
                c.requireOnlyKeys(o, "points")
                PocketProfile.Polygon(points(o, "points", c))
            }
            else -> c.fail(UNKNOWN_KIND, "unknown pocket profile kind ${quoteInput(k)}", "kind")
        }
    }

    fun pocketDepth(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): PocketDepth {
        val o = r.obj(parent, key)
        val c = r.at(key)
        return when (val k = kind(o, c)) {
            "blind" -> {
                c.requireOnlyKeys(o, "depth")
                PocketDepth.Blind(c.double(o, "depth"))
            }
            "through" -> {
                c.requireOnlyKeys(o)
                PocketDepth.Through
            }
            else -> c.fail(UNKNOWN_KIND, "unknown pocket depth kind ${quoteInput(k)}", "kind")
        }
    }

    fun neutralPlane(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): NeutralPlane {
        val o = r.obj(parent, key)
        val c = r.at(key)
        expectKind(o, c, "neutral-plane")
        c.requireOnlyKeys(o, "origin", "pullDirection")
        return NeutralPlane(point3(o, "origin", c), direction(o, "pullDirection", c))
    }
}

/** The write-side counterpart of [HistoryValueReader] for external codecs: strict numbers and shared geometry types. */
object HistoryValueWriter {
    /** A JSON number for [value]; a non-finite value throws [FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER]. */
    fun number(value: Double): JsonPrimitive = ValueEncoder.num(value)

    /** A [RevolveAxisSpec] as an object that [HistoryValueReader.revolveAxis] reads back. */
    fun revolveAxis(axis: RevolveAxisSpec): JsonObject = ValueEncoder.axis(axis)

    /** A [SweepPath] as an object that [HistoryValueReader.sweepPath] reads back. */
    fun sweepPath(path: SweepPath): JsonObject = ValueEncoder.sweepPath(path)
}
