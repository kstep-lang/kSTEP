package dev.kstep.desktop.feature

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.HelixFeature
import dev.kstep.geometry.feature.MirrorFeature
import dev.kstep.geometry.feature.ScaleFeature
import dev.kstep.geometry.feature.SphereFeature
import dev.kstep.geometry.feature.TorusFeature
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.geometry.select.Point3
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files

class FeatureTreeModelTest :
    StringSpec({
        fun encode(vararg f: Feature) = FeatureHistoryFormat.encode(FeatureSequence(f.toList()))

        fun loaded(vararg f: Feature) =
            FeatureTreeModel.load("h.json", encode(*f)).shouldBeInstanceOf<FeatureTreeState.Loaded>()

        fun params(f: Feature) = FeatureParameterText.text(f, full = false)

        "a history violating the structure rules is refused at load with no sequence to rebuild" {
            val bad =
                encode(BoxFeature(1.0, 1.0, 1.0), ScaleFeature(0, 2.0))
                    .replace(Regex("\"baseIndex\"\\s*:\\s*0"), "\"baseIndex\": 5")
            val load = FeatureTreeModel.loadWithSequence("h.json", bad)
            load.state.shouldBeInstanceOf<FeatureTreeState.LoadFailed>()
            load.sequence shouldBe null
        }

        "a valid history has no structure error" {
            loaded(BoxFeature(1.0, 1.0, 1.0)).structureError shouldBe null
        }

        "the spec examples read as written" {
            params(BoxFeature(40.0, 30.0, 20.0)) shouldBe "40 × 30 × 20"
            params(CylinderFeature(5.0, 20.0)) shouldBe "r 5 · h 20"
            params(ConeFeature(5.0, 2.0, 10.0)) shouldBe "r 5→2 · h 10"
            params(FilletFeature(0, listOf(0, 1, 2), 2.0)) shouldBe "r 2 · 3 edges"
            params(TranslateFeature(0, 10.0, 0.0, 0.0)) shouldBe "Δ 10, 0, 0"
            params(ScaleFeature(0, 2.0)) shouldBe "× 2"
            params(MirrorFeature(0)) shouldBe "normal 1, 0, 0"
            params(
                ExtrudeFeature(
                    listOf(
                        ProfilePoint(0.0, 0.0),
                        ProfilePoint(1.0, 0.0),
                        ProfilePoint(1.0, 1.0),
                        ProfilePoint(0.0, 1.0),
                    ),
                    10.0,
                ),
            ) shouldBe "h 10 · 4 pts"
            params(SphereFeature(5.0)) shouldBe "r 5"
            params(TorusFeature(10.0, 2.0)) shouldBe "R 10 · r 2"
            params(HelixFeature(5.0, 2.0, 10.0)) shouldBe "r 5 · pitch 2 · h 10"
            params(HelixFeature(5.0, 2.0, 10.0, leftHanded = true)) shouldBe "r 5 · pitch 2 · h 10 · left"
            val patch = List(3) { i -> List(4) { j -> Point3(i.toDouble(), j.toDouble(), 0.0) } }
            params(BsplineSurfaceFeature(patch, 2, 3)) shouldBe "3×4 · degree 2×3"
            params(BsplineSurfaceFeature(patch, 2, 3, List(3) { List(4) { 1.0 } })) shouldBe
                "3×4 · degree 2×3 · rational"
        }

        "numbers: four decimals, no trailing zeros, minus zero is zero" {
            FeatureText.number(-0.0) shouldBe "0"
            FeatureText.number(1.23456789) shouldBe "1.2346"
            FeatureText.number(2.50) shouldBe "2.5"
            FeatureText.number(Double.NaN) shouldBe "?"
        }

        "rows are numbered from one and carry references" {
            val s =
                loaded(BoxFeature(1.0, 1.0, 1.0), BoxFeature(2.0, 2.0, 2.0), BooleanFeature(BooleanOperation.CUT, 0, 1))
            s.rows.map { it.ordinal } shouldBe listOf("1", "2", "3")
            s.rows[2].kind shouldBe "boolean"
            s.rows[2].parameters shouldBe "cut ← #1, #2"
            s.rows[2].references shouldBe listOf(0, 1)
            s.rows.all { it.status == FeatureRowStatus.NOT_CHECKED } shouldBe true
            FeatureTreeModel.footer(s) shouldBe "3 features · not rebuilt"
        }

        "round trip through the writer" {
            val s =
                loaded(
                    BoxFeature(10.0, 10.0, 10.0),
                    FilletFeature(0, listOf(0), 1.0),
                    TranslateFeature(1, 1.0, 2.0, 3.0),
                )
            s.rows.map { it.kind } shouldBe listOf("box", "fillet", "translate")
            s.rows[1].parameters shouldBe "r 1 · 1 edge ← #1"
        }

        "long parameters are cut at 60 characters, the reference suffix stays whole" {
            val many = (0 until 40).map { ProfilePoint(it.toDouble(), 0.0) }
            val text = FeatureParameterText.text(ExtrudeFeature(many, 1.0), full = false)
            (text.length <= 60) shouldBe true
            FeatureText.end("x".repeat(100), 60).length shouldBe 60
            FeatureText.end("x".repeat(100), 60).endsWith("…") shouldBe true
        }

        "middle ellipsis keeps both ends" {
            FeatureText.middle("abcdefghij", 6) shouldBe "abc…ij"
            FeatureText.middle("abc", 6) shouldBe "abc"
        }

        "every concrete feature type has a short non-empty parameter text" {
            val samples: List<Feature> =
                listOf(
                    BoxFeature(1.0, 2.0, 3.0),
                    SphereFeature(1.0),
                    ConeFeature(1.0, 1.0, 1.0),
                    CylinderFeature(1.0, 1.0),
                    FilletFeature(0, listOf(0), 1.0),
                    TranslateFeature(0, 0.0, 0.0, 0.0),
                    MirrorFeature(0),
                    ScaleFeature(0, 1.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 1),
                )
            for (f in samples) {
                val t = params(f)
                t.isNotEmpty() shouldBe true
                (t.length <= FeatureText.MAX_PARAMETER_CHARS) shouldBe true
                FeatureParameterText.kind(f).isNotEmpty() shouldBe true
            }
            // a new Feature subclass breaks the exhaustive when in FeatureParameterText at compile time
        }

        "an empty history is loaded with no rows" {
            val s =
                FeatureTreeModel
                    .load("e.json", """{"format":"kstep-feature-history","version":1,"features":[]}""")
                    .shouldBeInstanceOf<FeatureTreeState.Loaded>()
            s.rows shouldBe emptyList()
            FeatureTreeModel.footer(s) shouldBe "No features"
        }

        "footer: singular and plural" {
            FeatureTreeModel.footer(loaded(BoxFeature(1.0, 1.0, 1.0))) shouldBe "1 feature · not rebuilt"
        }

        "withRebuild: success, failure in the middle, first, last, out of range" {
            val base =
                loaded(BoxFeature(1.0, 1.0, 1.0), FilletFeature(0, listOf(0), 9.0), TranslateFeature(1, 1.0, 0.0, 0.0))
            val ok =
                FeatureTreeModel
                    .withRebuild(
                        base,
                        RebuildOutcome.Success,
                    ).shouldBeInstanceOf<FeatureTreeState.Loaded>()
            ok.rows.all { it.status == FeatureRowStatus.OK } shouldBe true
            FeatureTreeModel.footer(ok) shouldBe "3 features · all ok"

            fun statuses(i: Int) =
                (
                    FeatureTreeModel.withRebuild(
                        base,
                        RebuildOutcome.Failed(i, "boom"),
                    ) as FeatureTreeState.Loaded
                ).rows.map { it.status }
            statuses(1) shouldBe listOf(FeatureRowStatus.OK, FeatureRowStatus.FAILED, FeatureRowStatus.NOT_REACHED)
            statuses(0) shouldBe
                listOf(FeatureRowStatus.FAILED, FeatureRowStatus.NOT_REACHED, FeatureRowStatus.NOT_REACHED)
            statuses(2) shouldBe listOf(FeatureRowStatus.OK, FeatureRowStatus.OK, FeatureRowStatus.FAILED)
            statuses(99) shouldBe statuses(2)
            statuses(-5) shouldBe statuses(0)
            val failed = FeatureTreeModel.withRebuild(base, RebuildOutcome.Failed(1, "boom")) as FeatureTreeState.Loaded
            FeatureTreeModel.footer(failed) shouldBe "3 features · failed at #2"
            failed.rows[1].message shouldBe "boom"
        }

        "withRebuild: unavailable and non-loaded states are unchanged" {
            val base = loaded(BoxFeature(1.0, 1.0, 1.0))
            FeatureTreeModel.withRebuild(base, RebuildOutcome.Unavailable("no")) shouldBe base
            FeatureTreeModel.withRebuild(FeatureTreeState.Empty, RebuildOutcome.Success) shouldBe FeatureTreeState.Empty
            val failedLoad = FeatureTreeState.LoadFailed("x", "h", "d")
            FeatureTreeModel.withRebuild(failedLoad, RebuildOutcome.Success) shouldBe failedLoad
        }

        "rebuild messages lose control characters and are capped" {
            val base = loaded(BoxFeature(1.0, 1.0, 1.0))
            val r =
                FeatureTreeModel.withRebuild(
                    base,
                    RebuildOutcome.Failed(0, "a\u0000b\u001b[31m" + "x".repeat(500)),
                ) as FeatureTreeState.Loaded
            val m = r.rows[0].message!!
            (m.length <= 200) shouldBe true
            m.none { it.isISOControl() } shouldBe true
        }

        "load errors get a headline and a detail" {
            fun failure(text: String) =
                FeatureTreeModel.load("f.json", text).shouldBeInstanceOf<FeatureTreeState.LoadFailed>()
            failure("{").headline shouldBe "The file is not valid JSON."
            failure("{").detail shouldContain "MALFORMED_JSON"
            failure("""{"format":"other","version":1,"features":[]}""").headline shouldBe
                "This is not a kSTEP feature history."
            failure("""{"format":"kstep-feature-history","version":7,"features":[]}""").headline shouldBe
                "This feature history version is not supported."
            failure("x".repeat(FeatureHistoryFormat.MAX_DOCUMENT_CHARS + 1)).headline shouldBe
                "The file is too large to open."
            failure(
                """{"format":"kstep-feature-history","version":1,"features":[{"kind":"box","dx":"1","dy":1,"dz":1}]}""",
            ).headline shouldBe "The feature history is invalid."
            failure(
                """{"format":"kstep-feature-history","version":1,"features":[{"kind":"sketch-x"}]}""",
            ).headline shouldBe "The feature history is invalid."
        }

        "files: unreadable, directory, not UTF-8, only the base name is shown" {
            val dir = Files.createTempDirectory("ks-feat")
            try {
                val missing =
                    FeatureTreeModel
                        .loadFile(
                            dir.resolve("nope.json"),
                        ).shouldBeInstanceOf<FeatureTreeState.LoadFailed>()
                missing.headline shouldBe "Could not read the file."
                missing.fileName shouldBe "nope.json"
                FeatureTreeModel.loadFile(dir).shouldBeInstanceOf<FeatureTreeState.LoadFailed>().headline shouldBe
                    "Could not read the file."
                val bad = dir.resolve("bad.json")
                Files.write(bad, byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()))
                FeatureTreeModel.loadFile(bad).shouldBeInstanceOf<FeatureTreeState.LoadFailed>().headline shouldBe
                    "Could not read the file."
                val good = dir.resolve("good.json")
                Files.writeString(good, encode(BoxFeature(1.0, 1.0, 1.0)))
                val s = FeatureTreeModel.loadFile(good).shouldBeInstanceOf<FeatureTreeState.Loaded>()
                s.fileName shouldBe "good.json"
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
