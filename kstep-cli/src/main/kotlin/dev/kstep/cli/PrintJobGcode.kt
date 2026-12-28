package dev.kstep.cli

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

// Reading the G-code of `kstep print-job` (ADR-0222). One streaming pass gives the hash and the facts, so both are about
// the same bytes. The rule is: whatever is not understood stays unchecked; nothing is guessed.

internal data class GcodeFacts(
    val sha256: String,
    val bytes: Long,
    val generator: String?,
    val readable: Boolean,
    val x: AxisRange?,
    val y: AxisRange?,
    val z: AxisRange?,
    val positionGaps: List<String>,
    val maxNozzle: Double?,
    val maxBed: Double?,
    val temperatureGaps: List<String>,
    val extrudes: Boolean,
    val unknownCommands: List<String>,
)

internal const val MAX_GCODE_BYTES: Long = 1L shl 30
private const val MAX_LINE_BYTES = 64 * 1024
private const val CHUNK_BYTES = 64 * 1024
private const val MAX_UNKNOWN = 10
private const val MAX_UNKNOWN_CHARS = 32
private const val MAX_GENERATOR_CHARS = 100
private const val GENERATOR_LINES = 50
private const val LONE_CARRIAGE_RETURN = "a carriage return without line feed"

/**
 * Commands that change neither position nor temperature (each one is documented at marlinfw.org), with the only parameter
 * letters read as theirs.
 */
private val NEUTRAL =
    mapOf(
        "G4" to "PS",
        "M73" to "PRQSCD",
        "M84" to "SXYZE",
        "M105" to "TR",
        "M106" to "PSIT",
        "M107" to "P",
        "M201" to "XYZET",
        "M203" to "XYZET",
        "M204" to "PRST",
        "M205" to "BEJSTXYZ",
        "M220" to "SBR",
        "M221" to "ST",
    )

/**
 * The parameter letters of the other known commands. A command that is not listed here or in [NEUTRAL] may have any
 * letter but `G` and `M`.
 */
private val PARAMETER_LETTERS =
    mapOf(
        "G0" to "XYZEF",
        "G1" to "XYZEF",
        "G2" to "XYZEFIJR",
        "G3" to "XYZEFIJR",
        "G20" to "",
        "G21" to "",
        "G28" to "XYZWORLHC",
        "G29" to "ABCDEFHIJKLOPQRSTUVWXYZ",
        "G90" to "",
        "G91" to "",
        "G92" to "XYZE",
        "M82" to "",
        "M83" to "",
    ) + NEUTRAL

private const val SECOND_COMMAND = "a line with more than one command or with parameters that are not read"

private val COMMAND_WORD = Regex("""([GMT])(\d{1,4})(?![\d.])""")
private val PARAMETER = Regex("""[ \t]*([A-Z])[ \t]*([+-]?(?:\d+(?:\.\d*)?|\.\d+))?""")
private val GENERATOR_TIME = Regex("""\s+on \d{4}-\d{2}-\d{2}.*$""")

internal fun scanGcode(file: Path): GcodeFacts {
    val digest = MessageDigest.getInstance("SHA-256")
    val scanner = GcodeScanner()
    var total = 0L
    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
        val chunk = ByteArray(CHUNK_BYTES)
        val line = ByteArray(MAX_LINE_BYTES)
        var length = 0
        // A CR ends a line for Marlin. Whether it belongs to a CRLF is only known at the next byte.
        var carriageReturn = false

        fun endLine() {
            scanner.line(String(line, 0, length, Charsets.ISO_8859_1))
            length = 0
        }
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            total += count
            if (total > MAX_GCODE_BYTES) {
                throw PrintJobException(PrintJobCodes.SLICER_RUN, "the G-code is larger than $MAX_GCODE_BYTES bytes")
            }
            digest.update(chunk, 0, count)
            for (i in 0 until count) {
                if (!scanner.readable) break
                val b = chunk[i]
                if (carriageReturn) {
                    carriageReturn = false
                    if (b != '\n'.code.toByte()) {
                        scanner.loneCarriageReturn()
                        endLine()
                    }
                }
                when {
                    b == '\n'.code.toByte() -> endLine()
                    b == '\r'.code.toByte() -> carriageReturn = true
                    b == 0.toByte() || length == MAX_LINE_BYTES -> scanner.readable = false
                    else -> line[length++] = b
                }
            }
        }
        if (scanner.readable && length > 0) endLine()
    }
    return scanner.facts(hexOf(digest.digest()), total)
}

