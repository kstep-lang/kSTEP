package dev.kstep.rules.report

import java.security.MessageDigest
import java.util.HexFormat

/** The canonical form of a requirement text and its hash (ADR-0197), as stored in [RequirementRef.textHash]. */
object RequirementText {
    /** CRLF becomes LF, then CR becomes LF. No trim, no Unicode normalization. */
    fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    /**
     * SHA-256 (lower-case hex) of the UTF-8 bytes of the normalized text.
     *
     * @throws IllegalArgumentException for an unpaired surrogate, which UTF-8 would silently replace by `?`.
     */
    fun hash(text: String): String {
        val normalized = normalize(text)
        require(normalized.codePoints().noneMatch { Character.getType(it).toByte() == Character.SURROGATE }) {
            "the text must not contain unpaired surrogate characters"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return HexFormat.of().formatHex(digest)
    }
}
