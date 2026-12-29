package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.seconds

/**
 * `motion-video` with the real geometry kernel, without ffmpeg (ADR-0228, ADR-0229, ADR-0230). The class name carries `Occt` for the CI
 * skip gate.
 */
class OcctMotionVideoTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-motion-video-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        afterSpec { workDir.deleteRecursively() }

        fun script(name: String): String {
            requireNotNull(OcctMotionVideoTest::class.java.getResourceAsStream("/$name")).use { input ->
                File(workDir, name).outputStream().use { input.copyTo(it) }
            }
            return name
        }

        fun video(
            name: String,
            animation: String,
            out: String,
            frames: Int,
            vararg extra: String,
        ) = runner.run(
            "motion-video",
            script(name),
            "--animation",
            animation,
            "--out",
            out,
            "--frames",
            "$frames",
            "--width",
            "160",
            "--height",
            "120",
            *extra,
            timeoutSeconds = 170,
        )

        fun pictures(out: String): List<List<Byte>> =
            File(workDir, out)
                .listFiles()
                .orEmpty()
                .sortedBy { it.name }
                .map { it.readBytes().toList() }

        "an assembly without a mechanism explodes".config(enabled = available, timeout = 180.seconds) {
            val result = video("export-golden-placed-assembly.kstep.kts", "explosion", "exploded", 3)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            result.stdout shouldContain "from assembled to 100 %"
            val frames = pictures("exploded")
            frames.size shouldBe 3
            (frames.first() == frames.last()) shouldBe false
        }

        "an assembly turns".config(enabled = available, timeout = 180.seconds) {
            val result = video("export-golden-placed-assembly.kstep.kts", "turntable", "turned", 4)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            result.stdout shouldContain "Turntable: one turn around the model"
            val frames = pictures("turned")
            frames.size shouldBe 4
            frames.toSet().size shouldBe 4
        }

        "a single part turns".config(enabled = available, timeout = 180.seconds) {
            val result = video("hello-box.kstep.kts", "turntable", "box-turned", 2)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            pictures("box-turned").size shouldBe 2
        }

        "a single part does not explode".config(enabled = available, timeout = 180.seconds) {
            val result = video("hello-box.kstep.kts", "explosion", "box-exploded", 2)
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-F-001"
            result.stderr shouldContain "at least two placed parts"
            File(workDir, "box-exploded").exists() shouldBe false
        }

        "a box is sectioned from top to bottom".config(enabled = available, timeout = 180.seconds) {
            val result = video("hello-box.kstep.kts", "section", "box-cut", 3)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            result.stdout shouldContain "Section: plane across Z"
            result.stderr shouldNotContain "no closed section surface"
            val frames = pictures("box-cut")
            frames.size shouldBe 3
            (frames.first() == frames.last()) shouldBe false
        }

        "a placed assembly is sectioned across x with every part capped"
            .config(enabled = available, timeout = 180.seconds) {
                val result =
                    video("export-golden-placed-assembly.kstep.kts", "section", "assembly-cut", 4, "--axis", "x")
                withClue(result.stderr) { result.exitCode shouldBe 0 }
                result.stdout shouldContain "Section: plane across X"
                result.stderr shouldNotContain "no closed section surface"
                val frames = pictures("assembly-cut")
                frames.size shouldBe 4
                (frames.first() == frames.last()) shouldBe false
            }

        "a mechanism is sectioned without a joint".config(enabled = available, timeout = 180.seconds) {
            val result = video("linear-axis.kstep.kts", "section", "axis-cut", 3)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            result.stderr shouldNotContain "no closed section surface"
            val frames = pictures("axis-cut")
            frames.size shouldBe 3
            (frames.first() == frames.last()) shouldBe false
        }

        "a mechanism explodes without a joint".config(enabled = available, timeout = 180.seconds) {
            val result = video("linear-axis.kstep.kts", "explosion", "axis-exploded", 2)
            withClue(result.stderr) { result.exitCode shouldBe 0 }
            pictures("axis-exploded").size shouldBe 2
        }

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
