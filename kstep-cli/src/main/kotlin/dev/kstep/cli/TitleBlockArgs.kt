package dev.kstep.cli

import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.geometry.drawing.TitleBlockDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.Clock
import java.util.Base64

/**
 * Collects the public title block flags of `kstep drawing` (ADR-0171 D13): `--title`, `--drawing-number`, `--owner`,
 * `--creator`, `--approver`, `--date`, `--revision`, `--document-type` (each at most once) and the bare `--title-block`
 * (enable with the automatic fields only). The exact `--date today` is resolved here, in the parent, before the value
 * checks (ADR-0179). Defined once so [resolveDrawingCommand] stays small.
 */
internal class TitleBlockAccumulator(
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val values = LinkedHashMap<String, String>()
    private var bare = false

    /** True if [flag] takes a value and belongs to the title block. */
    fun isValueFlag(flag: String): Boolean = flag in FLAG_TO_FIELD

    fun isBareFlag(flag: String): Boolean = flag == BARE_FLAG

    /** Records a value flag; false for a duplicate or a value the model rejects (empty, too long, control characters). */
    fun accept(
        flag: String,
        value: String?,
    ): Boolean {
        if (flag == BARE_FLAG) {
            bare = true
            return true
        }
        val field = FLAG_TO_FIELD[flag] ?: return false
        if (value == null || field in values) return false
        val text = if (field == "date") TitleBlockDate.resolveToday(value, clock) ?: return false else value
        if (text.isEmpty() || text.codePointCount(0, text.length) > TitleBlock.MAX_FIELD_CHARS) return false
        if (!TitleBlock.isClean(text)) return false
        values[field] = text
        return true
    }

    /** `null` when no title block was requested. */
    fun build(): TitleBlock? = if (bare || values.isNotEmpty()) TitleBlock.fromMap(values) else null

    companion object {
        const val BARE_FLAG = "--title-block"
        val FLAG_TO_FIELD: Map<String, String> =
            mapOf(
                "--title" to "title",
                "--drawing-number" to "drawingNumber",
                "--owner" to "owner",
                "--creator" to "creator",
                "--approver" to "approver",
                "--date" to "date",
                "--revision" to "revision",
                "--document-type" to "documentType",
            )
    }
}

/**
 * The one ASCII-safe worker flag `--title-block-data <base64url(UTF-8 JSON object)>` (ADR-0171 D13): non-ASCII argv
 * text is mangled on Windows (`sun.jnu.encoding`) and needs no shell quoting this way. Decoding is strict.
 */
internal object TitleBlockCodec {
    const val FLAG = "--title-block-data"
    const val MAX_ENCODED_CHARS = 4096
    private val ALPHABET = Regex("[A-Za-z0-9_-]*")

    fun encode(block: TitleBlock): String {
        val json =
            buildJsonObject {
                for ((id, value) in block.fields()) if (value != null) put(id, value)
            }.toString()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    /** `null` for anything that is not exactly what [encode] produces: length, alphabet, JSON object, keys, types, limits. */
    fun decode(text: String): TitleBlock? {
        if (text.length > MAX_ENCODED_CHARS || !ALPHABET.matches(text)) return null
        return try {
            val bytes = Base64.getUrlDecoder().decode(text)
            val json = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject ?: return null
            val map = LinkedHashMap<String, String>()
            for ((key, element) in json) {
                if (key !in TitleBlock.FIELD_IDS) return null
                val primitive = element as? JsonPrimitive ?: return null
                if (!primitive.isString) return null
                map[key] = primitive.contentOrNull ?: return null
            }
            // The parent must pass an already resolved date (ADR-0179): the unresolved keyword never crosses the transport.
            if (TitleBlockDate.isToday(map["date"])) return null
            TitleBlock.fromMap(map)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        }
    }
}
