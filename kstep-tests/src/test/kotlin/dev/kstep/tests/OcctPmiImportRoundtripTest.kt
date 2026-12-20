package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.importer.ImportedPmi
import dev.kstep.shape.importer.ImportedPmiStatus
import dev.kstep.shape.importer.StepImportOptions
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiRead
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val IMPORT_PRELUDE =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation("${'$'}id-F") { ofProduct = p }.getOrThrow()
        return productDefinition("${'$'}id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
"""

private const val PLATE =
    "val plate = part(\"PL\")\nroot(plate)\n" +
        "shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), " +
        "OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))\n"

private const val ALL_PMI =
    "pmi(plate) {\n" +
        "datum(\"A\", Faces.atMin(Direction3.Z))\n" +
        "datum(\"B\", Faces.atMin(Direction3.X))\n" +
        "datum(\"C\", Faces.atMin(Direction3.Y))\n" +
        "distance(Faces.atMin(Direction3.Z), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)\n" +
        "diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.05, minus = 0.05)\n" +
        "width(Faces.atMin(Direction3.X), Faces.atMax(Direction3.X), plus = 0.1, minus = 0.1)\n" +
        "flatness(Faces.atMin(Direction3.Z), zone = 0.05)\n" +
        "cylindricity(Faces.ofType(FaceKind.CYLINDER), zone = 0.02)\n" +
        "parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf(\"A\"))\n" +
        "position(Faces.ofType(FaceKind.CYLINDER), zone = 0.1, datums = listOf(\"A\", \"B\", \"C\"))\n" +
        "}\n"

/**
 * PMI read back by `kstep import` (ADR-0164, wave 6f) with real OCCT: script -> export -> import. The class name carries
 * `Occt` so the CI skip guard covers it; no case skips on purpose, so no case needs a skip marker.
 */
class OcctPmiImportRoundtripTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val workDir = File("build/pmi-import-roundtrip").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)

        fun export(body: String): String {
            val outcome =
                KStepScriptHost.eval(
                    "import dev.kstep.geometry.feature.*\n$IMPORT_PRELUDE\n" +
                        "stepFile(fileName = \"s.step\", timestamp = \"2026-01-01T00:00:00\") {\n$body\n}\n",
                )
            outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>()
            val model = (outcome as KStepScriptOutcome.Success).model
            return Ap242ShapeExporter.export(
                model.header,
                model.roots,
                model.shapes,
                model.placements,
                model.usageStyles,
                model.sketches,
                model.pmi,
            )
        }

        fun <T> import(
            text: String,
            block: (dev.kstep.shape.importer.ImportedStepModel) -> T,
        ): T {
            val result =
                StepImporter.read(
                    text.toByteArray(Charsets.ISO_8859_1),
                    StepImportOptions(timeout = Duration.ofSeconds(120)),
                )
            result.shouldBeInstanceOf<StepImportResult.Success>()
            return (result as StepImportResult.Success).model.use(block)
        }

        fun ImportedPmi.read() = items.map { it.item }

        "a plate with every PMI kind reads back exactly what the file holds".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text = export(PLATE + ALL_PMI)
            val expected = Ap242Pmi.read(text)
            import(text) { model ->
                val pmi = model.pmi!!
                pmi.status shouldBe ImportedPmiStatus.READ
                pmi.unrecognised shouldBe 0
                pmi.truncated shouldBe false
                pmi.read().map { it.toString() }.sorted() shouldContainExactly expected.map { it.toString() }.sorted()
                pmi.items.forEach { it.partIndex shouldBe 0 }
                pmi
                    .read()
                    .filterIsInstance<PmiRead.Datum>()
                    .map { it.label }
                    .sorted() shouldBe listOf("A", "B", "C")
                val distance = pmi.read().filterIsInstance<PmiRead.LinearDistance>().single()
                distance.nominal shouldBe (10.0 plusOrMinus 1e-9)
                distance.lower shouldBe (-0.1 plusOrMinus 1e-9)
                distance.upper shouldBe (0.1 plusOrMinus 1e-9)
                val sizes = pmi.read().filterIsInstance<PmiRead.Size>()
                sizes.single { it.faceIds.size == 1 }.nominal shouldBe (8.0 plusOrMinus 1e-9)
                pmi
                    .read()
                    .filterIsInstance<PmiRead.DatumTolerance>()
                    .single { it.datums.size == 3 }
                    .datums shouldBe
                    listOf("A", "B", "C")
                model.warnings.none { it.contains("ignored (not imported): pmi") } shouldBe true
                model.warnings.none { it.contains("not recognised") } shouldBe true
            }
        }

        "a file without PMI reads as READ with no items and no PMI warning".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            import(export(PLATE)) { model ->
                val pmi = model.pmi!!
                pmi.status shouldBe ImportedPmiStatus.READ
                pmi.items shouldHaveSize 0
                model.warnings.none { it.contains("pmi", ignoreCase = true) } shouldBe true
            }
        }

        "foreign PMI instances are counted, warned about, and never stop the import".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text = export(PLATE + ALL_PMI)
            val used = Regex("(?m)^#(\\d+)\\s*=").findAll(text).maxOf { it.groupValues[1].toInt() }
            val extra =
                "#${used + 1}=ANGULARITY_TOLERANCE('','',#1,#1,());\n" +
                    "#${used + 2}=DIMENSIONAL_LOCATION('curve length','',#1,#1);\n"
            val cut = text.lastIndexOf("ENDSEC;")
            val tampered = text.substring(0, cut) + extra + text.substring(cut)
            val expected = Ap242Pmi.read(text)
            import(tampered) { model ->
                val pmi = model.pmi!!
                pmi.status shouldBe ImportedPmiStatus.READ
                pmi.unrecognised shouldBe 2
                pmi.read() shouldHaveSize expected.size
                model.warnings shouldContain
                    "2 PMI items not recognised (only the AP242 layout kSTEP writes, in millimetres, is read), ignored"
            }
        }

        "in an assembly the items are read without a part index".config(enabled = available, timeout = 120.seconds) {
            val text =
                export(
                    """
                    val housing = part("HSG")
                    val pin = part("PIN")
                    root(
                        nextAssemblyUsageOccurrence("NAUO-1") {
                            name = "housing to pin"
                            relatingProductDefinition = housing
                            relatedProductDefinition = pin
                            referenceDesignator = "RD-1"
                        }.getOrThrow(),
                    )
                    shape(housing, OcctKernel.makeBox(50.0, 40.0, 30.0))
                    shape(pin, OcctKernel.makeCylinder(3.0, 12.0))
                    pmi(pin) {
                        datum("A", Faces.atMin(Direction3.Z))
                        perpendicularity(Faces.ofType(FaceKind.CYLINDER), zone = 0.01, datums = listOf("A"))
                    }
                    """.trimIndent(),
                )
            import(text) { model ->
                val pmi = model.pmi!!
                pmi.status shouldBe ImportedPmiStatus.READ
                pmi.items shouldHaveSize 2
                pmi.items.forEach { it.partIndex shouldBe null }
            }
        }

        "kstep import prints the PMI through the worker, in JSON and in text".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            val file = File(workDir, "plate.step")
            file.writeBytes(export(PLATE + ALL_PMI).toByteArray(Charsets.ISO_8859_1))
            val json = runner.run("import", file.name, "--output", "json")
            json.exitCode shouldBe 0
            val pmi = Json.parseToJsonElement(json.stdout.trim()).jsonObject["pmi"]!!.jsonObject
            pmi["status"]!!.jsonPrimitive.content shouldBe "read"
            val kinds = pmi["items"]!!.jsonArray.map { it.jsonObject["kind"]!!.jsonPrimitive.content }
            kinds shouldContain "datum"
            kinds shouldContain "linearDistance"
            kinds shouldContain "diameter"
            kinds shouldContain "width"
            kinds shouldContain "flatness"
            kinds shouldContain "cylindricity"
            kinds shouldContain "parallelism"
            kinds shouldContain "position"
            val text = runner.run("import", file.name)
            text.exitCode shouldBe 0
            text.stdout shouldContain "PMI: 10 items"
            text.stdout shouldContain "datum A  face #"
            text.stdout shouldNotContain "ignored (not imported): pmi"
        }
    })
