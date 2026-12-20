package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiDatumToleranceKind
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
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

private val SYSTEMS_PRELUDE =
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

private const val SYSTEMS_STAMP = "timestamp = \"2026-01-01T00:00:00\""

private const val BOX_PART =
    "val plate = part(\"PL\")\nroot(plate)\nshape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))\n"

private const val BORED_PART =
    "val plate = part(\"PL\")\nroot(plate)\n" +
        "shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), " +
        "OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))\n"

private const val ABC =
    "datum(\"A\", Faces.atMin(Direction3.Z))\n" +
        "datum(\"B\", Faces.atMin(Direction3.X))\n" +
        "datum(\"C\", Faces.atMin(Direction3.Y))\n"

private fun namedPlate(thickness: Double) =
    """
    val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
    val features = FeatureSequence(listOf(ExtrudeFeature(rect, $thickness)))
    val part = part("PL")
    root(part)
    shape(part, FeatureRebuilder.rebuild(features).final)
    fun face(edge: Int, role: GeneratedRole) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role)
    """.trimIndent() + "\n"

/**
 * Semantic PMI datum systems with parallelism, perpendicularity and position (ADR-0164, wave 6e) end to end with real
 * OCCT: script -> export -> read back, the surface each tolerance points at, and the refusal codes. The class name
 * carries `Occt` so the CI guard that forbids silent skips covers it.
 */
class OcctPmiDatumSystemsTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun eval(body: String): KStepScriptOutcome =
            KStepScriptHost.eval(
                "import dev.kstep.geometry.feature.*\n$SYSTEMS_PRELUDE\nstepFile(fileName = \"s.step\", $SYSTEMS_STAMP) {\n$body\n}\n",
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

        fun systems(text: String) = Ap242Pmi.read(text).filterIsInstance<PmiRead.DatumTolerance>()

        fun surfaceName(
            text: String,
            faceId: Int,
        ) = surfaceOfFace(text, faceId).entityName

        // The absolute components of the normal of the plane under a face (the sign depends on the orientation).
        fun normalOfFace(
            text: String,
            faceId: Int,
        ): List<Double> {
            val ids = byId(text)

            fun at(value: Part21Value) = ids.getValue((value as Part21Value.Ref).id) as Part21SimpleInstance
            val placement = at(surfaceOfFace(text, faceId).args[1])
            val direction = at(placement.args[2])
            return (direction.args[1] as Part21Value.ListValue).items.map {
                abs((it as Part21Value.Num).lexeme.toDouble())
            }
        }

        fun refused(
            body: String,
            code: String = KStepScriptOutcomeCodes.PMI_INVALID,
        ): String {
            val error = failure(body)
            error.code shouldBe code
            return error.message
        }

        "a box keeps parallelism and perpendicularity to datum A with the right faces".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    BOX_PART + "pmi(plate) {\n" + ABC +
                        "parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf(\"A\"))\n" +
                        "perpendicularity(Faces.atMax(Direction3.X), zone = 0.04, datums = listOf(\"A\", \"B\"))\n}",
                )
            val read = systems(text).associateBy { it.kind }
            read.size shouldBe 2
            val parallel = read.getValue(PmiDatumToleranceKind.PARALLELISM)
            parallel.zone shouldBe (0.05 plusOrMinus 1e-12)
            parallel.datums shouldBe listOf("A")
            surfaceName(text, parallel.faceId) shouldBe "PLANE"
            normalOfFace(text, parallel.faceId) shouldBe listOf(0.0, 0.0, 1.0)
            val perpendicular = read.getValue(PmiDatumToleranceKind.PERPENDICULARITY)
            perpendicular.zone shouldBe (0.04 plusOrMinus 1e-12)
            perpendicular.datums shouldBe listOf("A", "B")
            normalOfFace(text, perpendicular.faceId) shouldBe listOf(1.0, 0.0, 0.0)
        }

        "position and perpendicularity of a bore point at the cylindrical surface".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val text =
                export(
                    BORED_PART + "pmi(plate) {\n" + ABC +
                        "position(Faces.ofType(FaceKind.CYLINDER), zone = 0.1, " +
                        "datums = listOf(\"A\", \"B\", \"C\"))\n" +
                        "perpendicularity(Faces.ofType(FaceKind.CYLINDER), zone = 0.02, datums = listOf(\"A\"))\n}",
                )
            val read = systems(text).associateBy { it.kind }
            read.getValue(PmiDatumToleranceKind.POSITION).datums shouldBe listOf("A", "B", "C")
            read.getValue(PmiDatumToleranceKind.POSITION).zone shouldBe (0.1 plusOrMinus 1e-12)
            read.getValue(PmiDatumToleranceKind.PERPENDICULARITY).datums shouldBe listOf("A")
            read.values.forEach { surfaceName(text, it.faceId) shouldBe "CYLINDRICAL_SURFACE" }
            text shouldContain "POSITION_TOLERANCE()"
        }

        "persistent names carry datum tolerances through a parameter change".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            for (thickness in listOf(10.0, 15.0)) {
                val text =
                    export(
                        namedPlate(thickness) +
                            "pmi(part) {\n" +
                            "datum(\"A\", face(0, GeneratedRole.START), of = features)\n" +
                            "parallelism(face(0, GeneratedRole.END), of = features, zone = 0.05," +
                            " datums = listOf(\"A\"))\n" +
                            "perpendicularity(face(0, GeneratedRole.SIDE), of = features, zone = 0.04," +
                            " datums = listOf(\"A\"))\n}",
                    )
                val read = systems(text).associateBy { it.kind }
                read.size shouldBe 2
                normalOfFace(text, read.getValue(PmiDatumToleranceKind.PARALLELISM).faceId) shouldBe
                    listOf(0.0, 0.0, 1.0)
                normalOfFace(text, read.getValue(PmiDatumToleranceKind.PERPENDICULARITY).faceId) shouldBe
                    listOf(0.0, 1.0, 0.0)
            }
        }

        "a datum of an earlier block can be referenced, one of a later block cannot".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val use = "pmi(plate) { parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf(\"A\")) }\n"
            val define = "pmi(plate) { datum(\"A\", Faces.atMin(Direction3.Z)) }\n"
            systems(export(BOX_PART + define + use)).single().datums shouldBe listOf("A")
            refused(BOX_PART + use + define) shouldContain "datum 'A' is not defined for this part"
        }

        "the file with only the earlier PMI is a prefix of the file with datum tolerances".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val earlier =
                ABC + "diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.02, minus = 0.02)\n" +
                    "flatness(Faces.atMin(Direction3.Z), zone = 0.05)\n"
            val plain = export(BORED_PART + "pmi(plate) {\n$earlier}")
            val text =
                export(
                    BORED_PART + "pmi(plate) {\n$earlier" +
                        "position(Faces.ofType(FaceKind.CYLINDER), zone = 0.1, datums = listOf(\"A\"))\n}",
                )
            text shouldStartWith plain.substring(0, plain.lastIndexOf("ENDSEC;"))
            systems(plain) shouldBe emptyList()
            systems(text).size shouldBe 1
        }

        "datum tolerances are written once on the styled path and in an assembly".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val styled =
                export(
                    BOX_PART +
                        "styleFaces(plate, Faces.atMax(Direction3.Z), colour = StepColour.rgb(0.0, 0.0, 1.0)," +
                        " expected = 1)\n" +
                        "pmi(plate) {\n" + ABC +
                        "parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf(\"A\"))\n}",
                )
            styled shouldContain "STYLED_ITEM"
            surfaceName(styled, systems(styled).single().faceId) shouldBe "PLANE"
            val assembly =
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
            surfaceName(assembly, systems(assembly).single().faceId) shouldBe "CYLINDRICAL_SURFACE"
            Regex("PERPENDICULARITY_TOLERANCE\\(").findAll(assembly).count() shouldBe 1
            Regex("DATUM_SYSTEM\\(").findAll(assembly).count() shouldBe 1
        }

        "wrong references, orientations and zones are refused with KSTEP-S-019".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            fun block(call: String) = BOX_PART + "pmi(plate) {\n" + ABC + call + "\n}"
            val top = "Faces.atMax(Direction3.Z)"
            refused(block("parallelism($top, zone = 0.1, datums = listOf(\"D\"))")) shouldContain
                "datum 'D' is not defined"
            refused(block("parallelism(Faces.atMax(Direction3.X), zone = 0.1, datums = listOf(\"A\"))")) shouldContain
                "is not parallel to datum 'A'"
            refused(block("perpendicularity($top, zone = 0.1, datums = listOf(\"A\"))")) shouldContain
                "is not perpendicular to datum 'A'"
            refused(
                block("parallelism(Faces.atMin(Direction3.Z), zone = 0.1, datums = listOf(\"A\"))"),
            ) shouldContain "references its own datum 'A'"
            refused(block("parallelism($top, zone = 0.1, datums = listOf(\"A\", \"A\"))")) shouldContain
                "referenced twice"
            refused(block("parallelism($top, zone = 0.0, datums = listOf(\"A\"))")) shouldContain "tolerance zone"
            refused(block("position($top, zone = 0.1, datums = emptyList())")) shouldContain "1 to 3"
        }

        "an ambiguous selector and a merged face name in a datum tolerance are refused with KSTEP-S-011".config(
            enabled = available,
            timeout = 240.seconds,
        ) {
            refused(
                BOX_PART + "pmi(plate) {\n" + ABC +
                    "position(Faces.ofType(FaceKind.PLANE), zone = 0.1, datums = listOf(\"A\"))\n}",
                KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED,
            )
            val merged =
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
                pmi(plate) {
                    val end = GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END)
                    position(end, of = features, zone = 0.1, datums = listOf("A"))
                }
                """.trimIndent()
            refused(merged, KStepScriptOutcomeCodes.EDGE_SELECTION_FAILED) shouldContain "was merged by feature"
        }
    })
