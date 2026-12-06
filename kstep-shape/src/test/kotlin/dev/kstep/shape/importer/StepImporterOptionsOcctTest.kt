package dev.kstep.shape.importer

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/** [StepImportOptions] against the real kernel (ADR-0120). The class name carries `Occt` for the CI skip gate. */
class StepImporterOptionsOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun boxBytes(name: String): ByteArray {
            val file = File("build/importer-options").apply { mkdirs() }.resolve(name)
            OcctKernel.makeBox(20.0, 30.0, 40.0).use { it.writeStepFile(file.toPath()) }
            return file.readBytes()
        }

        "default and generous options import like read(content)".config(enabled = available, timeout = 60.seconds) {
            val content = boxBytes("box.step")
            val plain = StepImporter.read(content) as StepImportResult.Success
            val expected = plain.model.use { it.occurrences.size }
            for (options in listOf(StepImportOptions.DEFAULT, StepImportOptions(timeout = Duration.ofSeconds(30)))) {
                val r = StepImporter.read(content, options) as StepImportResult.Success
                r.model.use { it.occurrences.size shouldBe expected }
            }
        }

        "a deadline expiring after the native read closes the document".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val content = boxBytes("box-after.step")
            val shapesBefore = OcctBridge.nativeLiveShapeCount()
            val sessionsBefore = OcctBridge.nativeImportSessionCount()
            repeat(20) {
                // 1st call starts the deadline, 2nd (before the read) is in time, the rest are expired.
                var calls = 0
                val clock = { if (calls++ < 2) 0L else 1_000_000_000_000L }
                val r = StepImporter.read(content, StepImportOptions(timeout = Duration.ofSeconds(1)), clock)
                (r as StepImportResult.Failure).kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
                r.message shouldContain "time limit"
            }
            (OcctBridge.nativeLiveShapeCount() - shapesBefore <= 2) shouldBe true
            (OcctBridge.nativeImportSessionCount() - sessionsBefore <= 2) shouldBe true
        }

        "a deadline expiring in the part loop releases the owned shapes".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val content = boxBytes("box-loop.step")
            val shapesBefore = OcctBridge.nativeLiveShapeCount()
            val sessionsBefore = OcctBridge.nativeImportSessionCount()
            repeat(20) {
                // in time for: start, before read, after read, before enrich; expired at the first part.
                var calls = 0
                val clock = { if (calls++ < 4) 0L else 1_000_000_000_000L }
                val r = StepImporter.read(content, StepImportOptions(timeout = Duration.ofSeconds(1)), clock)
                (r as StepImportResult.Failure).kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
            }
            (OcctBridge.nativeLiveShapeCount() - shapesBefore <= 2) shouldBe true
            (OcctBridge.nativeImportSessionCount() - sessionsBefore <= 2) shouldBe true
        }
    })
