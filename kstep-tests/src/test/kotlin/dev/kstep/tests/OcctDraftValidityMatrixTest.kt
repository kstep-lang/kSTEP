package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * Welle H2 (ADR-0122): can a draft of planar faces return a solid that is invalid, self-intersecting or on the wrong
 * side without any check noticing? Every case of [draftValidityCases] runs in its OWN child JVM (a native crash would
 * take the test JVM down). The matrix is written to `build/sample-output/draft-validity-matrix.txt`.
 */
class OcctDraftValidityMatrixTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "draft validity matrix: nothing wrong is accepted, no crash, no hang, every case as measured".config(
            enabled = available,
            timeout = 900.seconds,
        ) {
            val work = File("build/draft-validity-probe").also { it.mkdirs() }
            work.listFiles()?.forEach { f -> if (f.name.startsWith("hs_err")) f.delete() }
            val cases = draftValidityCases()
            val pool = Executors.newFixedThreadPool(4)
            val measured: Map<String, Triple<DraftOutcome, String, Double?>> =
                try {
                    cases
                        .map { case -> pool.submit(Callable { case.id to runChild(work, case.id) }) }
                        .associate { it.get() }
                } finally {
                    pool.shutdown()
                }
            val sample = File("build/sample-output").also { it.mkdirs() }
            File(sample, "draft-validity-matrix.txt").writeText(
                cases.joinToString("\n", postfix = "\n") { c ->
                    val (o, detail, _) = measured.getValue(c.id)
                    "${c.id}\t$o\t$detail"
                },
            )
            val dangerous =
                setOf(DraftOutcome.CRASH, DraftOutcome.HANG, DraftOutcome.UNEXPECTED, DraftOutcome.WRONG_ACCEPTED)
            measured.filter { it.value.first in dangerous }.keys.sorted() shouldBe emptyList<String>()
            measured.filter { (id, v) -> DraftValidityExpectations.expected[id] != v.first }.keys.sorted() shouldBe
                emptyList<String>()
            DraftValidityExpectations.expected.keys.sorted() shouldBe cases.map { it.id }.sorted()
            (work.listFiles()?.count { it.name.startsWith("hs_err") } ?: 0) shouldBe 0
            // Direction reversal: draft(pull +Z, a) and draft(pull -Z, -a) from the same neutral plane describe one body.
            val up = measured["R.up.5"]
            val down = measured["R.down.-5"]
            if (up?.first == DraftOutcome.CONSISTENT && down?.first == DraftOutcome.CONSISTENT) {
                (abs(up.third!! - down.third!!) <= 1e-9 * up.third!!) shouldBe true
            }
        }
    })

private fun runChild(
    work: File,
    id: String,
): Triple<DraftOutcome, String, Double?> {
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
                mainClass = "dev.kstep.tests.DraftValidityProbeMain",
            )
        } catch (e: IllegalStateException) {
            return Triple(DraftOutcome.HANG, (e.message ?: "timeout").take(120), null)
        }
    val line = result.stdout.lines().firstOrNull { it.startsWith("RESULT $id ") }
    if (line == null) return Triple(DraftOutcome.CRASH, "exit=${result.exitCode}", null)
    val parts = line.removePrefix("RESULT $id ").split(' ', limit = 2)
    val detail = parts.getOrElse(1) { "" }
    val volume =
        Regex("""vol=([-0-9.eE+]+)""")
            .find(detail)
            ?.groupValues
            ?.get(1)
            ?.toDouble()
    return Triple(DraftOutcome.valueOf(parts[0]), detail, volume)
}
