package dev.kstep.tests

import dev.kstep.geometry.OcctEmptyResultException
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import java.nio.file.Files
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * Child-JVM entry point of the planar-draft validity matrix (ADR-0122). Runs the given case ids one after the other and
 * prints exactly one `RESULT <id> <outcome> ...` line per case. A native crash kills this JVM before the line is printed;
 * the parent ([OcctDraftValidityMatrixTest]) classifies that as CRASH.
 */
object DraftValidityProbeMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val byId = draftValidityCases().associateBy { it.id }
        for (id in args) {
            val case = byId[id]
            println(if (case == null) "RESULT $id UNEXPECTED UnknownCase" else runCase(case))
            System.out.flush()
        }
        exitProcess(0)
    }

    private fun runCase(case: DraftValidityCase): String {
        val id = case.id
        return try {
            val run = case.run()
            run.original.use { original ->
                run.result.use { result -> judge(id, case, original, result) }
            }
        } catch (e: IllegalArgumentException) {
            "RESULT $id ${DraftOutcome.REJECTED} ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctEmptyResultException) {
            "RESULT $id ${DraftOutcome.EMPTY} ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctGeometryException) {
            "RESULT $id ${DraftOutcome.GEOMETRY_ERROR} ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctUnavailableException) {
            "RESULT $id ${DraftOutcome.REJECTED} ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: RuntimeException) {
            "RESULT $id ${DraftOutcome.UNEXPECTED} ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        }
    }

    private fun judge(
        id: String,
        case: DraftValidityCase,
        original: OcctShape,
        result: OcctShape,
    ): String {
        val v0 = original.volume
        val v = result.volume
        val bad = mutableListOf<String>()
        if (!(v > 0.0 && v.isFinite())) bad += "V"
        case.expectedVolume?.let { if (!(abs(v - it) <= 1e-6 * maxOf(1.0, abs(it)))) bad += "vexp" }
        val box = result.boundingBox
        val diag =
            if (box == null) {
                1.0
            } else {
                kotlin.math.sqrt(
                    (box.maxX - box.minX).let { it * it } + (box.maxY - box.minY).let { it * it } +
                        (box.maxZ - box.minZ).let { it * it },
                )
            }
        val soup = result.triangulate(0.01 * diag).coordinates
        val mesh = MeshValidity.weld(soup, 1e-7 * diag)
        val defects = MeshValidity.edgeDefects(mesh.triangles)
        if (defects.open > 0) bad += "meshOpen"
        if (defects.nonManifold > 0) bad += "meshNonManifold"
        if (defects.misoriented > 0) bad += "meshOrient"
        val selfX = MeshValidity.selfIntersections(mesh.vertices, mesh.triangles, 1e-7 * diag)
        if (selfX > 0) bad += "meshSelfX"
        val meshErr = abs(MeshValidity.signedVolume(mesh.vertices, mesh.triangles) - v) / maxOf(1.0, abs(v))
        if (meshErr > 2e-2) bad += "meshVolume"
        if (case.expectShrink != 0) {
            val contained = if (case.expectShrink == 1) volumeOfCut(result, original) else volumeOfCut(original, result)
            if (!(abs(contained) <= 1e-9 * maxOf(1.0, v0))) bad += "contain"
        }
        val common = volumeOfCommonWithItself(result)
        if (!(abs(common - v) <= 1e-6 * maxOf(1.0, v))) bad += "selfCommon"
        val file = Files.createTempFile("kstep-draft", ".step")
        try {
            result.writeStepFile(file)
        } finally {
            Files.deleteIfExists(file)
        }
        val outcome = if (bad.isEmpty()) DraftOutcome.CONSISTENT else DraftOutcome.WRONG_ACCEPTED
        return "RESULT $id $outcome vol=$v tris=${mesh.triangles.size / 3} checks=${if (bad.isEmpty()) {
            "ok"
        } else {
            bad
                .joinToString(
                    ",",
                )
        }}"
    }

    private fun volumeOfCut(
        a: OcctShape,
        b: OcctShape,
    ): Double =
        try {
            OcctKernel.cut(a, b).use { it.volume }
        } catch (e: OcctEmptyResultException) {
            0.0 // nothing left is the success case of a containment test
        }

    private fun volumeOfCommonWithItself(s: OcctShape): Double =
        OcctKernel.translate(s, 0.0, 0.0, 0.0).use { copy -> OcctKernel.common(s, copy).use { it.volume } }

    private fun oneLine(message: String?): String = (message ?: "").replace('\n', ' ').take(160)
}
