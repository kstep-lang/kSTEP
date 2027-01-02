package dev.kstep.cli

import java.lang.invoke.MethodHandle
import java.nio.charset.Charset

/**
 * Recovers the arguments of the public CLI on Windows (ADR-0244). `java.exe` there reads the command line in the ANSI
 * code page: a character outside it arrives as `?` or, through best-fit mapping, silently as a different character
 * (`\u0101` as `a`, U+FF02 as a quote). The launcher also expands an unquoted `?` or `*`, so a damaged name can select
 * another file. Only the real command line (`GetCommandLineW`) is reliable.
 *
 * Not API: kstep-cli is unpublished (ADR-0043); public only for kstep-tests.
 */
object CommandLineArguments {
    sealed interface Result {
        class Ok(
            val args: Array<String>,
            val warning: String? = null,
        ) : Result

        class Unreadable(
            val message: String,
        ) : Result
    }

    private const val UNREADABLE_ADVICE =
        "cannot read the command line reliably; use file names and values of the system's ANSI code page"

    /**
     * The arguments the user typed. Anything but Windows, and a command line that the ANSI code page [ansi] holds
     * completely, gives [args] unchanged. [mainClass] marks where the program's own arguments start.
     */
    fun recover(
        args: Array<String>,
        mainClass: String,
        osName: String = System.getProperty("os.name").orEmpty(),
        ansi: Charset? = ansiCharset(),
        readCommandLine: () -> String? = WindowsCommandLine::read,
    ): Result {
        if (!osName.startsWith("Windows", ignoreCase = true) || args.isEmpty()) return Result.Ok(args)
        val encoder = (ansi ?: Charsets.US_ASCII).newEncoder()
        val line = readCommandLine() ?: return withoutCommandLine(args)
        if (encoder.canEncode(line)) return Result.Ok(args)

        val tokens = split(line)
        val anchor = tokens.indices.firstOrNull { it >= 1 && tokens[it] == mainClass }
        if (anchor == null) return Result.Unreadable("$UNREADABLE_ADVICE (program name not found)")
        val real = tokens.drop(anchor + 1)
        if (real.any { '*' in it || '?' in it }) {
            return Result.Unreadable(
                "wildcards (* and ?) are not supported together with characters outside the system's ANSI code page",
            )
        }
        if (real.size == args.size) {
            val differs = real.indices.any { encoder.canEncode(real[it]) && real[it] != args[it] }
            if (differs) return Result.Unreadable("$UNREADABLE_ADVICE (the two readings differ)")
        }
        return Result.Ok(real.toTypedArray())
    }

    private fun withoutCommandLine(args: Array<String>): Result =
        if (args.any { '?' in it || '\uFFFD' in it }) {
            Result.Unreadable("$UNREADABLE_ADVICE (an argument was damaged)")
        } else {
            Result.Ok(
                args,
                "kstep: warning: the command line could not be read; characters outside the ANSI code page " +
                    "may have been replaced",
            )
        }

    private fun ansiCharset(): Charset? =
        System.getProperty("sun.jnu.encoding")?.let { runCatching { Charset.forName(it) }.getOrNull() }

    /** Splits [commandLine] by the rules of the Microsoft C runtime; the first token is the program name. */
    fun split(commandLine: String): List<String> {
        val tokens = mutableListOf<String>()
        val n = commandLine.length
        var i = 0
        // The program name has its own rule: no escapes, a quote only opens or closes.
        val program = StringBuilder()
        var quoted = false
        while (i < n && (quoted || !isSeparator(commandLine[i]))) {
            if (commandLine[i] == '"') quoted = !quoted else program.append(commandLine[i])
            i++
        }
        tokens += program.toString()
        while (true) {
            while (i < n && isSeparator(commandLine[i])) i++
            if (i >= n) return tokens
            val token = StringBuilder()
            quoted = false
            while (i < n && (quoted || !isSeparator(commandLine[i]))) {
                var backslashes = 0
                while (i < n && commandLine[i] == '\\') {
                    backslashes++
                    i++
                }
                if (i < n && commandLine[i] == '"') {
                    repeat(backslashes / 2) { token.append('\\') }
                    if (backslashes % 2 == 1) {
                        token.append('"')
                    } else if (quoted && i + 1 < n && commandLine[i + 1] == '"') {
                        token.append('"')
                        i++
                    } else {
                        quoted = !quoted
                    }
                    i++
                } else {
                    repeat(backslashes) { token.append('\\') }
                    if (i < n && (quoted || !isSeparator(commandLine[i]))) {
                        token.append(commandLine[i])
                        i++
                    }
                }
            }
            tokens += token.toString()
        }
    }

