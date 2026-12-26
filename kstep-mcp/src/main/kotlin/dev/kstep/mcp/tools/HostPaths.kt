package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.InvalidPathException
import java.nio.file.Path

private const val REDACTED = "<path>"
private const val QUOTES = "'\"`"

/**
 * Where an absolute path may start: POSIX with at least two segments (not inside a relative path, a unit like `mm/s`, a
 * `//` comment or a URL), a `file:` URL, a Windows drive, or a UNC host.
 */
private val PATH_START =
    Regex(
        """(?i)(?<![\p{L}\p{N}_])file:[/\\]""" +
            """|(?<![\p{L}\p{N}_])[a-z]:[\\/]""" +
            """|\\\\[\p{L}\p{N}?.]""" +
            """|(?<![\p{L}\p{N}._~/\\-])/[^/\s'"`\\]+/[^/\s'"`]""",
    )

/** Keeps paths of this computer out of the answers of the MCP server (ADR-0199). */
internal object HostPaths {
    /**
     * Replaces every absolute path in [text], from its start to the closing quote, else to the end of the line, by
     * `<path>`. Occurrences of one of the [roots] are found even where the general pattern does not see a path.
     */
    fun redact(
        text: String,
        roots: List<Path>,
    ): String {
        val needles = needles(roots)
        return text.split('\n').joinToString("\n") { redactLine(it, needles) }
    }

    /** `true` if any string of [json] (keys included) holds one of the [roots], written with `/` or `\`. */
    fun containsRoot(
        json: JsonElement,
        roots: List<Path>,
    ): Boolean = contains(json, needles(roots))

    /** The folders of this computer that must not appear: working and script folder, home and temp folder. */
    fun roots(
        workDir: Path,
        script: Path,
    ): List<Path> {
        val given =
            listOfNotNull(
                workDir,
                script.parent,
                pathOf(System.getProperty("user.home")),
                pathOf(System.getProperty("java.io.tmpdir")),
            )
        return (given + given.mapNotNull { runCatching { it.toRealPath() }.getOrNull() })
            .map { it.normalize() }
            .filter { it.isAbsolute && it.nameCount >= 1 }
            .distinct()
    }

    private fun pathOf(text: String?): Path? =
        try {
            text?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        } catch (_: InvalidPathException) {
            null
        }

    private fun needles(roots: List<Path>): List<String> =
        roots
            .filter { it.isAbsolute && it.nameCount >= 1 }
            .flatMap {
                val text = it.toString()
                val forward = text.replace('\\', '/')
                // macOS: /var and /tmp are links to /private/var and /private/tmp.
                val alias = forward.removePrefix("/private").takeIf { a -> a != forward && a.startsWith("/") }
                listOfNotNull(text, forward, text.replace('/', '\\'), alias)
            }.distinct()

    private fun contains(
        element: JsonElement,
        needles: List<String>,
    ): Boolean =
        when (element) {
            is JsonObject -> element.any { (k, v) -> indexOfRoot(k, needles) >= 0 || contains(v, needles) }
            is JsonArray -> element.any { contains(it, needles) }
            is JsonPrimitive -> element.isString && indexOfRoot(element.content, needles) >= 0
        }

    /** The first position of a needle that starts and ends at a segment boundary, or -1. */
    private fun indexOfRoot(
        text: String,
        needles: List<String>,
    ): Int {
        var first = -1
        for (needle in needles) {
            var at = text.indexOf(needle, ignoreCase = needle.getOrNull(1) == ':')
            while (at >= 0) {
                val before = text.getOrNull(at - 1)
                val after = text.getOrNull(at + needle.length)
                val starts = before == null || !(before.isLetterOrDigit() || before in "_-.")
                val ends = after == null || !(after.isLetterOrDigit() || after in "_-")
                if (starts && ends) {
                    if (first < 0 || at < first) first = at
                    break
                }
                at = text.indexOf(needle, at + 1, ignoreCase = needle.getOrNull(1) == ':')
            }
        }
        return first
    }

    private fun redactLine(
        line: String,
        needles: List<String>,
    ): String {
        val out = StringBuilder()
        var rest = line
        while (true) {
            val byPattern = PATH_START.find(rest)?.range?.first ?: -1
            val byRoot = indexOfRoot(rest, needles)
            val start = listOf(byPattern, byRoot).filter { it >= 0 }.minOrNull() ?: break
            out.append(rest, 0, start).append(REDACTED)
            val quote = rest.getOrNull(start - 1)?.takeIf { it in QUOTES }
            val end = quote?.let { closingQuote(rest, start, it) } ?: rest.length
            rest = rest.substring(end)
        }
        return out.append(rest).toString()
    }

    // A quote followed by a letter or digit is part of the name (o'brien), not the end of the path.
    private fun closingQuote(
        text: String,
        from: Int,
        quote: Char,
    ): Int? =
        (from until text.length).firstOrNull {
            text[it] == quote && text.getOrNull(it + 1)?.isLetterOrDigit() != true
        }
}
