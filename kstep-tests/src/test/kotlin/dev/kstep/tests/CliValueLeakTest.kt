package dev.kstep.tests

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
    })
