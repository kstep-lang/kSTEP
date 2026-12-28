package dev.kstep.cli

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

// Running the slicer for `kstep print-job` (ADR-0222): a fixed command line, fixed file names in a private folder, no
// shell and no PATH search. The user's paths never reach the slicer's command line.

/** The names of the files of a job folder. */
internal object JobFiles {
    const val SCRIPT: String = "script.kstep.kts"
    const val MODEL: String = "model.stl"
    const val PROFILE: String = "profile.ini"
    const val GCODE: String = "job.gcode"
    const val LOG: String = "slicer.log"
    const val REPORT: String = "report.json"
    const val APPROVAL: String = "approval.json"

    /** The files `prepare` leaves behind. */
    val PREPARED: Set<String> = setOf(SCRIPT, MODEL, PROFILE, GCODE, LOG, REPORT)
}

internal val SLICER_ARGUMENTS: List<String> =
    listOf(
        "--export-gcode",
        "--config-compatibility=disable",
        "--load",
        JobFiles.PROFILE,
        "--output",
        JobFiles.GCODE,
        JobFiles.MODEL,
    )

private const val MAX_PROFILE_BYTES = 1 shl 20
private const val DIGEST_BUFFER = 64 * 1024
private const val MAX_SHOWN_KEY = 40

/** A new digest per call: MessageDigest is not thread-safe. */
internal fun sha256Of(bytes: ByteArray): String = hexOf(MessageDigest.getInstance("SHA-256").digest(bytes))

internal fun hexOf(digest: ByteArray): String =
    java.util.HexFormat
        .of()
        .formatHex(digest)

/** The hash of a file, read without following a link and only up to [max] bytes. */
internal fun sha256Of(
    file: Path,
    max: Long,
    code: String,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { stream ->
        val buffer = ByteArray(DIGEST_BUFFER)
        var total = 0L
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > max) throw PrintJobException(code, "a file is larger than $max bytes")
            digest.update(buffer, 0, count)
        }
    }
    return hexOf(digest.digest())
}

/** An existing, executable regular file (links are resolved). Never searched in PATH, never a batch file. */
internal fun slicerProgram(path: String): Path =
    externalProgram(path, "the slicer") { throw PrintJobException(PrintJobCodes.SLICER_PROGRAM, it) }

internal class SlicerProfile(
    val bytes: ByteArray,
    val sha256: String,
)

/** Options that make PrusaSlicer run programs or that hold secrets which would be copied into the job folder. */
private val FORBIDDEN_KEYS =
    listOf("post_process", "printhost_apikey", "printhost_password", "octoprint_apikey")

/** Options PrusaSlicer fills with a default without saying so. */
private val REQUIRED_KEYS =
    listOf(
        "bed_shape",
        "max_print_height",
        "nozzle_diameter",
        "filament_diameter",
        "layer_height",
        "gcode_flavor",
        "temperature",
        "first_layer_temperature",
        "bed_temperature",
        "first_layer_bed_temperature",
    )

/** A flat `key = value` configuration. A refusal names a key or a line, never a value. */
internal fun readSlicerProfile(path: String): SlicerProfile {
    fun refuse(problem: String): Nothing = throw PrintJobException(PrintJobCodes.PROFILE, "the profile $problem")

    if (!path.endsWith(".ini", ignoreCase = true)) refuse("must be a .ini file")
    val file =
        try {
            Path.of(path)
        } catch (_: InvalidPathException) {
            refuse("path is not valid")
        }
    val bytes =
        when (val read = readBoundedRegularFile(file, MAX_PROFILE_BYTES)) {
            is BoundedRead.Ok -> read.bytes
            BoundedRead.TooLarge -> refuse("is larger than $MAX_PROFILE_BYTES bytes")
            BoundedRead.Missing -> refuse("'${shown(path)}' is not a readable, non-empty regular file (no link)")
        }
    val text =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            refuse("is not valid UTF-8")
        }.removePrefix("\uFEFF")
    if (text.indexOf('\u0000') >= 0) refuse("contains a NUL character")
    val values = HashMap<String, String>()
    for ((index, raw) in text.split('\n').withIndex()) {
        val number = index + 1
        // A lone carriage return would split the line for some readers and not for others.
        if (raw.removeSuffix("\r").contains('\r')) refuse("has a lone carriage return in line $number")
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
        if (line.startsWith("[")) refuse("has a section in line $number; only a flat configuration is read")
        val equals = line.indexOf('=')
        if (equals <= 0) refuse("has no 'key = value' in line $number")
        val key = line.substring(0, equals).trim()
        if (values.put(key, line.substring(equals + 1).trim()) != null) {
            refuse("sets '${shown(key.take(MAX_SHOWN_KEY))}' twice")
        }
    }
    for (key in FORBIDDEN_KEYS) {
        if (!values[key].isNullOrEmpty()) refuse("sets '$key', which is not allowed here")
    }
    val missing = REQUIRED_KEYS.filter { values[it].isNullOrEmpty() }
    if (missing.isNotEmpty()) {
        refuse("does not set ${missing.joinToString(", ")}; PrusaSlicer would silently use defaults")
    }
    return SlicerProfile(bytes, sha256Of(bytes))
}

internal class SlicerResult(
    val log: String,
    val exitCode: Int,
)

/**
 * Runs the slicer in [run]'s work folder with [SLICER_ARGUMENTS], bounded in time, output and file size. [command] is
 * a test seam for a stand-in program.
 */
internal class SlicerRunner(
    private val timeoutMillis: Long = 30 * 60_000L,
    private val maxLogBytes: Int = 1 shl 20,
    private val maxFileBytes: Long = 1L shl 30,
    private val command: (Path) -> List<String> = { listOf(it.toString()) },
) {
    fun run(
        program: Path,
        work: Path,
        onStarted: (Process) -> Unit,
    ): SlicerResult {
        val runner =
            BoundedProgramRunner("the slicer", SLICER_ARGUMENTS, timeoutMillis, maxLogBytes, maxFileBytes, command) {
                throw PrintJobException(PrintJobCodes.SLICER_RUN, it)
            }
        val result = runner.run(program, work, onStarted)
        return SlicerResult(result.log, result.exitCode)
    }
}
