package dev.kstep.shape

import dev.kstep.geometry.StepContainer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files

private const val TEXT = "ISO-10303-21;\nHEADER;\n/* ü */\nENDSEC;\nEND-ISO-10303-21;\n"

class StepFileWriterTest :
    StringSpec({
        "a .step or .stp name gives the UTF-8 text unchanged" {
            StepFileWriter.encode("a.step", TEXT) shouldBe TEXT.toByteArray(Charsets.UTF_8)
            StepFileWriter.encode("a.STP", TEXT) shouldBe TEXT.toByteArray(Charsets.UTF_8)
        }

        "a .stpZ name gives an archive with the same content, written atomically" {
            val folder = Files.createTempDirectory("kstep-step-writer")
            try {
                val written = StepFileWriter.write(folder.resolve("part.stpZ"), TEXT)
                val bytes = Files.readAllBytes(written)
                bytes shouldBe StepFileWriter.encode("part.stpZ", TEXT)
                StepContainer.decompress(bytes) shouldBe TEXT.toByteArray(Charsets.UTF_8)
                Files.list(folder).use { it.count() } shouldBe 1L
            } finally {
                folder.toFile().deleteRecursively()
            }
        }
    })
