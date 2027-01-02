package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.Charset

private val NAME = "\u00FC \u90E8 \uD840\uDC00"

private fun printed(
    text: String,
    charset: Charset,
): String {
    val bytes = ByteArrayOutputStream()
    PrintStream(bytes, true, charset).printLine(text)
    return bytes.toString(charset)
}

class CliOutputTest :
    StringSpec({
        "UTF-8 output is unchanged" {
            printed(NAME, Charsets.UTF_8) shouldBe "$NAME\n"
        }

        "a character the charset cannot hold is written as its UTF-16 code units" {
            printed(NAME, Charset.forName("windows-1252")) shouldBe "\u00FC \\u90e8 \\ud840\\udc00\n"
            printed(NAME, Charsets.US_ASCII) shouldBe "\\u00fc \\u90e8 \\ud840\\udc00\n"
        }

        "a JSON document on another charset than UTF-8 is pure ASCII, so a reader of UTF-8 gets it" {
            val document = buildJsonObject { put("name", "J\u00F6rg M\u00FCller") }.toString()
            val bytes = ByteArrayOutputStream()
            PrintStream(bytes, true, Charset.forName("windows-1252")).printLine(document)

            bytes.toByteArray().all { it >= 0 } shouldBe true
            val parsed = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            parsed.getValue("name").jsonPrimitive.content shouldBe "J\u00F6rg M\u00FCller"
        }

        "an escaped JSON document parses to the same string" {
            val document = buildJsonObject { put("name", NAME) }.toString()
            for (charset in listOf(Charsets.US_ASCII, Charset.forName("windows-1252"))) {
                val parsed = Json.parseToJsonElement(printed(document, charset)).jsonObject
                parsed.getValue("name").jsonPrimitive.content shouldBe NAME
            }
        }
    })
