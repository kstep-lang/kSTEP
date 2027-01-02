package dev.kstep.cli

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean

// Running a program the user names (ADR-0222, ADR-0228): a fixed command line, no shell, no PATH search, and bounds on
// time, output and the size of the work folder.

private val BATCH_EXTENSIONS = listOf(".bat", ".cmd")

/**
 * An existing, executable regular file (links are resolved). Never searched in PATH, never a batch file. [what] names
 * the program in a refusal, [refuse] throws the caller's exception.
 */
internal fun externalProgram(
    path: String,
    what: String,
    refuse: (String) -> Nothing,
): Path {
    fun refused(problem: String): Nothing = refuse("'${shown(path)}' $problem")

    fun isBatch(name: String): Boolean {
        // Windows ignores trailing dots and blanks of a file name.
        val trimmed = name.trimEnd('.', ' ').lowercase()
        return BATCH_EXTENSIONS.any { trimmed.endsWith(it) }
    }
    val real =
        try {
            Path.of(path).toAbsolutePath().toRealPath()
        } catch (_: IOException) {
            refused("is not a program file (give the path of $what; PATH is not searched)")
        } catch (_: InvalidPathException) {
            refused("is not a valid path")
        }
    // ProcessBuilder runs a batch file through cmd.exe, a shell.
    if (isBatch(path) || isBatch(real.fileName.toString())) refused("is a batch file, which would run in a shell")
    if (!Files.isRegularFile(real)) refused("is not a program file")
    if (!Files.isExecutable(real)) refused("is not executable")
    return real
}

internal class ProgramResult(
    val log: String,
    val exitCode: Int,
)

/**
 * Runs a program in a work folder with [arguments], bounded in time, output and file size. [command] is a test seam for
 * a stand-in program, [removedEnvironment] names variables the child must not inherit (secret-like ones are always
 * removed, ADR-0246), [fail] throws the caller's exception.
 */
@Suppress("LongParameterList")
internal class BoundedProgramRunner(
    private val what: String,
    private val arguments: List<String>,
    private val timeoutMillis: Long,
    private val maxLogBytes: Int,
    private val maxFileBytes: Long,
    private val command: (Path) -> List<String>,
    private val removedEnvironment: Set<String> = emptySet(),
    private val fail: (String) -> Nothing,
) {
    fun run(
        program: Path,
        work: Path,
        onStarted: (Process) -> Unit,
    ): ProgramResult {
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
                        }, "kstep-program-size-watch").apply {
                            isDaemon = true
                            start()
                        }
                },
                start = {
                    val builder = ProcessBuilder(it).directory(work.toFile())
                    WorkerProcessEnvironment.scrub(builder.environment())
                    for (name in removedEnvironment) builder.environment().remove(name)
                    builder.start()
                },
            )
        val outcome =
            try {
                supervisor.run(command(program) + arguments)
            } finally {
                watch?.interrupt()
            }
        if (tooLarge.get() || sizeOf(work) > maxFileBytes) fail("$what wrote more than $maxFileBytes bytes")
        return when (outcome) {
            is WorkerOutcome.Exited -> {
                val log = String(outcome.stdout, Charsets.UTF_8) + String(outcome.stderr, Charsets.UTF_8)
                if (outcome.exitCode != 0) {
                    fail("$what failed (exit code ${outcome.exitCode})" + detail(outcome.stderr, outcome.stdout))
                }
                ProgramResult(log, outcome.exitCode)
            }
            is WorkerOutcome.TimedOut -> fail("$what did not finish within ${timeoutMillis / 1000} seconds")
            is WorkerOutcome.OutputOverflow -> fail("$what printed more than ${outcome.limitBytes} bytes")
            is WorkerOutcome.IncompleteOutput -> fail("$what left a process running that still writes output")
            is WorkerOutcome.StartFailed -> fail("$what could not be started")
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
