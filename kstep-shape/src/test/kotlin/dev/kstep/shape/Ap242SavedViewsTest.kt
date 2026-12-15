package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21RawDocument
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

private fun fixture(name: String): String =
    Ap242SavedViewsTest::class.java.getResource("/saved-view/$name")!!.readText(Charsets.ISO_8859_1)

private fun vector(
    x: Double,
    y: Double,
    z: Double,
) = doubleArrayOf(x, y, z)

private val CAMERA = ViewCamera(vector(-100.0, 5.0, 5.0), vector(1.0, 0.0, 0.0), vector(0.0, 0.0, 1.0), 105.0, 60.0)

private fun plane(
    origin: DoubleArray,
    normal: DoubleArray,
) = ClipPlane(origin, normal)

private fun spec(
    vararg planes: ClipPlane,
    name: String = "kSTEP section X 40 %",
    camera: ViewCamera = CAMERA,
) = SectionViewSpec(name, planes.toList(), camera)

private val BELOW = plane(vector(8.0, 0.0, 0.0), vector(-1.0, 0.0, 0.0))

private fun parse(text: String): Part21RawDocument = Part21Reader.readRawDocument(text)

private fun Part21RawDocument.named(name: String) =
    instances.filterIsInstance<Part21SimpleInstance>().filter { it.entityName == name }

private fun refId(value: Part21Value) = (value as Part21Value.Ref).id

private fun messageOf(block: () -> Unit): String = shouldThrow<SectionViewException> { block() }.message!!

