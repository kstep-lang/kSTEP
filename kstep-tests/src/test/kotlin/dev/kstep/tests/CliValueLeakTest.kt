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
import kotlin.time.Duration.Companion.seconds

private const val DEBUG_LOG = "-Dorg.slf4j.simpleLogger.defaultLogLevel=debug"

/** ADR-0210: `verify`, `export` and `render` in real processes with debug logging, without OCCT. */
class CliValueLeakTest :
    StringSpec({
        val limit = 180.seconds
        val root = Files.createTempDirectory("kstep-value-leak").toFile().canonicalFile
        val workDir = File(root, "project").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        File(workDir, SKELETON_FILE).writeText(skeletonJson())
        val values = tempValuesFile()

        afterSpec {
            root.deleteRecursively()
            values.parentFile.deleteRecursively()
        }

        // Control: the value was really delivered, else the script would end here with another message.
        val delivered = "val d = ${skeletonCall()}.value\ncheck(d > 73.0)\n"

        fun write(
            name: String,
            body: String,
        ) = File(workDir, name).writeText(
            "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" + body +
                "val appCtx = applicationContext { application = \"config control\" }.getOrThrow()\n" +
                "val prodCtx = productContext { name = \"e\"; frameOfReference = appCtx; " +
                "disciplineType = \"mechanical\" }.getOrThrow()\n" +
                "val defCtx = productDefinitionContext { name = \"e\"; frameOfReference = appCtx; " +
                "lifeCycleStage = \"design\" }.getOrThrow()\n" +
                "val p = product(\"P\") { name = \"plate \$d\"; frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
                "val f = productDefinitionFormation(\"F\") { ofProduct = p }.getOrThrow()\n" +
                "root(productDefinition(\"D\") { formation = f; frameOfReference = defCtx }.getOrThrow())\n" +
                "requirement(\"R\", \"radius \$d\") { notMeasurable(\"by eye, \$d\") }\n}\n",
        )

        fun run(vararg args: String): CliInvocationResult {
            val result =
                runner.run(*args, "--standard-values", values.path, jvmArgs = listOf(DEBUG_LOG), timeoutSeconds = 150)
            for (shown in listOf(result.stdout, result.stderr)) {
                withClue(args.toList().toString() + "\n" + shown) {
                    requireNoValueLeak(shown)
                    shown shouldNotContain values.parentFile.name
                }
            }
            return result
        }

        "debug logging is active in the child process".config(timeout = limit) {
            write("v.kstep.kts", delivered + "org.slf4j.LoggerFactory.getLogger(\"control\").debug(\"on\")\n")
            val result = run("verify", "v.kstep.kts", "--as-of", "2026-03-31")
            result.stderr shouldContain "DEBUG control - on"
        }

        "verify: a report, an error of the script and a value that is not delivered".config(timeout = limit) {
            write("v.kstep.kts", delivered)
            val result = run("verify", "v.kstep.kts", "--as-of", "2026-03-31", "--out", "report.json")
            result.exitCode shouldBe 4
            result.stdout shouldContain "value withheld"
            val report = File(workDir, "report.json").readText()
            report shouldContain "(withheld)"
            requireNoValueLeak(report)

            write("e.kstep.kts", delivered + "error(\"radius \$d mm\")\n")
            val failed = run("verify", "e.kstep.kts", "--as-of", "2026-03-31")
            failed.exitCode shouldBe 1
            failed.stderr shouldContain "radius (withheld)"

            write("n.kstep.kts", delivered + "${skeletonCall(size = "B2")}\n")
            val missing = run("verify", "n.kstep.kts", "--as-of", "2026-03-31")
            missing.exitCode shouldBe 4
            missing.stderr shouldContain "KSTEP-N-015"
        }

        // ADR-0212: a name and a part block mass that could show the value.
        "bom as CSV and JSON".config(timeout = limit) {
            write(
                "b.kstep.kts",
                delivered +
                    "val ctx = applicationContext { application = \"config control\" }.getOrThrow()\n" +
                    "val pctx = productContext { name = \"e\"; frameOfReference = ctx; " +
                    "disciplineType = \"mechanical\" }.getOrThrow()\n" +
                    "val dctx = productDefinitionContext { name = \"e\"; frameOfReference = ctx; " +
                    "lifeCycleStage = \"design\" }.getOrThrow()\n" +
                    "fun pd(number: String) = productDefinition(number + \"-D\") {\n" +
                    "  formation = productDefinitionFormation(number + \"-F\") { ofProduct = " +
                    "product(number) { name = \"plate \$d\"; frameOfReference = setOf(pctx) }.getOrThrow() " +
                    "}.getOrThrow()\n" +
                    "  frameOfReference = dctx\n}.getOrThrow()\n" +
                    "root(nextAssemblyUsageOccurrence(\"u\") { name = \"u\"; " +
                    "relatingProductDefinition = pd(\"A\"); relatedProductDefinition = pd(\"B\") }" +
                    ".getOrThrow())\n",
            )
            val csv = run("bom", "b.kstep.kts")
            csv.exitCode shouldBe 0
            csv.stdout shouldContain "plate (withheld)"
            val json = run("bom", "b.kstep.kts", "--out", "l.json")
            json.exitCode shouldBe 0
            val text = File(workDir, "l.json").readText()
            text shouldContain "plate (withheld)"
            requireNoValueLeak(text)
        }

        "export and export --validate".config(timeout = limit) {
            write("v.kstep.kts", delivered)
            val exported = run("export", "v.kstep.kts", "--out", "v.step")
            exported.exitCode shouldBe 0
            // Control: the script really used the value; the STEP file itself keeps it (a known limit).
            File(workDir, "v.step").readText() shouldContain "plate $SECRET_DIAMETER"
            run("export", "v.kstep.kts", "--out", "w.step", "--validate", "--output", "json").exitCode shouldBe 0
        }

        "render as text and as JSON".config(timeout = limit) {
            write("v.kstep.kts", delivered)
            val text = run("render", "v.kstep.kts", "--format", "text", "--out", "card.txt")
            text.exitCode shouldBe 0
            val card = File(workDir, "card.txt").readText()
            card shouldContain "Part 21 instances"
            requireNoValueLeak(card)
            val json = run("render", "v.kstep.kts", "--format", "text", "--out", "card2.txt", "--output", "json")
            json.exitCode shouldBe 0
            json.stdout shouldContain "\"redacted\":true"
        }

        // ADR-0218 D14: a pitch from a values file must not come back as the value of a coupled joint.
        val axis = CliValueLeakTest::class.java.getResource("/linear-axis.kstep.kts")!!.readText()
        val opening = "stepFile(fileName = \"linear-axis.step\", timestamp = \"2026-01-01T00:00:00\") {\n"
        val secretPitch =
            axis
                .replace(opening, opening + standards(SKELETON_USE) + "\nval d = ${skeletonCall()}.value\n")
                .replace("pitchMm = 5.0", "pitchMm = d")

        fun withoutGeometry(script: String) =
            script
                .lines()
                .filterNot { line ->
                    val code = line.trim()
                    listOf("shape(", "val body", "val bore", "body.close", "bore.close", "place(")
                        .any { code.startsWith(it) }
                }.joinToString("\n")

        // Without geometry: the range check comes before anything needs OCCT.
        "render --at: a range message does not show a converted value".config(timeout = limit) {
            File(workDir, "k.kstep.kts").writeText(withoutGeometry(secretPitch))
            for (output in listOf(emptyList(), listOf("--output", "json"))) {
                val args = listOf("render", "k.kstep.kts", "--at", "spindle=-1800", "--out", "k.glb") + output
                val result = run(*args.toTypedArray())
                result.exitCode shouldBe 1
                val shown = result.stdout + result.stderr
                shown shouldContain "KSTEP-K-010"
                shown shouldContain "would be at (withheld) mm (from spindle = -1800.0 deg)"
                shown shouldNotContain "365.625"
            }
        }

        "render --at: coupled joint values are withheld in text and JSON"
            .config(enabled = OcctKernel.availability() is OcctAvailability.Available, timeout = limit) {
                File(workDir, "a.kstep.kts").writeText(secretPitch)
                val text = run("render", "a.kstep.kts", "--at", "spindle=-720", "--out", "a.glb")
                text.exitCode shouldBe 0
                text.stdout shouldContain
                    "Position: slide = (withheld) mm, spindle = -720.0 deg, nut = (withheld) deg"
                text.stdout shouldNotContain "146.25"
                val json =
                    run("render", "a.kstep.kts", "--at", "spindle=-360", "--out", "b.glb", "--output", "json")
                json.exitCode shouldBe 0
                json.stdout shouldContain "{\"id\":\"slide\",\"redacted\":true,\"unit\":\"mm\"}"
                json.stdout shouldContain "{\"id\":\"spindle\",\"value\":-360.0,\"unit\":\"deg\"}"
            }

        // ADR-0221: with a values file no kinematics are written; refused before anything is derived from them.
        "export --kinematics with a pitch or a range from a values file gives no file and no value"
            .config(timeout = limit) {
                val secretRange =
                    axis
                        .replace(opening, opening + standards(SKELETON_USE) + "\nval d = ${skeletonCall()}.value\n")
                        .replace("pitchMm = 5.0", "pitchMm = 5.0 + 0.0 * d")
                for ((name, script) in listOf("pitch" to secretPitch, "range" to secretRange)) {
                    File(workDir, "$name.kstep.kts").writeText(withoutGeometry(script))
                    val result =
                        run("export", "$name.kstep.kts", "--kinematics", "--out", "$name.step", "--output", "json")
                    result.exitCode shouldBe 1
                    result.stdout shouldContain "KSTEP-K-016"
                    File(workDir, "$name.step").exists() shouldBe false
                    val shown = result.stdout + result.stderr
                    shown shouldNotContain "365.625"
                    shown shouldNotContain "kinematics of"
                }
            }

        // ADR-0223: volume, area and centroid could show a value; with a values file nothing is measured or written.
        "export --validation-properties with a values file gives no file and no value"
            .config(enabled = OcctKernel.availability() is OcctAvailability.Available, timeout = limit) {
                File(workDir, "g.kstep.kts")
                    .writeText(secretPitch.replace(opening, opening + "export { step(\"g.step\") }\n"))
                for (arguments in listOf(
                    listOf("--out", "g.step"),
                    listOf("--out", "g.step", "--output", "json"),
                    listOf("--all-targets", "--force", "--output", "json"),
                )) {
                    val args = listOf("export", "g.kstep.kts", "--validation-properties") + arguments
                    val result = run(*args.toTypedArray())
                    result.exitCode shouldBe 1
                    val shown = result.stdout + result.stderr
                    // the text report names no code, the JSON document does
                    val expected =
                        if ("json" in arguments) "KSTEP-E-002" else "no validation properties are written"
                    shown shouldContain expected
                    shown shouldNotContain "365.625"
                    File(workDir, "g.step").exists() shouldBe false
                    workDir.walk().none { it.name == "linear-axis.step" } shouldBe true
                }
                // control: the same script exports without the flag
                run("export", "g.kstep.kts", "--out", "g2.step").exitCode shouldBe 0
            }

        // ADR-0220: klipper-config never loads a values file, so a script that needs one gives no template.
        "klipper-config with a script that needs values gives no file and no value".config(timeout = limit) {
            File(workDir, "c.kstep.kts").writeText(withoutGeometry(secretPitch))
            val result =
                runner.run(
                    "klipper-config",
                    "c.kstep.kts",
                    "--out",
                    "c.cfg",
                    jvmArgs = listOf(DEBUG_LOG),
                    timeoutSeconds = 150,
                )
            result.exitCode shouldBe 1
            result.stdout shouldBe ""
            File(workDir, "c.cfg").exists() shouldBe false
            requireNoValueLeak(result.stderr)
            result.stderr shouldNotContain "365.625"
        }

        // ADR-0228, ADR-0229, ADR-0230: motion-video never loads a values file, so a script that needs one gives no folder.
        for (animation in listOf("motion", "explosion", "turntable", "section")) {
            "motion-video ($animation) with a script that needs values gives no folder and no value"
                .config(timeout = limit) {
                    File(workDir, "m.kstep.kts").writeText(withoutGeometry(secretPitch))
                    val result =
                        runner.run(
                            "motion-video",
                            "m.kstep.kts",
                            "--animation",
                            animation,
                            "--out",
                            "movie",
                            jvmArgs = listOf(DEBUG_LOG),
                            timeoutSeconds = 150,
                        )
                    result.exitCode shouldBe 1
                    result.stdout shouldBe ""
                    File(workDir, "movie").exists() shouldBe false
                    workDir.list().orEmpty().none { it.startsWith(".movie") } shouldBe true
                    requireNoValueLeak(result.stderr)
                    result.stderr shouldNotContain "365.625"
                }
        }

        // ADR-0222: print-job never loads a values file, so a script that needs one gives no job folder.
        "print-job with a script that needs values gives no folder and no value".config(timeout = limit) {
            File(workDir, "p.kstep.kts").writeText(withoutGeometry(secretPitch))
            File(workDir, "p.ini").writeText(
                listOf(
                    "bed_shape",
                    "max_print_height",
                    "nozzle_diameter",
                    "filament_diameter",
                    "layer_height",
                    "gcode_flavor",
                    "temperature",
                    "first_layer_temperature",
                    "bed_temperature",
                    "first_layer_bed_temperature",
                ).joinToString("") { "$it = 1\n" },
            )
            // Any executable file will do: it is never started.
            val program = File(File(System.getProperty("java.home"), "bin"), "java")
            val executable = if (program.isFile) program else File(program.path + ".exe")
            val result =
                runner.run(
                    "print-job",
                    "prepare",
                    "p.kstep.kts",
                    "--slicer",
                    executable.path,
                    "--profile",
                    "p.ini",
                    "--volume",
                    "0:1,0:1,0:1",
                    "--max-nozzle",
                    "1",
                    "--max-bed",
                    "1",
                    "--out",
                    "p-job",
                    jvmArgs = listOf(DEBUG_LOG),
                    timeoutSeconds = 150,
                )
            result.exitCode shouldBe 1
            result.stdout shouldBe ""
            File(workDir, "p-job").exists() shouldBe false
            result.stderr shouldContain "KSTEP-J-"
            requireNoValueLeak(result.stderr)
            result.stderr shouldNotContain "365.625"
        }

        // ADR-0219: motion never loads a values file, so a script that needs one ends without a report.
        "motion with a script that needs values gives no report and no value"
            .config(enabled = OcctKernel.availability() is OcctAvailability.Available, timeout = limit) {
                File(workDir, "m.kstep.kts").writeText(secretPitch)
                val result = runner.run("motion", "m.kstep.kts", timeoutSeconds = 150)
                result.exitCode shouldBe 1
                result.stdout shouldBe ""
                requireNoValueLeak(result.stderr)
                result.stderr shouldNotContain "365.625"
            }
    })
