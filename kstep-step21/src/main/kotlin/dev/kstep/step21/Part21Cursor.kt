package dev.kstep.step21

/**
 * Minimal char-scanning cursor over a Part-21 source string, tracking `line`/`col` purely for
 * error messages. No backtracking is ever needed for this fixed grammar, so a single forward
 * position suffices — deliberately not a token stream/lexer-generator (see [Part21Tokenizer]'s
 * KDoc for why).
 */
internal class Part21Cursor(
    private val source: String,
) {
    var pos: Int = 0
        private set
    var line: Int = 1
        private set
    var col: Int = 1
        private set

    fun isAtEnd(): Boolean = pos >= source.length

    fun peek(): Char? = if (isAtEnd()) null else source[pos]

    fun advance(): Char {
        val c = source[pos]
        pos++
        if (c == '\n') {
            line++
            col = 1
        } else {
            col++
        }
        return c
    }

    /** The character [offset] positions ahead of the cursor (0 = [peek]), or `null` past the end. */
    fun peekAt(offset: Int): Char? = if (pos + offset >= source.length) null else source[pos + offset]

    /** `true` when the upcoming input starts with [literal]; consumes nothing. */
    fun lookingAt(literal: String): Boolean = source.startsWith(literal, pos)

    /**
     * Skips whitespace and `/* ... */` comments (ISO 10303-21 allows a comment wherever whitespace may
     * appear between tokens). Comments do not nest: the first closing delimiter ends one. Linear in the
     * skipped text; an unterminated comment is a [Part21SyntaxException] naming its start. A lone `/` is
     * left in place for the caller to reject. Never called inside a string literal or a token.
     */
    fun skipWhitespace() {
        while (!isAtEnd()) {
            val c = peek()!!
            if (c.isWhitespace()) {
                advance()
            } else if (c == '/' && peekAt(1) == '*') {
                val start = currentPosition()
                advance()
                advance()
                while (true) {
                    if (isAtEnd()) {
                        throw Part21SyntaxException("unterminated comment starting at $start")
                    }
                    if (peek() == '*' && peekAt(1) == '/') {
                        advance()
                        advance()
                        break
                    }
                    advance()
                }
            } else {
                return
            }
        }
    }

    /** Skips leading whitespace, then matches [literal] character-for-character (no internal whitespace tolerance). */
    fun expectLiteral(literal: String) {
        skipWhitespace()
        for (expected in literal) {
            val actual = peek()
            if (actual != expected) {
                throw Part21SyntaxException(
                    "expected '$literal' at ${currentPosition()}" +
                        if (actual == null) " but reached end of input" else " but found '$actual'",
                )
            }
            advance()
        }
    }

    fun currentPosition(): String = "line $line:$col"
}
