package dev.kstep.geometry

import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.ChamferFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureHistoryErrorKind
import dev.kstep.geometry.feature.FeatureHistoryException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.MirrorFeature
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.ScaleFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.ThickenFeature
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.geometry.feature.io.FeatureHistoryFormatException
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.and
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** GeneratedFaces (ADR-0134) structure is validated in Kotlin BEFORE any native call: these cases need no OCCT. */
class GeneratedFacesPlanningTest :
    StringSpec({
        val profile =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 0.0), ProfilePoint(10.0, 10.0), ProfilePoint(0.0, 10.0))
        val extrude = ExtrudeFeature(profile, 5.0)
        val edge = listOf<GenerationSource>(ProfileEdge(0))
        val shell = { reference: GeneratedFaces, base: Int -> ShellFeature(base, reference, 1.0) }

        fun reject(
            features: List<Feature>,
            fragment: String,
        ) {
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.validateStructure(FeatureSequence(features)) }
                .message!! shouldContain fragment
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.rebuild(FeatureSequence(features)) }
        }

        fun accept(features: List<Feature>) = FeatureRebuilder.validateStructure(FeatureSequence(features))

        "a sweep, a path through translate, boolean, hole, fillet and an inward shell are accepted" {
            accept(listOf(extrude, shell(GeneratedFaces(0, edge, GeneratedRole.END), 0)))
            accept(
                listOf(
                    extrude,
                    TranslateFeature(0, 1.0, 0.0, 0.0),
                    MirrorFeature(1, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                    ScaleFeature(2, 2.0, 0.0, 0.0, 0.0),
                    HoleFeature(3, 1.0, 1.0, 5.0, 5.0, 20.0),
                    shell(GeneratedFaces(0, edge, GeneratedRole.START), 4),
                ),
            )
            accept(
                listOf(
                    extrude,
                    BoxFeature(1.0, 1.0, 1.0),
                    BooleanFeature(BooleanOperation.CUT, 0, 1),
                    FilletFeature(2, listOf(0), 0.1),
                    ChamferFeature(3, listOf(0), 0.1),
                    shell(GeneratedFaces(0, edge, GeneratedRole.SIDE), 4),
                ),
            )
        }

        "box, cylinder, cone, loft and the derived generators cannot be face generators" {
            val ge = GeneratedFaces(0, edge, GeneratedRole.SIDE)
            reject(listOf(BoxFeature(1.0, 1.0, 1.0), shell(ge, 0)), "BoxFeature")
            reject(listOf(CylinderFeature(1.0, 1.0), shell(ge, 0)), "CylinderFeature")
            reject(listOf(ConeFeature(1.0, 2.0, 1.0), shell(ge, 0)), "ConeFeature")
            reject(
                listOf(extrude, TranslateFeature(0, 1.0, 0.0, 0.0), shell(GeneratedFaces(1, edge), 1)),
                "TranslateFeature",
            )
            reject(listOf(extrude, FilletFeature(0, listOf(0), 0.1), shell(GeneratedFaces(1, edge), 1)), "ADR-0134")
            reject(
                listOf(extrude, shell(GeneratedFaces(0, edge), 0), shell(GeneratedFaces(1, edge), 1)),
                "ShellFeature",
            )
            val loft =
                LoftFeature(
                    listOf(
                        LoftSection(ProfileLoop(squareSegments(0.0)), 0.0),
                        LoftSection(ProfileLoop(squareSegments(0.0)), 5.0),
                    ),
                )
            reject(listOf(loft, shell(GeneratedFaces(0, listOf(LoftEdge(0, 0)), GeneratedRole.START), 0)), "loft")
        }

        "a multi-body sweep, vertex and derived sources and roles that name no face are refused" {
            val region = ProfileRegion(ProfileLoop(squareSegments(0.0)))
            val multi = ExtrudeRegionsFeature(listOf(region, ProfileRegion(ProfileLoop(squareSegments(20.0)))), 5.0)
            reject(
                listOf(multi, shell(GeneratedFaces(0, listOf(MultiRegionEdge(0, 0, 0)), GeneratedRole.END), 0)),
                "multi-body",
            )
            reject(listOf(extrude, shell(GeneratedFaces(0, listOf(ProfileVertex(0)), GeneratedRole.SIDE), 0)), "vertex")
            reject(
                listOf(extrude, shell(GeneratedFaces(0, listOf(PointAt(0.0, 0.0)), GeneratedRole.SIDE), 0)),
                "vertex",
            )
            reject(listOf(extrude, shell(GeneratedFaces(0, listOf(BooleanSection), GeneratedRole.SIDE), 0)), "derived")
            for (role in listOf(
                GeneratedRole.BOUNDARY,
                GeneratedRole.SECTION,
                GeneratedRole.CAVITY,
                GeneratedRole.OFFSET,
            )) {
                reject(listOf(extrude, shell(GeneratedFaces(0, edge, role), 0)), "does not name a face")
            }
        }

        "index, count and duplicate rules mirror GeneratedEdges" {
            reject(listOf(extrude, shell(GeneratedFaces(1, edge), 0)), "featureIndex 1")
            reject(listOf(extrude, shell(GeneratedFaces(-1, edge), 0)), "featureIndex -1")
            reject(listOf(extrude, shell(GeneratedFaces(0, emptyList()), 0)), "at least one source")
            reject(listOf(extrude, shell(GeneratedFaces(0, listOf(ProfileEdge(0), ProfileEdge(0))), 0)), "duplicate")
            val many = (0..OcctKernel.MAX_NAMING_SOURCES).map { ProfileEdge(it) }
            reject(listOf(extrude, shell(GeneratedFaces(0, many), 0)), "at most")
        }

        "two operation paths are ambiguous and not an ancestor is refused" {
            reject(
                listOf(
                    extrude,
                    TranslateFeature(0, 1.0, 0.0, 0.0),
                    TranslateFeature(0, 2.0, 0.0, 0.0),
                    BooleanFeature(BooleanOperation.UNION, 1, 2),
                    shell(GeneratedFaces(0, edge), 3),
                ),
                "ambiguous",
            )
            reject(
                listOf(
                    extrude,
                    BoxFeature(1.0, 1.0, 1.0),
                    TranslateFeature(1, 1.0, 0.0, 0.0),
                    shell(GeneratedFaces(0, edge), 2),
                ),
                "not an ancestor",
            )
        }

        "a path through thicken, recess or an outward shell has no face history; a draft has (ADR-0138)" {
            val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
            val top =
                dev.kstep.geometry.feature
                    .SelectFaces(Faces.atMax(Direction3.Z))
            val ge = GeneratedFaces(0, edge, GeneratedRole.END)
            // ADR-0138: the native draft records one-to-one face fates, so a path through a draft is planned
            accept(listOf(extrude, DraftFeature(0, top, 5.0, neutral), shell(ge, 1)))
            reject(
                listOf(extrude, ThickenFeature(0, top, 1.0), shell(ge, 1)),
                "thicken and recess record no face history",
            )
            reject(
                listOf(extrude, RecessFeature(0, top, 1.0), shell(ge, 1)),
                "thicken and recess record no face history",
            )
            reject(
                listOf(extrude, ShellFeature(0, top, 1.0, ShellDirection.OUTWARD), shell(ge, 1)),
                "OUTWARD",
            )
            // as a direct generator-consumer the same draft is fine (no step in between)
            accept(listOf(extrude, DraftFeature(0, ge, 5.0, neutral)))
        }

        "an unsupported operation on a sibling branch does not block a valid path" {
            val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
            val top =
                dev.kstep.geometry.feature
                    .SelectFaces(Faces.atMax(Direction3.Z))
            val ge = GeneratedFaces(0, edge, GeneratedRole.END)
            for (sibling in listOf(
                DraftFeature(1, top, 5.0, neutral),
                ThickenFeature(1, top, 1.0),
                RecessFeature(1, top, 1.0),
                ShellFeature(1, top, 1.0, ShellDirection.OUTWARD),
            )) {
                // feature 2 sits between the generator and the consumer in index order but on another branch
                accept(
                    listOf(
                        extrude,
                        BoxFeature(1.0, 1.0, 1.0),
                        sibling,
                        TranslateFeature(0, 1.0, 0.0, 0.0),
                        shell(ge, 3),
                    ),
                )
            }
        }

        "a hostile deep selector in a GeneratedFaces source is bounded, not a stack overflow" {
            var deep = Faces.atMax(Direction3.Z)
            repeat(10_000) { deep = deep and Faces.atMin(Direction3.Z) }
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.validateStructure(
                    FeatureSequence(
                        listOf(extrude, shell(GeneratedFaces(0, listOf(OperandFaces(0, deep)), GeneratedRole.END), 0)),
                    ),
                )
            }
        }

        "a hostile deep within-selector is bounded before anything hashes it" {
            var deep = Faces.atMax(Direction3.Z)
            repeat(10_000) { deep = deep and Faces.atMin(Direction3.Z) }
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.validateStructure(
                    FeatureSequence(listOf(extrude, shell(GeneratedFaces(0, edge, within = deep), 0))),
                )
            }
        }

        "a pocket accepts a GeneratedFaces reference structurally" {
            accept(
                listOf(
                    extrude,
                    PocketFeature(
                        0,
                        GeneratedFaces(0, edge, GeneratedRole.END, expected = 1),
                        PocketProfile.Rectangle(2.0, 2.0),
                        PocketDepth.Blind(1.0),
                    ),
                ),
            )
        }

        "moving and removing keep GeneratedFaces.featureIndex consistent and protect the generator" {
            val h =
                FeatureHistory(
                    FeatureSequence(listOf(extrude, shell(GeneratedFaces(0, edge, GeneratedRole.END), 0))),
                )
            h.add(BoxFeature(1.0, 1.0, 1.0), at = 0)
            (h.current.features[2] as ShellFeature).baseIndex shouldBe 1
            ((h.current.features[2] as ShellFeature).openFaces as GeneratedFaces).featureIndex shouldBe 1
            shouldThrow<FeatureHistoryException> { h.remove(1) }.let {
                it.kind shouldBe FeatureHistoryErrorKind.REFERENCED_BY_LATER_FEATURE
                it.dependents shouldBe listOf(2)
            }
            h.remove(0)
            ((h.current.features[1] as ShellFeature).openFaces as GeneratedFaces).featureIndex shouldBe 0
            h.undo()
            ((h.current.features[2] as ShellFeature).openFaces as GeneratedFaces).featureIndex shouldBe 1
        }

        "the codec round-trips generated-faces and refuses an unknown key or role" {
            val features =
                FeatureSequence(
                    listOf(
                        extrude,
                        shell(
                            GeneratedFaces(
                                0,
                                edge,
                                GeneratedRole.END,
                                expected = 1,
                                within = Faces.atMax(Direction3.Z),
                            ),
                            0,
                        ),
                    ),
                )
            val text = FeatureHistoryFormat.encode(features)
            text shouldContain "generated-faces"
            FeatureHistoryFormat.decode(text) shouldBe features
            shouldThrow<FeatureHistoryFormatException> {
                FeatureHistoryFormat.decode(text.replace("\"featureIndex\"", "\"bogus\":1,\"featureIndex\""))
            }
            shouldThrow<FeatureHistoryFormatException> {
                FeatureHistoryFormat.decode(
                    text.replace("\"END\"", "\"NOPE\""),
                )
            }
        }
    })

