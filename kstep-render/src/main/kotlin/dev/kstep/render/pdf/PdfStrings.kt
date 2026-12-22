package dev.kstep.render.pdf

/** Groundwork for the title block (ISO 7200); no caller yet. */
internal object PdfStrings {
    /** Escapes [s] for a PDF literal string. Characters above U+00FF are refused (no text encoding yet). */
    fun escapeLiteral(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            require(c.code <= 0xFF) { "character above U+00FF is not supported in a PDF literal string" }
            when (c) {
                '\\' -> sb.append("\\\\")
                '(' -> sb.append("\\(")
                ')' -> sb.append("\\)")
                '\r' -> sb.append("\\r")
                '\n' -> sb.append("\\n")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
