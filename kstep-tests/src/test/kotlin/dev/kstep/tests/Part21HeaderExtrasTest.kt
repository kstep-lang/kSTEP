package dev.kstep.tests

import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21HeaderStatement
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SyntaxException
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private const val D = "FILE_DESCRIPTION((''),'2;1');\n"
private const val N = "FILE_NAME('n','t',('a'),('o'),'','','');\n"
private const val S = "FILE_SCHEMA(('S'));\n"

private fun file(
    extra: String = "",
    beforeSchema: String = "",
): String = "ISO-10303-21;\nHEADER;\n$D$N$beforeSchema$S${extra}ENDSEC;\nDATA;\n#1=A();\nENDSEC;\nEND-ISO-10303-21;\n"

class Part21HeaderExtrasTest :
    StringSpec({
        "FILE_POPULATION, SECTION_LANGUAGE and SECTION_CONTEXT are read in order" {
            val extra =
                "FILE_POPULATION('AP242',\$,'',(1,2.5),'x');\nSECTION_LANGUAGE('DATA','en');\nSECTION_CONTEXT('DATA',('x'),/* c */'y');\n"
            val header = Part21Reader.readRawDocument(file(extra)).header
            header.extraStatements.map { it.name } shouldBe
                listOf("FILE_POPULATION", "SECTION_LANGUAGE", "SECTION_CONTEXT")
            header.extraStatements[0].args.size shouldBe 5
            header.extraStatements[0].args[3] shouldBe
                Part21Value.ListValue(listOf(Part21Value.Num("1"), Part21Value.Num("2.5")))
            header.extraStatements[1].args shouldBe listOf(Part21Value.Str("DATA"), Part21Value.Str("en"))
        }

        "extra statements survive render and re-read" {
            val doc =
                Part21Reader.readRawDocument(
                    file("section_language('DATA','en');\nFILE_POPULATION('x',\$,'',(),'y');\n"),
                )
            val text = doc.let { Part21Document(it.header, it.instances).render() }
            text shouldContain "SECTION_LANGUAGE('DATA','en');"
            Part21Reader.readRawDocument(text).header shouldBe doc.header
        }

        "a duplicate mandatory statement, or one out of order, is rejected" {
            shouldThrow<Part21SyntaxException> {
                Part21Reader.readRawDocument(
                    file("FILE_NAME('n','t',('a'),('o'),'','','');\n"),
                )
            }
            shouldThrow<Part21SyntaxException> {
                Part21Reader.readRawDocument(file(beforeSchema = "SECTION_LANGUAGE('DATA','en');\n"))
            }
        }

        "more than 256 extra statements exceed the limit" {
            shouldThrow<Part21LimitExceededException> { Part21Reader.readRawDocument(file("X('a');\n".repeat(257))) }
            Part21Reader
                .readRawDocument(file("X('a');\n".repeat(256)))
                .header.extraStatements.size shouldBe 256
        }

        "an instance reference in an extra HEADER statement is rejected on read and on write" {
            shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(file("X(('a',#5));\n")) }
            val doc = Part21Reader.readRawDocument(file("X('a');\n"))
            val bad =
                doc.header.copy(
                    extraStatements =
                        listOf(
                            Part21HeaderStatement("X", listOf(Part21Value.ListValue(listOf(Part21Value.Ref(5))))),
                        ),
                )
            shouldThrow<dev.kstep.step21.Part21EncodingException> { Part21Document(bad, doc.instances).render() }
        }

        "a user-defined keyword is a clear error" {
            shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(file("!USER_DEF('a');\n")) }
        }

        "header arguments obey the nesting limit" {
            val deep = "(".repeat(40) + ")".repeat(40)
            shouldThrow<Part21LimitExceededException> { Part21Reader.readRawDocument(file("X($deep);\n")) }
        }
    })