private fun squareSegments(x: Double) =
    listOf(
        ProfileSegment.Line(ProfilePoint(x, 0.0), ProfilePoint(x + 10.0, 0.0)),
        ProfileSegment.Line(ProfilePoint(x + 10.0, 0.0), ProfilePoint(x + 10.0, 10.0)),
        ProfileSegment.Line(ProfilePoint(x + 10.0, 10.0), ProfilePoint(x, 10.0)),
        ProfileSegment.Line(ProfilePoint(x, 10.0), ProfilePoint(x, 0.0)),
    )

// The decoders of ADR-0134 (face sections of the history and generation payloads).
class FaceHistoryDecodeTest :
    StringSpec({
        // one operand, 2 edges (kept -> 0, deleted), 3 faces (kept -> 1, modified -> {0, 2}, lost); result: 1 edge, 3 faces
        val edgeSection = intArrayOf(1, 2, 0, 1, 0, 2, 0)
        val faceSection = intArrayOf(1, 3, 0, 1, 1, 1, 2, 0, 2, 3, 0)

        "a history without a face section has no face operands" {
            decodeEdgeHistory(edgeSection, listOf(2), 1, listOf(3), 3).faceOperands shouldBe null
        }

        "a face section is decoded with the same fates" {
            val h = decodeEdgeHistory(edgeSection + faceSection, listOf(2), 1, listOf(3), 3)
            h.operands[0] shouldBe listOf(EdgeFate.Kept(0), EdgeFate.Deleted)
            h.faceOperands!![0] shouldBe listOf(EdgeFate.Kept(1), EdgeFate.Modified(listOf(0, 2)), EdgeFate.Lost)
        }

        "a malformed face section is rejected" {
            val payload = edgeSection + faceSection
            shouldThrow<IllegalStateException> { decodeEdgeHistory(payload + 0, listOf(2), 1, listOf(3), 3) }
            shouldThrow<IllegalStateException> {
                decodeEdgeHistory(
                    payload.copyOf(payload.size - 1),
                    listOf(2),
                    1,
                    listOf(3),
                    3,
                )
            }
            shouldThrow<IllegalStateException> { decodeEdgeHistory(payload, listOf(2), 1, listOf(4), 3) }
            shouldThrow<IllegalStateException> { decodeEdgeHistory(payload, listOf(2), 1, listOf(3), 2) }
            shouldThrow<IllegalStateException> { decodeEdgeHistory(payload, listOf(2), 1, listOf(3, 3), 3) }
            shouldThrow<IllegalStateException> {
                decodeEdgeHistory(
                    edgeSection + intArrayOf(0),
                    listOf(2),
                    1,
                    listOf(3),
                    3,
                )
            }
            shouldThrow<IllegalStateException> {
                decodeEdgeHistory(
                    edgeSection + intArrayOf(2, 3),
                    listOf(2),
                    1,
                    listOf(3),
                    3,
                )
            }
            shouldThrow<IllegalStateException> {
                decodeEdgeHistory(edgeSection + faceSection.copyOf().also { it[2] = 9 }, listOf(2), 1, listOf(3), 3)
            }
        }

        val e0 = ProfileEdge(0)
        val v0 = ProfileVertex(0)
        val queries = NamingQueries(listOf(v0), doubleArrayOf(0.0, 0.0), listOf(e0), DoubleArray(6))
        // vertex v0 -> {3}; segment: start {0}, end {1}; faces: side {2}, start {}, end {4}; result: 5 edges, 6 faces
        val generation = intArrayOf(1, 1, 3, 1, 1, 0, 1, 1, 1, 1, 2, 0, 1, 4)

        "a generation map with face triples names SIDE, START and END faces" {
            val map = decodeGenerationMap(generation, queries, 5, 6)
            map.faceImages(e0, GeneratedRole.SIDE) shouldBe listOf(2)
            map.faceImages(e0, GeneratedRole.START) shouldBe emptyList()
            map.faceImages(e0, GeneratedRole.END) shouldBe listOf(4)
            shouldThrow<IllegalArgumentException> { map.faceImages(v0, GeneratedRole.SIDE) }.message!! shouldContain
                "vertex"
            shouldThrow<IllegalArgumentException> { map.faceImages(e0, GeneratedRole.CAVITY) }
        }

        "a generation map without face triples reports that face names are not available" {
            val map = decodeGenerationMap(generation.copyOf(8), queries, 5, 6)
            shouldThrow<IllegalArgumentException> { map.faceImages(e0, GeneratedRole.END) }.message!! shouldContain
                "not available"
            map.images(e0, GeneratedRole.END) shouldBe listOf(1)
        }

        "a malformed face section of a generation map is rejected" {
            shouldThrow<IllegalStateException> { decodeGenerationMap(generation + 0, queries, 5, 6) }
            shouldThrow<IllegalStateException> {
                decodeGenerationMap(
                    generation.copyOf(generation.size - 1),
                    queries,
                    5,
                    6,
                )
            }
            shouldThrow<IllegalStateException> { decodeGenerationMap(generation, queries, 5, 4) }
            shouldThrow<IllegalStateException> {
                decodeGenerationMap(generation.copyOf().also { it[9] = 7 }, queries, 5, 6)
            }
        }

        "a map remapped for a compound drops its face names (fail closed)" {
            val map = decodeGenerationMap(generation, queries, 5, 6).remapped(intArrayOf(0, 1, 2, 3, 4))
            shouldThrow<IllegalArgumentException> { map.faceImages(e0, GeneratedRole.END) }.message!! shouldContain
                "not available"
        }
    })
