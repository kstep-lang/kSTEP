package dev.kstep.tests

import dev.kstep.cli.McpScriptRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerParameterTools
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFallbackReasons
import dev.kstep.preview.RenderFormat
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleStatus
import dev.kstep.script.ExpectationValue
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.StandardValueFiles
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

// A box whose edge `d` comes from the invented package: the value decides the geometry.
private fun boxScript(extra: String = "") =
    """
    |stepFile(fileName = "b.step") {
    |${standards(VALUES_USE)}
    |part("BOX", "box") {
    |val d by param(${standardCall()}, range = 5.0..20.0)
    |result(OcctKernel.makeBox(d, 10.0, 10.0))
    |$extra
    |}
    |export { step("b.step")
    |stl("b.stl") }
    |}
    """.trimMargin() + "\n"

private const val PREVIEW_PARTS =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun pd(id: String): ProductDefinition {
        val p = product(id) { name = "part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation("${'$'}id-F") { ofProduct = p }.getOrThrow()
        return productDefinition("${'$'}id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
        nextAssemblyUsageOccurrence(id) {
            name = id
            relatingProductDefinition = parent
            relatedProductDefinition = child
        }.getOrThrow()
    """

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(root: Path): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerParameterTools(server, McpScriptRunner(), root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "standard-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/** ADR-0203 with real geometry. */
@OptIn(ExperimentalMcpApi::class)
class OcctStandardParamTest :
    StringSpec({
        val limit = 180.seconds
        val available = OcctKernel.availability() is OcctAvailability.Available
        val workDir = Files.createTempDirectory("kstep-occt-values").toFile()
        File(workDir, "rules").mkdirs()
        File(workDir, VALUES_FILE).writeText(valuesRulePackage())
        File(workDir, "box.kstep.kts").writeText(boxScript())
        val cli = CliProcessRunner(workDir)
        val day = LocalDate.of(2026, 6, 1)

        afterSpec { workDir.deleteRecursively() }

        fun eval(
            source: String,
            parameters: Map<String, Double> = emptyMap(),
        ) = KStepScriptHost
            .evalRecording(source, "box.kstep.kts", workDir, parameters, day)
            .outcome
            .shouldBeInstanceOf<KStepScriptOutcome.Success>()
            .model

        "the table value decides the geometry, an override deviates".config(enabled = available, timeout = limit) {
            val standard = eval(boxScript())
            val overridden = eval(boxScript(), mapOf("BOX.d" to 15.0))
            try {
                standard.shapes
                    .single()
                    .shape.measurement.volume shouldBe (1250.0 plusOrMinus 1e-6)
                overridden.shapes
                    .single()
                    .shape.measurement.volume shouldBe (1500.0 plusOrMinus 1e-6)
                standard.ruleResults.none { it.rule.startsWith("kstep#standardDeviation/") } shouldBe true
                val deviation = overridden.ruleResults.single { it.rule == "kstep#standardDeviation/1" }
                deviation.status shouldBe RuleStatus.VIOLATED
                deviation.subject.id shouldBe "BOX.d"
                overridden.parameters.single().deviates shouldBe true
            } finally {
                (standard.shapes + overridden.shapes).forEach { it.shape.close() }
            }
        }

        "export --set reports the deviation in text and JSON".config(enabled = available, timeout = limit) {
            val text = cli.run("export", "box.kstep.kts", "--out", "box.step", "--set", "BOX.d=15")
            text.exitCode shouldBe 0
            text.stdout shouldContain
                "Deviation: BOX.d = 15.0 mm, standard 12.5 mm from demo-values@2026-03#demo-holes"
            val json =
                cli.run("export", "box.kstep.kts", "--out", "box.step", "--set", "BOX.d=15", "--output", "json")
            val standards = Json.parseToJsonElement(json.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["deviationCount"]!!.jsonPrimitive.content shouldBe "1"
            standards["deviations"]!!
                .jsonArray
                .single()
                .jsonObject["key"]!!
                .jsonPrimitive.content shouldBe "BOX.d"
        }

        "export --target reports the deviation of the first evaluation".config(enabled = available, timeout = limit) {
            File(workDir, "out").mkdirs()
            val result =
                cli.run(
                    "export",
                    "box.kstep.kts",
                    "--all-targets",
                    "--out-dir",
                    "out",
                    "--set",
                    "BOX.d=15",
                    "--force",
                    "--output",
                    "json",
                )
            result.exitCode shouldBe 0
            val standards = Json.parseToJsonElement(result.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["deviationCount"]!!.jsonPrimitive.content shouldBe "1"
            val text =
                cli.run("export", "box.kstep.kts", "--all-targets", "--out-dir", "out", "--set", "BOX.d=15", "--force")
            text.stdout shouldContain "Deviation: BOX.d = 15.0 mm"
        }

        "set_parameters shows deviates and deviatesFromStandard".config(enabled = available, timeout = limit) {
            val client = clientFor(workDir.toPath())
            val arguments =
                JsonObject(
                    mapOf(
                        "script" to JsonPrimitive("box.kstep.kts"),
                        "values" to JsonObject(mapOf("BOX.d" to JsonPrimitive(15))),
                    ),
                )
            val answer = client.callTool("set_parameters", arguments) as CallToolResult
            val content = answer.structuredContent!!
            content["changed"]!!
                .jsonArray
                .single()
                .jsonObject["deviatesFromStandard"]!!
                .jsonPrimitive.content shouldBe "true"
            val parameter =
                content["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject["parameters"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            parameter["deviates"]!!.jsonPrimitive.content shouldBe "true"
            parameter["standard"]!!.jsonObject["package"]!!.jsonPrimitive.content shouldBe "demo-values"
            (answer.content.single() as TextContent).text!! shouldContain "DEVIATES"
            client.close()
        }

        // ADR-0205: the planning evaluation and the one of each mesh target get the same values.
        "export --target with a skeleton and a values file withholds the value".config(
            enabled = available,
            timeout = limit,
        ) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val valuesFile = tempValuesFile()
            try {
                File(workDir, "skeleton.kstep.kts").writeText(
                    boxScript()
                        .replace(VALUES_USE, SKELETON_USE)
                        .replace(standardCall(), skeletonCall())
                        .replace("5.0..20.0", "5.0..100.0"),
                )
                File(workDir, "out-skeleton").mkdirs()
                val common =
                    arrayOf(
                        "export",
                        "skeleton.kstep.kts",
                        "--all-targets",
                        "--out-dir",
                        "out-skeleton",
                        "--standard-values",
                        valuesFile.absolutePath,
                        "--set",
                        "BOX.d=15",
                        "--force",
                    )
                val text = cli.run(*common)
                text.exitCode shouldBe 0
                text.stdout shouldContain "value withheld"
                requireNoValueLeak(text.stdout + text.stderr)
                val json = cli.run(*common, "--output", "json")
                json.exitCode shouldBe 0
                val standards = Json.parseToJsonElement(json.stdout.trim()).jsonObject["standards"]!!.jsonObject
                standards["deviationCount"]!!.jsonPrimitive.content shouldBe "1"
                requireNoValueLeak(json.stdout + json.stderr)
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "a value used as the limit or bound of a check is withheld from the results".config(
            enabled = available,
            timeout = limit,
        ) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val valuesFile = tempValuesFile()
            try {
                val values = StandardValueFiles.load(listOf(valuesFile.toPath()))
                val inRange = LocalDate.of(2026, 6, 1)

                fun outcome(body: String): KStepScriptOutcome {
                    val source =
                        "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) +
                            "\nval d = ${skeletonCall()}.value\n$body\n}\n"
                    return KStepScriptHost
                        .evalRecording(source, "v.kstep.kts", workDir, emptyMap(), inRange, values)
                        .outcome
                }
                val results =
                    outcome(
                        "part(\"PLT-001\", \"plate \$d\") {\n" +
                            "requirement(\"R1\", \"small\") { volume() lessOrEqual d }\n" +
                            "requirement(\"R2\", \"big\") { volume() greaterOrEqual d }\n" +
                            "result(dev.kstep.geometry.OcctKernel.makeBox(1.0, 1.0, 1.0))\n}",
                    ).shouldBeInstanceOf<KStepScriptOutcome.Success>().model.ruleResults
                for (id in listOf("local#R1", "local#R2")) {
                    val result = results.single { it.rule == id }
                    result.measurement shouldBe Measurement.Redacted("mm3")
                    requireNoValueLeak(result.toString())
                }
                results.single { it.rule == "local#R2" }.reason!! shouldContain "required at least (withheld)"

                val error =
                    outcome(
                        "expectShape(dev.kstep.geometry.OcctKernel.makeBox(10.0, 10.0, 10.0), \"box\") " +
                            "{ volumeBetween(d, 80.0) }",
                    ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.expectations!!.single().expected shouldBe ExpectationValue.Withheld
                requireNoValueLeak(error.message)
                requireNoValueLeak(error.expectations.toString())
                requireNoValueLeak(error.ruleResults.toString())
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "a withheld bound is not written by export, render or verify".config(
            enabled = available,
            timeout = limit,
        ) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val valuesFile = tempValuesFile()
            try {
                val bound = "val d = ${skeletonCall()}.value"

                fun script(body: String) =
                    "stepFile(fileName = \"b.step\") {\n" + standards(SKELETON_USE) + "\n$bound\n$body\n}\n"
                File(workDir, "expect.kstep.kts").writeText(
                    script(
                        "expectShape(dev.kstep.geometry.OcctKernel.makeBox(10.0, 10.0, 10.0), \"box\") " +
                            "{ volumeBetween(d, 80.0) }",
                    ),
                )
                val values = arrayOf("--standard-values", valuesFile.absolutePath)
                for (command in listOf("export", "render")) {
                    val result = cli.run(command, "expect.kstep.kts", *values, "--output", "json")
                    result.exitCode shouldNotBe 0
                    result.stdout shouldContain "\"redacted\":true"
                    requireNoValueLeak(result.stdout + result.stderr)
                }
                File(workDir, "required.kstep.kts").writeText(
                    script(
                        "part(\"PLT-001\", \"plate\") {\n" +
                            "requirement(\"R\", \"big\") { volume() greaterOrEqual d }\n" +
                            "result(dev.kstep.geometry.OcctKernel.makeBox(1.0, 1.0, 1.0))\n}",
                    ),
                )
                val verify =
                    cli.run("verify", "required.kstep.kts", *values, "--as-of", "2026-06-01", "--out", "required.json")
                val report = File(workDir, "required.json").readText()
                report shouldContain "\"redacted\": true"
                requireNoValueLeak(verify.stdout + verify.stderr + report)
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "export does not write a value through a part or material name".config(
            enabled = available,
            timeout = limit,
        ) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val valuesFile = tempValuesFile()
            try {
                File(workDir, "names.kstep.kts").writeText(
                    "stepFile(fileName = \"b.step\") {\n" + standards(SKELETON_USE) +
                        "\nval d = ${skeletonCall()}.value\n" +
                        "part(\"PL\", \"plate \$d\") {\n" +
                        "material(\"steel \$d\", 7850.0)\n" +
                        "purchased(\"bolt \$d\", supplier = \"maker \$d\", orderNumber = \"no \$d\")\n" +
                        "result(dev.kstep.geometry.OcctKernel.makeBox(1.0, 1.0, 1.0))\n}\n}\n",
                )
                val common =
                    arrayOf(
                        "export",
                        "names.kstep.kts",
                        "--out",
                        "names.step",
                        "--measure",
                        "--standard-values",
                        valuesFile.absolutePath,
                    )
                val text = cli.run(*common)
                val json = cli.run(*common, "--output", "json")

                for (result in listOf(text, json)) {
                    result.exitCode shouldBe 0
                    requireNoValueLeak(result.stdout + result.stderr)
                }
                text.stdout shouldContain "material 'steel (withheld)'"
                val document = Json.parseToJsonElement(json.stdout.trim()).jsonObject
                val part = document["parts"]!!.jsonArray.single().jsonObject
                part["name"]!!.jsonPrimitive.content shouldBe "plate (withheld)"
                part["material"]!!.jsonObject["name"]!!.jsonPrimitive.content shouldBe "steel (withheld)"

                // ADR-0213: the model of the host holds no raw purchase text either.
                val model =
                    KStepScriptHost
                        .eval(
                            File(workDir, "names.kstep.kts"),
                            standardValues = StandardValueFiles.load(listOf(valuesFile.toPath())),
                        ).shouldBeInstanceOf<KStepScriptOutcome.Success>()
                        .model
                try {
                    model.parts.single().purchased shouldBe
                        PurchaseInfo("bolt (withheld)", "maker (withheld)", "no (withheld)")
                } finally {
                    model.shapes.forEach { it.shape.close() }
                }
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        // ADR-0206: B2 of the skeleton is entered, not verified.
        "expectShape and requirements keep their checks around a missing value".config(
            enabled = available,
            timeout = limit,
        ) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val valuesFile = tempValuesFile()
            try {
                val values = StandardValueFiles.load(listOf(valuesFile.toPath()))
                val inRange = LocalDate.of(2026, 6, 1)
                val missing = "${skeletonCall(size = "B2")}.value"
                val box = "dev.kstep.geometry.OcctKernel.makeBox(10.0, 10.0, 10.0)"

                fun outcome(body: String) =
                    KStepScriptHost
                        .evalRecording(
                            "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n$body\n}\n",
                            "v.kstep.kts",
                            workDir,
                            emptyMap(),
                            inRange,
                            values,
                        ).outcome

                val model =
                    outcome("expectShape($box, \"box\") { volumeBetween(900.0, 1100.0)\nareaBetween($missing, 1e9) }")
                        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                        .model
                model.expectationsChecked shouldBe 1
                val status = model.ruleResults.associate { it.rule to it.status }
                status["local#expectShape/1/volume_between"] shouldBe RuleStatus.SATISFIED
                status["local#expectShape/1/standard_value"] shouldBe RuleStatus.NOT_CHECKED

                val failed =
                    outcome("expectShape($box, \"box\") { volumeBetween(1.0, 2.0)\nareaBetween($missing, 1e9) }")
                        .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                val after = failed.ruleResults!!.associate { it.rule to it.status }
                after["local#expectShape/1/volume_between"] shouldBe RuleStatus.VIOLATED
                after["local#expectShape/1/standard_value"] shouldBe RuleStatus.NOT_CHECKED

                val part =
                    outcome(
                        "part(\"PL\", \"plate\") {\n" +
                            "requirement(\"R\", \"t\") { volume() lessOrEqual $missing }\n" +
                            "requirement(\"S\", \"t\") { volume() lessOrEqual 2000.0 }\n" +
                            "result($box)\n}",
                    ).shouldBeInstanceOf<KStepScriptOutcome.Success>().model.ruleResults.associate {
                        it.rule to
                            it.status
                    }
                part["local#R"] shouldBe RuleStatus.NOT_CHECKED
                part["local#S"] shouldBe RuleStatus.SATISFIED
                part["kstep#missingStandardValue/1"] shouldBe RuleStatus.NOT_CHECKED
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        // ADR-0210: notices, warnings and errors of `kstep render` show no number of a values file.
        fun preview(
            body: String,
            values: File,
            format: RenderFormat = RenderFormat.TEXT,
        ): PreviewOutcome.Rendered {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val source =
                "stepFile(fileName = \"r.step\") {\n" + standards(SKELETON_USE) + "\n" +
                    "val d = ${skeletonCall()}.value\n" + PREVIEW_PARTS + body + "\n}\n"
            return PreviewRenderer
                .render(
                    PreviewRequest(
                        source = PreviewSource.BufferScript(source, "r.kstep.kts", workDir),
                        format = format,
                        standardValues = StandardValueFiles.load(listOf(values.toPath())),
                    ),
                ).shouldBeInstanceOf<PreviewOutcome.Rendered>()
        }

        "a render notice that quotes a value is cleaned".config(enabled = available, timeout = limit) {
            val valuesFile = tempValuesFile()
            try {
                // Two shapes on one definition: the notice names the id, which the script built from the value.
                val outcome =
                    preview(
                        "val top = pd(\"TOP\")\nval b = pd(\"B-\$d\")\nroot(usage(\"U\", top, b))\n" +
                            "shape(b, OcctKernel.makeBox(1.0, 1.0, 1.0))\n" +
                            "shape(b, OcctKernel.makeBox(2.0, 2.0, 2.0))",
                        valuesFile,
                    )
                outcome.fallbackReason shouldBe RenderFallbackReasons.PLACEMENT_INVALID
                val shown = outcome.noticeLines.joinToString("\n")
                shown shouldContain "product definition 'B-(withheld)-D'"
                requireNoValueLeak(shown)
                requireNoValueLeak(outcome.bytes.toString(Charsets.UTF_8))
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "a render warning that quotes a value is cleaned".config(enabled = available, timeout = limit) {
            val valuesFile = wholeValuesFile()
            try {
                val outcome =
                    preview(
                        "val b = pd(\"B\")\nroot(b)\n" +
                            "shape(dev.kstep.shape.ShapeAssignment(b, OcctKernel.makeBox(1.0, 1.0, 1.0), \"\", " +
                            "ShapeStyle(faces = listOf(FaceStyle(d.toInt(), StepColour.rgb(1.0, 0.0, 0.0))))))",
                        valuesFile,
                        RenderFormat.SVG,
                    )
                outcome.warnings.single() shouldContain "face style index (withheld) is outside the shape's 6 faces"
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "a refused mesh export does not quote a value".config(enabled = available, timeout = limit) {
            val valuesFile = tempValuesFile()
            try {
                val refused =
                    shouldThrow<IllegalArgumentException> {
                        preview(
                            // Repeated moves put the mesh beyond the coordinate limit of 3MF (1e9 mm).
                            "val b = pd(\"B-\$d\")\nroot(b)\nvar s = OcctKernel.makeBox(1000.0, 1000.0, 1000.0)\n" +
                                "repeat(200) { s = OcctKernel.translate(s, 1.0e7, 0.0, 0.0) }\nshape(b, s)",
                            valuesFile,
                            RenderFormat.THREE_MF,
                        )
                    }
                refused.message!! shouldContain "in part '"
                refused.message!! shouldContain "(withheld)"
                refused.cause.shouldBeNull()
                requireNoValueLeak(refused.message!!)
            } finally {
                valuesFile.parentFile.deleteRecursively()
            }
        }

        "verify with a fulfilled requirement still passes".config(enabled = available, timeout = limit) {
            val requirement = "requirement(\"R\", \"small\") { volume() lessOrEqual 2000.0 }"
            File(workDir, "verify.kstep.kts").writeText(boxScript(requirement))
            val result = cli.run("verify", "verify.kstep.kts", "--as-of", "2026-06-01")
            result.exitCode shouldBe 0
            result.stdout shouldContain "kstep#standardValue/1"
        }
    })
