package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** The contexts of [example] with `definition(id, label)` and `use(id, parent, child)`, then [tree]. */
private fun bigScript(
    example: String,
    tree: String,
): String {
    val helpers =
        """
        val definitions = HashMap<String, dev.kstep.generated.ap242v1.ProductDefinition>()
        val usages = ArrayList<dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence>()
        fun definition(id: String, label: String) =
            definitions.getOrPut(id) {
                val item =
                    product(id) {
                        name = label
                        frameOfReference = setOf(prodCtx)
                    }.getOrThrow()
                val formation = productDefinitionFormation(id + "-F") { ofProduct = item }.getOrThrow()
                productDefinition(id + "-D") {
                    this.formation = formation
                    frameOfReference = defCtx
                }.getOrThrow()
            }
        fun use(id: String, parent: dev.kstep.generated.ap242v1.ProductDefinition,
            child: dev.kstep.generated.ap242v1.ProductDefinition) {
            // The same pair twice is one usage here.
            if (usages.any { it.relatingProductDefinition === parent && it.relatedProductDefinition === child }) return
            usages +=
                nextAssemblyUsageOccurrence(id) {
                    name = id
                    relatingProductDefinition = parent
                    relatedProductDefinition = child
                }.getOrThrow()
        }
        """.trimIndent()
    val end = "stepFile(fileName = \"big.step\") { usages.forEach { root(it) } }"
    return listOf(example.substringBefore("val bracket ="), helpers, tree.trimIndent(), end).joinToString("\n")
}

