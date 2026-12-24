package dev.kstep.geometry.feature.io

import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_FEATURE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.INVALID_VALUE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.LIMIT_EXCEEDED
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MALFORMED_JSON
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.MISSING_FIELD
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.TOO_DEEP
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.TOO_LARGE
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_FIELD
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_KIND
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNSUPPORTED_FORMAT
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNSUPPORTED_VERSION
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.WRONG_TYPE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** Welle G10a (ADR-0117): hostile and malformed documents never crash, hang or build anything unvalidated. */
@Suppress("ktlint:standard:max-line-length")
class FeatureHistoryFormatHostileInputTest :
    StringSpec({
        fun doc(
            features: String,
            header: String = "\"format\":\"kstep-feature-history\",\"version\":1",
        ) = "{$header,\"features\":[$features]}"

        val box = "{\"kind\":\"box\",\"dx\":1.0,\"dy\":2.0,\"dz\":3.0}"

        fun reject(
            text: String,
            kind: FeatureHistoryFormatErrorKind,
            path: String? = null,
        ): FeatureHistoryFormatException {
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(text) }
            ex.kind shouldBe kind
            if (path != null) ex.path shouldBe path
            return ex
        }

        fun boxWith(dx: String) = doc("{\"kind\":\"box\",\"dx\":$dx,\"dy\":2.0,\"dz\":3.0}")

        "the baseline document decodes" {
            FeatureHistoryFormat.decode(doc(box)) shouldBe FeatureSequence(listOf(BoxFeature(1.0, 2.0, 3.0)))
        }

        "header problems" {
            reject(doc(box, "\"format\":\"other\",\"version\":1"), UNSUPPORTED_FORMAT, "/format")
            reject(doc(box, "\"version\":1"), MISSING_FIELD, "/format")
            reject(doc(box, "\"format\":\"kstep-feature-history\""), MISSING_FIELD, "/version")
            for (v in listOf("0", "2", "\"1\"", "1.0", "null", "true", "-1")) {
                reject(doc(box, "\"format\":\"kstep-feature-history\",\"version\":$v"), UNSUPPORTED_VERSION, "/version")
            }
            reject("[]", WRONG_TYPE, "")
            reject("\"x\"", WRONG_TYPE, "")
        }

        "unknown kinds, fields, missing fields and wrong types carry a path" {
            reject(doc("{\"kind\":\"spiral\"}"), UNKNOWN_KIND, "/features/0/kind")
            reject(doc("{\"dx\":1.0}"), MISSING_FIELD, "/features/0/kind")
            reject(
                doc("{\"kind\":\"box\",\"dx\":1.0,\"dy\":2.0,\"dz\":3.0,\"extra\":1}"),
                UNKNOWN_FIELD,
                "/features/0/extra",
            )
            reject(doc("{\"kind\":\"box\",\"dx\":1.0,\"dy\":2.0}"), MISSING_FIELD, "/features/0/dz")
            reject(doc("[1]"), WRONG_TYPE, "/features/0")
            reject(doc("{\"kind\":5}"), WRONG_TYPE, "/features/0/kind")
            reject(
                doc("{\"kind\":\"loft\",\"sections\":[],\"ruled\":\"true\"}"),
                WRONG_TYPE,
                "/features/0/ruled",
            )
            reject("{\"format\":\"kstep-feature-history\",\"version\":1,\"features\":[],\"x\":1}", UNKNOWN_FIELD, "/x")
        }

        "a nested selector error is located precisely" {
            val bad =
                "{\"kind\":\"selected-fillet\",\"baseIndex\":0,\"radius\":1.0,\"edges\":{\"kind\":\"select-edges\"," +
                    "\"expected\":null,\"tolerance\":{\"kind\":\"tolerance\",\"linear\":1.0E-6,\"angularRadians\":1.0E-6}," +
                    "\"selector\":{\"kind\":\"and\",\"left\":{\"kind\":\"all-edges\"},\"right\":{\"kind\":\"nope\"}}}}"
            reject(doc("$box,$bad"), UNKNOWN_KIND, "/features/1/edges/selector/right/kind")
        }

        "numbers must be plain, unquoted and finite" {
            reject(boxWith("\"5\""), WRONG_TYPE, "/features/0/dx")
            reject(boxWith("true"), WRONG_TYPE, "/features/0/dx")
            reject(boxWith("null"), WRONG_TYPE, "/features/0/dx")
            reject(boxWith("[1]"), WRONG_TYPE, "/features/0/dx")
            reject(boxWith("1e999"), NON_FINITE_NUMBER, "/features/0/dx")
            reject(boxWith("-1e400"), NON_FINITE_NUMBER, "/features/0/dx")
            for (literal in listOf("NaN", "Infinity", "-Infinity", "0x10", "1.0d", "+1", ".5", "01", "1.")) {
                val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(boxWith(literal)) }
                (ex.kind in setOf(MALFORMED_JSON, WRONG_TYPE, NON_FINITE_NUMBER)) shouldBe true
            }
            FeatureHistoryFormat.decode(boxWith("1E2")).features shouldBe listOf(BoxFeature(100.0, 2.0, 3.0))
        }

        "integers must fit and be integer literals" {
            val fillet = { idx: String ->
                doc("$box,{\"kind\":\"fillet\",\"baseIndex\":$idx,\"edgeIndices\":[],\"radius\":1.0}")
            }
            reject(fillet("2147483648"), INVALID_VALUE, "/features/1/baseIndex")
            reject(fillet("1.0"), WRONG_TYPE, "/features/1/baseIndex")
            reject(fillet("\"0\""), WRONG_TYPE, "/features/1/baseIndex")
            reject(fillet("1"), INVALID_FEATURE, "/features")
        }

        "a forward or self baseIndex is an invalid feature" {
            reject(doc("{\"kind\":\"translate\",\"baseIndex\":0,\"dx\":1.0,\"dy\":1.0,\"dz\":1.0}"), INVALID_FEATURE)
            reject(
                doc("$box,{\"kind\":\"translate\",\"baseIndex\":5,\"dx\":1.0,\"dy\":1.0,\"dz\":1.0}"),
                INVALID_FEATURE,
            )
        }

        "constructor checks become INVALID_VALUE with the path" {
            val dir = "{\"x\":0.0,\"y\":0.0,\"z\":0.0}"
            val tolerance = { lin: String -> "{\"kind\":\"tolerance\",\"linear\":$lin,\"angularRadians\":1.0E-6}" }
            val faces = { sel: String, tol: String ->
                "{\"kind\":\"shell\",\"baseIndex\":0,\"thickness\":1.0,\"direction\":\"INWARD\"," +
                    "\"openFaces\":{\"kind\":\"select-faces\",\"expected\":null,\"tolerance\":$tol,\"selector\":$sel}}"
            }
            reject(
                doc("$box,${faces("{\"kind\":\"face-normal\",\"direction\":$dir}", tolerance("1.0E-6"))}"),
                INVALID_VALUE,
                "/features/1/openFaces/selector/direction",
            )
            reject(
                doc("$box,${faces("{\"kind\":\"all-faces\"}", tolerance("0.0"))}"),
                INVALID_VALUE,
                "/features/1/openFaces/tolerance",
            )
            val corner =
                "{\"kind\":\"selected-fillet\",\"baseIndex\":0,\"radius\":1.0,\"edges\":{\"kind\":\"generated-edges\"," +
                    "\"featureIndex\":0,\"sources\":[{\"kind\":\"pocket-corner\",\"index\":-1}],\"role\":\"SIDE\"," +
                    "\"expected\":null,\"within\":null,\"tolerance\":${tolerance("1.0E-6")}}}"
            reject(doc("$box,$corner"), INVALID_VALUE, "/features/1/edges/sources/0/index")
            reject(
                doc(
                    "$box,{\"kind\":\"shell\",\"baseIndex\":0,\"thickness\":1.0,\"direction\":\"SIDEWAYS\",\"openFaces\":{\"kind\":\"face-indices\",\"indices\":[0]}}",
                ),
                INVALID_VALUE,
                "/features/1/direction",
            )
        }

        "size, element and string limits" {
            val big = " ".repeat(FeatureHistoryFormat.MAX_DOCUMENT_CHARS + 1)
            reject(big, TOO_LARGE, "")
            reject(doc(List(257) { box }.joinToString(",")), LIMIT_EXCEEDED, "/features")
            val points = List(FeatureHistoryFormat.MAX_ARRAY_ELEMENTS + 1) { "{\"x\":0.0,\"y\":0.0}" }.joinToString(",")
            reject(
                doc("{\"kind\":\"extrude\",\"height\":1.0,\"profile\":[$points]}"),
                LIMIT_EXCEEDED,
                "/features/0/profile",
            )
            reject(doc("{\"kind\":\"${"a".repeat(257)}\"}"), LIMIT_EXCEEDED)
            reject(doc(box, "\"format\":\"${"f".repeat(300)}\",\"version\":1"), LIMIT_EXCEEDED)
        }

        "deep nesting is rejected before parsing, quickly, without a stack overflow" {
            reject(doc("[".repeat(65) + "]".repeat(65)), TOO_DEEP)
            reject("[".repeat(1_000_000), TOO_DEEP)
            reject("{\"a\":".repeat(100_000), TOO_DEEP)
            reject("[".repeat(60) + "{" + "[".repeat(10), TOO_DEEP)
        }

        "a selector nested 33 levels is rejected as an invalid value" {
            fun nested(depth: Int): String {
                var s = "{\"kind\":\"all-edges\"}"
                repeat(depth - 1) { s = "{\"kind\":\"and\",\"left\":$s,\"right\":{\"kind\":\"all-edges\"}}" }
                return s
            }

            fun fillet(depth: Int) =
                "{\"kind\":\"selected-fillet\",\"baseIndex\":0,\"radius\":1.0,\"edges\":{\"kind\":\"select-edges\",\"expected\":null," +
                    "\"tolerance\":{\"kind\":\"tolerance\",\"linear\":1.0E-6,\"angularRadians\":1.0E-6},\"selector\":${nested(
                        depth,
                    )}}}"
            FeatureHistoryFormat.decode(doc("$box,${fillet(32)}")).features.size shouldBe 2
            reject(doc("$box,${fillet(33)}"), INVALID_VALUE, "/features/1/edges/selector")
        }

        "malformed JSON, trailing garbage and duplicate keys" {
            reject("{", MALFORMED_JSON)
            reject("", MALFORMED_JSON)
            reject("{\"format\":\"kstep-feature-history\",\"version\":1,\"features\":[]} x", MALFORMED_JSON)
            reject("{\"format\":\"kstep-feature-history\",\"version\":1,\"features\":[,]}", MALFORMED_JSON)
            reject(
                doc("{\"kind\":\"box\",\"dx\":1.0,\"dx\":2.0,\"dy\":2.0,\"dz\":3.0}"),
                MALFORMED_JSON,
            )
            reject(
                "{\"format\":\"kstep-feature-history\",\"format\":\"x\",\"version\":1,\"features\":[]}",
                MALFORMED_JSON,
            )
            reject(doc("{\"kind\":\"box\",\"d\\u0078\":1.0,\"dy\":2.0,\"dz\":3.0}"), MALFORMED_JSON)
            reject("{\"format\":\"kstep-feature-history\",\"version\":1,\"features\":[\"unterminated]}", MALFORMED_JSON)
            // the same key in sibling objects is fine
            FeatureHistoryFormat.decode(doc("$box,$box")).features.size shouldBe 2
        }

        "a hostile value count is rejected" {
            reject("[" + "0,".repeat(FeatureHistoryFormat.MAX_TOTAL_VALUES) + "0]", LIMIT_EXCEEDED)
        }

        "messages are capped and contain no raw control characters" {
            val kindText = "\\u0001\\u001b[31m" + "x".repeat(200) + "\\n"
            val ex =
                shouldThrow<FeatureHistoryFormatException> {
                    FeatureHistoryFormat.decode(
                        doc("{\"kind\":\"$kindText\"}"),
                    )
                }
            (ex.message!!.length < 400) shouldBe true
            ex.message!!.all { it.code in 0x20..0x7E } shouldBe true
            val key =
                shouldThrow<FeatureHistoryFormatException> {
                    FeatureHistoryFormat.decode(doc("{\"kind\":\"box\",\"\u0001zz\":1}"))
                }
            key.message!!.all { it.code in 0x20..0x7E } shouldBe true
        }

        "hostile decoding stays fast".config(timeout = 30.seconds) {
            val started = System.nanoTime()
            reject("[".repeat(2_000_000).take(FeatureHistoryFormat.MAX_DOCUMENT_CHARS), TOO_DEEP)
            ((System.nanoTime() - started) / 1_000_000 < 5_000) shouldBe true
        }
    })
