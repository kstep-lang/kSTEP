package dev.kstep.geometry.drawing

/**
 * The user-settable data fields of a drawing title block (ADR-0171 D6). All fields are optional free text; an absent
 * field is drawn as an empty cell. Scale, projection symbol, sheet number and unit are automatic and not settable.
 *
 * Each present value is 1..[MAX_FIELD_CHARS] code points without ISO control characters or U+2028/U+2029. A violation
 * throws [IllegalArgumentException] naming the FIELD, never echoing the value.
 */
data class TitleBlock(
    val title: String? = null,
    val drawingNumber: String? = null,
    val owner: String? = null,
    val creator: String? = null,
    val approver: String? = null,
    val date: String? = null,
    val revision: String? = null,
    val documentType: String? = null,
) {
    init {
        for ((id, value) in fields()) {
            if (value == null) continue
            val count = value.codePointCount(0, value.length)
            require(count in 1..MAX_FIELD_CHARS) { "title block field '$id' must be 1..$MAX_FIELD_CHARS characters" }
            require(isClean(value)) { "title block field '$id' contains control characters" }
        }
    }

    /** The fields in a stable order as (id, value) pairs. */
    fun fields(): List<Pair<String, String?>> =
        listOf(
            "title" to title,
            "drawingNumber" to drawingNumber,
            "owner" to owner,
            "creator" to creator,
            "approver" to approver,
            "date" to date,
            "revision" to revision,
            "documentType" to documentType,
        )

    companion object {
        const val MAX_FIELD_CHARS: Int = 120

        val FIELD_IDS: List<String> =
            listOf("title", "drawingNumber", "owner", "creator", "approver", "date", "revision", "documentType")

        /** True when [s] has no ISO control character, no U+2028/U+2029 and no unpaired surrogate. */
        fun isClean(s: String): Boolean {
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029) return false
                if (cp in 0xD800..0xDFFF) return false
                i += Character.charCount(cp)
            }
            return true
        }

        /** Builds a block from an id-to-value map (`null` for unknown ids is the caller's job to check). */
        fun fromMap(values: Map<String, String>): TitleBlock =
            TitleBlock(
                values["title"],
                values["drawingNumber"],
                values["owner"],
                values["creator"],
                values["approver"],
                values["date"],
                values["revision"],
                values["documentType"],
            )
    }
}
