package dev.kstep.tests

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctEmptyResultException
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import java.nio.file.Files
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * Child-JVM entry point of the tiny-tool boolean probe (ADR-0125). For every case id it prints exactly one
 * `RESULT <id> <outcome> ...` line. An accepted result is judged independently of the guard: volume (analytic),
 * face count (measured on the same construction at a well-conditioned size, so it is scale invariant) and
 * bounding box (analytic). A native crash kills this JVM before the line is printed; the parent classifies that
 * as CRASH.
 */
object TinyBooleanProbeMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val byId = tinyBooleanCases().associateBy { it.id }
        for (id in args) {
            val case = byId[id]
            println(if (case == null) "RESULT $id REJECTED UnknownCase: no such case" else runCase(case))
            System.out.flush()
        }
        exitProcess(0)
    }

    private fun referenceFaces(case: TinyBooleanCase): Int? {
        if (case.expectRejection) return null
        val ref = case.reference()
        val (a, b) = ref.build()
        return try {
            ref.run(a, b).use { it.faces.size }
        } finally {
            a.close()
            b.close()
        }
    }

    private fun runCase(case: TinyBooleanCase): String {
        val id = case.id
        var a: OcctShape? = null
        var b: OcctShape? = null
        return try {
            val (sa, sb) = case.build()
            a = sa
            b = sb
            val refFaces = referenceFaces(case)
            val result = case.run(sa, sb)
            result.use { judge(case, it, refFaces) }
        } catch (e: IllegalArgumentException) {
            "RESULT $id REJECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctEmptyResultException) {
            "RESULT $id EMPTY ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctGeometryException) {
            val outcome = if (case.expectRejection) "CORRECT" else "GEOMETRY_ERROR"
            "RESULT $id $outcome ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctUnavailableException) {
            "RESULT $id REJECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: RuntimeException) {
            "RESULT $id UNEXPECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } finally {
            a?.close()
            b?.close()
        }
    }

    private fun judge(
        case: TinyBooleanCase,
        shape: OcctShape,
        refFaces: Int?,
    ): String {
        val id = case.id
        val bad = mutableListOf<String>()
        val volume = shape.volume
        val dv = volume - case.expectedVolume
        val volTol = 1e-9 * case.body * case.body * case.body
        if (case.expectRejection) bad += "acceptedVoid"
        if (abs(dv) > volTol) bad += "volume"
        val faces = shape.faces.size
        if (refFaces != null && faces != refFaces) bad += "faces($faces!=$refFaces)"
        val box = shape.boundingBox
        val boxTol = 3e-7 + 1e-9 * case.body
        if (box == null || !near(box, case.expectedBox, boxTol)) bad += "box"
        val tris = shape.triangulate().coordinates.size / 9
        val file = Files.createTempFile("kstep-tiny-bool", ".step")
        try {
            shape.writeStepFile(file)
        } finally {
            Files.deleteIfExists(file)
        }
        if (tris == 0) bad += "noTriangles"
        val outcome = if (bad.isEmpty()) "CORRECT" else "WRONG_ACCEPTED"
        return "RESULT $id $outcome vol=$volume dV=$dv faces=$faces checks=${bad.joinToString(",").ifEmpty { "ok" }}"
    }

    private fun near(
        a: BoundingBox,
        b: BoundingBox,
        tol: Double,
    ): Boolean =
        abs(a.minX - b.minX) <= tol &&
            abs(a.minY - b.minY) <= tol &&
            abs(a.minZ - b.minZ) <= tol &&
            abs(a.maxX - b.maxX) <= tol &&
            abs(a.maxY - b.maxY) <= tol &&
            abs(a.maxZ - b.maxZ) <= tol

    private fun oneLine(message: String?): String = (message ?: "").replace('\n', ' ').take(160)
}
