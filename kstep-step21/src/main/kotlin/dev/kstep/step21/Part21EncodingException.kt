package dev.kstep.step21

/**
 * Thrown when a string value cannot be carried by an ISO 10303-21 string literal, in either direction: a
 * raw (unescaped) non-printable or non-ASCII character in the source, an escape sequence that decodes to a
 * code point kSTEP does not accept (control characters, C1, surrogates, values above U+10FFFF), a `\S\`
 * code page the runtime lacks, or a [Part21Writer] value containing such a code point. Malformed escape
 * syntax is a [Part21SyntaxException] instead. Reader and writer share one predicate (ADR-0185), so a string
 * the reader accepts is always writable. Messages carry positions, never the offending text.
 */
class Part21EncodingException(
    message: String,
) : RuntimeException(message)
