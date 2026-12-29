package dev.kstep.step21

import java.nio.charset.Charset

/**
 * The one place that knows how an ISO 10303-21 string literal's text relates to the Kotlin string it
 * stands for (ADR-0185). [Part21Tokenizer] decodes escape sequences through [decodeEscape], and
 * [Part21Renderer] writes through [encode]; both consult [isPermittedCodePoint], so "the reader accepts
 * a value if and only if the writer can write it" and `read(write(v)) == v` hold by construction.
 *
 * Decoded: `\\`, `\X\hh`, `\X2\(hhhh)+\X0\` (UTF-16), `\X4\(hhhhhhhh)+\X0\` (UCS-4), `\S\c` and the
 * `\PA\`..`\PI\` code-page directives (ISO 8859-1..-9; the selection is reset to part 1 at the start of
 * every string). Everything else after a backslash is a [Part21SyntaxException]. All scanning is by hand,
 * linear, with no regex backtracking. Error messages carry positions and never echo string content.
 */
internal object Part21StringCodec {
    /** Selected ISO 8859 part for `\S\` within one string literal; `'A'` (part 1) at the start. */
    class PageState {
        var page: Char = 'A'
    }

    /**
     * Control characters and surrogates are rejected on read and on write: a decoded NUL/ESC/C1 character
     * in a layer or product name would reach logs and terminals (log/terminal injection). CR (it overwrites the
     * terminal line) and the bidirectional controls (they reorder displayed text) are rejected as well. TAB and
     * LF stay permitted.
     */
    fun isPermittedCodePoint(cp: Int): Boolean =
        when {
            cp < 0 || cp > 0x10FFFF -> false
            cp in 0xD800..0xDFFF -> false
            cp in 0x00..0x08 || cp == 0x0B || cp == 0x0C || cp in 0x0D..0x1F -> false
            cp in 0x7F..0x9F -> false
            cp == 0x061C || cp == 0x200E || cp == 0x200F || cp in 0x202A..0x202E || cp in 0x2066..0x2069 -> false
            else -> true
        }

    // ---- reading ----------------------------------------------------------------------------------

    /**
     * Decodes the escape sequence whose reverse solidus (at [backslashPos]) the caller has just consumed,
     * appending the result to [out].
     */
    fun decodeEscape(
        cursor: Part21Cursor,
        out: StringBuilder,
        stringStart: String,
        backslashPos: String,
        state: PageState,
    ) {
        val where = "at $backslashPos (string starting at $stringStart)"

        fun syntax(what: String): Nothing = throw Part21SyntaxException("$what $where")

        fun encoding(what: String): Nothing = throw Part21EncodingException("$what $where")

        fun take(n: Int) = repeat(n) { cursor.advance() }

        fun emit(cp: Int) {
            if (!isPermittedCodePoint(cp)) {
                encoding("escape sequence yields the unsupported code point U+${hex(cp, 4)}")
            }
            out.appendCodePoint(cp)
        }

        fun readHex(digits: Int): Long {
            var v = 0L
            repeat(digits) {
                val d = hexValue(cursor.peek())
                if (d < 0) syntax("malformed escape sequence: expected $digits hexadecimal digits")
                v = v * 16 + d
                cursor.advance()
            }
            return v
        }

        when {
            cursor.peek() == '\\' -> {
                cursor.advance()
                out.append('\\')
            }
            cursor.lookingAt("X\\") -> {
                take(2)
                emit(readHex(2).toInt())
            }
            cursor.lookingAt("X2\\") -> {
                take(3)
                val units = StringBuilder()
                while (!cursor.lookingAt("\\X0\\")) {
                    if (cursor.isAtEnd() || cursor.peek() == '\'') {
                        syntax("unterminated \\X2\\ escape sequence (missing \\X0\\)")
                    }
                    units.append(readHex(4).toInt().toChar())
                }
                take(4)
                if (units.isEmpty()) syntax("empty \\X2\\ escape sequence")
                var i = 0
                while (i < units.length) {
                    val ch = units[i]
                    if (Character.isHighSurrogate(ch) &&
                        i + 1 < units.length &&
                        Character.isLowSurrogate(units[i + 1])
                    ) {
                        emit(Character.toCodePoint(ch, units[i + 1]))
                        i += 2
                    } else {
                        emit(ch.code) // a lone surrogate is rejected by isPermittedCodePoint
                        i++
                    }
                }
            }
            cursor.lookingAt("X4\\") -> {
                take(3)
                var groups = 0
                while (!cursor.lookingAt("\\X0\\")) {
                    if (cursor.isAtEnd() || cursor.peek() == '\'') {
                        syntax("unterminated \\X4\\ escape sequence (missing \\X0\\)")
                    }
                    val cp = readHex(8)
                    if (cp >
                        0x10FFFF
                    ) {
                        encoding("escape sequence yields the code point U+${cp.toString(16).uppercase()}")
                    }
                    emit(cp.toInt())
                    groups++
                }
                take(4)
                if (groups == 0) syntax("empty \\X4\\ escape sequence")
            }
            cursor.lookingAt("S\\") -> {
                take(2)
                val c = cursor.peek()
                if (c == null ||
                    c.code !in 0x20..0x7E
                ) {
                    syntax("malformed \\S\\ escape: expected a printable ASCII character")
                }
                cursor.advance()
                emit(
                    isoPageCodePoint(state.page, c)
                        ?: encoding("code page ISO 8859-${state.page - 'A' + 1} is unavailable or unmapped for \\S\\"),
                )
            }
            cursor.peek() == 'P' && cursor.peekAt(1) in 'A'..'I' && cursor.peekAt(2) == '\\' -> {
                cursor.advance()
                state.page = cursor.advance()
                cursor.advance()
            }
            else -> syntax("unsupported escape sequence after reverse solidus")
        }
    }

