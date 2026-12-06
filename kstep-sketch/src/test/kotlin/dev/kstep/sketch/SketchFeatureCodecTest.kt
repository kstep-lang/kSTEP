package dev.kstep.sketch

import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind
import dev.kstep.geometry.feature.io.FeatureHistoryFormatException
import dev.kstep.geometry.select.Point3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

/** Welle G10a (ADR-0117): sketches in a stored feature history, "definition by key". No native code, no solver. */
@Suppress("ktlint:standard:max-line-length")
class SketchFeatureCodecTest :
    StringSpec({
        val plate: SketchDefinition = { p -> rectangle(0.0, 0.0, p["width"], p["height"]) }
        val ring: SketchDefinition = { p -> rectangle(0.0, 0.0, p["size"], p["size"]) }
        val registry = mapOf("plate" to plate, "ring" to ring)
        val codec = SketchFeatureCodec(registry)
        val params = mapOf("width" to 40.0, "height" to 20.0)

        fun load(text: String) = FeatureHistoryFormat.decode(text, listOf(codec))

        fun store(vararg f: dev.kstep.geometry.feature.Feature) =
            FeatureHistoryFormat.encode(FeatureSequence(f.toList()), listOf(codec))

        "an extrude sketch round-trips, equal to the original and with the registered definition" {
            val feature = SketchFeature(params, SketchOperation.Extrude(10.0), true, "plate sketch", plate)
            val back = load(store(feature)).features.single() as SketchFeature
            back shouldBe feature
            back.definition shouldBeSameInstanceAs plate
        }

        "revolve about Y and about a line round-trip" {
            val y =
                SketchFeature(mapOf("size" to 5.0), SketchOperation.Revolve(180.0, RevolveAxis.Y), false, "ring", ring)
            val line =
                SketchFeature(
                    mapOf("size" to 5.0),
                    SketchOperation.Revolve(90.0, RevolveAxisLine(1.0, 2.0, 0.0, 1.0)),
                    true,
                    "ring",
                    ring,
                )
            load(store(y, line)).features shouldBe listOf(y, line)
        }

        "a sweep sketch round-trips" {
            val path = SweepPath(Point3(0.0, 0.0, 0.0), listOf(PathSegment.Line(Point3(0.0, 0.0, 5.0))))
            val feature = SketchFeature(params, SketchOperation.Sweep(path), true, "sweep", plate)
            load(store(feature)).features.single() shouldBe feature
        }

        "parameters are written sorted by name, so the text is deterministic" {
            val a =
                SketchFeature(
                    linkedMapOf("width" to 1.0, "height" to 2.0),
                    SketchOperation.Extrude(1.0),
                    true,
                    "s",
                    plate,
                )
            val b =
                SketchFeature(
                    linkedMapOf("height" to 2.0, "width" to 1.0),
                    SketchOperation.Extrude(1.0),
                    true,
                    "s",
                    plate,
                )
            store(a) shouldBe store(b)
            (store(a).indexOf("\"height\"") < store(a).indexOf("\"width\"")) shouldBe true
        }

        "a parameter edit after reload flows into the decoded feature" {
            val back =
                load(
                    store(SketchFeature(params, SketchOperation.Extrude(10.0), true, "p", plate)),
                ).features.single()
            val edited = (back as SketchFeature).withParameter("width", 50.0)
            edited.parameters["width"] shouldBe 50.0
            edited.definition shouldBeSameInstanceAs plate
        }

        "SketchCorner and SketchEdgeOf sources round-trip next to the sketch" {
            val sketch = SketchFeature(params, SketchOperation.Extrude(10.0), true, "p", plate)
            val fillet =
                SelectedFilletFeature(
                    0,
                    GeneratedEdges(0, listOf(SketchCorner("a"), SketchEdgeOf("a", "b"))),
                    1.0,
                )
            val seq = listOf(sketch, fillet)
            load(store(*seq.toTypedArray())).features shouldBe seq
        }

        "an unregistered definition cannot be stored" {
            val other: SketchDefinition = { p -> rectangle(0.0, 0.0, p["width"], p["height"]) }
            val ex =
                shouldThrow<FeatureHistoryFormatException> {
                    store(SketchFeature(params, SketchOperation.Extrude(1.0), true, "x", other))
                }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL
            ex.path.startsWith("/features/0") shouldBe true
        }

        "two keys for the same definition are refused" {
            shouldThrow<IllegalArgumentException> { SketchFeatureCodec(mapOf("a" to plate, "b" to plate)) }
        }

        "registry keys are validated" {
            shouldThrow<IllegalArgumentException> { SketchFeatureCodec(mapOf("" to plate)) }
            shouldThrow<IllegalArgumentException> { SketchFeatureCodec(mapOf("a".repeat(65) to plate)) }
            shouldThrow<IllegalArgumentException> { SketchFeatureCodec(mapOf("café" to plate)) }
        }

        "an unknown definition key fails on load" {
            val text = store(SketchFeature(params, SketchOperation.Extrude(1.0), true, "p", plate))
            val partial = SketchFeatureCodec(mapOf("ring" to ring))
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(text, listOf(partial)) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL
            ex.path shouldBe "/features/0/definition"
        }

        "a stored sketch without any codec is an unknown kind" {
            val text = store(SketchFeature(params, SketchOperation.Extrude(1.0), true, "p", plate))
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(text) }.kind shouldBe
                FeatureHistoryFormatErrorKind.UNKNOWN_KIND
        }

        "SketchFeature's own limits become INVALID_VALUE on load" {
            val text = store(SketchFeature(params, SketchOperation.Extrude(1.0), true, "p", plate))
            val many = (0..64).joinToString(",") { "\"p$it\": 1.0" }
            val tooMany = text.replace(Regex("\"parameters\": \\{[^}]*}"), "\"parameters\": {$many}")
            shouldThrow<FeatureHistoryFormatException> { load(tooMany) }.kind shouldBe
                FeatureHistoryFormatErrorKind.INVALID_VALUE
            val nonAscii = text.replace("\"width\"", "\"wä\"")
            shouldThrow<FeatureHistoryFormatException> { load(nonAscii) }.kind shouldBe
                FeatureHistoryFormatErrorKind.INVALID_VALUE
        }

        "a non-finite parameter is refused on load, and malformed bodies are located" {
            val text = store(SketchFeature(params, SketchOperation.Extrude(1.0), true, "p", plate))
            val inf = shouldThrow<FeatureHistoryFormatException> { load(text.replace("40.0", "1e999")) }
            inf.kind shouldBe FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER
            inf.path shouldBe "/features/0/parameters/width"
            val extra =
                shouldThrow<FeatureHistoryFormatException> {
                    load(
                        text.replace("\"label\"", "\"surprise\": 1,\n \"label\""),
                    )
                }
            extra.kind shouldBe FeatureHistoryFormatErrorKind.UNKNOWN_FIELD
            val op = shouldThrow<FeatureHistoryFormatException> { load(text.replace("\"extrude\"", "\"twist\"")) }
            op.kind shouldBe FeatureHistoryFormatErrorKind.UNKNOWN_KIND
        }

        "bad point names are refused on store and on load" {
            val sketch = SketchFeature(params, SketchOperation.Extrude(10.0), true, "p", plate)
            val bad = SelectedFilletFeature(0, GeneratedEdges(0, listOf(SketchCorner("café"))), 1.0)
            shouldThrow<FeatureHistoryFormatException> { store(sketch, bad) }.kind shouldBe
                FeatureHistoryFormatErrorKind.INVALID_VALUE
            val good = SelectedFilletFeature(0, GeneratedEdges(0, listOf(SketchCorner("cafe"))), 1.0)
            val text = store(sketch, good).replace("cafe", "café")
            shouldThrow<FeatureHistoryFormatException> { load(text) }.kind shouldBe
                FeatureHistoryFormatErrorKind.INVALID_VALUE
        }

        "other features mix with a sketch in one document" {
            val seq =
                FeatureSequence(
                    listOf(
                        BoxFeature(1.0, 2.0, 3.0),
                        SketchFeature(params, SketchOperation.Extrude(1.0), true, "p", plate),
                    ),
                )
            FeatureHistoryFormat.decode(FeatureHistoryFormat.encode(seq, listOf(codec)), listOf(codec)) shouldBe seq
        }

        "a parameter name with a quote or a backslash is refused on encode, never saved unloadable" {
            for (bad in listOf("w\"x", "w\\x")) {
                val f = SketchFeature(mapOf(bad to 10.0), SketchOperation.Extrude(5.0), true, "l", plate)
                val e = shouldThrow<FeatureHistoryFormatException> { store(f) }
                e.kind shouldBe FeatureHistoryFormatErrorKind.INVALID_VALUE
                e.path shouldBe "/features/0/parameters"
            }
        }

        "an unstorable point name fails encode with a format exception carrying the feature path" {
            val sketch = SketchFeature(params, SketchOperation.Extrude(5.0), true, "l", plate)
            val e =
                shouldThrow<FeatureHistoryFormatException> {
                    store(sketch, SelectedFilletFeature(0, GeneratedEdges(0, listOf(SketchCorner(""))), 1.0))
                }
            e.kind shouldBe FeatureHistoryFormatErrorKind.INVALID_VALUE
            e.path.startsWith("/features/1") shouldBe true
        }
    })
