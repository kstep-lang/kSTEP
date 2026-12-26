package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.pack.RulePackageErrorKind.MALFORMED_JSON
import dev.kstep.rules.pack.RulePackageErrorKind.NON_FINITE_NUMBER
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_DEEP
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_LARGE
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

private class Format(
    val name: String,
    val document: () -> String,
    val decode: (ByteArray) -> Any,
)

private val FORMATS =
    listOf(
        Format("rule skeleton", { skeletonDocument() }) { RuleSkeletonFormat.decode(it) },
        Format("rule values", { valuesDocument() }) { RuleValuesFormat.decode(it) },
    )

private fun Format.rejectedBytes(
    kind: RulePackageErrorKind,
    bytes: () -> ByteArray,
): RulePackageException = checkQuiet(shouldThrow<RulePackageException> { decode(bytes()) }, kind, name)

private fun Format.rejected(
    kind: RulePackageErrorKind,
    text: () -> String,
): RulePackageException = rejectedBytes(kind) { text().toByteArray() }

private fun list(
    count: Int,
    item: (Int) -> String,
) = (0 until count).joinToString(",", "[", "]") { item(it) }

private fun oneColumn(rows: String) = """{"id":"t","keys":["k"],"columns":[{"id":"c","unit":"mm"}],"rows":$rows}"""

private fun skeletonWithRows(count: Int) =
    skeletonDocument("tables" to "[${oneColumn(list(count) { "[\"$it\"]" })}]", "rules" to null)

private fun valuesWithCells(count: Int): String {
    val cells = list(count) { """{"row":["$it"],"column":"c","status":"empty"}""" }
    val table = """{"id":"t","keys":["k"],"columns":[{"id":"c","unit":"mm"}],"cells":$cells}"""
    return valuesDocument("tables" to "[$table]")
}

