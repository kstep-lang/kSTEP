package dev.kstep.geometry

import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.feature.remapIndices
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Welle G3 (ADR-0109): the pocket source rules and the wall classification, all without OCCT. */
class PocketNamingPlanningTest :
    StringSpec({
        val top = SelectFaces(Faces.atMax(Direction3.Z), expected = 1)
        val rect = PocketProfile.Rectangle(10.0, 10.0)
        val circle = PocketProfile.Circle(8.0)
        val blind = PocketDepth.Blind(5.0)
        val through = PocketDepth.Through
        val box = BoxFeature(40.0, 30.0, 20.0)

        fun features(
            sources: List<GenerationSource>,
            role: GeneratedRole,
            profile: PocketProfile = rect,
            depth: PocketDepth = blind,
        ) = listOf(
            box,
            PocketFeature(0, top, profile, depth),
            SelectedFilletFeature(1, GeneratedEdges(1, sources, role), 1.0),
        )

        fun validate(f: List<dev.kstep.geometry.feature.Feature>) =
            FeatureRebuilder.validateStructure(FeatureSequence(f))

        fun reject(
            f: List<dev.kstep.geometry.feature.Feature>,
            fragment: String,
        ) {
            shouldThrow<IllegalArgumentException> { validate(f) }.message!! shouldContain fragment
        }

        val corners = (0..3).map { PocketCorner(it) }
        val wall = listOf<GenerationSource>(PocketWall(0))

        "corners with SIDE and walls with every fitting role are accepted" {
            validate(features(corners, GeneratedRole.SIDE))
            for (role in listOf(GeneratedRole.SECTION, GeneratedRole.RIM_ENTRY, GeneratedRole.FLOOR)) {
                validate(features(wall, role))
            }
            validate(features(wall, GeneratedRole.RIM_EXIT, depth = through))
            validate(features(wall, GeneratedRole.RIM_ENTRY, profile = circle))
        }

        "indices beyond the profile, corners on a circle and impossible roles are refused" {
            reject(features(listOf(PocketCorner(0)), GeneratedRole.SIDE, profile = circle), "0 corners")
            reject(features(listOf(PocketCorner(4)), GeneratedRole.SIDE), "4 corners")
            reject(features(listOf(PocketWall(4)), GeneratedRole.SECTION), "4 walls")
            reject(features(listOf(PocketWall(1)), GeneratedRole.SECTION, profile = circle), "1 walls")
            reject(features(wall, GeneratedRole.FLOOR, depth = through), "does not support role")
            reject(features(wall, GeneratedRole.RIM_EXIT), "does not support role")
            reject(features(corners, GeneratedRole.RIM_ENTRY), "does not support role")
            reject(features(corners + PocketWall(0), GeneratedRole.SIDE), "does not support role")
            reject(features(listOf(ProfileVertex(0)), GeneratedRole.SIDE), "derived feature")
            reject(features(listOf(HoleWall), GeneratedRole.SECTION), "does not fit a pocket")
            reject(features(listOf(BooleanSection), GeneratedRole.SECTION), "does not fit a pocket")
            reject(
                features(listOf(OperandFaces(0, Faces.atMax(Direction3.Z))), GeneratedRole.SECTION),
                "does not fit a pocket",
            )
            reject(features(listOf(PocketWall(0), PocketWall(0)), GeneratedRole.SECTION), "duplicate")
            reject(features((0..1024).map { PocketWall(it % 1024) }, GeneratedRole.SECTION), "at most")
            shouldThrow<IllegalArgumentException> { PocketCorner(-1) }
            shouldThrow<IllegalArgumentException> { PocketWall(OcctKernel.MAX_POCKET_PROFILE_POINTS) }
        }

        "pocket sources do not fit a hole" {
            val f =
                listOf(
                    box,
                    HoleFeature(0, 8.0, 6.0, 20.0, 15.0, 20.0),
                    SelectedFilletFeature(1, GeneratedEdges(1, wall, GeneratedRole.SECTION), 1.0),
                )
            shouldThrow<IllegalArgumentException> { validate(f) }.message!! shouldContain "cannot be named by"
        }

        "pocket names are followed through a later step and survive removal and moves of unrelated features" {
            validate(
                listOf(
                    box,
                    PocketFeature(0, top, rect, blind),
                    TranslateFeature(1, 1.0, 0.0, 0.0),
                    SelectedFilletFeature(2, GeneratedEdges(1, corners, GeneratedRole.SIDE), 1.0),
                ),
            )
            val consumer = SelectedFilletFeature(1, GeneratedEdges(1, corners, GeneratedRole.SIDE), 1.0)
            val shifted = consumer.remapIndices { it + 1 } as SelectedFilletFeature
            (shifted.edges as GeneratedEdges).sources shouldBe corners
        }

        "changing the profile to a circle while a corner is named is refused" {
            val h = FeatureHistory(FeatureSequence(features(corners, GeneratedRole.SIDE)))
            shouldThrow<RuntimeException> { h.update(1) { (it as PocketFeature).copy(profile = circle) } }
            (h.current.features[1] as PocketFeature).profile shouldBe rect
        }

        "descriptions are short" {
            for (source in listOf(PocketCorner(1023), PocketWall(1023))) {
                source.describe().length shouldBeLessThanOrEqual 64
            }
            PocketCorner(3).describe() shouldBe "PocketCorner(3)"
        }

        fun line(
            index: Int,
            a: Point3,
            b: Point3,
        ) = EdgeInfo(
            index,
            EdgeKind.LINE,
            1.0,
            a,
            b,
            Point3((a.x + b.x) / 2, (a.y + b.y) / 2, (a.z + b.z) / 2),
            null,
            null,
            null,
            false,
            false,
            emptyList(),
        )

        fun at(z: Double) = line(0, Point3(0.0, 0.0, z), Point3(1.0, 0.0, z))
        val origin = Point3(20.0, 15.0, 20.0)

        "classifyPocketWall splits entry and one exit plane, and refuses a stepped exit" {
            val entry = at(20.0).copy(index = 0)
            val exit = at(0.0).copy(index = 1)
            classifyPocketWall(listOf(entry, exit), origin, Direction3.Z, 1e-5) shouldBe (listOf(0) to listOf(1))
            val step = at(5.0).copy(index = 2)
            shouldThrow<EdgeNamingException> {
                classifyPocketWall(listOf(entry, exit, step), origin, Direction3.Z, 1e-5)
            }.message!! shouldContain "not one plane"
            val upright = line(3, Point3(0.0, 0.0, 5.0), Point3(0.0, 0.0, 0.0))
            shouldThrow<EdgeNamingException> {
                classifyPocketWall(listOf(entry, upright), origin, Direction3.Z, 1e-5)
            }
        }

        "a corner with two images is a role error, not a pick" {
            val queries = DerivedQueries(intArrayOf(0, POCKET_KIND_CORNER, 0), intArrayOf(0))
            val edges = listOf(at(0.0).copy(index = 0), at(5.0).copy(index = 1))
            val (roles, errors) =
                pocketRoles(
                    0,
                    PocketCorner(0),
                    queries,
                    listOf(DerivedImages(listOf(0, 1), emptyList())),
                    edges,
                    origin,
                    Direction3.Z,
                    false,
                    false,
                    1e-5,
                )
            roles[GeneratedRole.SIDE] shouldBe listOf(0, 1)
            errors[GeneratedRole.SIDE]!!.message!! shouldContain "exactly one edge"
        }

        "an open pocket has no RIM_EXIT, an inside through pocket still has one" {
            val openPocket = PocketFeature(0, top, rect, through, PocketBoundary.OPEN)
            val f =
                listOf(box, openPocket, SelectedFilletFeature(1, GeneratedEdges(1, wall, GeneratedRole.RIM_EXIT), 1.0))
            reject(f, "RIM_EXIT")
            validate(features(wall, GeneratedRole.RIM_EXIT, depth = through))
            validate(
                listOf(box, openPocket, SelectedFilletFeature(1, GeneratedEdges(1, wall, GeneratedRole.SECTION), 1.0)),
            )
        }

        "an open wall: exactly the edges in the face plane are the entry, depths of the others may vary" {
            val origin = Point3(0.0, 0.0, 20.0)

            val entry = line(4, Point3(0.0, 0.0, 20.0), Point3(5.0, 0.0, 20.0))
            val upright = line(7, Point3(5.0, 0.0, 20.0), Point3(5.0, 0.0, 15.0))
            val second = line(9, Point3(0.0, 1.0, 20.0), Point3(5.0, 1.0, 20.0))
            classifyOpenPocketWall(listOf(entry, upright), origin, Direction3.Z, 1e-5) shouldBe listOf(4)
            classifyOpenPocketWall(listOf(entry, second, upright), origin, Direction3.Z, 1e-5) shouldBe listOf(4, 9)
            classifyOpenPocketWall(listOf(upright), origin, Direction3.Z, 1e-5) shouldBe emptyList()

            fun errorsOf(edges: List<EdgeInfo>) =
                pocketRoles(
                    0,
                    PocketWall(0),
                    DerivedQueries(intArrayOf(0, POCKET_KIND_WALL, 0), intArrayOf(0)),
                    listOf(DerivedImages(edges.indices.toList(), emptyList())),
                    edges.mapIndexed { i, e -> e.copy(index = i) },
                    origin,
                    Direction3.Z,
                    true,
                    true,
                    1e-5,
                ).second
            errorsOf(listOf(entry, upright))[GeneratedRole.RIM_ENTRY] shouldBe null
            errorsOf(listOf(entry, second))[GeneratedRole.RIM_ENTRY]!!.message!! shouldContain "exactly one"
            errorsOf(listOf(upright))[GeneratedRole.RIM_ENTRY]!!.message!! shouldContain "exactly one"
            errorsOf(emptyList())[GeneratedRole.SECTION]!!.message!! shouldContain "does not meet"
        }
        // Welle L4b (ADR-0135): wall classification on a curved face, without OCCT.
        val cylinder = PocketSurface(PocketSurfaceKind.CYLINDER, Point3(0.0, 0.0, 0.0), Direction3.Z, 10.0, 0.0)
        val sphere = PocketSurface(PocketSurfaceKind.SPHERE, Point3(0.0, 0.0, 0.0), Direction3.Z, 15.0, 0.0)
        // a cone with its apex at z = -60 opening towards +z: radius 0.2 |z + 60|
        val cone =
            PocketSurface(PocketSurfaceKind.CONE, Point3(0.0, 0.0, -60.0), Direction3.Z, 12.0, kotlin.math.atan(0.2))

        fun onCylinder(index: Int) = line(index, Point3(-10.0, 0.0, 16.0), Point3(-10.0, 0.0, 24.0))

        "classifyCurvedPocketWall: the distance from the surface of a cylinder, a cone and a sphere" {
            cylinder.distance(Point3(-10.0, 0.0, 5.0)) shouldBe (0.0 plusOrMinus 1e-12)
            cylinder.distance(Point3(-7.0, 0.0, 5.0)) shouldBe (3.0 plusOrMinus 1e-12)
            sphere.distance(Point3(0.0, 0.0, 15.0)) shouldBe (0.0 plusOrMinus 1e-12)
            sphere.distance(Point3(0.0, 0.0, 12.0)) shouldBe (3.0 plusOrMinus 1e-12)
            // at z = 15 the radius is 0.2 * 75 = 15
            cone.distance(Point3(15.0, 0.0, 15.0)) shouldBe (0.0 plusOrMinus 1e-9)
            cone.distance(Point3(0.0, -12.0, 0.0)) shouldBe (0.0 plusOrMinus 1e-9)
            (cone.distance(Point3(10.0, 0.0, 15.0)) > 1.0) shouldBe true
        }

        "classifyCurvedPocketWall: an edge on the face is the entry, the floor edge is the rest, tolerance applies" {
            val onFace = line(2, Point3(-10.0, 0.0, 16.0), Point3(-10.0, 0.0, 24.0))
            val floor = line(5, Point3(-7.0, 0.0, 16.0), Point3(-7.0, 0.0, 24.0))
            classifyCurvedPocketWall(listOf(onFace, floor), cylinder, 1e-5) shouldBe (listOf(2) to listOf(5))
            // 1e-6 off the face still counts, 1e-4 off does not
            val near = onFace.copy(mid = Point3(-10.0 + 1e-6, 0.0, 20.0), index = 3)
            val far = onFace.copy(mid = Point3(-10.0 + 1e-4, 0.0, 20.0), index = 4)
            classifyCurvedPocketWall(listOf(near, far), cylinder, 1e-5) shouldBe (listOf(3) to listOf(4))
            // an edge whose START is off the face is not an entry although its mid point is on it
            val bent = onFace.copy(start = Point3(-9.0, 0.0, 16.0), index = 6)
            classifyCurvedPocketWall(listOf(bent), cylinder, 1e-5) shouldBe (emptyList<Int>() to listOf(6))
        }

        "pocketRoles on a curved face: exactly one entry and one floor edge, no exit, a second entry is an error" {
            val entry = onCylinder(0)
            val floor = line(1, Point3(-7.0, 0.0, 16.0), Point3(-7.0, 0.0, 24.0))

            fun rolesOf(
                section: List<EdgeInfo>,
                floors: List<EdgeInfo>,
                surface: PocketSurface = cylinder,
            ): Pair<Map<GeneratedRole, List<Int>>, Map<GeneratedRole, EdgeNamingException>> {
                val all = (section + floors).mapIndexed { i, e -> e.copy(index = i) }
                val queries =
                    DerivedQueries(intArrayOf(0, POCKET_KIND_WALL, 0, 0, POCKET_KIND_FLOOR, 0), intArrayOf(0, 0))
                return pocketRoles(
                    0,
                    PocketWall(0),
                    queries,
                    listOf(
                        DerivedImages(section.indices.toList(), emptyList()),
                        DerivedImages(floors.indices.map { it + section.size }, emptyList()),
                    ),
                    all,
                    Point3(-10.0, 0.0, 20.0),
                    Direction3(-1.0, 0.0, 0.0),
                    false,
                    false,
                    1e-5,
                    surface,
                )
            }
            val (roles, errors) = rolesOf(listOf(entry), listOf(floor))
            roles[GeneratedRole.RIM_ENTRY] shouldBe listOf(0)
            roles[GeneratedRole.FLOOR] shouldBe listOf(1)
            errors[GeneratedRole.RIM_ENTRY] shouldBe null
            errors[GeneratedRole.FLOOR] shouldBe null
            errors[GeneratedRole.RIM_EXIT]!!.message!! shouldContain "blind pocket has no exit"
            // a wall across the seam has two entry edges
            val twoEntries = rolesOf(listOf(entry, entry.copy(index = 9)), listOf(floor)).second
            twoEntries[GeneratedRole.RIM_ENTRY]!!.message!! shouldContain
                "exactly one edge on the pocketed cylinder face"
            // no entry edge at all
            rolesOf(listOf(floor), listOf(floor)).second[GeneratedRole.RIM_ENTRY]!!.message!! shouldContain
                "exactly one"
            // two floor edges
            rolesOf(listOf(entry), listOf(floor, floor)).second[GeneratedRole.FLOOR]!!.message!! shouldContain
                "exactly one floor edge"
        }
    })
