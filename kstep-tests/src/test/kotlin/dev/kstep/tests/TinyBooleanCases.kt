package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape

/** Outcome of one tiny-tool boolean case (ADR-0125). */
internal enum class TinyBooleanOutcome {
    CORRECT,
    WRONG_ACCEPTED,
    REJECTED,
    GEOMETRY_ERROR,
    EMPTY,
    CRASH,
    HANG,
    UNEXPECTED,
}

/** Where the tool cube sits relative to the body cube. */
internal enum class TinyPosition { INSIDE, CORNER, FACE, EDGE, THROUGH }

/** Which native entry point a case uses. */
internal enum class TinyPath { PLAIN, HISTORY, NAMED }

/** Shape of the tool: cube or cylinder. */
internal enum class TinyToolKind { CUBE, CYLINDER, HOLE }

/**
 * One boolean case: a cube body of edge [body] (at the origin) and a tool of size [tool] (cube edge, or cylinder
 * diameter) at [position]. The expectations are analytic (volume, bounding box); the face count is measured on the
 * same construction at a well-conditioned size (see TinyBooleanProbeMain).
 */
internal class TinyBooleanCase(
    val id: String,
    val op: BooleanOperation,
    val position: TinyPosition,
    val body: Double,
    val tool: Double,
    val kind: TinyToolKind = TinyToolKind.CUBE,
    val path: TinyPath = TinyPath.PLAIN,
) {
    /** The reference size (same construction, scaled so the tool is 0.1 of the body). */
    fun reference(): TinyBooleanCase = TinyBooleanCase("$id.ref", op, position, body, body * 0.1, kind, path)

    private val bodyVolume get() = body * body * body

    /** Analytic overlap volume of body and tool. */
    val overlap: Double
        get() {
            val t = tool
            if (kind != TinyToolKind.CUBE) {
                val r = t / 2.0
                return Math.PI * r * r * body
            }
            return when (position) {
                TinyPosition.INSIDE -> t * t * t
                TinyPosition.CORNER -> (t / 2) * (t / 2) * (t / 2)
                TinyPosition.FACE -> t * t * (t / 2)
                TinyPosition.EDGE -> t * (t / 2) * (t / 2)
                TinyPosition.THROUGH -> t * t * body
            }
        }

    private val toolVolume get() =
        when (kind) {
            TinyToolKind.CUBE ->
                if (position == TinyPosition.THROUGH) tool * tool * (body + 2 * tool) else tool * tool * tool
            TinyToolKind.CYLINDER -> Math.PI * (tool / 2) * (tool / 2) * (body + 2 * tool)
            TinyToolKind.HOLE -> Math.PI * (tool / 2) * (tool / 2) * body
        }

    /** The inside cut leaves an internal void: rejection is the correct outcome. */
    val expectRejection: Boolean
        get() = op == BooleanOperation.CUT && position == TinyPosition.INSIDE && kind == TinyToolKind.CUBE

    val expectedVolume: Double
        get() =
            when (op) {
                BooleanOperation.CUT -> bodyVolume - overlap
                BooleanOperation.UNION -> bodyVolume + toolVolume - overlap
                BooleanOperation.COMMON -> overlap
            }

    /** The tool box (lo..hi per axis). */
    private fun toolBox(): BoundingBox {
        val l = body
        val t = tool
        return when {
            kind != TinyToolKind.CUBE ->
                BoundingBox(
                    l / 2 - t / 2,
                    l / 2 - t / 2,
                    if (kind == TinyToolKind.CYLINDER) -t else 0.0,
                    l / 2 + t / 2,
                    l / 2 + t / 2,
                    if (kind == TinyToolKind.CYLINDER) l + t else l,
                )
            position == TinyPosition.INSIDE -> BoundingBox(l / 2, l / 2, l / 2, l / 2 + t, l / 2 + t, l / 2 + t)
            position == TinyPosition.CORNER ->
                BoundingBox(
                    l - t / 2,
                    l - t / 2,
                    l - t / 2,
                    l + t / 2,
                    l + t / 2,
                    l + t / 2,
                )
            position == TinyPosition.FACE ->
                BoundingBox(
                    l / 2 - t / 2,
                    l / 2 - t / 2,
                    l - t / 2,
                    l / 2 + t / 2,
                    l / 2 + t / 2,
                    l + t / 2,
                )
            position == TinyPosition.EDGE ->
                BoundingBox(
                    l / 2 - t / 2,
                    l - t / 2,
                    l - t / 2,
                    l / 2 + t / 2,
                    l + t / 2,
                    l + t / 2,
                )
            else -> BoundingBox(l / 2 - t / 2, l / 2 - t / 2, -t, l / 2 + t / 2, l / 2 + t / 2, l + t)
        }
    }

    val expectedBox: BoundingBox
        get() {
            val b = BoundingBox(0.0, 0.0, 0.0, body, body, body)
            val t = toolBox()
            return when (op) {
                BooleanOperation.CUT -> b
                BooleanOperation.UNION -> b.union(t)
                BooleanOperation.COMMON ->
                    BoundingBox(
                        maxOf(b.minX, t.minX),
                        maxOf(b.minY, t.minY),
                        maxOf(b.minZ, t.minZ),
                        minOf(b.maxX, t.maxX),
                        minOf(b.maxY, t.maxY),
                        minOf(b.maxZ, t.maxZ),
                    )
            }
        }

    /** Builds body and tool; the caller closes both. */
    fun build(): Pair<OcctShape, OcctShape> {
        val l = body
        val t = tool
        val bodyShape = OcctKernel.makeBox(l, l, l)
        if (kind == TinyToolKind.CYLINDER) {
            return bodyShape to OcctKernel.makeCylinder(t / 2, l + 2 * t, l / 2, l / 2, -t, 0.0, 0.0, 1.0)
        }
        if (kind == TinyToolKind.HOLE) {
            return bodyShape to OcctKernel.makeCylinder(t / 2, l, l / 2, l / 2, l, 0.0, 0.0, -1.0)
        }
        val box =
            if (position == TinyPosition.THROUGH) {
                OcctKernel.makeBox(t, t, l + 2 * t)
            } else {
                OcctKernel.makeBox(t, t, t)
            }
        val moved =
            when (position) {
                TinyPosition.INSIDE -> OcctKernel.translate(box, l / 2, l / 2, l / 2)
                TinyPosition.CORNER -> OcctKernel.translate(box, l - t / 2, l - t / 2, l - t / 2)
                TinyPosition.FACE -> OcctKernel.translate(box, l / 2 - t / 2, l / 2 - t / 2, l - t / 2)
                TinyPosition.EDGE -> OcctKernel.translate(box, l / 2 - t / 2, l - t / 2, l - t / 2)
                TinyPosition.THROUGH -> OcctKernel.translate(box, l / 2 - t / 2, l / 2 - t / 2, -t)
            }
        box.close()
        return bodyShape to moved
    }

    /** Runs the boolean over the selected native entry point. */
    fun run(
        a: OcctShape,
        b: OcctShape,
    ): OcctShape =
        when (path) {
            TinyPath.PLAIN -> OcctKernel.boolean(op, a, b)
            TinyPath.HISTORY -> OcctKernel.booleanWithHistory(op, a, b).shape
            TinyPath.NAMED -> OcctKernel.booleanNamed(op, a, b, listOf(BooleanSection)).shape
        }
}

