package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

// `kstep print-job approve|check` (ADR-0222). The approval is a record that a person at a terminal typed a name and a
// random code; it binds the hashes of all files. It is no cryptographic proof and nothing enforces it.

private const val APPROVE = "print-job approve"
private const val CHECK = "print-job check"
private const val APPROVAL_SCHEMA = "print-approval/0"
private const val APPROVAL_STATEMENT =
    "A person at a terminal approved exactly these files. This is no proof of who acted and no statement that the " +
        "job is safe to print."

private const val MAX_REPORT_BYTES = 1 shl 20
private const val MAX_APPROVAL_BYTES = 64 * 1024
private const val MAX_NAME_CHARS = 100
private const val MAX_SCRIPT = 4L * 1024 * 1024
private const val MAX_PROFILE = 1L shl 20
private const val MAX_LOG = 4L shl 20
private const val MAX_STL = 512L shl 20
private const val CODE_CHARS = 6

// No 0/O, 1/I/L.
private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

private const val DONE = 0
private const val ERROR = 1
private const val INVALID = 3
private const val OPEN = 4

/** The person in front of the terminal; a test replaces it. */
internal interface HumanTerminal {
    val interactive: Boolean

    fun show(text: String)

    fun ask(prompt: String): String?
}

/** The real console only: no standard input, no environment variable and no flag can take its place. */
internal object ConsoleTerminal : HumanTerminal {
    override val interactive: Boolean
        get() {
            val console = System.console() ?: return false
            // From Java 22 on there is a console object without a terminal too; isTerminal() tells them apart.
            if (Runtime.version().feature() >= CONSOLE_ALWAYS_PRESENT) {
                return try {
                    java.io.Console::class.java.getMethod("isTerminal").invoke(console) == true
                } catch (_: ReflectiveOperationException) {
                    false
                }
            }
            // Before 22 another console provider could give an object without a terminal.
            val provider = System.getProperty("jdk.console")
            return provider == null || provider == "java.base" || provider == "internal"
        }

    override fun show(text: String) {
        val console = System.console() ?: return
        console.writer().print("$text\n")
        console.writer().flush()
    }

    override fun ask(prompt: String): String? = System.console()?.readLine("%s", prompt)

    private const val CONSOLE_ALWAYS_PRESENT = 22
}

private fun randomChallenge(): String {
    val random = SecureRandom()
    return (1..CODE_CHARS).map { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }.joinToString("")
}

/** The folder cannot be read at all. */
private class UnreadableFolder : RuntimeException()

/** A job folder whose files agree with its report, and the hashes of all of them (the report included). */
private class VerifiedJob(
    val report: PrintJobReport,
    val hashes: Map<String, String>,
)

private fun invalid(problem: String): Nothing = throw PrintJobException(PrintJobCodes.APPROVAL_INVALID, problem)

private fun realFolder(folder: Path): Path =
    try {
        folder.toRealPath().takeIf { Files.isDirectory(it) } ?: throw UnreadableFolder()
    } catch (_: IOException) {
        throw UnreadableFolder()
    }

