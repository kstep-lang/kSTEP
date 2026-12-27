package dev.kstep.mcp.tools

import dev.kstep.mcp.ToolInputException
import dev.kstep.rules.pack.RulePackageLoader
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

internal const val MAX_PATH_CHARS = 4096

private const val VALUES_NAME_MARK = ".kstep-values."
private const val HEAD_BYTES = 4096

internal fun strictString(
    value: JsonElement?,
    field: String,
): String? {
    if (value == null) return null
    if (value !is JsonPrimitive || !value.isString) throw ToolInputException("$field must be a string")
    return value.content
}

// A flag that gates a safety check must be a genuine JSON boolean (the quoted string "true" is not one).
internal fun strictBoolean(
    value: JsonElement?,
    field: String,
): Boolean? {
    if (value == null) return null
    if (value !is JsonPrimitive || value.isString) throw ToolInputException("$field must be a JSON boolean")
    return value.booleanOrNull ?: throw ToolInputException("$field must be a JSON boolean")
}

/** An integer argument: a genuine JSON integer (not a string, not a decimal or exponent form) within [min]..[max]. */
internal fun strictInt(
    value: JsonElement?,
    field: String,
    min: Int,
    max: Int,
): Int? {
    if (value == null) return null
    if (value !is JsonPrimitive || value.isString) throw ToolInputException("$field must be a JSON integer")
    val n = value.content.takeIf { INTEGER_TEXT.matches(it) }?.toIntOrNull()
    if (n == null || n < min || n > max) throw ToolInputException("$field must be an integer from $min to $max")
    return n
}

private val INTEGER_TEXT = Regex("[0-9]{1,9}")

/** A number argument: a genuine finite JSON number (not a string) from [min] to [max]; `-0.0` is `0.0`. */
internal fun strictNumber(
    value: JsonElement?,
    field: String,
    min: Double,
    max: Double,
): Double? {
    if (value == null) return null
    val primitive = value as? JsonPrimitive
    val n =
        primitive
            ?.takeIf { !it.isString && it !is JsonNull }
            ?.content
            ?.toDoubleOrNull()
    if (n == null || !n.isFinite() || n < min || n > max) {
        throw ToolInputException("$field must be a JSON number from $min to $max")
    }
    return if (n == 0.0) 0.0 else n
}

internal fun checkText(
    text: String,
    field: String,
) {
    if (text.isBlank() || text.length > MAX_PATH_CHARS || text.any { it.isISOControl() }) {
        throw ToolInputException("$field is not a usable path")
    }
}

/**
 * An existing file for the tools that read one: inside [root], ending in one of [suffixes], a regular file, and no link
 * anywhere on its way (the real path must equal the normalized one; [root] is already a real path). A values file is
 * refused, also a renamed JSON one (ADR-0211). A check before the start, not a lock.
 */
internal fun resolveExistingFile(
    root: Path,
    arg: String,
    field: String,
    suffixes: List<String>,
    ignoreCase: Boolean,
): Path {
    checkText(arg, field)
    if (suffixes.none { arg.endsWith(it, ignoreCase = ignoreCase) }) {
        throw ToolInputException("$field must end with ${suffixes.joinToString(" or ")}")
    }
    val candidate = inside(root, arg, field)
    if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
        throw ToolInputException("$field is not a regular file")
    }
    if (candidate.toRealPath() != candidate) throw ToolInputException("$field must not contain a link")
    refuseValuesFile(candidate, field)
    return candidate
}

/**
 * The one place that keeps values files out of every tool that reads a file (ADR-0211): by the name, and by the content
 * of a file that starts like a JSON object (so that a script that only mentions `rule-values/0` is not refused). A CSV
 * values file under another name is not recognised.
 */
private fun refuseValuesFile(
    file: Path,
    field: String,
) {
    val named = file.fileName.toString().contains(VALUES_NAME_MARK, ignoreCase = true)
    if (named || (startsLikeJson(file) && RulePackageLoader.isValuesDocument(file))) {
        throw ToolInputException("$field is a values file; values files are never read over MCP")
    }
}

// The first byte after a byte order mark and white space is `{`. White space only, as far as it is read, counts too, so
// that padding does not hide a document. A file that cannot be read is not a values file here; the tool itself fails.
private fun startsLikeJson(file: Path): Boolean {
    val head =
        try {
            val options = setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            Files.newByteChannel(file, options).use { Channels.newInputStream(it).readNBytes(HEAD_BYTES) }
        } catch (_: IOException) {
            return false
        } catch (_: SecurityException) {
            return false
        }
    val bom = head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()
    val first = head.drop(if (bom) 3 else 0).firstOrNull { it.toInt().toChar() !in " \t\r\n" }
    return if (first == null) head.size == HEAD_BYTES else first == '{'.code.toByte()
}

internal fun inside(
    root: Path,
    arg: String,
    field: String,
): Path {
    val candidate =
        try {
            root.resolve(arg).normalize()
        } catch (_: java.nio.file.InvalidPathException) {
            throw ToolInputException("$field is not a usable path")
        }
    if (candidate == root ||
        !candidate.startsWith(root)
    ) {
        throw ToolInputException("$field must be inside the working folder")
    }
    return candidate
}
