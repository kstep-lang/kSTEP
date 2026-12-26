package dev.kstep.cli

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.io.PrintStream

// CLI output ends lines with '\n' on every platform, never with the platform's separator: the JSON reports are
// machine-readable and the text reports are pinned by golden files.

/** One `print`, so a line is written atomically. */
internal fun PrintStream.printLine(text: Any? = "") {
    print("$text\n")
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
