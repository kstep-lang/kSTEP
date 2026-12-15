package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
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
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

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

private fun plateFeatures(width: Double) =
    """
    val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint($width, 0.0), ProfilePoint($width, 30.0), ProfilePoint(0.0, 30.0))
    val features = FeatureSequence(listOf(ExtrudeFeature(rect, 10.0)))
    val plate = part("PL")
    root(plate)
    shape(plate, FeatureRebuilder.rebuild(features).final)
    fun face(edge: Int, role: GeneratedRole) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role)
    """.trimIndent()

/**
 * Persistent face names as PMI targets (ADR-0164, wave 6b) end to end with real OCCT: script -> export -> read back,
 * plus the refusal codes. The class name carries `Occt` so the CI guard that forbids silent skips covers it.
 */
class OcctPmiPersistentNamesTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun eval(body: String): KStepScriptOutcome =
            KStepScriptHost.eval(
                "import dev.kstep.geometry.feature.*\n$PRELUDE\nstepFile(fileName = \"s.step\", $FIXED_STAMP) {\n$body\n}\n",
            )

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

        // (axis, location) of the PLANE below the ADVANCED_FACE #faceId
        fun planeOfFace(
            text: String,
            faceId: Int,
        ): Pair<DoubleArray, DoubleArray> {
            val byId =
                Part21Reader
                    .readRawDocument(text, Part21ReadMode.TOLERANT, Part21ReadLimits.DEFAULT)
                    .instances
                    .associateBy { it.id }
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

        val namedPmi =
            """
            pmi(plate) {
                datum("A", face(0, GeneratedRole.START), of = features)
                datum("B", face(0, GeneratedRole.SIDE), of = features)
                distance(
                    from = face(0, GeneratedRole.START),
                    to = face(0, GeneratedRole.END),
                    of = features,
                    plus = 0.1,
                    minus = 0.1,
                    nominal = 10.0,
                )
            }
            """.trimIndent()

        "datums and a distance by persistent names point at the right planes".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text = export(plateFeatures(40.0) + "\n" + namedPmi)
            val read = Ap242Pmi.read(text)
            val datums = read.filterIsInstance<PmiRead.Datum>()
            datums.map { it.label } shouldContainExactlyInAnyOrder listOf("A", "B")
            val (axisA, locA) = planeOfFace(text, datums.single { it.label == "A" }.faceId)
            Math.abs(axisA[2]) shouldBe (1.0 plusOrMinus 1e-9)
            locA[2] shouldBe (0.0 plusOrMinus 1e-9)
            val (axisB, locB) = planeOfFace(text, datums.single { it.label == "B" }.faceId)
            Math.abs(axisB[1]) shouldBe (1.0 plusOrMinus 1e-9)
            locB[1] shouldBe (0.0 plusOrMinus 1e-9)
            val d = read.filterIsInstance<PmiRead.LinearDistance>().single()
            d.nominal shouldBe (10.0 plusOrMinus 1e-9)
            d.lower shouldBe (-0.1 plusOrMinus 1e-12)
            d.upper shouldBe (0.1 plusOrMinus 1e-12)
            planeOfFace(text, d.fromFaceId).second[2] shouldBe (0.0 plusOrMinus 1e-9)
            planeOfFace(text, d.toFaceId).second[2] shouldBe (10.0 plusOrMinus 1e-9)
        }

        "a name still finds its face when the width parameter changes".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            for (w in listOf(40.0, 50.0)) {
                val text =
                    export(
                        plateFeatures(w) +
                            "\npmi(plate) { datum(\"C\", face(1, GeneratedRole.SIDE), of = features) }",
                    )
                val datum = Ap242Pmi.read(text).filterIsInstance<PmiRead.Datum>().single()
                val (axis, loc) = planeOfFace(text, datum.faceId)
                Math.abs(axis[0]) shouldBe (1.0 plusOrMinus 1e-9)
                loc[0] shouldBe (w plusOrMinus 1e-9)
            }
        }

        "a geometric selector and a named face can be mixed in one block".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    plateFeatures(40.0) +
                        """

                        pmi(plate) {
                            datum("A", Faces.atMin(Direction3.Z))
                            datum("B", face(1, GeneratedRole.SIDE), of = features)
                        }
                        """.trimIndent(),
                )
            Ap242Pmi.read(text).filterIsInstance<PmiRead.Datum>().map { it.label } shouldContainExactlyInAnyOrder
                listOf("A", "B")
        }

        "a merged face name is refused with KSTEP-S-011 and no file".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val outcome =
                failure(
                    """
                    val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
                    val features =
                        FeatureSequence(
                            listOf(
                                ExtrudeFeature(rect, 10.0),
                                BoxFeature(20.0, 30.0, 10.0),
                                TranslateFeature(1, 40.0, 0.0, 0.0),
                                BooleanFeature(BooleanOperation.UNION, 0, 2),
                            ),
                        )
                    val plate = part("PL")
                    root(plate)
                    shape(plate, FeatureRebuilder.rebuild(features).final)
                    pmi(plate) { datum("A", GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END), of = features) }
                    """.trimIndent(),
                )
            outcome.code shouldBe "KSTEP-S-011"
            outcome.message shouldContain "was merged by feature"
        }

        "an ambiguous selector and a missing cap are refused with KSTEP-S-011".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val ambiguous =
                failure(
                    plateFeatures(40.0) +
                        "\npmi(plate) { datum(\"A\", SelectFaces(Faces.atMin(Direction3.Z) or Faces.atMax(Direction3.Z)), of = features) }",
                )
            ambiguous.code shouldBe "KSTEP-S-011"
            val noCap =
                failure(
                    """
                    val ring = listOf(ProfilePoint(10.0, 0.0), ProfilePoint(30.0, 0.0), ProfilePoint(30.0, 20.0), ProfilePoint(10.0, 20.0))
                    val features = FeatureSequence(listOf(RevolveFeature(ring, 360.0, RevolveAxis.Y)))
                    val plate = part("PL")
                    root(plate)
                    shape(plate, FeatureRebuilder.rebuild(features).final)
                    pmi(plate) { datum("A", GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.START), of = features) }
                    """.trimIndent(),
                )
            noCap.code shouldBe "KSTEP-S-011"
            noCap.message shouldContain "no START face"
        }

        "a sequence that does not produce the registered shape is refused with KSTEP-S-019".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val outcome =
                failure(
                    plateFeatures(40.0) +
                        """

                        val other = FeatureSequence(listOf(ExtrudeFeature(
                            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(55.0, 0.0), ProfilePoint(55.0, 30.0), ProfilePoint(0.0, 30.0)), 10.0)))
                        pmi(plate) { datum("A", face(0, GeneratedRole.START), of = other) }
                        """.trimIndent(),
                )
            outcome.code shouldBe "KSTEP-S-019"
            outcome.message shouldContain "does not produce"
        }

        "a shape replaced after the pmi block keeps the existing refusal".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val outcome =
                failure(
                    plateFeatures(40.0) +
                        """

                        pmi(plate) { datum("A", face(0, GeneratedRole.START), of = features) }
                        shape(plate, OcctKernel.makeBox(10.0, 10.0, 10.0))
                        pmi(plate) { datum("B", Faces.atMin(Direction3.Z)) }
                        """.trimIndent(),
                )
            outcome.code shouldBe "KSTEP-S-019"
            outcome.message shouldContain "was replaced"
        }

        "a named face that is not planar, an index out of range and a derived generator are KSTEP-S-019".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val cylinder =
                failure(
                    """
                    val ring = listOf(ProfilePoint(10.0, 0.0), ProfilePoint(30.0, 0.0), ProfilePoint(30.0, 20.0), ProfilePoint(10.0, 20.0))
                    val features = FeatureSequence(listOf(RevolveFeature(ring, 360.0, RevolveAxis.Y)))
                    val plate = part("PL")
                    root(plate)
                    shape(plate, FeatureRebuilder.rebuild(features).final)
                    pmi(plate) { datum("A", GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE), of = features) }
                    """.trimIndent(),
                )
            cylinder.code shouldBe "KSTEP-S-019"
            cylinder.message shouldContain "not planar"
            val outOfRange =
                failure(plateFeatures(40.0) + "\npmi(plate) { datum(\"A\", FaceIndices(listOf(99)), of = features) }")
            outOfRange.code shouldBe "KSTEP-S-019"
            val derived =
                failure(
                    plateFeatures(40.0) +
                        """

                        val filleted = FeatureSequence(listOf(ExtrudeFeature(rect, 10.0), FilletFeature(0, listOf(0), 1.0)))
                        shape(plate, FeatureRebuilder.rebuild(filleted).final)
                        pmi(plate) { datum("A", GeneratedFaces(1, listOf(ProfileEdge(0)), GeneratedRole.SIDE), of = filleted) }
                        """.trimIndent(),
                )
            derived.code shouldBe "KSTEP-S-019"
            derived.message shouldContain "PMI target #1"
        }

        "the 65th named resolution of one part is refused with KSTEP-S-019".config(
            enabled = available,
            timeout = 300.seconds,
        ) {
            val outcome =
                failure(
                    plateFeatures(40.0) +
                        "\npmi(plate) { repeat(65) { datum(\"A\", face(0, GeneratedRole.START), of = features) } }",
                )
            outcome.code shouldBe "KSTEP-S-019"
            outcome.message shouldContain "more than 64"
        }
    })
