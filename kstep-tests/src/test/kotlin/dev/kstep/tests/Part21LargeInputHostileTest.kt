package dev.kstep.tests

import dev.kstep.express.validation.ReverseReferenceIndexLimitExceededException
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21SyntaxException
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private fun wrap(data: String): String =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
        "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
        data + "ENDSEC;\nEND-ISO-10303-21;\n"

private fun lines(
    n: Int,
    line: (Int) -> String,
): String = buildString { for (i in 1..n) append(line(i)).append('\n') }

/** Large and hostile inputs below [Part21ReadLimits.DEFAULT] (ADR-0104). No native code, so nothing is skipped. */
class Part21LargeInputHostileTest :
    StringSpec({
        fun both(source: String): Pair<Int, Int> =
            Part21Reader.readRawDocument(source).instances.size to
                Part21Reader.read(source, Part21ReadMode.TOLERANT).opaque.size

        "a hub referenced by 200 000 instances is read".config(timeout = 60.seconds) {
            both(wrap("#1=A();\n" + lines(200_000) { "#${it + 1}=A(#1);" })) shouldBe (200_001 to 200_001)
        }

        "one list with 200 000 references is read".config(timeout = 60.seconds) {
            val refs = List(200_000) { "#1" }.joinToString(",")
            both(wrap("#1=A();\n#2=A(($refs));\n")) shouldBe (2 to 2)
        }

        "many instances nested 31 deep are read".config(timeout = 60.seconds) {
            val nested = "(".repeat(31) + ")".repeat(31)
            both(wrap(lines(10_000) { "#$it=A($nested);" })) shouldBe (10_000 to 10_000)
        }

        "many complex instances with 64 parts are read".config(timeout = 60.seconds) {
            val parts = "A()".repeat(64)
            both(wrap(lines(5_000) { "#$it=($parts);" })) shouldBe (5_000 to 5_000)
        }

        "a huge string is read and an error message does not echo it".config(timeout = 60.seconds) {
            val huge = "x".repeat(Part21ReadLimits.DEFAULT.maxSourceLength - 1_000)
            Part21Reader.readRawDocument(wrap("#1=A('$huge');\n")).instances.size shouldBe 1
            // The same string in front of a syntax error and in a wrong-arity known entity.
            listOf("#1=A('$huge') junk;\n", "#1=APPLICATION_CONTEXT('$huge','y');\n").forEach { data ->
                val e = shouldThrow<RuntimeException> { Part21Reader.read(wrap(data)) }
                (e.message!!.length < 500) shouldBe true
            }
        }

        "an 8 MB comment is skipped in linear time".config(timeout = 60.seconds) {
            val comment = "/*" + "x".repeat(8_000_000) + "*/"
            Part21Reader.readRawDocument(wrap(comment + "#1=A();\n")).instances.size shouldBe 1
        }

        "a string with 1 000 000 \\X2\\ groups is decoded".config(timeout = 60.seconds) {
            val body = "\\X2\\" + "0041".repeat(1_000_000) + "\\X0\\"
            val text = (
                Part21Reader
                    .readRawDocument(
                        wrap("#1=A('$body');\n"),
                    ).instances
                    .single() as Part21SimpleInstance
            )
            (text.args[0] as Part21Value.Str).text.length shouldBe 1_000_000
        }

        "hundreds of thousands of short escapes are decoded".config(timeout = 60.seconds) {
            val body = "\\X\\E4".repeat(500_000) + "\\\\".repeat(500_000)
            val text = (
                Part21Reader
                    .readRawDocument(
                        wrap("#1=A('$body');\n"),
                    ).instances
                    .single() as Part21SimpleInstance
            )
            (text.args[0] as Part21Value.Str).text.length shouldBe 1_000_000
        }

        "an unterminated \\X2\\ in a large file fails fast with a short message".config(timeout = 60.seconds) {
            val data = lines(100_000) { "#$it=A('x');" } + "#999999=A('\\X2\\" + "0041".repeat(100_000) + "');\n"
            val e = shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(wrap(data)) }
            (e.message!!.length < 300) shouldBe true
        }

        "200 000 opaque instances with unknown names do not repeat the schema lookup".config(timeout = 60.seconds) {
            both(wrap(lines(200_000) { "#$it=UNKNOWN_THING_${it % 7}('a');" })) shouldBe (200_000 to 200_000)
        }

        "more than 100 000 typed V1 instances trip the index limit and --validate fails closed".config(
            timeout = 60.seconds,
        ) {
            val source = wrap(lines(100_001) { "#$it=APPLICATION_CONTEXT('x');" })
            Part21Reader.read(source).instances.size shouldBe 100_001
            shouldThrow<ReverseReferenceIndexLimitExceededException> {
                Part21Reader.read(source, validateModel = true)
            }
            StepImportValidation
                .validate(source.toByteArray(Charsets.ISO_8859_1))
                .shouldBeInstanceOf<ImportValidationOutcome.Unavailable>()
        }

        "a file above the default instance count is unavailable for --validate".config(timeout = 60.seconds) {
            val source = wrap(lines(Part21ReadLimits.DEFAULT.maxInstances + 1) { "#$it=A();" })
            shouldThrow<Part21LimitExceededException> { Part21Reader.readRawDocument(source) }
            StepImportValidation
                .validate(source.toByteArray(Charsets.ISO_8859_1))
                .shouldBeInstanceOf<ImportValidationOutcome.Unavailable>()
        }
    })
