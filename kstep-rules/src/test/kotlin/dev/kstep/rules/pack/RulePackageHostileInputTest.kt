package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.pack.RulePackageErrorKind.MALFORMED_JSON
import dev.kstep.rules.pack.RulePackageErrorKind.NON_FINITE_NUMBER
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_DEEP
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_LARGE
import dev.kstep.rules.pack.RulePackageErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class RulePackageHostileInputTest :
    FunSpec({
        fun rejectedBytes(
            kind: RulePackageErrorKind,
            bytes: () -> ByteArray,
        ): RulePackageException =
            checkRejection(shouldThrow<RulePackageException> { RulePackageFormat.decode(bytes()) }, kind)

        fun padded(length: Int): String = document().let { it + " ".repeat(length - it.length) }

        fun names(
            count: Int,
            name: (Int) -> String,
        ) = (0 until count).joinToString(",", "[", "]") { "\"${name(it)}\"" }

        fun tables(count: Int) = (0 until count).joinToString(",", "[", "]") { table(id = "t-$it") }

        fun withKeys(count: Int): String {
            val cells = (0 until count).joinToString("") { "\"k$it\":\"$SECRET\"," }
            val rows = "[{$cells\"diameter\":1}]"
            return document("tables" to "[${table(keys = names(count) { "k$it" }, rows = rows)}]")
        }

        fun withColumns(count: Int): String {
            val columns = (0 until count).joinToString(",", "[", "]") { """{"id":"c$it","unit":"mm"}""" }
            val cells = (0 until count).joinToString("") { ",\"c$it\":1" }
            val rows = """[{"size":"a","fit":"b"$cells}]"""
            return document("tables" to "[${table(columns = columns, rows = rows)}]")
        }

        fun withRows(count: Int): String {
            val rows = (0 until count).joinToString(",", "[", "]") { """{"size":"$it","fit":"a","diameter":1}""" }
            return document("tables" to "[${table(rows = rows)}]")
        }

        test("size limit, exactly and one over").config(timeout = 30.seconds) {
            val limit = RulePackageLimits.MAX_DOCUMENT_BYTES
            decode(padded(limit))
            rejected(TOO_LARGE) { padded(limit + 1) }
            RulePackageFormat.read(ByteArrayInputStream(padded(limit).toByteArray()))
            checkRejection(
                shouldThrow<RulePackageException> {
                    RulePackageFormat.read(ByteArrayInputStream(padded(limit + 100).toByteArray()))
                },
                TOO_LARGE,
            )
        }

        test("read does not close the stream") {
            var closed = false
            val input =
                object : ByteArrayInputStream(document().toByteArray()) {
                    override fun close() {
                        closed = true
                    }
                }
            RulePackageFormat.read(input)
            closed shouldBe false
        }

        test("nesting depth").config(timeout = 30.seconds) {
            rejected(TOO_DEEP) { "[".repeat(1_000_000) }
            // The document object is level 1. Level 8 passes the guard and fails as a wrong type.
            rejected(WRONG_TYPE) { document("title" to "[".repeat(7) + "]".repeat(7)) }
            rejected(TOO_DEEP) { document("title" to "[".repeat(8) + "]".repeat(8)) }
        }

        test("number of values").config(timeout = 30.seconds) {
            rejected(LIMIT_EXCEEDED) { document("title" to "[" + "1,".repeat(250_000) + "1]") }
            // Exactly at the limit the guard lets the document through: the object and the array count too.
            rejected(WRONG_TYPE) { "[" + "1,".repeat(249_998) + "1]" }
            rejected(LIMIT_EXCEEDED) { "[" + "1,".repeat(249_999) + "1]" }
        }

        test("every count limit, exactly and one over").config(timeout = 30.seconds) {
            decode(document("tables" to tables(256))).tables.size shouldBe 256
            rejected(LIMIT_EXCEEDED) { document("tables" to tables(257)) }.path shouldBe "/tables"
            decode(withKeys(4)).tables[0].keys.size shouldBe 4
            rejected(LIMIT_EXCEEDED) { withKeys(5) }.path shouldBe "/tables/0/keys"
            decode(withColumns(32)).tables[0].columns.size shouldBe 32
            rejected(LIMIT_EXCEEDED) { withColumns(33) }.path shouldBe "/tables/0/columns"
            decode(withRows(10_000)).tables[0].rows.size shouldBe 10_000
            rejected(LIMIT_EXCEEDED) { withRows(10_001) }.path shouldBe "/tables/0/rows"
            val country = { i: Int -> "${'A' + i / 26}${'A' + i % 26}" }
            decode(document("jurisdictions" to names(64, country))).jurisdictions.size shouldBe 64
            rejected(LIMIT_EXCEEDED) { document("jurisdictions" to names(65, country)) }
            decode(document("sectors" to names(32) { "s$it" })).sectors.size shouldBe 32
            rejected(LIMIT_EXCEEDED) { document("sectors" to names(33) { "s$it" }) }
            for (key in listOf("tables", "jurisdictions", "sectors")) {
                rejected(INVALID_VALUE) { document(key to "[]") }.path shouldBe "/$key"
            }
            rejected(INVALID_VALUE) { document("tables" to "[${table(rows = "[]")}]") }
        }

        test("every length limit, exactly and one over") {
            val texts =
                listOf("id" to 64, "edition" to 64, "title" to 256, "coverage" to 4_096)
            for ((key, max) in texts) {
                withClue(key) {
                    decode(document(key to "\"${"a".repeat(max)}\""))
                    rejected(INVALID_VALUE) { document(key to "\"${"a".repeat(max + 1)}\"") }
                }
            }

            fun cell(length: Int) =
                document(
                    "tables" to "[${table(rows = "[${ROW.replace(SECRET, "a".repeat(length))}]")}]",
                )
            decode(cell(64))
            rejected(INVALID_VALUE) { cell(65) }
            rejected(LIMIT_EXCEEDED) { document("coverage" to "\"${"a".repeat(24_577)}\"") }

            fun number(length: Int) =
                document("tables" to "[${table(rows = "[${ROW.replace("12.5", "1." + "0".repeat(length - 2))}]")}]")
            decode(number(64))
            rejected(LIMIT_EXCEEDED) { number(65) }
        }

        test("duplicate and escaped keys on every level") {
            val doubled =
                listOf(
                    document().replaceFirst("\"id\":", "\"id\":\"x\",\"id\":"),
                    document().replaceFirst("\"keys\":", "\"id\":\"x\",\"keys\":"),
                    document().replaceFirst("\"unit\":", "\"id\":\"x\",\"unit\":"),
                    document().replaceFirst("\"fit\":\"loose\"", "\"fit\":\"loose\",\"fit\":\"loose\""),
                    document().replaceFirst("\"schema\"", "\"\\u0061\":1,\"schema\""),
                    document().replaceFirst("\"size\":", "\"\\u0073ize\":"),
                )
            for (text in doubled) rejected(MALFORMED_JSON) { text }
        }

        test("encodings other than strict UTF-8") {
            val good = document().toByteArray()
            rejectedBytes(MALFORMED_JSON) { byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + good }
            rejectedBytes(MALFORMED_JSON) { document().toByteArray(Charsets.UTF_16) }
            rejectedBytes(MALFORMED_JSON) { document().toByteArray(Charsets.UTF_16LE) }
            // Overlong form of '/', and a lead byte without a continuation byte.
            for (bad in listOf(byteArrayOf(0xC0.toByte(), 0xAF.toByte()), byteArrayOf(0xC3.toByte()))) {
                val at = document().indexOf(SECRET)
                rejectedBytes(MALFORMED_JSON) { good.copyOfRange(0, at) + bad + good.copyOfRange(at, good.size) }
            }
        }

        test("unicode tricks in texts, ids and key cells") {
            for (escape in listOf("\\ud800", "\\udc00", "\\u202e", "\\u2028", "\\u0000", "\\u200b")) {
                withClue(escape) {
                    rejected(INVALID_VALUE) { document("title" to "\"a$escape\"") }.path shouldBe "/title"
                    rejected(INVALID_VALUE) { document("coverage" to "\"a$escape\"") }.path shouldBe "/coverage"
                    rejected(INVALID_VALUE) { document("id" to "\"a$escape\"") }.path shouldBe "/id"
                }
            }
            // Cyrillic capital A.
            rejected(INVALID_VALUE) { document("id" to "\"\u0410\"") }
            rejected(INVALID_VALUE) { document("tables" to "[${table(rows = "[${ROW.replace(SECRET, "\u0410")}]")}]") }
        }

        test("literals and syntax the parser would tolerate") {
            fun number(literal: String) = document("tables" to "[${table(rows = "[${ROW.replace("12.5", literal)}]")}]")
            for (literal in listOf("NaN", "Infinity", "-Infinity", "1e999", "-1e999")) {
                withClue(literal) { rejected(NON_FINITE_NUMBER) { number(literal) } }
            }
            for (literal in listOf("0x10", "01", "1.", ".5", "+1", "abc", "/*c*/1", "//c\n1", "1,")) {
                withClue(literal) { rejected(MALFORMED_JSON) { number(literal) } }
            }
            rejected(WRONG_TYPE) { number("null") }
            rejected(WRONG_TYPE) { number("true") }
            rejected(WRONG_TYPE) { "null" }
            rejected(WRONG_TYPE) { "[]" }
            rejected(MALFORMED_JSON) { "" }
            rejected(MALFORMED_JSON) { document().dropLast(1) + ",}" }
            rejected(MALFORMED_JSON) { document() + "{}" }
            rejected(MALFORMED_JSON) { document() + " 1" }
            rejected(MALFORMED_JSON) { document().dropLast(3) }
            rejected(MALFORMED_JSON) { document("title" to "\"a\u0001\"") }
            rejected(MALFORMED_JSON) { document("title" to "\"\\x\"") }
            rejected(MALFORMED_JSON) { "\"$SECRET" }
        }

        test("key cells with equal hash codes are not slower than ordinary ones").config(timeout = 120.seconds) {
            // "Aa" and "BB" have the same String.hashCode, so every concatenation of them collides.
            fun colliding(i: Int) = (0 until 14).joinToString("") { if (i and (1 shl it) == 0) "Aa" else "BB" }

            fun ordinary(i: Int) = i.toString().padStart(28, 'x')

            fun big(cell: (Int) -> String): String {
                val rows =
                    (0 until 9_000).joinToString(",", "[", "]") { """{"size":"${cell(it)}","diameter":1}""" }
                return document(
                    "tables" to
                        (0 until 8).joinToString(",", "[", "]") {
                            table(id = "t-$it", keys = """["size"]""", rows = rows)
                        },
                )
            }

            val threads = ManagementFactory.getThreadMXBean()

            fun cpuNanos(text: String): Long {
                val start = threads.currentThreadCpuTime
                decode(text)
                return threads.currentThreadCpuTime - start
            }

            val hostile = big(::colliding)
            val harmless = big(::ordinary)
            decode(harmless)
            // Relative to the same amount of ordinary data; the floor keeps a fast machine from being strict.
            cpuNanos(hostile) shouldBeLessThan maxOf(10 * cpuNanos(harmless), 3_000_000_000L)
            val table = decode(hostile).tables[0]
            table.find(listOf(colliding(8_999)))!!.keys shouldBe listOf(colliding(8_999))
        }

        test("a lookup with a separator in a cell does not hit a row of more keys") {
            val table = decode(document()).tables[0]
            table.find(listOf(SECRET, "loose"))!!.keys shouldBe listOf(SECRET, "loose")
            table.find(listOf("$SECRET\nloose")).shouldBeNull()
            table.find(listOf("$SECRET\nloose", "")).shouldBeNull()
        }

        test("a later schema is reported as such, not as unknown fields") {
            rejected(UNSUPPORTED_SCHEMA) { document("schema" to "\"rule-package/1\"", "rules" to "[]") }
                .path shouldBe "/schema"
        }

        test("damaged documents only ever raise the package exception").config(timeout = 60.seconds) {
            val golden = String(resourceBytes("/rule-package/valid/full.json"), Charsets.UTF_8)
            val pieces = listOf("", "{", "}", "[", "]", ",", ":", "\"", "\\", "0", "-", "e", "null", "true", " ")
            val random = Random(20261226)
            repeat(20_000) {
                val at = random.nextInt(golden.length)
                val drop = random.nextInt(0, minOf(8, golden.length - at) + 1)
                val damaged = golden.replaceRange(at, at + drop, pieces.random(random))
                try {
                    decode(damaged)
                } catch (_: RulePackageException) {
                    // expected
                }
            }
        }
    })