/** Tool-size ladder (the ADR-0121 ladder plus finer steps around the threshold). */
internal val TINY_BOOLEAN_LADDER: List<Pair<String, Double>> =
    listOf(
        "1e-3" to 1e-3,
        "1e-4" to 1e-4,
        "5e-5" to 5e-5,
        "3e-5" to 3e-5,
        "2e-5" to 2e-5,
        "1.5e-5" to 1.5e-5,
        "1e-5" to 1e-5,
        "5e-6" to 5e-6,
        "1e-6" to 1e-6,
        "2e-7" to 2e-7,
    )

private val OPS =
    listOf(
        "cut" to BooleanOperation.CUT,
        "fuse" to BooleanOperation.UNION,
        "common" to BooleanOperation.COMMON,
    )

internal fun tinyBooleanCases(): List<TinyBooleanCase> {
    val cases = mutableListOf<TinyBooleanCase>()
    // Matrix: op x position x ladder, unit body.
    for ((opName, op) in OPS) {
        for (pos in TinyPosition.entries) {
            for ((n, s) in TINY_BOOLEAN_LADDER) {
                cases += TinyBooleanCase("boolean.$opName.${pos.name.lowercase()}.$n", op, pos, 1.0, s)
            }
        }
    }
    // Scale: cut inside / corner, tool relative to the body (1000, 0.01) and an absolute tool in a 1000 body.
    val scaleLadder = TINY_BOOLEAN_LADDER.filter { it.first in setOf("1e-3", "1e-4", "1e-5", "1e-6", "2e-7") }
    for (pos in listOf(TinyPosition.INSIDE, TinyPosition.CORNER)) {
        for ((n, s) in scaleLadder) {
            val p = pos.name.lowercase()
            cases += TinyBooleanCase("boolean.cut.$p.body1000rel.$n", BooleanOperation.CUT, pos, 1000.0, s * 1000.0)
            cases += TinyBooleanCase("boolean.cut.$p.body1000abs.$n", BooleanOperation.CUT, pos, 1000.0, s)
            cases += TinyBooleanCase("boolean.cut.$p.body0.01rel.$n", BooleanOperation.CUT, pos, 0.01, s * 0.01)
        }
    }
    // Curved tools: cylinder through, and the hole() construction.
    for ((opName, op) in OPS) {
        for ((n, s) in scaleLadder) {
            cases +=
                TinyBooleanCase(
                    "boolean.$opName.cylthrough.$n",
                    op,
                    TinyPosition.THROUGH,
                    1.0,
                    s,
                    TinyToolKind.CYLINDER,
                )
        }
    }
    for ((n, s) in scaleLadder) {
        cases +=
            TinyBooleanCase(
                "boolean.cut.hole.$n",
                BooleanOperation.CUT,
                TinyPosition.THROUGH,
                1.0,
                s,
                TinyToolKind.HOLE,
            )
    }
    for ((n, s) in scaleLadder) {
        cases +=
            TinyBooleanCase(
                "boolean.cut.hole.body1000abs.$n",
                BooleanOperation.CUT,
                TinyPosition.THROUGH,
                1000.0,
                s,
                TinyToolKind.HOLE,
            )
    }
    // Entry points: history and named paths share the implementation; prove it.
    for (pos in listOf(TinyPosition.INSIDE, TinyPosition.CORNER)) {
        for ((n, s) in TINY_BOOLEAN_LADDER.filter { it.first in setOf("1e-5", "1e-6") }) {
            val p = pos.name.lowercase()
            cases +=
                TinyBooleanCase("boolean.cut.$p.history.$n", BooleanOperation.CUT, pos, 1.0, s, path = TinyPath.HISTORY)
            cases +=
                TinyBooleanCase("boolean.cut.$p.named.$n", BooleanOperation.CUT, pos, 1.0, s, path = TinyPath.NAMED)
        }
    }
    return cases
}
