package dev.kstep.cli

import java.util.Base64

/** The arguments of a worker exceed what one command line can carry. */
internal class WorkerArgumentsTooLongException :
    IllegalArgumentException("the arguments of the worker process are too long")

/**
 * ASCII transport of the arguments from a supervisor to its worker JVM (ADR-0244). On Windows the child's `java.exe`
 * would read anything outside the ANSI code page as `?` again. Arguments that are all ASCII travel unchanged;
 * otherwise the command line holds [FLAG] and one further argument: every argument as base64url (no padding) of its
 * UTF-16LE code units, joined with `.`. Parent and worker always come from the same build.
 */
internal object WorkerArguments {
    const val FLAG = "--kstep-argv"

    /** Bound of the encoded argument; a Windows command line holds 32767 characters, the class path included. */
    const val MAX_ENCODED_LENGTH = 24_000

    private val ENCODED = Regex("[A-Za-z0-9_.-]*")

    fun encode(args: List<String>): List<String> {
        val plain = args.all { arg -> arg.all { it.code < 128 } } && args.firstOrNull() != FLAG
        if (plain) return args
        val encoder = Base64.getUrlEncoder().withoutPadding()
        var length = 0
        val segments =
            args.map { arg ->
                // Each argument alone is bounded first, so that nothing large is built only to be refused.
                if (arg.length > MAX_ENCODED_LENGTH) throw WorkerArgumentsTooLongException()
                val bytes = ByteArray(arg.length * 2)
                for ((i, c) in arg.withIndex()) {
                    bytes[2 * i] = (c.code and 0xFF).toByte()
                    bytes[2 * i + 1] = (c.code shr 8).toByte()
                }
                encoder.encodeToString(bytes).also {
                    length += it.length + 1
                    if (length - 1 > MAX_ENCODED_LENGTH) throw WorkerArgumentsTooLongException()
                }
            }
        return listOf(FLAG, segments.joinToString("."))
    }

    /** The arguments as the supervisor had them, or null if the encoded form is not valid. */
    fun decode(args: Array<String>): Array<String>? {
        if (args.firstOrNull() != FLAG) return args
        if (args.size != 2) return null
        val encoded = args[1]
        if (encoded.length > MAX_ENCODED_LENGTH || !ENCODED.matches(encoded)) return null
        val decoder = Base64.getUrlDecoder()
        return encoded
            .split('.')
            .map { segment ->
                val bytes =
                    try {
                        decoder.decode(segment)
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                if (bytes.size % 2 != 0) return null
                String(
                    CharArray(bytes.size / 2) { i ->
                        ((bytes[2 * i].toInt() and 0xFF) or ((bytes[2 * i + 1].toInt() and 0xFF) shl 8)).toChar()
                    },
                )
            }.toTypedArray()
    }
}
