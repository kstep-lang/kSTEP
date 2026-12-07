package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds

/**
 * Welle H1 (ADR-0121): every tiny-feature case runs in its OWN child JVM, because a native crash would take the
 * test JVM down. A case without a `RESULT` line is a CRASH (JVM fatal error, exit 134), a case that exceeds the
 * child timeout is a HANG. The measured matrix is written to `build/sample-output/tiny-feature-matrix.txt`.
 */
class OcctTinyFeatureCrashTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "tiny-feature matrix: no crash, no hang, no silent invalid result, every case as measured".config(
            enabled = available,
            timeout = 600.seconds,
        ) {
            val work = File("build/tiny-feature-probe").also { it.mkdirs() }
            work.listFiles()?.forEach { f -> if (f.name.startsWith("hs_err")) f.delete() }
            val cases = tinyFeatureCases()
            val pool = Executors.newFixedThreadPool(4)
            val measured: Map<String, Pair<TinyOutcome, String>> =
                try {
                    cases
                        .map { case ->
                            pool.submit(Callable { case.id to runChild(work, case.id) })
                        }.associate { it.get() }
                } finally {
                    pool.shutdown()
                }
            val sample = File("build/sample-output").also { it.mkdirs() }
            File(sample, "tiny-feature-matrix.txt").writeText(
                cases.joinToString("\n", postfix = "\n") { c ->
                    val (o, detail) = measured.getValue(c.id)
                    "${c.id}\t$o\t$detail"
                },
            )
            val dangerous =
                setOf(TinyOutcome.CRASH, TinyOutcome.HANG, TinyOutcome.SILENT_INVALID, TinyOutcome.UNEXPECTED)
            measured.filter { it.value.first in dangerous }.keys.sorted() shouldBe emptyList<String>()
            measured.filter { (id, v) -> TinyFeatureExpectations.expected[id] != v.first }.keys.sorted() shouldBe
                emptyList<String>()
            TinyFeatureExpectations.expected.keys.sorted() shouldBe cases.map { it.id }.sorted()
            (work.listFiles()?.count { it.name.startsWith("hs_err") } ?: 0) shouldBe 0
        }
    })

private fun runChild(
    work: File,
    id: String,
): Pair<TinyOutcome, String> {
    val runner = CliProcessRunner(work)
    val result =
        try {
            runner.run(
                id,
                jvmArgs =
                    listOf(
                        "-Xmx512m",
                        "-XX:ErrorFile=${work.absolutePath}/hs_err_%p.log",
                        "-XX:-CreateCoredumpOnCrash",
                    ),
                timeoutSeconds = 90,
                mainClass = "dev.kstep.tests.TinyFeatureProbeMain",
            )
        } catch (e: IllegalStateException) {
            return TinyOutcome.HANG to (e.message ?: "timeout").take(120)
        }
    val line = result.stdout.lines().firstOrNull { it.startsWith("RESULT $id ") }
    if (line == null) return TinyOutcome.CRASH to "exit=${result.exitCode}"
    val parts = line.removePrefix("RESULT $id ").split(' ', limit = 2)
    return TinyOutcome.valueOf(parts[0]) to parts.getOrElse(1) { "" }
}