    private fun isSeparator(c: Char): Boolean = c == ' ' || c == '\t'
}

/**
 * `GetCommandLineW` through `java.lang.foreign`, by reflection: the API is a preview on the JDK 21 this project
 * targets. Used on Windows only; needs `--enable-native-access=ALL-UNNAMED` on newer JDKs to stay silent.
 */
internal object WindowsCommandLine {
    /** A Windows command line holds at most 32767 characters and the final NUL. */
    private const val MAX_BYTES = 65_536L

    /** The classes and methods this needs; resolving them works on every operating system. */
    class ForeignApi {
        private val linkerType = type("java.lang.foreign.Linker")
        private val lookupType = type("java.lang.foreign.SymbolLookup")
        private val arenaType = type("java.lang.foreign.Arena")
        private val segmentType = type("java.lang.foreign.MemorySegment")
        private val layoutType = type("java.lang.foreign.MemoryLayout")
        private val descriptorType = type("java.lang.foreign.FunctionDescriptor")
        private val optionType = type("java.lang.foreign.Linker\$Option")
        private val valueLayoutType = type("java.lang.foreign.ValueLayout")
        private val ofCharType = type("java.lang.foreign.ValueLayout\$OfChar")

        private val nativeLinker = linkerType.getMethod("nativeLinker")
        private val globalArena = arenaType.getMethod("global")
        private val libraryLookup = lookupType.getMethod("libraryLookup", String::class.java, arenaType)
        private val find = lookupType.getMethod("find", String::class.java)
        private val descriptorOf =
            descriptorType.getMethod(
                "of",
                layoutType,
                java.lang.reflect.Array
                    .newInstance(layoutType, 0)
                    .javaClass,
            )
        private val downcallHandle =
            linkerType.getMethod(
                "downcallHandle",
                segmentType,
                descriptorType,
                java.lang.reflect.Array
                    .newInstance(optionType, 0)
                    .javaClass,
            )
        private val reinterpret = segmentType.getMethod("reinterpret", Long::class.javaPrimitiveType)
        private val getChar = segmentType.getMethod("get", ofCharType, Long::class.javaPrimitiveType)
        private val address = valueLayoutType.getField("ADDRESS").get(null)
        private val javaChar = valueLayoutType.getField("JAVA_CHAR").get(null)

        /** A no-argument function of [library] that returns a pointer to a NUL-terminated UTF-16 string. */
        fun readUtf16(
            library: String,
            function: String,
        ): String? {
            val lookup = libraryLookup.invoke(null, library, globalArena.invoke(null))
            val symbol = (find.invoke(lookup, function) as java.util.Optional<*>).orElse(null) ?: return null
            val descriptor =
                descriptorOf.invoke(
                    null,
                    address,
                    java.lang.reflect.Array
                        .newInstance(layoutType, 0),
                )
            val handle =
                downcallHandle.invoke(
                    nativeLinker.invoke(null),
                    symbol,
                    descriptor,
                    java.lang.reflect.Array
                        .newInstance(optionType, 0),
                ) as MethodHandle
            val pointer = handle.invokeWithArguments(emptyList<Any>()) ?: return null
            val text = reinterpret.invoke(pointer, MAX_BYTES)
            val result = StringBuilder()
            var offset = 0L
            while (offset + 1 < MAX_BYTES) {
                val c = getChar.invoke(text, javaChar, offset) as Char
                if (c == '\u0000') return result.toString()
                result.append(c)
                offset += 2
            }
            return null
        }

        private fun type(name: String): Class<*> = Class.forName(name)
    }

    fun read(): String? =
        try {
            ForeignApi().readUtf16("kernel32", "GetCommandLineW")
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        }
}
