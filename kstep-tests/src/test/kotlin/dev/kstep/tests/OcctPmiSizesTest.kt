package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.PmiSizeKind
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
 * Semantic PMI sizes (ADR-0164, wave 6c) end to end with real OCCT: script -> export -> read back, a geometric check of
 * the cylinders and planes the sizes point at, and the refusal codes. The class name carries `Occt` so the CI guard that
 * forbids silent skips covers it.
 */
class OcctPmiSizesTest :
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

        // radius of the CYLINDRICAL_SURFACE below the ADVANCED_FACE #faceId
        fun cylinderRadius(
            text: String,
            faceId: Int,
        ): Double {
            val surface = surfaceOfFace(text, faceId)
            surface.entityName shouldBe "CYLINDRICAL_SURFACE"
            return (surface.args[2] as Part21Value.Num).lexeme.toDouble()
        }

        // (axis, location) of the PLANE below the ADVANCED_FACE #faceId
        fun planeOfFace(
            text: String,
            faceId: Int,
        ): Pair<DoubleArray, DoubleArray> {
            val surface = surfaceOfFace(text, faceId)
            surface.entityName shouldBe "PLANE"
            val ids = byId(text)
            val placement = ids.getValue((surface.args[1] as Part21Value.Ref).id) as Part21SimpleInstance

            fun vec(v: Part21Value): DoubleArray {
                val p = ids.getValue((v as Part21Value.Ref).id) as Part21SimpleInstance
                return (p.args[1] as Part21Value.ListValue)
                    .items
                    .map { (it as Part21Value.Num).lexeme.toDouble() }
                    .toDoubleArray()
            }
            return vec(placement.args[2]) to vec(placement.args[1])
        }

        fun sizes(text: String) = Ap242Pmi.read(text).filterIsInstance<PmiRead.Size>()

        "a diameter on a cylinder is computed from the geometry and points at the cylindrical surface".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    PIN +
                        "\npmi(pin) { diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.05, minus = 0.02) }",
                )
            val size = sizes(text).single()
            size.kind shouldBe PmiSizeKind.DIAMETER
            size.nominal shouldBe (10.0 plusOrMinus 1e-9)
            size.lower shouldBe (-0.02 plusOrMinus 1e-12)
            size.upper shouldBe (0.05 plusOrMinus 1e-12)
            cylinderRadius(text, size.faceIds.single()) shouldBe (5.0 plusOrMinus 1e-9)
            text shouldContain "DIMENSIONAL_SIZE("
        }

        "a radius on a cylinder has the radius as nominal value".config(enabled = available, timeout = 120.seconds) {
            val text =
                export(
                    PIN +
                        "\npmi(pin) { radius(Faces.ofType(FaceKind.CYLINDER), plus = 0.1, minus = 0.1, nominal = 5.0) }",
                )
            val size = sizes(text).single()
            size.kind shouldBe PmiSizeKind.RADIUS
            size.nominal shouldBe (5.0 plusOrMinus 1e-9)
            cylinderRadius(text, size.faceIds.single()) shouldBe (5.0 plusOrMinus 1e-9)
        }

        "the diameter of a bore made by a boolean cut is verified against its cylindrical surface".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    HOLED + "\npmi(plate) { diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.0, minus = 0.03) }",
                )
            val size = sizes(text).single()
            size.nominal shouldBe (8.0 plusOrMinus 1e-9)
            size.upper shouldBe 0.0
            cylinderRadius(text, size.faceIds.single()) shouldBe (4.0 plusOrMinus 1e-9)
        }

        "a width between opposite planar faces is the distance of the planes".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    """
                    val plate = part("PL")
                    root(plate)
                    shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
                    pmi(plate) { width(Faces.atMin(Direction3.X), Faces.atMax(Direction3.X), plus = 0.1, minus = 0.1) }
                    """.trimIndent(),
                )
            val size = sizes(text).single()
            size.kind shouldBe PmiSizeKind.WIDTH
            size.nominal shouldBe (40.0 plusOrMinus 1e-9)
            size.faceIds.size shouldBe 2
            val xs = size.faceIds.map { planeOfFace(text, it) }
            xs.forEach { Math.abs(it.first[0]) shouldBe (1.0 plusOrMinus 1e-9) }
            xs.map { it.second[0] }.sorted().let {
                it[0] shouldBe (0.0 plusOrMinus 1e-9)
                it[1] shouldBe (40.0 plusOrMinus 1e-9)
            }
            text shouldContain "COMPOSITE_SHAPE_ASPECT("
        }

        "one block with datum, distance, diameter and width reads back; the file without PMI is its prefix".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val base =
                """
                val plate = part("PL")
                root(plate)
                shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
                """.trimIndent()
            val pmi =
                """
                pmi(plate) {
                    datum("A", Faces.atMin(Direction3.Z))
                    distance(Faces.atMin(Direction3.Z), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)
                    diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.02, minus = 0.02)
                    width(Faces.atMin(Direction3.X), Faces.atMax(Direction3.X), plus = 0.2, minus = 0.1)
                }
                """.trimIndent()
            val plain = export(base)
            val text = export("$base\n$pmi")
            val read = Ap242Pmi.read(text)
            read.size shouldBe 4
            sizes(text).map { it.kind }.toSet() shouldBe setOf(PmiSizeKind.DIAMETER, PmiSizeKind.WIDTH)
            text shouldStartWith plain.substring(0, plain.lastIndexOf("ENDSEC;"))
            plain.contains("DIMENSIONAL_SIZE") shouldBe false
        }

        "the sizes are correct when a face colour takes the styled write path".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    PIN +
                        "\nstyleFaces(pin, Faces.atMax(Direction3.Z), colour = StepColour.rgb(0.0, 0.0, 1.0)," +
                        " expected = 1)" +
                        "\npmi(pin) { diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.05, minus = 0.05) }",
                )
            text shouldContain "STYLED_ITEM"
            cylinderRadius(text, sizes(text).single().faceIds.single()) shouldBe (5.0 plusOrMinus 1e-9)
        }

        "a size on the second part of an assembly is written once with correct ids".config(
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
                    pmi(pin) { diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.01, minus = 0.01) }
                    """.trimIndent(),
                )
            val size = sizes(text).single()
            size.nominal shouldBe (6.0 plusOrMinus 1e-9)
            cylinderRadius(text, size.faceIds.single()) shouldBe (3.0 plusOrMinus 1e-9)
            Regex("DIMENSIONAL_SIZE\\(").findAll(text).count() shouldBe 1
        }

        "a diameter on a planar face is refused with KSTEP-S-019 and nothing is written".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val err =
                failure(
                    PIN + "\npmi(pin) { diameter(Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1) }",
                )
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            err.message shouldContain "not cylindrical"
        }

        "a wrong nominal value is refused with KSTEP-S-019".config(enabled = available, timeout = 120.seconds) {
            val err =
                failure(
                    PIN +
                        "\npmi(pin) { diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.1, minus = 0.1, nominal = 10.5) }",
                )
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            err.message shouldContain "does not match"
        }

        "a width between non parallel faces and on a cylinder is refused with KSTEP-S-019".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val box = "val plate = part(\"PL\")\nroot(plate)\nshape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))\n"
            val skew =
                failure(
                    box +
                        "pmi(plate) { width(Faces.atMin(Direction3.Z), Faces.atMin(Direction3.X), plus = 0.1, minus = 0.1) }",
                )
            skew.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            skew.message shouldContain "not parallel"
            val round =
                failure(
                    PIN +
                        "\npmi(pin) { width(Faces.ofType(FaceKind.CYLINDER), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1) }",
                )
            round.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            round.message shouldContain "not planar"
        }

        "a width between two faces with the same normal is refused as not opposite".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            // an L-shaped extrusion has two parallel faces that both look in the +Y direction
            val err =
                failure(
                    """
                    val l = listOf(
                        ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 10.0),
                        ProfilePoint(10.0, 10.0), ProfilePoint(10.0, 30.0), ProfilePoint(0.0, 30.0),
                    )
                    val features = FeatureSequence(listOf(ExtrudeFeature(l, 5.0)))
                    val plate = part("PL")
                    root(plate)
                    shape(plate, FeatureRebuilder.rebuild(features).final)
                    pmi(plate) {
                        width(
                            GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE),
                            GeneratedFaces(0, listOf(ProfileEdge(3)), GeneratedRole.SIDE),
                            of = features, plus = 0.1, minus = 0.1,
                        )
                    }
                    """.trimIndent(),
                )
            err.message shouldContain "face the same way"
            err.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "an ambiguous selector for a diameter is refused with KSTEP-S-011".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            failure(
                PIN + "\npmi(pin) { diameter(Faces.ofType(FaceKind.PLANE), plus = 0.1, minus = 0.1) }",
            ).code shouldBe KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED
        }

        "a diameter and a radius on the same face are refused as a duplicate".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            failure(
                PIN +
                    "\npmi(pin) {\n" +
                    "diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.1, minus = 0.1)\n" +
                    "radius(Faces.ofType(FaceKind.CYLINDER), plus = 0.1, minus = 0.1)\n}",
            ).code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "a datum on a cylinder face is still refused".config(enabled = available, timeout = 120.seconds) {
            failure(PIN + "\npmi(pin) { datum(\"A\", Faces.ofType(FaceKind.CYLINDER)) }")
                .code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
        }

        "persistent names: the outer and the inner cylinder of a ring revolve give 60 and 20 and follow a parameter change"
            .config(
                enabled = available,
                timeout = 240.seconds,
            ) {
                val body = { outer: Double ->
                    ringFeatures(outer) +
                        """

                        pmi(part) {
                            diameter(side(1), of = features, plus = 0.1, minus = 0.1)
                            diameter(side(3), of = features, plus = 0.05, minus = 0.05)
                        }
                        """.trimIndent()
                }
                val nominals = { text: String -> sizes(text).map { it.nominal }.sorted() }
                val first = nominals(export(body(30.0)))
                first[0] shouldBe (20.0 plusOrMinus 1e-9)
                first[1] shouldBe (60.0 plusOrMinus 1e-9)
                val second = nominals(export(body(35.0)))
                second[1] shouldBe (70.0 plusOrMinus 1e-9)
            }

        "persistent names: a width between the start and end face of a plate extrude".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            val text =
                export(
                    plateFeatures() +
                        """

                        pmi(part) { width(face(0, GeneratedRole.START), face(0, GeneratedRole.END), of = features, plus = 0.1, minus = 0.1) }
                        """.trimIndent(),
                )
            sizes(text).single().nominal shouldBe (10.0 plusOrMinus 1e-9)
        }

        "persistent names: a named planar face for a diameter and a named cylinder for a width are refused".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            val plane =
                failure(
                    plateFeatures() +
                        "\npmi(part) { diameter(face(0, GeneratedRole.START), of = features, plus = 0.1, minus = 0.1) }",
                )
            plane.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            plane.message shouldContain "not cylindrical"
            val cylinder =
                failure(
                    ringFeatures(30.0) +
                        "\npmi(part) { width(side(1), side(3), of = features, plus = 0.1, minus = 0.1) }",
                )
            cylinder.code shouldBe KStepScriptOutcomeCodes.PMI_INVALID
            cylinder.message shouldContain "not planar"
        }
    })
