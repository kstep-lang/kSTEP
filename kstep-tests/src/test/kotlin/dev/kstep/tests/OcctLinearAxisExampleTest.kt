package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.time.Duration.Companion.seconds

private const val SCRIPT = "linear-axis-assembly.kstep.kts"

/** The commands of docs/usage-linear-axis.adoc with their exit codes, in real processes. */
class OcctLinearAxisExampleTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-linear-axis-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val script =
            OcctLinearAxisExampleTest::class.java
                .getResource("/examples/$SCRIPT")!!
                .readText()
                .replace("\r\n", "\n")

        val normal =
            listOf(
                "kstep bom $SCRIPT --out out/linear-axis-bom.csv" to 0,
                "kstep bom $SCRIPT --totals" to 0,
                "kstep drawing $SCRIPT --out out/linear-axis.pdf" to 0,
                "kstep export $SCRIPT --all-targets --out-dir out" to 0,
                "kstep export $SCRIPT --kinematics --out out/linear-axis-kinematics.step" to 0,
                "kstep interference $SCRIPT" to 0,
                "kstep interference $SCRIPT --at slide=200" to 0,
                "kstep klipper-config $SCRIPT --out out/linear-axis.cfg" to 0,
                "kstep motion $SCRIPT" to 0,
                "kstep render $SCRIPT --at slide=200 --out out/linear-axis-end.png" to 0,
            )
        val colliding =
            listOf(
                "kstep motion $SCRIPT" to 3,
                "kstep interference $SCRIPT --at slide=245.003663" to 3,
            )

        afterSpec { workDir.deleteRecursively() }

        fun prepare(text: String) {
            File(workDir, SCRIPT).writeText(text)
            File(workDir, "out").mkdirs()
        }

        fun run(command: String) =
            runner.run(*command.removePrefix("kstep ").split(" ").toTypedArray(), timeoutSeconds = 170)

        fun repoFile(relative: String): File {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null && !File(dir, relative).isFile) dir = dir.parentFile
            return requireNotNull(dir) { "$relative not found" }.resolve(relative)
        }

        "the document names exactly the commands that are run here" {
            val documented =
                repoFile("docs/usage-linear-axis.adoc")
                    .readText()
                    .replace("\r\n", "\n")
                    .lines()
                    .filter { it.startsWith("kstep ") }
                    .toSet()
            documented shouldBe (normal + colliding).map { it.first }.toSet()
        }

        "every documented command ends as documented and writes its files".config(
            enabled = available,
            timeout = limit,
        ) {
            prepare(script)
            for ((command, exit) in normal) {
                val result = run(command)
                (command to result.exitCode) shouldBe (command to exit)
            }
            val out = File(workDir, "out")
            for (name in listOf("linear-axis.step", "linear-axis.stl", "linear-axis.3mf")) {
                (File(out, name).length() > 0) shouldBe true
            }
            ZipFile(File(out, "linear-axis.3mf")).use { zip ->
                val model =
                    zip.getInputStream(zip.getEntry("3D/3dmodel.model")).use { String(it.readBytes(), Charsets.UTF_8) }
                Regex("<object ").findAll(model).count() shouldBe 8
                Regex("<item ").findAll(model).count() shouldBe 11
            }
            File(out, "linear-axis-kinematics.step").readText() shouldContain "MECHANISM_REPRESENTATION("
            val pdf = String(File(out, "linear-axis.pdf").readBytes(), Charsets.ISO_8859_1)
            for (number in listOf(100, 200, 300, 400, 500, 600, 700, 800)) {
                pdf shouldContain "(LAX-$number) Tj"
            }
            val config = File(out, "linear-axis.cfg").readText()
            config shouldContain "\nrotation_distance: 5\n"
            config shouldContain "\nposition_max: 200\n"
            val csv = File(out, "linear-axis-bom.csv").readText()
            csv shouldContain "\"LAX-200\",\"End block\",2,"
            csv shouldContain "\"LAX-400\",\"Guide rod\",2,"
            csv shouldContain "\"LAX-500\",\"Bushing\",2,"
        }

        "the travel is clear for all instances".config(enabled = available, timeout = limit) {
            prepare(script)
            val result = run("kstep motion $SCRIPT --format json")
            result.exitCode shouldBe 0
            val report = Json.parseToJsonElement(result.stdout).jsonObject
            report["verdict"]!!.jsonPrimitive.content shouldBe "clear"
            report["instanceCount"]!!.jsonPrimitive.content shouldBe "11"
            report["uncheckedParts"]!!.jsonArray.size shouldBe 0
        }

        "a travel of 260 mm collides with the far end block and its bushing"
            .config(enabled = available, timeout = limit) {
                script shouldContain "val travelMm = 200.0"
                prepare(script.replace("val travelMm = 200.0", "val travelMm = 260.0"))
                for ((command, exit) in colliding) {
                    val result = run(command)
                    (command to result.exitCode) shouldBe (command to exit)
                }
                val report = Json.parseToJsonElement(run("kstep motion $SCRIPT --format json").stdout).jsonObject
                val paths =
                    report["instances"]!!.jsonArray.associate {
                        it.jsonObject["index"]!!.jsonPrimitive.content to
                            it.jsonObject["path"]!!.jsonPrimitive.content
                    }
                val findings =
                    report["pairs"]!!.jsonArray.map { it.jsonObject }.filter {
                        it["finding"]!!.jsonPrimitive.content == "true"
                    }
                findings
                    .map {
                        setOf(
                            paths.getValue(it["first"]!!.jsonPrimitive.content),
                            paths.getValue(it["second"]!!.jsonPrimitive.content),
                        )
                    }.toSet() shouldBe
                    setOf(setOf("U-BLOCK-FAR", "U-CARRIAGE"), setOf("U-BUSHING-FAR", "U-CARRIAGE"))
                for (finding in findings) {
                    (finding["foundAt"]!!.jsonPrimitive.content.toDouble() in 245.0..245.02) shouldBe true
                }
            }
    })
