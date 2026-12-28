package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.seconds

/**
 * `motion-video` with the real geometry kernel, without ffmpeg (ADR-0228). The class name carries `Occt` for the CI
 * skip gate.
 */
class OcctMotionVideoTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-motion-video-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        afterSpec { workDir.deleteRecursively() }

        "the linear axis gives three pictures that differ from end to end"
            .config(enabled = available, timeout = 180.seconds) {
                val name = "linear-axis.kstep.kts"
                requireNotNull(OcctMotionVideoTest::class.java.getResourceAsStream("/$name")).use { input ->
                    File(workDir, name).outputStream().use { input.copyTo(it) }
                }
                val result =
                    runner.run(
                        "motion-video",
                        name,
                        "--out",
                        "frames",
                        "--frames",
                        "3",
                        "--width",
                        "160",
                        "--height",
                        "120",
                        timeoutSeconds = 170,
                    )
                withClue(result.stderr) { result.exitCode shouldBe 0 }
                result.stdout shouldContain "Joint slide: 0 to 250 mm"
                val folder = File(workDir, "frames")
                folder.list().orEmpty().sorted() shouldBe
                    listOf("frame-0001.png", "frame-0002.png", "frame-0003.png")
                for (file in folder.listFiles().orEmpty()) {
                    val image = ImageIO.read(file)
                    image.width shouldBe 160
                    image.height shouldBe 120
                }
                File(folder, "frame-0001.png").readBytes().contentEquals(
                    File(folder, "frame-0003.png").readBytes(),
                ) shouldBe false
            }
    })