/** Recomputes everything that can be recomputed. [folder] is a real path. */
private fun verifyJob(folder: Path): VerifiedJob {
    val entries = Files.list(folder).use { it.toList() }
    val names = HashSet<String>()
    for (entry in entries) {
        val name = entry.fileName.toString()
        if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) invalid("an entry of the folder is not a file")
        // The Finder leaves this file behind when a folder is only looked at; nothing reads it.
        if (name != ".DS_Store") names += name
    }
    val missing = JobFiles.PREPARED - names
    if (missing.isNotEmpty()) invalid("missing: ${missing.sorted().joinToString(", ")}")
    if ((names - JobFiles.PREPARED - JobFiles.APPROVAL).isNotEmpty()) invalid("the folder has files that do not belong")

    val reportBytes = bounded(folder, JobFiles.REPORT, MAX_REPORT_BYTES)
    val report = parsePrintJobReport(reportBytes) ?: invalid("the report is not a print-job report as written")

    fun hash(
        name: String,
        max: Long,
    ): String = sha256Of(folder.resolve(name), max, PrintJobCodes.APPROVAL_INVALID)

    val stlBytes = bounded(folder, JobFiles.MODEL, MAX_STL.toInt())
    val gcode = scanGcode(folder.resolve(JobFiles.GCODE))
    if (gcode.bytes > MAX_GCODE_BYTES) invalid("the G-code is too large")
    val files =
        linkedMapOf(
            JobFiles.SCRIPT to hash(JobFiles.SCRIPT, MAX_SCRIPT),
            JobFiles.MODEL to sha256Of(stlBytes),
            JobFiles.PROFILE to hash(JobFiles.PROFILE, MAX_PROFILE),
            JobFiles.GCODE to gcode.sha256,
            JobFiles.LOG to hash(JobFiles.LOG, MAX_LOG),
        )
    val changed = files.filter { (name, value) -> report.files[name] != value }.keys
    if (changed.isNotEmpty() || report.files.keys != files.keys) {
        invalid("changed since the report was written: ${changed.joinToString(", ").ifEmpty { "the file list" }}")
    }
    if (report.slicer.arguments != SLICER_ARGUMENTS) invalid("the report names another slicer call")
    if (report.generator != gcode.generator) invalid("the report does not match the G-code")
    val stl =
        try {
            stlBounds(stlBytes)
        } catch (e: IllegalArgumentException) {
            invalid(e.message ?: "the STL file cannot be read")
        }
    // The mesh check cannot be repeated from the STL file; its wording is fixed, its status is the report's.
    val mesh = meshCheck(report.checks.firstOrNull()?.status == CheckStatus.PASSED)
    val expected = listOf(mesh) + fileChecks(stl, gcode, report.limits)
    if (report.checks != expected || report.verdict != verdictOf(expected)) {
        invalid("the checks in the report do not match the files")
    }
    return VerifiedJob(report, files + (JobFiles.REPORT to sha256Of(reportBytes)))
}

private fun bounded(
    folder: Path,
    name: String,
    max: Int,
): ByteArray =
    when (val read = readBoundedRegularFile(folder.resolve(name), max)) {
        is BoundedRead.Ok -> read.bytes
        BoundedRead.TooLarge -> invalid("$name is too large")
        BoundedRead.Missing -> invalid("$name is missing, empty or not a file")
    }

private fun refuse(
    command: String,
    exit: Int,
    code: String,
    problem: String,
): Int {
    errLine(printableReport("kstep $command: $code: ${withoutPaths(problem)}"))
    return exit
}

private fun isName(name: String): Boolean =
    name.length in 1..MAX_NAME_CHARS &&
        name.isNotBlank() &&
        name.all {
            !Character.isISOControl(it) &&
                Character.getType(it) != Character.FORMAT.toInt() &&
                !Character.isSurrogate(it)
        }

internal fun approvePrintJob(
    folder: Path,
    terminal: HumanTerminal = ConsoleTerminal,
    clock: Clock = Clock.systemUTC(),
    challenge: () -> String = ::randomChallenge,
): Int {
    fun notApprovable(
        exit: Int,
        problem: String,
    ) = refuse(APPROVE, exit, PrintJobCodes.NOT_APPROVABLE, problem)

    if (!terminal.interactive) {
        return notApprovable(ERROR, "approval needs a person at a terminal; input and output must not be redirected")
    }
    return try {
        val real = realFolder(folder)
        if (Files.exists(real.resolve(JobFiles.APPROVAL), LinkOption.NOFOLLOW_LINKS)) {
            return notApprovable(ERROR, "this folder already has an approval file")
        }
        val job = verifyJob(real)
        when (job.report.verdict) {
            PrintVerdict.FAILED -> return notApprovable(INVALID, "a check failed; this job cannot be approved")
            PrintVerdict.INCOMPLETE ->
                return notApprovable(OPEN, "not everything was checked; this job cannot be approved")
            PrintVerdict.PASSED -> Unit
        }
        show(terminal, job)
        val name = terminal.ask("Your name: ")?.trim()
        if (name == null || !isName(name)) return notApprovable(ERROR, "no usable name; nothing was written")
        val code = challenge()
        val answer = terminal.ask("Type $code to approve: ")
        if (answer?.trim() != code) return notApprovable(ERROR, "not approved; nothing was written")
        // Everything again: the files may have changed while the person was reading.
        if (verifyJob(real).hashes != job.hashes) {
            return notApprovable(INVALID, "files changed while you were reading; nothing was written")
        }
        val approval = Approval(job.hashes, name, Instant.now(clock).truncatedTo(ChronoUnit.SECONDS))
        AtomicFileWriter.writeString(
            real.resolve(JobFiles.APPROVAL),
            approvalJson(approval),
            replaceExisting = false,
            createParentDirectories = false,
        )
        outLine("Approved. The approval is in ${JobFiles.APPROVAL}.")
        DONE
    } catch (_: UnreadableFolder) {
        notApprovable(ERROR, "the job folder cannot be read")
    } catch (e: PrintJobException) {
        refuse(APPROVE, INVALID, e.code, e.message.orEmpty())
    } catch (_: FileAlreadyExistsException) {
        notApprovable(ERROR, "this folder already has an approval file")
    } catch (e: IOException) {
        notApprovable(ERROR, "a file cannot be read or written (${e::class.simpleName})")
    }
}

