package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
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

private fun ringFeatures(outer: Double) =
    """
    val ring = listOf(ProfilePoint(10.0, 0.0), ProfilePoint($outer, 0.0), ProfilePoint($outer, 20.0), ProfilePoint(10.0, 20.0))
    val features = FeatureSequence(listOf(RevolveFeature(ring, 360.0, RevolveAxis.Y)))
    val part = part("RING")
    root(part)
    shape(part, FeatureRebuilder.rebuild(features).final)
    fun side(edge: Int) = GeneratedFaces(0, listOf(ProfileEdge(edge)), GeneratedRole.SIDE)
    """.trimIndent()

private fun plateFeatures() =
    """
    val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
    val features = FeatureSequence(listOf(ExtrudeFeature(rect, 10.0)))
    val part = part("PL")
    root(part)
    shape(part, FeatureRebuilder.rebuild(features).final)
    fun face(edge: Int, role: GeneratedRole) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role)
    """.trimIndent()

private const val PIN =
    """
    val pin = part("PIN")
    root(pin)
    shape(pin, OcctKernel.makeCylinder(5.0, 20.0))
    """

private const val HOLED =
    """
    val plate = part("PL")
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    """

/**
 * Semantic PMI form tolerances (ADR-0164, wave 6d) end to end with real OCCT: script -> export -> read back, the surface
 * each tolerance points at, and the refusal codes. The class name carries `Occt` so the CI guard that forbids silent
 * skips covers it.
 */