class Ap242SavedViewsTest :
    StringSpec({
        val box = fixture("export-golden-box.step")
        val placed = fixture("export-golden-placed-assembly.step")
        val assembly = fixture("export-golden-assembly.step")

        fun checkPrefix(
            before: String,
            after: String,
        ) {
            val insert = before.lastIndexOf("ENDSEC;")
            after.substring(0, insert) shouldBe before.substring(0, insert)
            after.substring(after.length - (before.length - insert)) shouldBe before.substring(insert)
        }

        "one plane: the text before the insertion point is unchanged and the view reads back" {
            val result = Ap242SavedViews.append(box, spec(BELOW))
            checkPrefix(box, result)
            val view = Ap242SavedViews.read(result).single()
            view.name shouldBe "kSTEP section X 40 %"
            view.intersection shouldBe true
            val read = view.planes.single()
            read.normal[0] shouldBe (-1.0 plusOrMinus 1e-9)
            read.normal[1] shouldBe (0.0 plusOrMinus 1e-9)
            read.normal[2] shouldBe (0.0 plusOrMinus 1e-9)
            read.origin[0] shouldBe (8.0 plusOrMinus 1e-9)
            // the geometry is the same
            val geometry = setOf("CARTESIAN_POINT", "ADVANCED_FACE", "EDGE_CURVE", "MANIFOLD_SOLID_BREP")
            (geometry - "CARTESIAN_POINT").forEach { name ->
                parse(result).named(name).size shouldBe parse(box).named(name).size
            }
        }

        "the kept side is the one the normal points into" {
            for (sign in listOf(-1.0, 1.0)) {
                val written = plane(vector(8.0, 0.0, 0.0), vector(sign, 0.0, 0.0))
                val read =
                    Ap242SavedViews
                        .read(Ap242SavedViews.append(box, spec(written)))
                        .single()
                        .planes
                        .single()

                fun side(p: DoubleArray) = (0 until 3).sumOf { (p[it] - read.origin[it]) * read.normal[it] }
                // keep above (+1) keeps x > 8, keep below (-1) keeps x < 8
                (side(vector(8.0 + sign, 1.0, 1.0)) > 0) shouldBe true
                (side(vector(8.0 - sign, 1.0, 1.0)) < 0) shouldBe true
            }
        }

        "four planes of a box over two axes are an intersection with inward normals" {
            val planes =
                listOf(
                    plane(vector(2.0, 0.0, 0.0), vector(1.0, 0.0, 0.0)),
                    plane(vector(8.0, 0.0, 0.0), vector(-1.0, 0.0, 0.0)),
                    plane(vector(0.0, 3.0, 0.0), vector(0.0, 1.0, 0.0)),
                    plane(vector(0.0, 9.0, 0.0), vector(0.0, -1.0, 0.0)),
                )
            val result = Ap242SavedViews.append(box, SectionViewSpec("kSTEP section box 60 %", planes, CAMERA))
            val view = Ap242SavedViews.read(result).single()
            view.intersection shouldBe true
            view.planes shouldBe planes
        }

        "planes over all three axes are refused" {
            val planes =
                arrayOf(
                    BELOW,
                    plane(vector(0.0, 1.0, 0.0), vector(0.0, 1.0, 0.0)),
                    plane(vector(0.0, 0.0, 1.0), vector(0.0, 0.0, 1.0)),
                )
            messageOf { Ap242SavedViews.append(box, spec(*planes)) } shouldBe Ap242SavedViews.NOT_COPLANAR_FAMILY
            Ap242SavedViews.perpendicularToCommonPlane(planes.toList()) shouldBe false
            Ap242SavedViews.perpendicularToCommonPlane(planes.take(2)) shouldBe true
            Ap242SavedViews.perpendicularToCommonPlane(listOf(BELOW)) shouldBe true
        }

        "a placed assembly maps only the top representation, from an identity placement among its items" {
            val result = Ap242SavedViews.append(placed, spec(BELOW))
            checkPrefix(placed, result)
            val document = parse(result)
            val map = document.named("REPRESENTATION_MAP").single()
            refId(map.args[1]) shouldBe 1089
            val origin = refId(map.args[0])
            origin shouldBe 1076
            refId(document.named("MAPPED_ITEM").single().args[2]) shouldBe origin
        }

        "an assembly without geometry is refused" {
            messageOf { Ap242SavedViews.append(assembly, spec(BELOW)) } shouldBe Ap242SavedViews.NO_GEOMETRY
        }

        "other units, other placements and several contexts are refused" {
            val inches = box.replace("SI_UNIT(.MILLI.,.METRE.)", "SI_UNIT(.CENTI.,.METRE.)")
            messageOf { Ap242SavedViews.append(inches, spec(BELOW)) } shouldBe Ap242SavedViews.NOT_MILLIMETRE
            val moved = box.replace("#18=CARTESIAN_POINT('',(0.,0.,0.));", "#18=CARTESIAN_POINT('',(1.,0.,0.));")
            messageOf { Ap242SavedViews.append(moved, spec(BELOW)) } shouldBe Ap242SavedViews.NO_IDENTITY_PLACEMENT
            val twoContexts =
                box.replace(
                    "ENDSEC;\nEND-ISO",
                    "#400=PRODUCT_DEFINITION('b',\$,#4,#5);\n" +
                        "#401=PRODUCT_DEFINITION_SHAPE('',\$,#400);\n" +
                        "#402=SHAPE_REPRESENTATION('',(#17),#48);\n" +
                        "#403=SHAPE_DEFINITION_REPRESENTATION(#401,#402);\n" +
                        "ENDSEC;\nEND-ISO",
                )
            messageOf { Ap242SavedViews.append(twoContexts, spec(BELOW)) } shouldBe Ap242SavedViews.SEVERAL_ROOTS
        }

        "an existing global draughting model is used as the second representation" {
            val withGlobal = box.replace("ENDSEC;\nEND-ISO", "#400=DRAUGHTING_MODEL('',(#17),#351);\nENDSEC;\nEND-ISO")
            val document = parse(Ap242SavedViews.append(withGlobal, spec(BELOW)))
            document.named("DRAUGHTING_MODEL").size shouldBe 2
            refId(document.named("MECHANICAL_DESIGN_AND_DRAUGHTING_RELATIONSHIP").single().args[3]) shouldBe 400
        }

        "bad names, numbers, planes and cameras get fixed texts" {
            for (name in listOf("", "a'b", "a\\b", "Schnitt ä", "x\ny", "x".repeat(65))) {
                messageOf { Ap242SavedViews.append(box, spec(BELOW, name = name)) } shouldBe Ap242SavedViews.BAD_NAME
            }
            Ap242SavedViews.append(box, spec(BELOW, name = "x".repeat(64)))
            for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, 2e9)) {
                messageOf {
                    Ap242SavedViews.append(box, spec(plane(vector(bad, 0.0, 0.0), vector(1.0, 0.0, 0.0))))
                } shouldBe Ap242SavedViews.BAD_NUMBER
            }
            messageOf { Ap242SavedViews.append(box, spec()) } shouldBe Ap242SavedViews.BAD_PLANE_COUNT
            messageOf {
                Ap242SavedViews.append(box, spec(*Array(7) { BELOW }))
            } shouldBe Ap242SavedViews.BAD_PLANE_COUNT
            messageOf {
                Ap242SavedViews.append(box, spec(plane(vector(0.0, 0.0, 0.0), vector(2.0, 0.0, 0.0))))
            } shouldBe Ap242SavedViews.BAD_NORMAL
            val parallelUp = ViewCamera(vector(0.0, 0.0, 0.0), vector(0.0, 0.0, 1.0), vector(0.0, 0.0, 1.0), 1.0, 1.0)
            messageOf {
                Ap242SavedViews.append(box, spec(BELOW, camera = parallelUp))
            } shouldBe Ap242SavedViews.BAD_CAMERA
            messageOf { Ap242SavedViews.append("not a step file", spec(BELOW)) } shouldBe Ap242SavedViews.BAD_FILE
        }

        "the output is deterministic and the new ids are unique and above all old ids" {
            val first = Ap242SavedViews.append(placed, spec(BELOW))
            first shouldBe Ap242SavedViews.append(placed, spec(BELOW))
            val oldMax = parse(placed).instances.maxOf { it.id }
            val ids = parse(first).instances.map { it.id }
            ids.size shouldBe ids.toSet().size
            val old = parse(placed).instances.map { it.id }.toSet()
            ids.filterNot { it in old }.all { it > oldMax } shouldBe true
        }

        "the entities have the attribute counts of the schema and the window lies on the view plane" {
            val document = parse(Ap242SavedViews.append(box, spec(BELOW)))
            val camera = document.named("CAMERA_MODEL_D3_MULTI_CLIPPING").single()
            camera.args.size shouldBe 4
            val volume = document.named("VIEW_VOLUME").single()
            volume.args.size shouldBe 9
            volume.args[0] shouldBe Part21Value.Enumeration("PARALLEL")
            document
                .named("MODEL_GEOMETRIC_VIEW")
                .single()
                .args.size shouldBe 4
            val planarBox = document.named("PLANAR_BOX").single()
            planarBox.args.size shouldBe 4
            val window = document.instances.single { it.id == refId(planarBox.args[3]) } as Part21SimpleInstance
            val corner = document.instances.single { it.id == refId(window.args[1]) } as Part21SimpleInstance
            val coordinates = (corner.args[1] as Part21Value.ListValue).items.map { (it as Part21Value.Num).lexeme }
            coordinates shouldBe listOf("-30.0", "-30.0", "105.0")
            (volume.args[2] as Part21Value.Num).lexeme shouldBe "105.0"
            document.named("DRAUGHTING_MODEL").size shouldBe 2
            document.instances.filterIsInstance<Part21ComplexInstance>().size shouldBe
                parse(box).instances.filterIsInstance<Part21ComplexInstance>().size
        }

        "a file without a view reads as empty" {
            Ap242SavedViews.read(box).shouldBeEmpty()
        }

        "broken views are skipped and never crash the reader" {
            val good = Ap242SavedViews.append(box, spec(BELOW))
            val document = parse(good)
            val view = document.named("MODEL_GEOMETRIC_VIEW").single()
            val viewLine = good.lines().single { it.startsWith("#${view.id}=") }
            val planeLine = good.lines().single { "=PLANE('kSTEP section" in it }
            val cameraLine = good.lines().single { "=CAMERA_MODEL_D3_MULTI_CLIPPING(" in it }
            val planeId = planeLine.substringBefore('=')
            val cameraId = cameraLine.substringBefore('=')
            val tampered =
                listOf(
                    // the representation is not a draughting model
                    good.replace(viewLine, viewLine.replace(Regex("#\\d+\\);$"), "#16);")),
                    // the plane has no placement
                    good.replace(planeLine, "$planeId=PLANE('kSTEP section',#18);"),
                    // the clipping list names the camera itself
                    good.replace(cameraLine, cameraLine.replace(Regex("\\(#\\d+\\)\\);$"), "($cameraId));")),
                    // an overlong list
                    good.replace(
                        cameraLine,
                        cameraLine.replace(
                            Regex("\\((#\\d+)\\)\\);$"),
                        ) { m -> "(" + List(65) { m.groupValues[1] }.joinToString(",") + "));" },
                    ),
                    good.replace(cameraLine, cameraLine.replace(Regex("\\(#\\d+\\)\\);$"), "());")),
                )
            tampered.forEach {
                (it == good) shouldBe false
                Ap242SavedViews.read(it).shouldBeEmpty()
            }
            val union =
                good.replace(planeLine, "$planeId=CAMERA_MODEL_D3_MULTI_CLIPPING_UNION('u',($planeId,$planeId));")
            val read = Ap242SavedViews.read(union).single()
            read.intersection shouldBe false
            read.planes.shouldBeEmpty()
        }

        "the name of the camera is the fallback name" {
            val good = Ap242SavedViews.append(box, spec(BELOW))
            val viewLine = good.lines().single { "=MODEL_GEOMETRIC_VIEW(" in it }
            val unnamed = good.replace(viewLine, viewLine.replace("('kSTEP section X 40 %',", "('',"))
            Ap242SavedViews.read(unnamed).single().name shouldStartWith "kSTEP section X"
        }
    })