    private fun hexValue(c: Char?): Int =
        when (c) {
            in '0'..'9' -> c!! - '0'
            in 'A'..'F' -> c!! - 'A' + 10
            in 'a'..'f' -> c!! - 'a' + 10
            else -> -1
        }

    // Part A is ISO 8859-1: c + 0x80 is the code point itself. Other parts go through the JDK charset
    // (some live in the optional jdk.charsets module); unavailable -> null, never a silent fallback.
    private fun isoPageCodePoint(
        page: Char,
        c: Char,
    ): Int? {
        val high = c.code + 0x80
        if (page == 'A') return high
        val name = "ISO-8859-${page - 'A' + 1}"
        if (!Charset.isSupported(name)) return null
        val decoded = String(byteArrayOf(high.toByte()), Charset.forName(name))
        if (decoded.length != 1 || decoded[0] == '\uFFFD') return null
        return decoded[0].code
    }

    // ---- writing ----------------------------------------------------------------------------------

    /**
     * The literal body (without the surrounding quotes) for [value]: printable ASCII verbatim, `'` doubled
     * (written as `\X\27` where blanks only and then `)` or `,` follow, ADR-0233), `\` doubled, TAB/LF and
     * U+00A0..U+00FF as `\X\hh`, other BMP characters grouped into `\X2\..\X0\`,
     * supplementary characters into `\X4\..\X0\`. Hex is upper case. Throws [Part21EncodingException]
     * for exactly the code points [isPermittedCodePoint] rejects; the message names the position, not the text.
     */
    fun encode(
        value: String,
        context: String,
    ): String {
        val sb = StringBuilder(value.length + 8)
        var group = 0 // 0 = none, 2 = open \X2\ group, 4 = open \X4\ group

        fun close() {
            if (group != 0) sb.append("\\X0\\")
            group = 0
        }

        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            if (!isPermittedCodePoint(cp)) {
                throw Part21EncodingException(
                    "$context contains the unsupported code point U+${hex(cp, 4)} at index $i of ${value.length}",
                )
            }
            i += Character.charCount(cp)
            when {
                cp in 0x20..0x7E -> {
                    close()
                    if (cp == '\''.code) {
                        // i already points behind the apostrophe
                        sb.append(if (endsStringForOcct(value, i)) "\\X\\27" else "''")
                    } else if (cp == '\\'.code) {
                        sb.append("\\\\")
                    } else {
                        sb.append(cp.toChar())
                    }
                }
                cp <= 0xFF -> {
                    close()
                    sb.append("\\X\\").append(hex(cp, 2))
                }
                cp <= 0xFFFF -> {
                    if (group != 2) {
                        close()
                        sb.append("\\X2\\")
                        group = 2
                    }
                    sb.append(hex(cp, 4))
                }
                else -> {
                    if (group != 4) {
                        close()
                        sb.append("\\X4\\")
                        group = 4
                    }
                    sb.append(hex(cp, 8))
                }
            }
        }
        close()
        return sb.toString()
    }

    // OCCT's reader ends the string at such a doubled apostrophe (ADR-0233). The scan stops at the next non-blank, so
    // every blank is looked at once at most and encode stays linear.
    private fun endsStringForOcct(
        value: String,
        afterApostrophe: Int,
    ): Boolean {
        var i = afterApostrophe
        while (i < value.length && value[i] == ' ') i++
        return i < value.length && (value[i] == ')' || value[i] == ',')
    }

    private fun hex(
        cp: Int,
        width: Int,
    ): String = cp.toString(16).uppercase().padStart(width, '0')
}
