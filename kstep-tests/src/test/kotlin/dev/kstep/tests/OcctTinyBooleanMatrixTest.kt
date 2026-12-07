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
 * Welle H1b (ADR-0125): every boolean case with a tiny tool runs in its OWN child JVM (a native crash would take
 * the test JVM down). The matrix is written to `build/sample-output/tiny-boolean-matrix.txt`.
 */
class OcctTinyBooleanMatrixTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "tiny-tool boolean matrix: no crash, no hang, no silently wrong result, every case as measured".config(
            enabled = available,
            timeout = 900.seconds,
        ) {
            val work = File("build/tiny-boolean-probe").also { it.mkdirs() }
            work.listFiles()?.forEach { f -> if (f.name.startsWith("hs_err")) f.delete() }
            val cases = tinyBooleanCases()
            val pool = Executors.newFixedThreadPool(4)
            val measured: Map<String, Pair<TinyBooleanOutcome, String>> =
                try {
                    cases
                        .map { case -> pool.submit(Callable { case.id to runBooleanChild(work, case.id) }) }
                        .associate { it.get() }
                } finally {
                    pool.shutdown()
                }
            val sample = File("build/sample-output").also { it.mkdirs() }
            File(sample, "tiny-boolean-matrix.txt").writeText(
                cases.joinToString("\n", postfix = "\n") { c ->
                    val (o, detail) = measured.getValue(c.id)
                    "${c.id}\t$o\t$detail"
                },
            )
            val dangerous =
                setOf(
                    TinyBooleanOutcome.CRASH,
                    TinyBooleanOutcome.HANG,
                    TinyBooleanOutcome.UNEXPECTED,
                    TinyBooleanOutcome.WRONG_ACCEPTED,
                )
            val knownWrong = TinyBooleanExpectations.knownWrongAccepted
            measured.filter { it.value.first in dangerous && it.key !in knownWrong }.keys.sorted() shouldBe
                emptyList<String>()
            measured.filter { (id, v) -> TinyBooleanExpectations.expected[id] != v.first }.keys.sorted() shouldBe
                emptyList<String>()
            TinyBooleanExpectations.expected.keys.sorted() shouldBe cases.map { it.id }.sorted()
            (work.listFiles()?.count { it.name.startsWith("hs_err") } ?: 0) shouldBe 0
        }
    })

private fun runBooleanChild(
    work: File,
    id: String,
): Pair<TinyBooleanOutcome, String> {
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
                mainClass = "dev.kstep.tests.TinyBooleanProbeMain",
            )
        } catch (e: IllegalStateException) {
            return TinyBooleanOutcome.HANG to (e.message ?: "timeout").take(120)
        }
    val line = result.stdout.lines().firstOrNull { it.startsWith("RESULT $id ") }
    if (line == null) return TinyBooleanOutcome.CRASH to "exit=${result.exitCode}"
    val parts = line.removePrefix("RESULT $id ").split(' ', limit = 2)
    return TinyBooleanOutcome.valueOf(parts[0]) to parts.getOrElse(1) { "" }
}
