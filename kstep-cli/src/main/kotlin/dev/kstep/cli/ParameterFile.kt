package dev.kstep.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * How the overrides of `set_parameters` reach the export worker (ADR-0193): one flat JSON object `key -> number` in a
 * file. Not on the command line (512 keys of 265 characters do not fit on Windows) and not on stdin (closed at once).
 */
internal object ParameterFile {
    const val FLAG = "--parameters-file"
    const val MAX_BYTES = 1024 * 1024
    private const val FILE_NAME = "parameters.json"

    /** Linear: the grammar of a JSON number. */
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    /** Writes [values] as ASCII to a new file in [dir] (the private temp folder of the run) and returns its path. */
    fun write(
        dir: Path,
        values: Map<String, Double>,
    ): Path {
        val document = JsonObject(values.mapValues { JsonPrimitive(it.value) }).toString()
        return Files.write(
            dir.resolve(FILE_NAME),
            asciiJson(document).toByteArray(Charsets.US_ASCII),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
        )
    }

    /** The values, or `null` if [path] is not a regular file of at most [MAX_BYTES] holding a flat object of finite numbers. */
    fun read(path: Path): Map<String, Double>? {
        val text = readBounded(path) ?: return null
        if (!isFlatObject(text)) return null
        val json =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
        val values = LinkedHashMap<String, Double>()
        for ((key, element) in json) {
            val primitive = element as? JsonPrimitive ?: return null
            if (primitive.isString || !NUMBER.matches(primitive.content)) return null
            val value = primitive.content.toDouble()
            if (!value.isFinite()) return null
            values[key] = value
        }
        return values
    }

    private fun readBounded(path: Path): String? =
        try {
            if (!Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile) {
                null
            } else {
                Files.newByteChannel(path, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
                    val buffer = ByteBuffer.allocate(MAX_BYTES + 1)
                    while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                        // fill up to one byte over the limit
                    }
                    if (buffer.position() >
                        MAX_BYTES
                    ) {
                        null
                    } else {
                        String(buffer.array(), 0, buffer.position(), Charsets.UTF_8)
                    }
                }
            }
        } catch (_: IOException) {
            null
        }

    // Refuses nesting before the parser sees it: no array and no second object outside a string.
    private fun isFlatObject(text: String): Boolean {
        var inString = false
        var escaped = false
        var objects = 0
        for (c in text) {
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                if (c == '"') inString = true
                if (c == '[') return false
                if (c == '{' && ++objects > 1) return false
            }
        }
        return true
    }
}
