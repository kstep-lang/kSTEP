package dev.kstep.mcp.tools

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import java.nio.file.Path

/*
 * Shared reading rules for a document that a worker wrote, which is hostile input (ADR-0212, ADR-0216): a script can
 * steer it. A value of the wrong form rejects the whole document; nothing is dropped or cut.
 */

private const val REPLACEMENT_CHAR = "\uFFFD"
internal const val TOO_LONG_LABEL = "(name too long)"

private val QUANTITY = Regex("[0-9]{1,10}")

private val REPORT_NUMBER = Regex("[0-9]{1,310}\\.[0-9]{1,330}")
private val SIGNED_REPORT_NUMBER = Regex("-?[0-9]{1,310}\\.[0-9]{1,330}")

/** Ends the walk: the rebuilding function then returns `null`. */
internal class BadDocument : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

internal fun bad(): Nothing = throw BadDocument()

internal fun obj(element: JsonElement?): JsonObject = element as? JsonObject ?: bad()

internal fun array(element: JsonElement?): JsonArray = element as? JsonArray ?: bad()

internal fun string(element: JsonElement?): String =
    (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad()

internal fun boolean(element: JsonElement?): Boolean =
    (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: bad()

/** A genuine JSON integer: no string, no decimal point, no exponent. */
internal fun int(
    element: JsonElement?,
    min: Long,
    max: Long,
): Long {
    val p = element as? JsonPrimitive ?: bad()
    if (p.isString || !QUANTITY.matches(p.content)) bad()
    val value = p.content.toLong()
    if (value < min || value > max) bad()
    return value
}

/** A number as the command line writes it: a JSON number with a decimal point, finite. Kept as written. */
internal class ReportNumber(
    val text: String,
    val value: Double,
) {
    @OptIn(ExperimentalSerializationApi::class)
    val json: JsonPrimitive get() = JsonUnquotedLiteral(text)
}

/** With [signed] a leading minus is allowed. */
internal fun reportNumber(
    element: JsonElement?,
    signed: Boolean = false,
): ReportNumber {
    val p = element as? JsonPrimitive ?: bad()
    val form = if (signed) SIGNED_REPORT_NUMBER else REPORT_NUMBER
    if (p.isString || !form.matches(p.content)) bad()
    val value = p.content.toDouble()
    if (!value.isFinite()) bad()
    return ReportNumber(p.content, value)
}

/** The key must be there; `null` for JSON null. */
internal fun optionalReportNumber(
    element: JsonElement?,
    signed: Boolean = false,
): ReportNumber? {
    if (element == null) bad()
    return if (element is JsonNull) null else reportNumber(element, signed)
}

/** The texts of one document; [tooLong] turns true when one is too long for the answer. */
internal class WorkerTexts(
    private val hostRoots: List<Path>,
) {
    var tooLong = false
        private set

    /**
     * A text of the script, `null` for JSON null and for an empty text. Its length is checked as written; a text that is
     * too long is not cut (two numbers could look alike) but marks the whole document. Invisible characters are replaced
     * first, paths after that, so that a control character inside a path cannot hide it.
     */
    fun text(
        o: JsonObject,
        key: String,
        max: Int,
    ): String? {
        val element = o[key] ?: bad()
        if (element is JsonNull) return null
        val raw = string(element)
        if (raw.isEmpty()) return null
        if (raw.length > max) {
            tooLong = true
            return TOO_LONG_LABEL
        }
        return HostPaths.redact(visibleText(raw), hostRoots)
    }
}

// By code point, so that a pair of surrogates stays one visible character and a lone one does not.
internal fun visibleText(value: String): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val point = value.codePointAt(i)
        when (Character.getType(point).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR, Character.SURROGATE,
            -> out.append(REPLACEMENT_CHAR)
            else -> out.appendCodePoint(point)
        }
        i += Character.charCount(point)
    }
    return out.toString()
}
