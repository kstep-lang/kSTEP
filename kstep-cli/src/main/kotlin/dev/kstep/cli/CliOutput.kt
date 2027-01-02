package dev.kstep.cli

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.io.PrintStream
import java.nio.charset.Charset

// CLI output ends lines with '\n' on every platform, never with the platform's separator: the JSON reports are
// machine-readable and the text reports are pinned by golden files.

/**
 * One `print`, so a line is written atomically. A character the stream's charset cannot hold is written as `\uXXXX`
 * instead of `?` (ADR-0244): visible in text, and lossless inside a JSON string.
 */
internal fun PrintStream.printLine(text: Any? = "") {
    print(encodedFor("$text\n", charset()))
}

/**
 * [text] as it can be written to a stream with [charset]. A JSON document has to arrive as UTF-8 (RFC 8259), so on any
 * other charset (a Windows code page) it is written as pure ASCII: even a character the code page holds, such as `\u00fc`,
 * would otherwise be one byte that a reader of UTF-8 cannot decode.
 */
private fun encodedFor(
    text: String,
    charset: Charset,
): String {
    val isDocument = text.startsWith("{") && text.trimEnd().endsWith("}")
    return if (isDocument && charset != Charsets.UTF_8) asciiJson(text) else escapeUnencodable(text, charset)
}

/** [text] with every character [charset] cannot encode replaced by `\uXXXX`, one per UTF-16 code unit. */
internal fun escapeUnencodable(
    text: String,
    charset: Charset,
): String {
    val encoder = charset.newEncoder()
    if (encoder.canEncode(text)) return text
    val result = StringBuilder()
    var i = 0
    while (i < text.length) {
        val next = i + Character.charCount(text.codePointAt(i))
        val character = text.substring(i, next)
        if (encoder.canEncode(character)) {
            result.append(character)
        } else {
            for (unit in character) result.append("\\u").append(unit.code.toString(16).padStart(4, '0'))
        }
        i = next
    }
    return result.toString()
}

internal fun outLine(text: Any? = "") = System.out.printLine(text)

internal fun errLine(text: Any? = "") = System.err.printLine(text)

/** [text] as it is, always UTF-8: a result document must not depend on the console code page. */
internal fun outBytes(text: String) {
    System.out.write(text.toByteArray(Charsets.UTF_8))
    System.out.flush()
}

/** A JSON number, or `null` for a missing or non-finite value: NaN and Infinity are never valid JSON literals. */
internal fun jsonNum(value: Double?): JsonElement =
    if (value == null || !value.isFinite()) JsonNull else JsonPrimitive(value)
