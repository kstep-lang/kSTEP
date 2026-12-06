package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.sketch.SketchDefinition
import dev.kstep.sketch.SketchFeature
import dev.kstep.sketch.SketchFeatureCodec
import dev.kstep.sketch.SketchOperation
import dev.kstep.sketch.SketchSources
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/**
 * Welle G10a (ADR-0117): a stored feature history with sketches, "definition by key", through BOTH native bridges.
 * Hand-computed: a 40 x 20 plate extruded by 10 has V = 8000; rounding its four vertical edges at r = 1 removes
 * 4 * (1 - pi / 4) * 10 = 8.584; at width 60 the plate has V = 12000. The ring revolved about Y: 2 pi 15 (100 - 4 pi).
 */
class OcctSketchHistoryFormatTest :
    StringSpec({
        val both =
            OcctKernel.availability() is OcctAvailability.Available &&
                PlaneGcsSolver.availability() is PlaneGcsAvailability.Available

        val plateDefinition: SketchDefinition = { p ->
            rectangle(0.0, 0.0, p["width"], 20.0, names = listOf("bl", "br", "tr", "tl"))
        }
        val ringDefinition: SketchDefinition = { _ ->
            val frame = rectangle(10.0, 0.0, 10.0, 10.0)
            val centre = point(15.0, 5.0)
            offset(frame.bottomLeft, centre, dx = 5.0, dy = 5.0)
            circle(centre, 2.0)
        }
        val codec = SketchFeatureCodec(mapOf("plate" to plateDefinition, "ring" to ringDefinition))
        val corners = SketchSources.corners("bl", "br", "tr", "tl")
        val loss = 4.0 * (1.0 - Math.PI / 4.0) * 10.0

        fun plate(width: Double) =
            SketchFeature(mapOf("width" to width), SketchOperation.Extrude(10.0), true, "plate", plateDefinition)

        fun rounded(width: Double) =
            FeatureSequence(
                listOf(plate(width), SelectedFilletFeature(0, GeneratedEdges(0, corners, GeneratedRole.SIDE, 4), 1.0)),
            )

        fun reload(sequence: FeatureSequence) =
            FeatureHistoryFormat.decode(FeatureHistoryFormat.encode(sequence, listOf(codec)), listOf(codec))

        "a stored sketch extrude with a named-corner fillet rebuilds to the same volume and counts".config(
            enabled = both,
        ) {
            val sequence = rounded(40.0)
            val loaded = reload(sequence)
            // SketchFeature.equals compares the definition by identity: equality proves the registry's lambda came back
            loaded shouldBe sequence
            FeatureRebuilder.rebuild(sequence).use { a ->
                FeatureRebuilder.rebuild(loaded).use { b ->
                    a.final.volume shouldBe (8000.0 - loss plusOrMinus 1e-6)
                    b.final.volume shouldBe (a.final.volume plusOrMinus 1e-9)
                    b.final.topology shouldBe a.final.topology
                    b.shapes[0].volume shouldBe (8000.0 plusOrMinus 1e-6)
                }
            }
        }

        "a parameter edited after reload flows through the sketch and the named fillet".config(enabled = both) {
            val loaded = reload(rounded(40.0))
            val edited =
                FeatureSequence(
                    listOf((loaded.features[0] as SketchFeature).withParameter("width", 60.0), loaded.features[1]),
                )
            FeatureRebuilder.rebuild(edited).use { r ->
                r.shapes[0].volume shouldBe (12000.0 plusOrMinus 1e-6)
                r.final.volume shouldBe (12000.0 - loss plusOrMinus 1e-6)
            }
            FeatureRebuilder.rebuild(rounded(60.0)).use { direct ->
                FeatureRebuilder.rebuild(edited).use { viaFile ->
                    viaFile.final.volume shouldBe
                        (direct.final.volume plusOrMinus 1e-9)
                }
            }
        }

        "a stored sketch revolve rebuilds to its Pappus volume".config(enabled = both) {
            val sequence =
                FeatureSequence(
                    listOf(
                        SketchFeature(
                            emptyMap(),
                            SketchOperation.Revolve(360.0, RevolveAxis.Y),
                            true,
                            "ring",
                            ringDefinition,
                        ),
                    ),
                )
            val loaded = reload(sequence)
            loaded shouldBe sequence
            FeatureRebuilder.rebuild(loaded).use { r ->
                r.final.volume shouldBe (2.0 * Math.PI * 15.0 * (100.0 - 4.0 * Math.PI) plusOrMinus 1e-2)
                r.final.topology.faces shouldBe 5
            }
        }
    })