class SkeletonAndValuesHostileInputTest :
    FunSpec({
        test("size, depth and number of values, exactly and one over").config(timeout = 60.seconds) {
            val limit = RulePackageLimits.MAX_DOCUMENT_BYTES
            for (format in FORMATS) {
                withClue(format.name) {
                    val text = format.document()
                    format.decode((text + " ".repeat(limit - text.length)).toByteArray())
                    format.rejected(TOO_LARGE) { text + " ".repeat(limit - text.length + 1) }
                    format.rejected(TOO_DEEP) { "[".repeat(1_000_000) }
                    format.rejected(WRONG_TYPE) { "[".repeat(8) + "]".repeat(8) }
                    format.rejected(TOO_DEEP) { "[".repeat(9) + "]".repeat(9) }
                    format.rejected(WRONG_TYPE) { "[" + "1,".repeat(249_998) + "1]" }
                    format.rejected(LIMIT_EXCEEDED) { "[" + "1,".repeat(249_999) + "1]" }
                }
            }
        }

        test("cells, rules, rows and tables, exactly and one over").config(timeout = 60.seconds) {
            val skeleton = FORMATS[0]
            val values = FORMATS[1]
            decodeValues(valuesWithCells(20_000)).tables[0].cells.size shouldBe 20_000
            values.rejected(LIMIT_EXCEEDED) { valuesWithCells(20_001) }.path shouldBe "/tables/0/cells"
            decodeSkeleton(skeletonWithRows(10_000)).tables[0].rows.size shouldBe 10_000
            skeleton.rejected(LIMIT_EXCEEDED) { skeletonWithRows(10_001) }.path shouldBe "/tables/0/rows"

            fun rules(count: Int) = skeletonDocument("rules" to list(count) { skeletonRule(id = "r-$it") })
            decodeSkeleton(rules(256)).rules.size shouldBe 256
            skeleton.rejected(LIMIT_EXCEEDED) { rules(257) }.path shouldBe "/rules"

            fun skeletonTables(count: Int) =
                skeletonDocument("tables" to list(count) { skeletonTable(id = "t-$it") }, "rules" to null)

            fun valuesTables(count: Int) = valuesDocument("tables" to list(count) { valuesTable(id = "t-$it") })
            decodeSkeleton(skeletonTables(256)).tables.size shouldBe 256
            skeleton.rejected(LIMIT_EXCEEDED) { skeletonTables(257) }.path shouldBe "/tables"
            decodeValues(valuesTables(256)).tables.size shouldBe 256
            values.rejected(LIMIT_EXCEEDED) { valuesTables(257) }.path shouldBe "/tables"
        }

        test("duplicate and escaped keys on every level") {
            fun doubled(
                format: Format,
                vararg names: String,
            ) {
                for (name in names) {
                    withClue("${format.name} $name") {
                        val text = format.document()
                        val twice = text.replaceFirst("\"$name\":", "\"$name\":0,\"$name\":")
                        format.rejected(MALFORMED_JSON) { twice }
                        val escaped = "\"\\u%04x%s\":".format(name.first().code, name.drop(1))
                        format.rejected(MALFORMED_JSON) { text.replaceFirst("\"$name\":", escaped) }
                    }
                }
            }
            doubled(FORMATS[0], "schema", "tables", "clause", "keys", "unit", "rules")
            doubled(
                FORMATS[1],
                "schema",
                "skeleton",
                "edition",
                "licensee",
                "cells",
                "unit",
                "row",
                "value",
                "place",
                "verification",
            )
        }

        test("encodings and unicode tricks") {
            for (format in FORMATS) {
                withClue(format.name) {
                    val text = format.document()
                    val good = text.toByteArray()
                    val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
                    format.rejectedBytes(MALFORMED_JSON) { bom + good }
                    format.rejectedBytes(MALFORMED_JSON) { text.toByteArray(Charsets.UTF_16) }
                    format.rejectedBytes(MALFORMED_JSON) { text.toByteArray(Charsets.UTF_16LE) }
                    val at = text.indexOf(SECRET)
                    for (bad in listOf(byteArrayOf(0xC0.toByte(), 0xAF.toByte()), byteArrayOf(0xC3.toByte()))) {
                        format.rejectedBytes(MALFORMED_JSON) {
                            good.copyOfRange(0, at) + bad + good.copyOfRange(at, good.size)
                        }
                    }
                    for (escape in listOf("\\ud800", "\\udc00", "\\u202e", "\\u2028", "\\u0000", "\\u200b")) {
                        withClue(escape) {
                            format.rejected(INVALID_VALUE) { text.replaceFirst(SECRET, SECRET + escape) }
                        }
                    }
                    format.rejected(MALFORMED_JSON) { text.replaceFirst(SECRET, "$SECRET\u0001") }
                }
            }
        }

        test("literals the parser would tolerate") {
            val values = FORMATS[1]
            for (literal in listOf("NaN", "Infinity", "-Infinity", "1e999")) {
                withClue(literal) { values.rejected(NON_FINITE_NUMBER) { valuesWith(cell(value = literal)) } }
            }
            for (literal in listOf("0x10", "01", "1.", ".5", "+1", "abc", "73125,")) {
                withClue(literal) { values.rejected(MALFORMED_JSON) { valuesWith(cell(value = literal)) } }
            }
            for (format in FORMATS) {
                withClue(format.name) {
                    format.rejected(MALFORMED_JSON) { "" }
                    format.rejected(MALFORMED_JSON) { format.document() + "{}" }
                    format.rejected(MALFORMED_JSON) { format.document().dropLast(3) }
                    format.rejected(WRONG_TYPE) { "null" }
                }
            }
        }

        test("key cells with equal hash codes are not slower than ordinary ones").config(timeout = 120.seconds) {
            // "Aa" and "BB" have the same String.hashCode, so every concatenation of them collides.
            fun colliding(i: Int) = (0 until 14).joinToString("") { if (i and (1 shl it) == 0) "Aa" else "BB" }

            fun ordinary(i: Int) = i.toString().padStart(28, 'x')

            fun skeletonText(cell: (Int) -> String): String {
                val rows = list(9_000) { "[\"${cell(it)}\"]" }
                return skeletonDocument(
                    "tables" to list(4) { oneColumn(rows).replaceFirst("\"id\":\"t\"", "\"id\":\"t-$it\"") },
                    "rules" to null,
                )
            }

            fun valuesText(cell: (Int) -> String): String {
                val cells = list(9_000) { """{"row":["${cell(it)}"],"column":"c","status":"empty"}""" }
                return valuesDocument(
                    "tables" to
                        list(4) {
                            """{"id":"t-$it","keys":["k"],"columns":[{"id":"c","unit":"mm"}],"cells":$cells}"""
                        },
                )
            }

            val threads = ManagementFactory.getThreadMXBean()

            fun cpuNanos(
                skeleton: String,
                values: String,
            ): Long {
                val start = threads.currentThreadCpuTime
                val filled = decodeSkeleton(skeleton).fill(decodeValues(values))
                filled.count(CellStatus.EMPTY) shouldBe 36_000L
                return threads.currentThreadCpuTime - start
            }

            val harmlessSkeleton = skeletonText(::ordinary)
            val harmlessValues = valuesText(::ordinary)
            cpuNanos(harmlessSkeleton, harmlessValues)
            // Relative to the same amount of ordinary data; the floor keeps a fast machine from being strict.
            val harmless = cpuNanos(harmlessSkeleton, harmlessValues)
            cpuNanos(skeletonText(::colliding), valuesText(::colliding)) shouldBeLessThan
                maxOf(10 * harmless, 3_000_000_000L)
        }

        test(
            "damaged documents only ever raise the package exception and quote nothing",
        ).config(timeout = 120.seconds) {
            val pieces = listOf("", "{", "}", "[", "]", ",", ":", "\"", "\\", "0", "-", "e", "null", "true", " ")
            for (format in FORMATS) {
                val golden = format.document()
                val random = Random(20261226)
                repeat(20_000) {
                    val at = random.nextInt(golden.length)
                    val drop = random.nextInt(0, minOf(8, golden.length - at) + 1)
                    val damaged = golden.replaceRange(at, at + drop, pieces.random(random))
                    try {
                        format.decode(damaged.toByteArray())
                    } catch (e: RulePackageException) {
                        for (shown in listOf(e.message!!, e.path)) {
                            shown shouldNotContain "SECRET"
                            shown shouldNotContain SECRET_NUMBER
                        }
                    }
                }
            }
        }
    })
