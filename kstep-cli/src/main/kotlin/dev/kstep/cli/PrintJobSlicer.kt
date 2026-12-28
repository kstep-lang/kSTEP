package dev.kstep.cli

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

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

private val BATCH_EXTENSIONS = listOf(".bat", ".cmd")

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
internal fun slicerProgram(path: String): Path {
    fun refuse(problem: String): Nothing =
        throw PrintJobException(PrintJobCodes.SLICER_PROGRAM, "'${shown(path)}' $problem")

    fun isBatch(name: String): Boolean {
        // Windows ignores trailing dots and blanks of a file name.
        val trimmed = name.trimEnd('.', ' ').lowercase()
        return BATCH_EXTENSIONS.any { trimmed.endsWith(it) }
    }
    val real =
        try {
            Path.of(path).toAbsolutePath().toRealPath()
        } catch (_: IOException) {
            refuse("is not a program file (give the path of the slicer; PATH is not searched)")
        } catch (_: InvalidPathException) {
            refuse("is not a valid path")
        }
    // ProcessBuilder runs a batch file through cmd.exe, a shell.
    if (isBatch(path) || isBatch(real.fileName.toString())) refuse("is a batch file, which would run in a shell")
    if (!Files.isRegularFile(real)) refuse("is not a program file")
    if (!Files.isExecutable(real)) refuse("is not executable")
    return real
}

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
        val tooLarge = AtomicBoolean(false)
        var watch: Thread? = null
        val supervisor =
            ImportWorkerSupervisor(
                timeoutMillis = timeoutMillis,
                maxStdoutBytes = maxLogBytes,
                maxStderrBytes = maxLogBytes,
                onStarted = { process ->
                    onStarted(process)
                    watch =
                        Thread({
                            while (process.isAlive) {
                                if (sizeOf(work) > maxFileBytes) {
                                    tooLarge.set(true)
                                    ImportWorkerSupervisor.kill(process)
                                }
                                try {
                                    Thread.sleep(WATCH_MILLIS)
                                } catch (_: InterruptedException) {
                                    return@Thread
                                }
                            }
                        }, "kstep-slicer-size-watch").apply {
                            isDaemon = true
                            start()
                        }
                },
                start = { ProcessBuilder(it).directory(work.toFile()).start() },
            )
        val outcome =
            try {
                supervisor.run(command(program) + SLICER_ARGUMENTS)
            } finally {
                watch?.interrupt()
            }
        if (tooLarge.get() || sizeOf(work) > maxFileBytes) fail("the slicer wrote more than $maxFileBytes bytes")
        return when (outcome) {
            is WorkerOutcome.Exited -> {
                val log = String(outcome.stdout, Charsets.UTF_8) + String(outcome.stderr, Charsets.UTF_8)
                if (outcome.exitCode != 0) {
                    fail("the slicer failed (exit code ${outcome.exitCode})" + detail(outcome.stderr, outcome.stdout))
                }
                SlicerResult(log, outcome.exitCode)
            }
            is WorkerOutcome.TimedOut -> fail("the slicer did not finish within ${timeoutMillis / 1000} seconds")
            is WorkerOutcome.OutputOverflow -> fail("the slicer printed more than ${outcome.limitBytes} bytes")
            is WorkerOutcome.IncompleteOutput -> fail("the slicer left a process running that still writes output")
            is WorkerOutcome.StartFailed -> fail("the slicer could not be started")
        }
    }

    private fun detail(
        stderr: ByteArray,
        stdout: ByteArray,
    ): String {
        val line =
            diagnosticLine(String(stderr, Charsets.UTF_8)) ?: diagnosticLine(String(stdout, Charsets.UTF_8))
        return line?.let { ": $it" }.orEmpty()
    }

    private fun fail(message: String): Nothing = throw PrintJobException(PrintJobCodes.SLICER_RUN, message)

    /** The bytes of all files below [dir]; links are not followed, a file that vanishes counts as nothing. */
    private fun sizeOf(dir: Path): Long {
        var total = 0L
        try {
            Files.walkFileTree(
                dir,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        total += attrs.size()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(
                        file: Path,
                        exc: IOException,
                    ): FileVisitResult = FileVisitResult.CONTINUE
                },
            )
        } catch (_: IOException) {
            // the folder is being changed; the next look sees it
        }
        return total
    }

    private companion object {
        const val WATCH_MILLIS = 250L
    }
}
