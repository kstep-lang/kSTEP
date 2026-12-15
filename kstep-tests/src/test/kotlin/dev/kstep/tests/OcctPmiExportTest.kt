package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf

private val PRELUDE =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation("${'$'}id-F") { ofProduct = p }.getOrThrow()
        return productDefinition("${'$'}id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    """.trimIndent()

private const val FIXED_STAMP = "timestamp = \"2026-01-01T00:00:00\""

private const val PLATE_PMI =
    """
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        datum("B", Faces.atMin(Direction3.X))
        distance(from = Faces.atMin(Direction3.Z), to = Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)
    }
    """

/**
 * Semantic PMI (ADR-0164, wave 6a) end to end with real OCCT: script -> export -> read back, plus a geometric check of
 * the faces the PMI points at. The class name carries `Occt` so the CI guard that forbids silent skips covers it.
 */
class OcctPmiExportTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun eval(body: String): KStepScriptOutcome =
            KStepScriptHost.eval("$PRELUDE\nstepFile(fileName = \"s.step\", $FIXED_STAMP) {\n$body\n}\n")

        fun export(body: String): String {
            val outcome = eval(body)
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

        fun failure(body: String): KStepScriptOutcome.RuntimeError {
            val outcome = eval(body)
            outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            return outcome as KStepScriptOutcome.RuntimeError
        }

        val plateBody = { extra: String, pmi: String ->
            """
            val plate = part("PL")
            root(plate)
            shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
            $extra
            $pmi
            """.trimIndent()
        }

        // (axis z, location z) of the PLANE below the ADVANCED_FACE #faceId
        fun planeOfFace(
            text: String,
            faceId: Int,
        ): Pair<DoubleArray, DoubleArray> {
            val byId =
                Part21Reader
                    .readRawDocument(
                        text,
                        Part21ReadMode.TOLERANT,
                        Part21ReadLimits.DEFAULT,
                    ).instances
                    .associateBy {
                        it.id
                    }
            val face = byId.getValue(faceId) as Part21SimpleInstance
            face.entityName shouldBe "ADVANCED_FACE"
            val plane = byId.getValue((face.args[2] as Part21Value.Ref).id) as Part21SimpleInstance
            plane.entityName shouldBe "PLANE"
            val placement = byId.getValue((plane.args[1] as Part21Value.Ref).id) as Part21SimpleInstance

            fun vec(v: Part21Value): DoubleArray {
                val p = byId.getValue((v as Part21Value.Ref).id) as Part21SimpleInstance
                return (p.args[1] as Part21Value.ListValue)
                    .items
                    .map { (it as Part21Value.Num).lexeme.toDouble() }
                    .toDoubleArray()
            }
            return vec(placement.args[2]) to vec(placement.args[1])
        }

        fun checkPlate(text: String) {
            val read = Ap242Pmi.read(text)
            val datums = read.filterIsInstance<PmiRead.Datum>()
            datums.map { it.label } shouldContainExactlyInAnyOrder listOf("A", "B")
            val a = datums.single { it.label == "A" }
            val (axisA, locA) = planeOfFace(text, a.faceId)
            axisA[2] shouldBe (1.0 plusOrMinus 1e-9) // plane of the bottom face is horizontal ...
            locA[2] shouldBe (0.0 plusOrMinus 1e-9) // ... and sits at z = 0
            val b = datums.single { it.label == "B" }
            val (axisB, locB) = planeOfFace(text, b.faceId)
            Math.abs(axisB[0]) shouldBe (1.0 plusOrMinus 1e-9)
            locB[0] shouldBe (0.0 plusOrMinus 1e-9)
            val distance = read.filterIsInstance<PmiRead.LinearDistance>().single()
            distance.nominal shouldBe (10.0 plusOrMinus 1e-9)
            distance.lower shouldBe (-0.1 plusOrMinus 1e-12)
            distance.upper shouldBe (0.1 plusOrMinus 1e-12)
            planeOfFace(text, distance.fromFaceId).second[2] shouldBe (0.0 plusOrMinus 1e-9)
            planeOfFace(text, distance.toFaceId).second[2] shouldBe (10.0 plusOrMinus 1e-9)
        }

        "a plate with two datums and a distance writes PMI that points at the right planes".config(
            enabled = available,
        ) {
            checkPlate(export(plateBody("", PLATE_PMI)))
        }

        "the same PMI is correct when a face colour takes the styled write path".config(enabled = available) {
            val text =
                export(
                    plateBody(
                        "styleFaces(plate, Faces.atMax(Direction3.Z), colour = StepColour.rgb(0.0, 0.0, 1.0), expected = 1)",
                        PLATE_PMI,
                    ),
                )
            text shouldContain "STYLED_ITEM"
            checkPlate(text)
        }

        "a file without PMI is the byte-identical prefix of the same file with PMI".config(enabled = available) {
            val plain = export(plateBody("", ""))
            val withPmi = export(plateBody("", PLATE_PMI))
            val cut = plain.lastIndexOf("ENDSEC;")
            withPmi shouldStartWith plain.substring(0, cut)
            withPmi shouldContain "DATUM_FEATURE"
            plain.contains("DATUM") shouldBe false
        }

        "the distance and the datums follow the geometry when a dimension changes".config(enabled = available) {
            val text =
                export(
                    """
                    val plate = part("PL")
                    root(plate)
                    shape(plate, OcctKernel.makeBox(60.0, 30.0, 25.0))
                    pmi(plate) {
                        datum("A", Faces.atMin(Direction3.Z))
                        distance(from = Faces.atMin(Direction3.Z), to = Faces.atMax(Direction3.Z), plus = 0.2, minus = 0.0)
                    }
                    """.trimIndent(),
                )
            val read = Ap242Pmi.read(text)
            val d = read.filterIsInstance<PmiRead.LinearDistance>().single()
            d.nominal shouldBe (25.0 plusOrMinus 1e-9)
            d.upper shouldBe (0.2 plusOrMinus 1e-12)
            d.lower shouldBe (0.0 plusOrMinus 1e-12)
            planeOfFace(text, d.toFaceId).second[2] shouldBe (25.0 plusOrMinus 1e-9)
        }

        "PMI of one part of an assembly writes once with correct ids behind the other part".config(
            enabled = available,
        ) {
            val text =
                export(
                    """
                    val housing = part("HSG")
                    val bracket = part("BRK")
                    root(
                        nextAssemblyUsageOccurrence("NAUO-1") {
                            name = "housing to bracket"
                            relatingProductDefinition = housing
                            relatedProductDefinition = bracket
                            referenceDesignator = "RD-1"
                        }.getOrThrow(),
                    )
                    shape(housing, OcctKernel.makeBox(50.0, 40.0, 30.0))
                    shape(bracket, OcctKernel.makeBox(10.0, 20.0, 5.0))
                    pmi(bracket) {
                        datum("C", Faces.atMax(Direction3.Z))
                        distance(from = Faces.atMin(Direction3.X), to = Faces.atMax(Direction3.X), plus = 0.05, minus = 0.05)
                    }
                    """.trimIndent(),
                )
            val read = Ap242Pmi.read(text)
            read.size shouldBe 2
            val datum = read.filterIsInstance<PmiRead.Datum>().single()
            datum.label shouldBe "C"
            // the bracket (5 mm high), not the housing
            planeOfFace(text, datum.faceId).second[2] shouldBe (5.0 plusOrMinus 1e-9)
            read.filterIsInstance<PmiRead.LinearDistance>().single().nominal shouldBe (10.0 plusOrMinus 1e-9)
            Regex("DATUM\\(").findAll(text).count() shouldBe 1
        }

        "an ambiguous face selector is refused with KSTEP-S-011 and no PMI is written".config(enabled = available) {
            val err =
                failure(
                    plateBody(
                        "",
                        "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z) or Faces.atMax(Direction3.Z)) }",
                    ),
                )
            err.code shouldBe KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED
        }

        "a datum on a cylinder face is refused with KSTEP-S-019".config(enabled = available) {
            val err =
                failure(
                    """
                    val pin = part("PIN")
                    root(pin)
                    shape(pin, OcctKernel.makeCylinder(5.0, 20.0))
                    pmi(pin) { datum("A", Faces.ofType(FaceKind.CYLINDER)) }
                    """.trimIndent(),
                )
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "a distance between non parallel faces is refused with KSTEP-S-019".config(enabled = available) {
            val err =
                failure(
                    plateBody(
                        "",
                        "pmi(plate) { distance(Faces.atMin(Direction3.Z), Faces.atMin(Direction3.X), plus = 0.1, minus = 0.1) }",
                    ),
                )
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "pmi before shape, a wrong nominal and a bad label are refused with KSTEP-S-019".config(enabled = available) {
            failure("val plate = part(\"PL\")\nroot(plate)\npmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }")
                .code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            failure(
                plateBody(
                    "",
                    "pmi(plate) { distance(Faces.atMin(Direction3.Z), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1, nominal = 11.0) }",
                ),
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            failure(plateBody("", "pmi(plate) { datum(\"I\", Faces.atMin(Direction3.Z)) }"))
                .code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "replacing the shape after a pmi block is refused with a PMI error".config(enabled = available) {
            val err =
                failure(
                    plateBody(
                        "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }",
                        "shape(plate, OcctKernel.makeBox(20.0, 20.0, 5.0))\npmi(plate) { datum(\"B\", Faces.atMin(Direction3.X)) }",
                    ),
                )
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            err.message shouldContain "was replaced after its first pmi block"
        }

        "two pmi blocks for one part are merged".config(enabled = available) {
            val text =
                export(
                    plateBody(
                        "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }",
                        "pmi(plate) { datum(\"B\", Faces.atMin(Direction3.X)) }",
                    ),
                )
            text shouldContain "DATUM('','',#"
            text shouldContain ".F.,'A')"
            text shouldContain ".F.,'B')"
        }

        "two pmi blocks that put a datum on the same face are refused".config(enabled = available) {
            failure(
                plateBody(
                    "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }",
                    "pmi(plate) { datum(\"B\", Faces.atMin(Direction3.Z)) }",
                ),
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "two pmi blocks that reuse a datum label are refused".config(enabled = available) {
            failure(
                plateBody(
                    "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }",
                    "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.X)) }",
                ),
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "the same face pair in both directions is refused as a duplicate distance".config(enabled = available) {
            failure(
                plateBody(
                    "",
                    "pmi(plate) {\n" +
                        "distance(Faces.atMin(Direction3.Z), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)\n" +
                        "distance(Faces.atMax(Direction3.Z), Faces.atMin(Direction3.Z), plus = 0.1, minus = 0.1)\n}",
                ),
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "face entity numbers from the native bridge match the geometry for every face of a box".config(
            enabled = available,
        ) {
            val shape = OcctKernel.makeBox(40.0, 30.0, 10.0)
            shape.use {
                val tmp =
                    java.nio.file.Files
                        .createTempDirectory("kstep-pmi-test")
                try {
                    val faceCount = it.faces.size
                    val numbers =
                        it.writeStepFileWithFaceNumbers(
                            tmp.resolve("b.step"),
                            faceIndices =
                                (
                                    0 until
                                        faceCount
                                ).toList(),
                        )
                    numbers.size shouldBe faceCount
                    numbers.values.toSet().size shouldBe faceCount
                    val text =
                        java.nio.file.Files
                            .readString(tmp.resolve("b.step"))
                    for (face in it.faces) {
                        val (axis, loc) = planeOfFace(text, numbers.getValue(face.index))
                        val n = face.normal!!
                        Math.abs(axis[0] * n.x + axis[1] * n.y + axis[2] * n.z) shouldBe (1.0 plusOrMinus 1e-9)
                        val offset =
                            (face.centroid.x - loc[0]) * axis[0] + (face.centroid.y - loc[1]) * axis[1] +
                                (face.centroid.z - loc[2]) * axis[2]
                        offset shouldBe (0.0 plusOrMinus 1e-9)
                    }
                } finally {
                    tmp.toFile().deleteRecursively()
                }
            }
        }
    })
