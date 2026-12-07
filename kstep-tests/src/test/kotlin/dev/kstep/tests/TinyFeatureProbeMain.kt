package dev.kstep.tests

import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctUnavailableException
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Child-JVM entry point of the tiny-feature probe (ADR-0121). Runs the given case ids one after the other,
 * pushes every resulting shape through volume, triangulation and STEP writing, and prints exactly one
 * `RESULT <id> <outcome> ...` line per case. A native crash kills this JVM before the line is printed; the parent
 * ([OcctTinyFeatureCrashTest]) classifies that as CRASH.
 */
object TinyFeatureProbeMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val byId = tinyFeatureCases().associateBy { it.id }
        for (id in args) {
            val case = byId[id]
            if (case == null) {
                println("RESULT $id REJECTED UnknownCase: no such case")
                continue
            }
            println(runCase(case))
            System.out.flush()
        }
        exitProcess(0)
    }

    private fun runCase(case: TinyFeatureCase): String {
        val id = case.id
        return try {
            val shape = case.run() ?: return "RESULT $id EMPTY NoShape: case returned no shape"
            shape.use {
                val volume = it.volume
                val tris = it.triangulate().coordinates.size / 9
                val file = Files.createTempFile("kstep-tiny", ".step")
                try {
                    it.writeStepFile(file)
                } finally {
                    Files.deleteIfExists(file)
                }
                if (!(volume > 0.0) || tris == 0) {
                    "RESULT $id SILENT_INVALID vol=$volume tris=$tris"
                } else {
                    "RESULT $id VALID vol=$volume tris=$tris"
                }
            }
        } catch (e: IllegalArgumentException) {
            "RESULT $id REJECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctGeometryException) {
            "RESULT $id GEOMETRY_ERROR ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: OcctUnavailableException) {
            "RESULT $id REJECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        } catch (e: RuntimeException) {
            // Not a typed bridge exception (for example NullPointerException, IllegalStateException): a regression.
            "RESULT $id UNEXPECTED ${e.javaClass.simpleName}: ${oneLine(e.message)}"
        }
    }

    private fun oneLine(message: String?): String = (message ?: "").replace('\n', ' ').take(160)
}