private class Range {
    private var min = Double.POSITIVE_INFINITY
    private var max = Double.NEGATIVE_INFINITY

    fun add(value: Double) {
        min = minOf(min, value)
        max = maxOf(max, value)
    }

    fun toRange(): AxisRange? = if (min <= max) AxisRange(min, max) else null
}

private class GcodeScanner {
    var readable = true
    private var lines = 0
    private var generator: String? = null

    private val ranges = arrayOf(Range(), Range(), Range())
    private val position = arrayOfNulls<Double>(3)
    private var relative: Boolean? = null
    private var inches = false
    private var extruderRelative: Boolean? = null
    private var extruder: Double? = null
    private var extrudes = false
    private var maxNozzle: Double? = null
    private var maxBed: Double? = null
    private val positionGaps = LinkedHashSet<String>()
    private val temperatureGaps = LinkedHashSet<String>()
    private val unknown = LinkedHashSet<String>()

    fun facts(
        sha256: String,
        bytes: Long,
    ) = GcodeFacts(
        sha256 = sha256,
        bytes = bytes,
        generator = generator,
        readable = readable,
        x = ranges[0].toRange(),
        y = ranges[1].toRange(),
        z = ranges[2].toRange(),
        positionGaps = positionGaps.toList(),
        maxNozzle = maxNozzle,
        maxBed = maxBed,
        temperatureGaps = temperatureGaps.toList(),
        extrudes = extrudes,
        unknownCommands = unknown.toList(),
    )

    /** Not every firmware ends a line there, so what follows is read, but nothing around it counts as checked. */
    fun loneCarriageReturn() {
        positionGaps += LONE_CARRIAGE_RETURN
        temperatureGaps += LONE_CARRIAGE_RETURN
    }

    fun line(text: String) {
        lines++
        if (lines == 1 && text.startsWith("GCDE")) {
            readable = false
            return
        }
        val comment = text.indexOf(';')
        if (comment >= 0 && generator == null && lines <= GENERATOR_LINES) readGenerator(text.substring(comment + 1))
        val code = (if (comment >= 0) text.substring(0, comment) else text).trim()
        if (code.isNotEmpty()) command(code)
    }

    private fun readGenerator(comment: String) {
        if (!comment.contains("generated by ")) return
        generator =
            withoutPaths(
                comment
                    .trim()
                    .replace(GENERATOR_TIME, "")
                    .map { if (it.code in 0x20..0x7E) it else '?' }
                    .joinToString("")
                    .take(MAX_GENERATOR_CHARS),
            )
    }

    private fun unknownCommand(code: String) {
        if (unknown.size >= MAX_UNKNOWN) return
        unknown +=
            code
                .takeWhile { !it.isWhitespace() }
                .take(MAX_UNKNOWN_CHARS)
                .map { if (it.code in 0x21..0x7E) it else '?' }
                .joinToString("")
    }

    private fun command(code: String) {
        val word = COMMAND_WORD.matchAt(code, 0) ?: return unknownCommand(code)
        val name = word.groupValues[1] + word.groupValues[2].toInt()
        // A message, not parameters.
        if (name == "M117") return
        val parameters = parametersOf(code, word.range.last + 1)
        if (parameters == null || !ownParameters(name, parameters.keys)) return notUnderstood(code)
        when {
            // A tool change.
            word.groupValues[1] == "T" || name in NEUTRAL -> Unit
            // Homing and probing: their own moves are not known to anyone here.
            name == "G28" || name == "G29" -> forget()
            name == "G0" || name == "G1" -> move(parameters, arc = false)
            name == "G2" || name == "G3" -> move(parameters, arc = true)
            name == "G20" -> {
                inches = true
                positionGaps += "inch units (G20)"
                forget()
            }
            name == "G21" -> inches = false
            name == "G90" -> {
                relative = false
                extruderRelative = false
            }
            name == "G91" -> {
                relative = true
                extruderRelative = true
            }
            name == "M82" -> extruderRelative = false
            name == "M83" -> extruderRelative = true
            name == "G92" -> setPosition(parameters)
            name == "M104" || name == "M109" -> temperature(name, parameters) { maxNozzle = higher(maxNozzle, it) }
            name == "M140" || name == "M190" -> temperature(name, parameters) { maxBed = higher(maxBed, it) }
            else -> unknownCommand(code)
        }
    }

