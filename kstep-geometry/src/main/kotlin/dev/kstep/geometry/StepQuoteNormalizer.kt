package dev.kstep.geometry

/**
 * Rewrites, in memory, the apostrophes of a STEP file that OCCT's reader mis-reads (ADR-0233). OCCT ends a string at an
 * apostrophe followed by blanks, LF or CR and then `)` or `,`, even when it is the second half of a doubled `''`.
 * Such a `''` is replaced by `\X\27`, which means the same apostrophe. Nothing else changes.
 *
 * One linear pass over the bytes; no decoding, no exceptions for malformed input (the rest is passed on unchanged).
 */
internal object StepQuoteNormalizer {
    private const val QUOTE = '\''.code.toByte()
    private const val BACKSLASH = '\\'.code.toByte()
    private val REPLACEMENT = "\\X\\27".toByteArray(Charsets.US_ASCII)

    private val X_GROUPS = "024".toByteArray(Charsets.US_ASCII)
    private val PAGES = "ABCDEFGHI".toByteArray(Charsets.US_ASCII)

    /** Same array instance if nothing is affected; otherwise a copy with `''` -> `\X\27` at the places OCCT misreads. */
    fun normalize(content: ByteArray): ByteArray {
        var hits = 0
        scan(content) { hits++ }
        if (hits == 0) return content
        // REPLACEMENT is three bytes longer than the pair it replaces
        val result = ByteArray(Math.addExact(content.size, Math.multiplyExact(hits, REPLACEMENT.size - 2)))
        var from = 0
        var to = 0
        scan(content) { at ->
            content.copyInto(result, to, from, at)
            to += at - from
            REPLACEMENT.copyInto(result, to)
            to += REPLACEMENT.size
            from = at + 2
        }
        content.copyInto(result, to, from, content.size)
        return result
    }

    /** The rule for a decoded text (layer names): an apostrophe, then only blanks or line breaks, then `)` or `,`. */
    fun isAffected(text: String): Boolean {
        var afterQuote = false
        for (c in text) {
            if (afterQuote && (c == ')' || c == ',')) return true
            afterQuote = c == '\'' || (afterQuote && (c == ' ' || c == '\n' || c == '\r'))
        }
        return false
    }

    /** Calls [onHit] with the position of every `''` to rewrite, in ascending order. */
    private inline fun scan(
        content: ByteArray,
        onHit: (Int) -> Unit,
    ) {
        var i = 0
        var inString = false
        while (i < content.size) {
            val b = content[i]
            if (!inString) {
                if (b == QUOTE) {
                    inString = true
                    i++
                } else if (b == '/'.code.toByte() && byteAt(content, i + 1) == '*'.code.toByte()) {
                    i = afterComment(content, i + 2)
                } else {
                    i++
                }
            } else if (b == BACKSLASH) {
                i += escapeLength(content, i)
            } else if (b != QUOTE) {
                i++
            } else if (byteAt(content, i + 1) != QUOTE) {
                inString = false
                i++
            } else {
                var next = i + 2
                while (next < content.size && isGap(content[next])) next++
                val delimiter = byteAt(content, next)
                if (delimiter == ')'.code.toByte() || delimiter == ','.code.toByte()) onHit(i)
                // nothing in the skipped gap can start an escape, a pair or the end of the string
                i = next
            }
        }
    }

    // How many bytes the reverse solidus at [at] consumes inside a string.
    private fun escapeLength(
        content: ByteArray,
        at: Int,
    ): Int {
        val next = byteAt(content, at + 1)
        return when {
            next == BACKSLASH -> 2
            // `\S\c`: the byte after it belongs to the directive, also when it is an apostrophe
            next == 'S'.code.toByte() && byteAt(content, at + 2) == BACKSLASH -> 4
            // `\X\`, `\X0\`, `\X2\`, `\X4\` and `\PA\`: consume the whole directive, so its last reverse solidus is
            // not taken for a lone one
            next == 'X'.code.toByte() && byteAt(content, at + 2) == BACKSLASH -> 3
            next == 'X'.code.toByte() &&
                byteAt(
                    content,
                    at + 2,
                ) in X_GROUPS &&
                byteAt(content, at + 3) == BACKSLASH -> 4
            next == 'P'.code.toByte() && byteAt(content, at + 2) in PAGES && byteAt(content, at + 3) == BACKSLASH -> 4
            // a lone reverse solidus before `''` (malformed): a rewrite would join it with `\X\27`, so leave the pair
            next == QUOTE && byteAt(content, at + 2) == QUOTE -> 3
            else -> 1
        }
    }

    private fun afterComment(
        content: ByteArray,
        from: Int,
    ): Int {
        var i = from
        while (i + 1 < content.size) {
            if (content[i] == '*'.code.toByte() && content[i + 1] == '/'.code.toByte()) return i + 2
            i++
        }
        return content.size
    }

    private fun byteAt(
        content: ByteArray,
        at: Int,
    ): Byte = if (at < content.size) content[at] else 0

    private fun isGap(b: Byte): Boolean = b == ' '.code.toByte() || b == '\n'.code.toByte() || b == '\r'.code.toByte()
}
