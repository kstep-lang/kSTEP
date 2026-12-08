package dev.kstep.geometry

import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Welle K3 (ADR-0129): the sweep and loft source rules and the loft query layout, all without OCCT. */
class SweepLoftNamingPlanningTest :
    StringSpec({
        fun rect(
            half: Double,
            z: Double = 0.0,
        ): LoftSection {
            val p =
                listOf(
                    ProfilePoint(-half, -half),
                    ProfilePoint(half, -half),
                    ProfilePoint(half, half),
                    ProfilePoint(-half, half),
                )
            return LoftSection(ProfileLoop(p.indices.map { ProfileSegment.Line(p[it], p[(it + 1) % 4]) }), z)
        }

        val circleLoop = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 3.0)))
        val region = ProfileRegion(rect(5.0).loop, listOf(circleLoop))
        val path = SweepPath(Point3(0.0, 0.0, 0.0), listOf(PathSegment.Line(Point3(0.0, 0.0, 20.0))))
        val sweep = SweepRegionFeature(region, path)
        val loft = LoftFeature(listOf(rect(5.0, 0.0), rect(6.0, 10.0), rect(4.0, 20.0)))

        fun validate(
            root: dev.kstep.geometry.feature.Feature,
            sources: List<GenerationSource>,
            role: GeneratedRole,
        ) = FeatureRebuilder.validateStructure(
            FeatureSequence(listOf(root, SelectedFilletFeature(0, GeneratedEdges(0, sources, role), 1.0))),
        )

        fun reject(
            root: dev.kstep.geometry.feature.Feature,
            sources: List<GenerationSource>,
            role: GeneratedRole,
            fragment: String,
        ) {
            shouldThrow<IllegalArgumentException> { validate(root, sources, role) }.message!! shouldContain fragment
        }

        "a path sweep accepts region and coordinate sources with their roles" {
            validate(sweep, listOf(RegionVertex(0, 1), RegionVertex(0, 3), PointAt(5.0, 5.0)), GeneratedRole.SIDE)
            validate(
                sweep,
                listOf(RegionEdge(0, 0), RegionEdge(1, 0), SegmentAt(0.0, 0.0, 1.0, 1.0)),
                GeneratedRole.START,
            )
            validate(sweep, listOf(RegionEdge(0, 2)), GeneratedRole.END)
        }

        "a path sweep refuses foreign sources, wrong roles and bad indices" {
            reject(sweep, listOf(BlendedEdges), GeneratedRole.SIDE, "profile sources")
            reject(sweep, listOf(RegionVertex(0, 0)), GeneratedRole.BOUNDARY, "only fits derived features")
            reject(sweep, listOf(RegionVertex(0, 0)), GeneratedRole.SECTION, "only fits derived features")
            reject(sweep, listOf(ProfileVertex(0)), GeneratedRole.SIDE, "cannot be named by")
            reject(sweep, listOf(MultiRegionVertex(0, 0, 0)), GeneratedRole.SIDE, "cannot be named by")
            reject(sweep, listOf(LoftVertex(0, 0)), GeneratedRole.SIDE, "cannot be named by")
            reject(sweep, listOf(LoftEdge(0, 0)), GeneratedRole.START, "cannot be named by")
            reject(sweep, listOf(RegionVertex(0, 4)), GeneratedRole.SIDE, "out of range")
            reject(sweep, listOf(RegionVertex(2, 0)), GeneratedRole.SIDE, "out of range")
            reject(sweep, listOf(RegionVertex(1, 0)), GeneratedRole.SIDE, "no corner")
            reject(sweep, listOf(RegionEdge(0, 0)), GeneratedRole.SIDE, "does not fit")
            reject(sweep, listOf(RegionVertex(0, 0)), GeneratedRole.START, "does not fit")
            reject(sweep, listOf(PointAt(0.0, 0.0)), GeneratedRole.END, "does not fit")
        }

        "a loft accepts LoftVertex SIDE, LoftEdge of the first section START and of the last END" {
            validate(loft, listOf(LoftVertex(0, 0), LoftVertex(1, 2), LoftVertex(2, 3)), GeneratedRole.SIDE)
            validate(loft, listOf(LoftEdge(0, 0), LoftEdge(0, 3)), GeneratedRole.START)
            validate(loft, listOf(LoftEdge(2, 1)), GeneratedRole.END)
        }

        "a loft refuses inner sections, wrong roles, foreign sources and bad indices" {
            reject(loft, listOf(LoftEdge(1, 0)), GeneratedRole.START, "no START image")
            reject(loft, listOf(LoftEdge(1, 0)), GeneratedRole.END, "no END image")
            reject(loft, listOf(LoftEdge(0, 0)), GeneratedRole.END, "no END image")
            reject(loft, listOf(LoftEdge(2, 0)), GeneratedRole.START, "no START image")
            reject(loft, listOf(LoftEdge(0, 0)), GeneratedRole.SIDE, "does not fit")
            reject(loft, listOf(LoftVertex(0, 0)), GeneratedRole.START, "does not fit")
            reject(loft, listOf(LoftVertex(0, 0), LoftEdge(0, 0)), GeneratedRole.SIDE, "does not fit")
            reject(loft, listOf(LoftVertex(0, 0)), GeneratedRole.BOUNDARY, "only fits derived features")
            reject(loft, listOf(LoftVertex(0, 0)), GeneratedRole.SECTION, "only fits derived features")
            reject(loft, listOf(RegionVertex(0, 0)), GeneratedRole.SIDE, "cannot be named by")
            reject(loft, listOf(PointAt(0.0, 0.0)), GeneratedRole.SIDE, "cannot be named by")
            reject(loft, listOf(ProfileVertex(0)), GeneratedRole.SIDE, "cannot be named by")
            reject(loft, listOf(BlendedEdges), GeneratedRole.SIDE, "cannot be named by")
            reject(loft, listOf(LoftVertex(3, 0)), GeneratedRole.SIDE, "section is out of range")
            reject(loft, listOf(LoftVertex(-1, 0)), GeneratedRole.SIDE, "section is out of range")
            reject(loft, listOf(LoftVertex(0, 4)), GeneratedRole.SIDE, "segment is out of range")
            reject(loft, listOf(LoftVertex(0, 0), LoftVertex(0, 0)), GeneratedRole.SIDE, "duplicate")
        }

        "a loft refuses a circle corner but names the edge of a circle section" {
            val circles = LoftFeature(listOf(LoftSection(circleLoop, 0.0), LoftSection(circleLoop, 5.0)))
            reject(circles, listOf(LoftVertex(0, 0)), GeneratedRole.SIDE, "no corner")
            validate(circles, listOf(LoftEdge(0, 0)), GeneratedRole.START)
            validate(circles, listOf(LoftEdge(1, 0)), GeneratedRole.END)
        }

        "a loft and a sweep refuse too many sources" {
            val many = (0 until OcctKernel.MAX_NAMING_SOURCES + 1).map { PointAt(it.toDouble(), 0.0) }
            reject(sweep, many, GeneratedRole.SIDE, "at most")
        }

        "resolveLoftSources lays the section next to every coordinate query" {
            val sections = listOf(rect(5.0, 0.0), rect(6.0, 10.0))
            val q =
                resolveLoftSources(
                    sections,
                    listOf(LoftVertex(1, 2), LoftVertex(0, 0), LoftEdge(0, 1), LoftEdge(1, 3)),
                )
            q.vertexQuery().toList() shouldBe listOf(1.0, 6.0, 6.0, 0.0, -5.0, -5.0)
            val segments = q.segmentQuery()
            segments.size shouldBe 14
            segments.slice(0..6) shouldBe listOf(0.0, 5.0, -5.0, 5.0, 5.0, 5.0, 0.0)
            segments.slice(7..13) shouldBe listOf(1.0, -6.0, 6.0, -6.0, -6.0, -6.0, 0.0)
        }

        "resolveLoftSources refuses what is not a loft section" {
            val sections = listOf(rect(5.0, 0.0), rect(6.0, 10.0), rect(7.0, 20.0))
            listOf(
                listOf<GenerationSource>(LoftEdge(1, 0)) to "first (0) and the last",
                listOf<GenerationSource>(LoftVertex(0, 9)) to "out of range",
                listOf<GenerationSource>(LoftVertex(5, 0)) to "out of range",
                listOf<GenerationSource>(RegionVertex(0, 0)) to "does not name a loft section",
                listOf<GenerationSource>(MultiRegionEdge(0, 0, 0)) to "does not name a loft section",
                listOf<GenerationSource>(BlendedEdges) to "derived",
                listOf<GenerationSource>(LoftVertex(0, 0), LoftVertex(0, 0)) to "duplicate",
                emptyList<GenerationSource>() to "at least one",
            ).forEach { (sources, fragment) ->
                shouldThrow<IllegalArgumentException> { resolveLoftSources(sections, sources) }.message!! shouldContain
                    fragment
            }
        }

        "the other resolvers refuse loft sources with a pointer to loftNamed" {
            val profile = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(0.0, 1.0))
            shouldThrow<IllegalArgumentException> {
                resolveProfileSources(profile, listOf(LoftVertex(0, 0)))
            }.message!! shouldContain
                "loftNamed"
            shouldThrow<IllegalArgumentException> {
                resolveRegionSources(
                    region,
                    listOf(LoftEdge(0, 0)),
                )
            }.message!! shouldContain
                "loftNamed"
            shouldThrow<IllegalArgumentException> {
                assignMultiRegionSources(listOf(region, region), listOf(LoftEdge(0, 0)))
            }.message!! shouldContain "loftNamed"
        }

        "the loft helpers list the corners of a section" {
            GenerationSources.loftVertices(listOf(rect(1.0), rect(2.0, 5.0)), 1) shouldBe
                (0..3).map { LoftVertex(1, it) }
            shouldThrow<IllegalArgumentException> {
                GenerationSources.loftVertices(listOf(LoftSection(circleLoop, 0.0)), 0)
            }.message!! shouldContain "circle"
        }

        "sources describe themselves" {
            LoftVertex(2, 3).describe() shouldBe "LoftVertex(section=2, segment=3)"
            LoftEdge(0, 1).describe() shouldBe "LoftEdge(section=0, segment=1)"
        }
    })