    /**
     * Whether all letters are parameters of this command. Some firmware runs several commands in one line, so a `G`, an
     * `M` or a `T` without that meaning here can be a second command.
     */
    private fun ownParameters(
        name: String,
        letters: Set<Char>,
    ): Boolean {
        val allowed = if (name.startsWith("T")) "" else PARAMETER_LETTERS[name]
        return letters.all { if (allowed == null) it != 'G' && it != 'M' else it in allowed }
    }

    /** The line can do anything: nothing around it counts as checked, and the position is not known after it. */
    private fun notUnderstood(code: String) {
        unknownCommand(code)
        positionGaps += SECOND_COMMAND
        temperatureGaps += SECOND_COMMAND
        forget()
    }

    /** The parameters after the command word, or `null` if something else is there or a letter is given twice. */
    private fun parametersOf(
        code: String,
        from: Int,
    ): Map<Char, Double?>? {
        val parameters = LinkedHashMap<Char, Double?>()
        var at = from
        while (at < code.length) {
            val match = PARAMETER.matchAt(code, at) ?: return if (code.substring(at).isBlank()) parameters else null
            val letter = match.groupValues[1][0]
            if (parameters.containsKey(letter)) return null
            val value = match.groups[2]?.value?.toDouble()
            if (value != null && !value.isFinite()) return null
            parameters[letter] = value
            at = match.range.last + 1
        }
        return parameters
    }

    private fun move(
        parameters: Map<Char, Double?>,
        arc: Boolean,
    ) {
        if (arc) positionGaps += "arcs (G2/G3): only the end points are read"
        var movesInPlane = false
        for ((axis, letter) in "XYZ".withIndex()) {
            if (letter !in parameters) continue
            val value = parameters[letter]
            val mode = relative
            val old = position[axis]
            val next =
                when {
                    value == null || inches || mode == null -> null
                    !mode -> value
                    old == null -> null
                    else -> old + value
                }
            if (next == null) {
                if (!inches) positionGaps += "a move with an unknown position or mode"
            } else {
                ranges[axis].add(next)
            }
            position[axis] = next
            if (axis < 2) movesInPlane = true
        }
        if ('E' in parameters) {
            val value = parameters['E']
            val mode = extruderRelative
            val old = extruder
            val delta =
                when {
                    value == null || mode == null -> null
                    mode -> value
                    old == null -> null
                    else -> value - old
                }
            if (delta != null && delta > 0.0 && movesInPlane) extrudes = true
            extruder =
                if (value == null || mode == null) {
                    null
                } else if (mode) {
                    old?.plus(value)
                } else {
                    value
                }
        }
    }

    private fun setPosition(parameters: Map<Char, Double?>) {
        if (parameters.keys.none { it in "XYZE" }) {
            positionGaps += "G92 without an axis"
            forget()
            extruder = null
            return
        }
        for ((axis, letter) in "XYZ".withIndex()) {
            if (letter !in parameters) continue
            positionGaps += "G92 moves the origin"
            position[axis] = null
        }
        if ('E' in parameters) extruder = parameters['E']
    }

    private fun forget() = position.fill(null)

    private fun temperature(
        name: String,
        parameters: Map<Char, Double?>,
        record: (Double) -> Unit,
    ) {
        // Other letters can set temperatures too (autotemp `B`, material preset `I`).
        if (parameters.keys.any { it !in "SRT" }) temperatureGaps += "$name with a parameter that is not read"
        val values = listOfNotNull(parameters['S'], parameters['R'])
        if (values.isEmpty()) {
            temperatureGaps += "$name without a temperature"
        } else {
            values.forEach(record)
        }
        if (('S' in parameters && parameters['S'] == null) || ('R' in parameters && parameters['R'] == null)) {
            temperatureGaps += "$name with an empty temperature"
        }
    }

    private fun higher(
        old: Double?,
        value: Double,
    ): Double = if (old == null) value else maxOf(old, value)
}