private fun show(
    terminal: HumanTerminal,
    job: VerifiedJob,
) {
    val report = job.report
    val limits = report.limits
    val lines = ArrayList<String>()
    lines += "Print job: verdict ${report.verdict.id}"
    report.checks.forEach { lines += checkLine(it) }
    lines +=
        "Limits: x ${limits.x.min}..${limits.x.max}, y ${limits.y.min}..${limits.y.max}, " +
        "z ${limits.z.min}..${limits.z.max} mm; nozzle ${limits.maxNozzle} C, bed ${limits.maxBed} C"
    lines += "Not checked at all: ${PRINT_JOB_NOT_COVERED.joinToString(", ")}"
    lines += "SHA-256 of ${JobFiles.GCODE}: ${job.hashes[JobFiles.GCODE]}"
    lines += PRINT_JOB_NOTICE
    terminal.show(lines.joinToString("\n") { printableReport(it, keepBreaks = false) })
}

private data class Approval(
    val files: Map<String, String>,
    val approvedBy: String,
    val approvedAt: Instant,
)

private fun approvalJson(approval: Approval): String {
    val document =
        buildJsonObject {
            put("schema", APPROVAL_SCHEMA)
            putJsonObject("files") { approval.files.forEach { (name, hash) -> put(name, hash) } }
            put("approvedBy", approval.approvedBy)
            put("approvedAt", approval.approvedAt.toString())
            put("statement", APPROVAL_STATEMENT)
        }
    return PRETTY_JSON.encodeToString(JsonObject.serializer(), document) + "\n"
}

private fun parseApproval(bytes: ByteArray): Approval? {
    val root = parseJsonObject(bytes) ?: return null
    val files = root["files"] as? JsonObject ?: return null
    val hashes = files.keys.associateWith { files.jsonString(it) ?: return null }
    val at =
        try {
            Instant.parse(root.jsonString("approvedAt") ?: return null)
        } catch (_: DateTimeParseException) {
            return null
        }
    val name = root.jsonString("approvedBy")?.takeIf(::isName) ?: return null
    val approval = Approval(hashes, name, at)
    return approval.takeIf { approvalJson(it).toByteArray(Charsets.UTF_8).contentEquals(bytes) }
}

/** 0 approval matches all files, 1 folder not readable, 3 invalid, 4 no approval. */
internal fun checkPrintJobApproval(folder: Path): Int =
    try {
        val real = realFolder(folder)
        val file = real.resolve(JobFiles.APPROVAL)
        // Listing first: an unreadable folder must not look like a folder without an approval.
        Files.list(real).use { it.count() }
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            refuse(CHECK, OPEN, PrintJobCodes.APPROVAL_INVALID, "there is no approval for this job")
        } else {
            val job = verifyJob(real)
            val approval =
                parseApproval(bounded(real, JobFiles.APPROVAL, MAX_APPROVAL_BYTES))
                    ?: invalid("the approval file is not an approval as written")
            val changed = job.hashes.filter { (name, hash) -> approval.files[name] != hash }.keys
            if (changed.isNotEmpty() || approval.files.keys != job.hashes.keys) {
                invalid("changed since the approval: ${changed.joinToString(", ").ifEmpty { "the file list" }}")
            }
            if (job.report.verdict != PrintVerdict.PASSED) invalid("the verdict is ${job.report.verdict.id}")
            outLine(
                printableReport(
                    "Approved by ${approval.approvedBy} at ${approval.approvedAt}; all files are unchanged.",
                    keepBreaks = false,
                ),
            )
            outLine(PRINT_JOB_NOTICE)
            DONE
        }
    } catch (_: UnreadableFolder) {
        refuse(CHECK, ERROR, PrintJobCodes.APPROVAL_INVALID, "the job folder cannot be read")
    } catch (e: PrintJobException) {
        refuse(CHECK, INVALID, e.code, e.message.orEmpty())
    } catch (e: IOException) {
        refuse(CHECK, ERROR, PrintJobCodes.APPROVAL_INVALID, "a file cannot be read (${e::class.simpleName})")
    }