class OcctPmiFormsTest :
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

        fun byId(text: String) =
            Part21Reader
                .readRawDocument(text, Part21ReadMode.TOLERANT, Part21ReadLimits.DEFAULT)
                .instances
                .associateBy { it.id }

        fun surfaceOfFace(
            text: String,
            faceId: Int,
        ): Part21SimpleInstance {
            val ids = byId(text)
            val face = ids.getValue(faceId) as Part21SimpleInstance
            face.entityName shouldBe "ADVANCED_FACE"
            return ids.getValue((face.args[2] as Part21Value.Ref).id) as Part21SimpleInstance
        }

        fun forms(text: String) = Ap242Pmi.read(text).filterIsInstance<PmiRead.FormTolerance>()

        fun surfaceName(
            text: String,
            faceId: Int,
        ): String {
            val ids =
                Part21Reader
                    .readRawDocument(text, Part21ReadMode.TOLERANT, Part21ReadLimits.DEFAULT)
                    .instances
                    .associateBy { it.id }
            val face = ids.getValue(faceId) as Part21SimpleInstance
            face.entityName shouldBe "ADVANCED_FACE"
            return (ids.getValue((face.args[2] as Part21Value.Ref).id) as Part21SimpleInstance).entityName
        }

        val box = "val plate = part(\"PL\")\nroot(plate)\nshape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))\n"

        "flatness on a box face points at a plane and keeps the zone".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text = export(box + "pmi(plate) { flatness(Faces.atMin(Direction3.Z), zone = 0.05) }")
            val form = forms(text).single()
            form.kind shouldBe PmiFormKind.FLATNESS
            form.zone shouldBe 0.05
            surfaceName(text, form.faceId) shouldBe "PLANE"
        }

        "cylindricity and straightness on a pin and on a bore point at cylindrical surfaces".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            for ((shape, name) in listOf(PIN to "pin", HOLED to "plate")) {
                val text =
                    export(
                        shape +
                            "\npmi($name) {\n" +
                            "cylindricity(Faces.ofType(FaceKind.CYLINDER), zone = 0.02)\n" +
                            "straightness(Faces.ofType(FaceKind.CYLINDER), zone = 0.01)\n}",
                    )
                val read = forms(text)
                read.map { it.kind to it.zone }.toSet() shouldBe
                    setOf(PmiFormKind.CYLINDRICITY to 0.02, PmiFormKind.STRAIGHTNESS to 0.01)
                read.forEach { surfaceName(text, it.faceId) shouldBe "CYLINDRICAL_SURFACE" }
            }
        }

        "datum, diameter and flatness read back; the file without PMI is its prefix".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val pmi =
                """

                pmi(plate) {
                    datum("A", Faces.atMin(Direction3.Z))
                    diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.02, minus = 0.02)
                    flatness(Faces.atMin(Direction3.Z), zone = 0.1)
                }
                """.trimIndent()
            val plain = export(HOLED.trimIndent())
            val text = export(HOLED.trimIndent() + "\n" + pmi)
            Ap242Pmi.read(text).size shouldBe 3
            forms(text).single().zone shouldBe 0.1
            text shouldStartWith plain.substring(0, plain.lastIndexOf("ENDSEC;"))
            plain.contains("_TOLERANCE") shouldBe false
        }

        "a form tolerance is correct when a face colour takes the styled write path".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    PIN +
                        "\nstyleFaces(pin, Faces.atMax(Direction3.Z), colour = StepColour.rgb(0.0, 0.0, 1.0)," +
                        " expected = 1)" +
                        "\npmi(pin) { cylindricity(Faces.ofType(FaceKind.CYLINDER), zone = 0.05) }",
                )
            text shouldContain "STYLED_ITEM"
            surfaceName(text, forms(text).single().faceId) shouldBe "CYLINDRICAL_SURFACE"
        }

        "a form tolerance on the second part of an assembly with one occurrence is written once".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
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
                    pmi(pin) { straightness(Faces.ofType(FaceKind.CYLINDER), zone = 0.01) }
                    """.trimIndent(),
                )
            surfaceName(text, forms(text).single().faceId) shouldBe "CYLINDRICAL_SURFACE"
            Regex("STRAIGHTNESS_TOLERANCE\\(").findAll(text).count() shouldBe 1
        }

        "persistent names: form tolerances on ring cylinders and on a plate start face".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            val ring =
                export(
                    ringFeatures(30.0) +
                        """

                        pmi(part) {
                            cylindricity(side(1), of = features, zone = 0.02)
                            straightness(side(3), of = features, zone = 0.01)
                        }
                        """.trimIndent(),
                )
            val read = forms(ring)
            read.size shouldBe 2
            read.map { it.faceId }.toSet().size shouldBe 2
            read.forEach { surfaceName(ring, it.faceId) shouldBe "CYLINDRICAL_SURFACE" }
            val plate =
                export(
                    plateFeatures() +
                        "\npmi(part) { flatness(face(0, GeneratedRole.START), of = features, zone = 0.03) }",
                )
            val flat = forms(plate).single()
            flat.zone shouldBe (0.03 plusOrMinus 1e-12)
            surfaceName(plate, flat.faceId) shouldBe "PLANE"
        }

        "the wrong kind of face is refused with KSTEP-S-019".config(enabled = available, timeout = 240.seconds) {
            val flat = failure(PIN + "\npmi(pin) { flatness(Faces.ofType(FaceKind.CYLINDER), zone = 0.1) }")
            flat.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            flat.message shouldContain "not planar"
            val cyl = failure(box + "pmi(plate) { cylindricity(Faces.atMin(Direction3.Z), zone = 0.1) }")
            cyl.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            cyl.message shouldContain "not cylindrical"
            val straight = failure(box + "pmi(plate) { straightness(Faces.atMin(Direction3.Z), zone = 0.1) }")
            straight.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            straight.message shouldContain "not cylindrical"
            straight.message shouldContain "straightness is covered only on cylinder faces"
            for (call in listOf("cylindricity", "straightness")) {
                val named =
                    failure(
                        plateFeatures() +
                            "\npmi(part) { $call(face(0, GeneratedRole.START), of = features, zone = 0.1) }",
                    )
                named.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
                named.message shouldContain "not cylindrical"
            }
            val namedFlat = failure(ringFeatures(30.0) + "\npmi(part) { flatness(side(1), of = features, zone = 0.1) }")
            namedFlat.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            namedFlat.message shouldContain "not planar"
        }

        "a bad zone, a duplicate and pmi before shape are refused with KSTEP-S-019".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            for (zone in listOf("0.0", "-0.1", "Double.NaN")) {
                failure(box + "pmi(plate) { flatness(Faces.atMin(Direction3.Z), zone = $zone) }")
                    .code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            }
            failure(
                box +
                    "pmi(plate) {\nflatness(Faces.atMin(Direction3.Z), zone = 0.1)\n" +
                    "flatness(Faces.atMin(Direction3.Z), zone = 0.2)\n}",
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            failure(
                "val plate = part(\"PL\")\nroot(plate)\npmi(plate) { flatness(Faces.atMin(Direction3.Z), zone = 0.1) }",
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "an ambiguous selector and a merged face name are refused with KSTEP-S-011".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            failure(PIN + "\npmi(pin) { flatness(Faces.ofType(FaceKind.PLANE), zone = 0.1) }")
                .code shouldBe KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED
            val merged =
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
                    pmi(plate) { flatness(GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END), of = features, zone = 0.1) }
                    """.trimIndent(),
                )
            merged.code shouldBe KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED
            merged.message shouldContain "was merged by feature"
        }

        "a second pmi block for the same part keeps both form tolerances".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    box +
                        "pmi(plate) { flatness(Faces.atMin(Direction3.Z), zone = 0.1) }\n" +
                        "pmi(plate) { flatness(Faces.atMax(Direction3.Z), zone = 0.2) }",
                )
            forms(text).map { it.zone }.sorted() shouldBe listOf(0.1, 0.2)
        }
    })
