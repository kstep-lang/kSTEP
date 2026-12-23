package dev.kstep.mcp.tools

import dev.kstep.mcp.ToolInputException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal const val MAX_PATH_CHARS = 4096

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
 * anywhere on its way (the real path must equal the normalized one; [root] is already a real path). A check before the
 * start, not a lock.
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
    return candidate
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
