package dev.kstep.shape.importer

import dev.kstep.geometry.StepImportLimits
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val HEADER =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((),'2;1');\n" +
        "FILE_NAME('part.step','2026-01-01T00:00:00',('me'),('org'),'pre','CAD Tool','');\n" +
        "FILE_SCHEMA(('AUTOMOTIVE_DESIGN { 1 0 10303 214 1 1 1 1 }'));\nENDSEC;\nDATA;\n"
private const val FOOTER = "ENDSEC;\nEND-ISO-10303-21;\n"

private fun step(data: String): ByteArray = (HEADER + data + FOOTER).toByteArray(Charsets.ISO_8859_1)

private fun points(count: Int): String =
    buildString { for (i in 1..count) append("#$i=CARTESIAN_POINT('',(0.,0.,0.));\n") }

private fun failure(result: StepImportResult): StepImportResult.Failure =
    (result as? StepImportResult.Failure) ?: error("expected a failure, got $result")

/** OCCT-free coverage of [StepImportOptions] (ADR-0120): runs in every CI job, so only kinds are asserted loosely. */
class StepImportOptionsTest :
    StringSpec({
        val dir = File("build/step-import-options").apply { mkdirs() }

        "the defaults equal the fixed limits and no timeout".config(timeout = 30.seconds) {
            val o = StepImportOptions()
            o.maxBytes shouldBe StepImportLimits.MAX_FILE_BYTES
            o.maxEntities shouldBe StepImportLimits.MAX_ENTITIES
            o.timeout shouldBe null
            StepImportOptions.DEFAULT shouldBe o
        }

        "the constructor rejects values out of range".config(timeout = 30.seconds) {
            for (bytes in listOf(0L, -1L, StepImportLimits.MAX_FILE_BYTES + 1)) {
                shouldThrow<IllegalArgumentException> { StepImportOptions(maxBytes = bytes) }
            }
            for (entities in listOf(0, StepImportLimits.MAX_ENTITIES + 1)) {
                shouldThrow<IllegalArgumentException> { StepImportOptions(maxEntities = entities) }
            }
            shouldThrow<IllegalArgumentException> { StepImportOptions(timeout = Duration.ZERO) }
            shouldThrow<IllegalArgumentException> { StepImportOptions(timeout = Duration.ofSeconds(-1)) }
        }

        "content larger than maxBytes is FILE_TOO_LARGE".config(timeout = 30.seconds) {
            val content = step(points(3))
            val f = failure(StepImporter.read(content, StepImportOptions(maxBytes = content.size - 1L)))
            f.kind shouldBe StepImportErrorKind.FILE_TOO_LARGE
            f.kind.code shouldBe "KSTEP-I-006"
        }

        "content of exactly maxBytes is not FILE_TOO_LARGE".config(timeout = 30.seconds) {
            val content = step(points(3))
            val result = StepImporter.read(content, StepImportOptions(maxBytes = content.size.toLong()))
            if (result is StepImportResult.Failure) (result.kind == StepImportErrorKind.FILE_TOO_LARGE) shouldBe false
            if (result is StepImportResult.Success) result.model.close()
        }

        "more entities than maxEntities is LIMIT_EXCEEDED naming the limit".config(timeout = 30.seconds) {
            val f = failure(StepImporter.read(step(points(11)), StepImportOptions(maxEntities = 10)))
            f.kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
            f.message shouldContain "10"
        }

        "exactly maxEntities is not LIMIT_EXCEEDED".config(timeout = 30.seconds) {
            val r = StepImporter.read(step(points(10)), StepImportOptions(maxEntities = 10))
            if (r is StepImportResult.Failure) (r.kind == StepImportErrorKind.LIMIT_EXCEEDED) shouldBe false
            if (r is StepImportResult.Success) r.model.close()
        }

        "definitions inside strings and comments and bare references do not count".config(timeout = 30.seconds) {
            val data =
                "#1=PRODUCT('#2=x #3= y','b',\$,(#9));\n/* #4=COMMENT #5= */\n#2=PRODUCT('c','d',\$,(#1,#7));\n"
            val r = StepImporter.read(step(data), StepImportOptions(maxEntities = 2))
            if (r is StepImportResult.Failure) (r.kind == StepImportErrorKind.LIMIT_EXCEEDED) shouldBe false
            if (r is StepImportResult.Success) r.model.close()
        }

        "an expired deadline in the prescan is LIMIT_EXCEEDED with the time message".config(timeout = 30.seconds) {
            val content = step(points(60_000)) // > 2 MB, several deadline checks
            var calls = 0
            val clock = { if (calls++ == 0) 0L else 1_000_000_000_000L }
            val f = failure(StepImporter.read(content, StepImportOptions(timeout = Duration.ofSeconds(1)), clock))
            f.kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
            f.message shouldContain "time limit"
        }

        "a hostile large input with a 1 ms timeout returns LIMIT_EXCEEDED".config(timeout = 60.seconds) {
            val content = step(points(220_000)) // roughly 8 MB
            val f = failure(StepImporter.read(content, StepImportOptions(timeout = Duration.ofMillis(1))))
            f.kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
        }

        "read(path, options) rejects a file larger than maxBytes and behaves like read(path) otherwise"
            .config(timeout = 30.seconds) {
                val content = step(points(3))
                val file = File(dir, "big.step").apply { writeBytes(content) }
                val tooBig = StepImportOptions(maxBytes = content.size - 1L)
                failure(StepImporter.read(file.path, tooBig)).kind shouldBe StepImportErrorKind.FILE_TOO_LARGE
                failure(StepImporter.read(File(dir, "missing.step").path, tooBig)).kind shouldBe
                    StepImportErrorKind.FILE_NOT_FOUND
            }

        "the public prescan has no entity cap".config(timeout = 30.seconds) {
            StepInputValidation.prescan(step(points(50))).schemas.size shouldBe 1
        }
    })
