package dev.kstep.tests

import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21SyntaxException
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private const val HEAD =
    "FILE_DESCRIPTION((''),'2;1');\nFILE_NAME('n','t',('a'),('o'),'','','');\n" +
        "FILE_SCHEMA(('S'));\n"

class Part21CommentTest :
    StringSpec({
        "comments are read at every whitespace position and change nothing" {
            val plain =
                "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n#1=PRODUCT('a','b',\$,(#2));\n#2=A();\nENDSEC;\nEND-ISO-10303-21;\n"
            val commented =
                "/* lead */ISO-10303-21; /* x */\nHEADER;\n/* between */FILE_DESCRIPTION((''),'2;1');/* a */\n" +
                    "FILE_NAME('n','t',('a'),('o'),'','','');\n/* multi\nline\ncomment */FILE_SCHEMA(('S'));\n" +
                    "ENDSEC;\nDATA;\n/* before */ #1 /* mid */ = PRODUCT('a' /*x*/ ,'b',\$,(#2)) /* e */ ;\n" +
                    "/* two\nlines */\n#2=A();\nENDSEC;\nEND-ISO-10303-21; /* trailing */\n"
            val a = Part21Reader.readRawDocument(plain)
            val b = Part21Reader.readRawDocument(commented)
            b.header shouldBe a.header
            b.instances.map { (it as Part21SimpleInstance).copy(sourceLine = 0) } shouldBe
                a.instances.map { (it as Part21SimpleInstance).copy(sourceLine = 0) }
        }

        "line numbers after a multi-line comment stay correct" {
            val source =
                "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n/* a\nb\nc */\n#1=A(;\nENDSEC;\nEND-ISO-10303-21;\n"
            val e = shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(source) }
            e.message!! shouldContain "line 11:"
        }

        "comment markers inside a string are string content" {
            val source =
                "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n#1=A('/* kein Kommentar */');\n" +
                    "ENDSEC;\nEND-ISO-10303-21;\n"
            val i = Part21Reader.readRawDocument(source).instances.single() as Part21SimpleInstance
            (i.args[0] as Part21Value.Str).text shouldBe "/* kein Kommentar */"
        }

        "comments do not nest" {
            val source =
                "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n/* a /* b */ #1=A();\n" +
                    "ENDSEC;\nEND-ISO-10303-21;\n"
            Part21Reader.readRawDocument(source).instances.size shouldBe 1
        }

        "an unterminated comment names its start" {
            val source = "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n  /* open\n#1=A();\n"
            val e = shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(source) }
            e.message!! shouldContain "unterminated comment starting at line 8:3"
        }

        "a lone slash and a comment inside a token are errors" {
            val base = "ISO-10303-21;\nHEADER;\n${HEAD}ENDSEC;\nDATA;\n"
            val tail = "ENDSEC;\nEND-ISO-10303-21;\n"
            shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(base + "/ #1=A();\n" + tail) }
            shouldThrow<Part21SyntaxException> { Part21Reader.readRawDocument(base + "#1/**/2=A();\n" + tail) }
            shouldThrow<Part21SyntaxException> {
                Part21Reader.readRawDocument(
                    "ISO-10303-21;\nHEADER;\n${HEAD}END/**/SEC;\n",
                )
            }
        }
    })