/** `kstep bom` (ADR-0212) in real processes, without OCCT. */
class CliBomIntegrationTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-bom-cli").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val example = javaClass.getResource("/hello-assembly.kstep.kts")!!.readText()
        File(workDir, "a.kstep.kts").writeText(example)

        afterSpec { workDir.deleteRecursively() }

        fun noAbsolutePath(vararg texts: String) {
            for (text in texts) text shouldNotContain workDir.name
        }

        fun leftovers(): List<String> = workDir.list().orEmpty().filter { it.endsWith(".tmp") }

        "the CSV goes to stdout, hints to stderr".config(timeout = limit) {
            val result = runner.run("bom", "a.kstep.kts")
            result.exitCode shouldBe 0
            result.stdout shouldContain
                "assembly,position,level,kind,part_number,name,quantity,quantity_total,material,mass_each_kg," +
                "mass_total_kg,mass_status,mass_reason,mass_known_total_kg,purchased_designation,supplier," +
                "order_number\r\n"
            result.stdout shouldContain "\"HSG-001\",\"1\",1,\"part\",\"BRK-001\",\"Bracket\",1,1,,,,\"missing\","
            result.stdout shouldContain "\"no_part_block\""
            result.stdout.endsWith("\r\n") shouldBe true
            result.stderr shouldContain "HSG-001: total mass incomplete: 2 part(s) without mass"
            noAbsolutePath(result.stdout, result.stderr)
        }

        "both file formats are written and two runs are byte equal".config(timeout = limit) {
            for (name in listOf("l.csv", "l.json")) {
                val first = runner.run("bom", "a.kstep.kts", "--out", name)
                first.exitCode shouldBe 0
                first.stdout shouldBe "Parts list written: $name\n"
                val bytes = File(workDir, name).readBytes()
                runner.run("bom", "a.kstep.kts", "--out", name).exitCode shouldBe 0
                File(workDir, name).readBytes().toList() shouldBe bytes.toList()
                noAbsolutePath(first.stdout, first.stderr, String(bytes))
            }
            File(workDir, "l.json").readText() shouldContain "\"schema\":\"bill-of-materials/0\""
            val totals = runner.run("bom", "a.kstep.kts", "--totals")
            totals.stdout shouldContain "assembly,part_number,name,quantity_total,"
            leftovers().shouldBeEmpty()
        }

        "declared revisions add a key and a column, unused parts alone do not".config(timeout = limit) {
            val revised =
                example
                    .replace("\"BRK-001-F\"", "\"=1+1\"")
                    .replace("\"HSG-001-F\"", "\";=x\"")
                    .replace(
                        "stepFile(fileName = \"hello-assembly.step\") {",
                        "stepFile(fileName = \"hello-assembly.step\") {\n    revision(bracketDefinition)\n" +
                            "    revision(housingDefinition)",
                    )
            File(workDir, "rev.kstep.kts").writeText(revised)

            val json = runner.run("bom", "rev.kstep.kts", "--format", "json")
            json.exitCode shouldBe 0
            // lines and totals carry the key, in the place right after the part number
            json.stdout shouldContain "\"partNumber\":\"BRK-001\",\"revision\":\"=1+1\",\"name\""
            json.stdout shouldContain "\"partNumber\":\"SCR-001\",\"revision\":null,\"name\""
            json.stdout shouldContain "\"partNumber\":\"HSG-001\",\"revision\":\";=x\""

            val csv = runner.run("bom", "rev.kstep.kts")
            csv.stdout shouldContain ",order_number,revision\r\n"
            csv.stdout shouldContain ",\"'=1+1\"\r\n"
            csv.stdout shouldContain ",\";'=x\"\r\n"
            val totals = runner.run("bom", "rev.kstep.kts", "--totals")
            totals.stdout shouldContain ",order_number,revision\r\n"
            totals.stdout shouldContain ",\"'=1+1\"\r\n"

            // without a revision nothing changes; a revision of an unused product alone does not show either
            val plain = runner.run("bom", "a.kstep.kts", "--format", "json")
            plain.stdout shouldNotContain "\"revision\""
            runner.run("bom", "a.kstep.kts").stdout shouldNotContain ",revision"
            val unused =
                example.replace(
                    "stepFile(fileName = \"hello-assembly.step\") {",
                    "val spare = productDefinition(\"SPR-D\") {\n" +
                        "    formation = productDefinitionFormation(\"B\") {\n" +
                        "        ofProduct = product(\"SPR\") { name = \"Spare\"; " +
                        "frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
                        "    }.getOrThrow()\n    frameOfReference = defCtx\n}.getOrThrow()\n" +
                        "stepFile(fileName = \"hello-assembly.step\") {\n    root(spare)\n    revision(spare)",
                )
            File(workDir, "unused.kstep.kts").writeText(unused)
            val spare = runner.run("bom", "unused.kstep.kts", "--format", "json")
            spare.exitCode shouldBe 0
            spare.stdout shouldContain "\"SPR\""
            spare.stdout shouldNotContain "\"revision\""
        }

        "a failing or exiting script writes nothing and keeps the old file".config(timeout = limit) {
            File(workDir, "keep.csv").writeText("old")
            File(workDir, "bad.kstep.kts").writeText("this is not kotlin(")
            File(workDir, "exit.kstep.kts").writeText("$example\nkotlin.system.exitProcess(0)\n")
            File(workDir, "throw.kstep.kts").writeText("error(\"boom\")\n")
            for (script in listOf("bad.kstep.kts", "exit.kstep.kts", "throw.kstep.kts", "absent.kstep.kts")) {
                val result = runner.run("bom", script, "--out", "keep.csv")
                result.exitCode shouldBe 1
                File(workDir, "keep.csv").readText() shouldBe "old"
                noAbsolutePath(result.stdout, result.stderr)
            }
            leftovers().shouldBeEmpty()
        }

        "a long name on many lines is KSTEP-B-005".config(timeout = limit) {
            // One part with a name of 100 000 characters below 100 sub-assemblies: 100 lines repeat it.
            val tree =
                """
                val screw = definition("SCREW", "n".repeat(100_000))
                repeat(100) {
                    val sub = definition("SUB-${'$'}it", "sub")
                    use("t${'$'}it", definition("TOP", "top"), sub)
                    use("s${'$'}it", sub, screw)
                }
                """
            File(workDir, "name.kstep.kts").writeText(bigScript(example, tree))
            File(workDir, "keep.csv").writeText("old")
            for (options in listOf(emptyList(), listOf("--format", "json"))) {
                val result = runner.run("bom", "name.kstep.kts", *options.toTypedArray())
                result.exitCode shouldBe 1
                result.stdout shouldBe ""
                result.stderr shouldContain "kstep bom: KSTEP-B-005"
            }
            val result = runner.run("bom", "name.kstep.kts", "--out", "keep.csv")
            result.exitCode shouldBe 1
            result.stderr shouldContain "kstep bom: KSTEP-B-005"
            File(workDir, "keep.csv").readText() shouldBe "old"
            leftovers().shouldBeEmpty()
        }

        "a long top part number counts on every CSV row, once in JSON".config(timeout = limit) {
            // 2 000 000 characters on 400 rows: the text must be refused before it is built, it would not fit the heap.
            val tree =
                """
                val top = definition("T".repeat(2_000_000), "top")
                repeat(400) { use("u${'$'}it", top, definition("P-${'$'}it", "part")) }
                """
            File(workDir, "top.kstep.kts").writeText(bigScript(example, tree))
            File(workDir, "keep.csv").writeText("old")
            for (options in listOf(emptyList(), listOf("--totals"))) {
                val result =
                    runner.run(
                        "bom",
                        "top.kstep.kts",
                        "--out",
                        "keep.csv",
                        *options.toTypedArray(),
                        jvmArgs = listOf("-Xmx512m"),
                    )
                result.exitCode shouldBe 1
                result.stdout shouldBe ""
                result.stderr shouldContain "kstep bom: KSTEP-B-005"
                File(workDir, "keep.csv").readText() shouldBe "old"
            }
            val json = runner.run("bom", "top.kstep.kts", "--out", "top.json")
            json.exitCode shouldBe 0
            (File(workDir, "top.json").length() < 8 * 1024 * 1024) shouldBe true
            leftovers().shouldBeEmpty()
        }

        "a script without an assembly is KSTEP-B-001".config(timeout = limit) {
            File(workDir, "none.kstep.kts").writeText("stepFile(fileName = \"n.step\") { }\n")
            val result = runner.run("bom", "none.kstep.kts")
            result.exitCode shouldBe 1
            result.stdout shouldBe ""
            result.stderr shouldContain "kstep bom: KSTEP-B-001"
        }

        "the script and an input file are never overwritten".config(timeout = limit) {
            File(workDir, "data.csv").writeText("data")
            File(workDir, "in.kstep.kts").writeText("val data = readInput(\"data.csv\")\n$example")
            val result = runner.run("bom", "in.kstep.kts", "--out", "data.csv")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-B-006"
            File(workDir, "data.csv").readText() shouldBe "data"

            // The script itself does not end in .csv, so only a link could name it; a usage error.
            runner.run("bom", "a.kstep.kts", "--out", "a.kstep.kts").exitCode shouldBe 2
            noAbsolutePath(result.stdout, result.stderr)
        }

        "a usage error ends with exit 2 and an empty stdout".config(timeout = limit) {
            val result = runner.run("bom", "a.kstep.kts", "--format", "xml")
            result.exitCode shouldBe 2
            result.stdout shouldBe ""
        }
    })
