package dev.kstep.shape.importer

import dev.kstep.geometry.StepContainer
import dev.kstep.geometry.StepContainerException
import dev.kstep.geometry.StepImportLimits
import dev.kstep.geometry.sanitizeImportText
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Error classes of `kstep import` (ADR-0030). [code] is the stable `KSTEP-I-*` identifier (the
 * geometry-unavailable case reuses the existing `KSTEP-S-007`), [jsonKind] the `errorKind` of the
 * JSON error document.
 */
enum class StepImportErrorKind(
    val code: String,
    val jsonKind: String,
) {
    INVALID_PATH("KSTEP-I-001", "invalid_path"),
    FILE_NOT_FOUND("KSTEP-I-002", "file_not_found"),
    SYMLINK_REJECTED("KSTEP-I-003", "symlink_rejected"),
    NOT_A_REGULAR_FILE("KSTEP-I-004", "not_a_regular_file"),
    EMPTY_FILE("KSTEP-I-005", "empty_file"),
    FILE_TOO_LARGE("KSTEP-I-006", "file_too_large"),
    NOT_STEP("KSTEP-I-007", "not_step"),
    EXTERNAL_REFERENCE_REJECTED("KSTEP-I-008", "external_reference"),
    READ_FAILED("KSTEP-I-009", "read_failed"),
    LIMIT_EXCEEDED("KSTEP-I-010", "limit_exceeded"),
    NO_CONTENT("KSTEP-I-011", "no_content"),
    GEOMETRY_UNAVAILABLE("KSTEP-S-007", "geometry_unavailable"),
    IO_ERROR("KSTEP-I-012", "io_error"),
    UNIT_UNRESOLVED("KSTEP-I-013", "unit_unresolved"),

    /** A `.stpZ` file that is not a ZIP or gzip of exactly one STEP file, or is damaged (ADR-0241). */
    ARCHIVE_REJECTED("KSTEP-I-014", "archive_rejected"),
}

/** Thrown by [StepInputValidation]; carries the [kind] that maps to the CLI error document. */
class StepInputException(
    val kind: StepImportErrorKind,
    message: String,
) : Exception(message)

/**
 * What the OCCT-free pre-scan learned from the file text.
 *
 * @property ignoredCategories counts of entity instances per category (`colours`, `layers`, `pmi`); only
 *   non-zero entries are present. These count OCCURRENCES IN THE FILE text, not what was imported: since
 *   ADR-0038 colours and layers are imported, PMI of the kSTEP layout is read since ADR-0164 wave 6f, the counter stays an occurrence count of the text.
 */
data class StepPrescan(
    val schemas: List<String>,
    val headerFileName: String?,
    val originatingSystem: String?,
    val ignoredCategories: Map<String, Int>,
)

/**
 * OCCT-free input hardening for `kstep import` (ADR-0030): path and file checks before any byte is
 * read, and a keyword pre-scan that rejects extern-file references before OCCT ever sees the text.
 * The CONTENT (bytes) is what travels on to OCCT -- OCCT never opens the file itself, so there is no
 * check-to-use gap.
 */
object StepInputValidation {
    private const val HEADER_WINDOW = 64 * 1024
    private const val MAX_TEXT_CHARS = 256
    private const val DEADLINE_CHECK_INTERVAL = 64 * 1024

    private val TOLERANCE_KEYWORDS =
        setOf(
            "FLATNESS_TOLERANCE",
            "CYLINDRICITY_TOLERANCE",
            "STRAIGHTNESS_TOLERANCE",
            "PARALLELISM_TOLERANCE",
            "PERPENDICULARITY_TOLERANCE",
            "POSITION_TOLERANCE",
        )

    /**
     * Keywords whose presence means the file references other files. `DOCUMENT_FILE` and
     * `APPLIED_DOCUMENT_REFERENCE` are the entities OCCT's `STEPConstruct_ExternRefs` loads extern
     * references from (`StepBasic_DocumentFile`, `StepAP214_AppliedDocumentReference`, see its public
     * header); `PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS` is the product-side document link.
     * This textual scan is only a fast first filter: the authoritative check is the typed one on the
     * parsed model in the native reader (it cannot be evaded by entity spelling).
     */
    private val EXTERNAL_REFERENCE_KEYWORDS =
        setOf(
            "DOCUMENT_FILE",
            "APPLIED_DOCUMENT_REFERENCE",
            "PRODUCT_DEFINITION_WITH_ASSOCIATED_DOCUMENTS",
            // AP203/AP214 short names OCCT also recognises (RWStepAP214_ReadWriteModule), and the
            // base DOCUMENT entity whose name STEPConstruct_ExternRefs treats as a file name.
            "PDWAD",
            "APDCRF",
            "DCMFL",
            "DCMNT",
            "DOCUMENT",
        )

    /**
     * Reads [rawPath] after checking, in order: path syntax, existence (no symlink following), not a
     * symbolic link (last path component only -- parent directories may be links, e.g. macOS `/tmp`),
     * a regular file (no directory, FIFO or device), non-empty, within [maxBytes]. The file is opened
     * with `NOFOLLOW_LINKS` (`O_NOFOLLOW`, closing the symlink check-to-open gap) and read bounded to
     * `maxBytes + 1` so a file that grew after the size check is still caught.
     *
     * A path ending in `.stpZ` (any case) is decompressed in memory (ADR-0241): [maxBytes] then bounds both the
     * compressed file and its content, and the content is returned. The file is read once; nothing is written.
     *
     * Messages name only the path as given by the caller, never a resolved real path.
     */
    fun readValidated(
        rawPath: String,
        maxBytes: Long = StepImportLimits.MAX_FILE_BYTES,
    ): ByteArray {
        val path: Path =
            try {
                Path.of(rawPath)
            } catch (e: InvalidPathException) {
                throw StepInputException(StepImportErrorKind.INVALID_PATH, "invalid path: ${sanitize(rawPath)}")
            }
        val noFollow = LinkOption.NOFOLLOW_LINKS
        try {
            if (!Files.exists(path, noFollow)) {
                throw StepInputException(StepImportErrorKind.FILE_NOT_FOUND, "file not found: ${sanitize(rawPath)}")
            }
            if (Files.isSymbolicLink(path)) {
                throw StepInputException(
                    StepImportErrorKind.SYMLINK_REJECTED,
                    "refusing to follow a symbolic link: ${sanitize(rawPath)}",
                )
            }
            if (!Files.isRegularFile(path, noFollow)) {
                throw StepInputException(
                    StepImportErrorKind.NOT_A_REGULAR_FILE,
                    "not a regular file: ${sanitize(rawPath)}",
                )
            }
            val size = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow).size()
            if (size ==
                0L
            ) {
                throw StepInputException(StepImportErrorKind.EMPTY_FILE, "file is empty: ${sanitize(rawPath)}")
            }
            if (size > maxBytes) {
                throw StepInputException(
                    StepImportErrorKind.FILE_TOO_LARGE,
                    "file is larger than $maxBytes bytes: ${sanitize(rawPath)}",
                )
            }
            val bytes =
                Files.newInputStream(path, noFollow).use { input ->
                    input.readNBytes(
                        maxBytes.toInt().coerceAtLeast(0) + 1,
                    )
                }
            if (bytes.size > maxBytes) {
                throw StepInputException(
                    StepImportErrorKind.FILE_TOO_LARGE,
                    "file is larger than $maxBytes bytes: ${sanitize(rawPath)}",
                )
            }
            if (bytes.isEmpty()) {
                throw StepInputException(
                    StepImportErrorKind.EMPTY_FILE,
                    "file is empty: ${sanitize(rawPath)}",
                )
            }
            return if (StepContainer.isCompressedName(rawPath)) decompress(bytes, rawPath, maxBytes) else bytes
        } catch (e: IOException) {
            throw StepInputException(StepImportErrorKind.IO_ERROR, "cannot read file: ${sanitize(rawPath)}")
        } catch (e: UnsupportedOperationException) {
            throw StepInputException(StepImportErrorKind.IO_ERROR, "cannot read file: ${sanitize(rawPath)}")
        }
    }

    private fun decompress(
        container: ByteArray,
        rawPath: String,
        maxBytes: Long,
    ): ByteArray =
        try {
            StepContainer.decompress(container, maxBytes)
        } catch (e: StepContainerException) {
            val kind =
                when (e.reason) {
                    StepContainerException.Reason.REJECTED -> StepImportErrorKind.ARCHIVE_REJECTED
                    StepContainerException.Reason.TOO_LARGE -> StepImportErrorKind.FILE_TOO_LARGE
                    StepContainerException.Reason.RATIO -> StepImportErrorKind.LIMIT_EXCEEDED
                }
            // the message of the container never holds anything read from the file (no entry name)
            throw StepInputException(kind, "${e.message}: ${sanitize(rawPath)}")
        }

    /**
     * Light-weight scan of [content]: must start with `ISO-10303-21;` (an optional UTF-8 BOM and leading
     * white space are accepted), then every keyword outside string literals and comments is counted.
     *
     * @throws StepInputException [StepImportErrorKind.NOT_STEP] or
     *   [StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED].
     */
    fun prescan(content: ByteArray): StepPrescan = prescan(content, Int.MAX_VALUE, null)

    /**
     * As [prescan], additionally enforcing [maxEntities] (instance definitions `#n=` outside strings and comments;
     * ignored when `Int.MAX_VALUE`) and a cooperative [deadline] (ADR-0120).
     *
     * @throws StepInputException [StepImportErrorKind.LIMIT_EXCEEDED] when more than [maxEntities] are defined.
     * @throws StepImporter.LimitExceeded when the deadline passed.
     */
    internal fun prescan(
        content: ByteArray,
        maxEntities: Int,
        deadline: ImportDeadline?,
    ): StepPrescan {
        var start = 0
        if (content.size >= 3 &&
            content[0] == 0xEF.toByte() &&
            content[1] == 0xBB.toByte() &&
            content[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < content.size && isWhitespace(content[start])) start++
        val magic = "ISO-10303-21;"
        val looksStep =
            content.size - start >= magic.length &&
                String(content, start, magic.length, StandardCharsets.ISO_8859_1).equals(magic, ignoreCase = true)
        if (!looksStep) throw StepInputException(StepImportErrorKind.NOT_STEP, notStepMessage(content, start))

        var colours = 0
        var layers = 0
        var pmi = 0
        var i = start
        val n = content.size
        val sb = StringBuilder()
        val countEntities = maxEntities != Int.MAX_VALUE
        var entities = 0
        var nextDeadlineCheck = start + DEADLINE_CHECK_INTERVAL
        while (i < n) {
            if (deadline != null && i >= nextDeadlineCheck) {
                deadline.check()
                nextDeadlineCheck = i + DEADLINE_CHECK_INTERVAL
            }
            val c = content[i].toInt() and 0xFF
            when {
                countEntities && c == '#'.code -> {
                    // `#<digits> =` defines an instance; references (`#12` without `=`) do not count.
                    var j = i + 1
                    val digitsStart = j
                    while (j < n && content[j] >= '0'.code.toByte() && content[j] <= '9'.code.toByte()) j++
                    val hasDigits = j > digitsStart
                    while (j < n && isWhitespace(content[j])) j++
                    if (hasDigits && j < n && content[j] == '='.code.toByte()) {
                        entities++
                        if (entities > maxEntities) {
                            throw StepInputException(
                                StepImportErrorKind.LIMIT_EXCEEDED,
                                "more than $maxEntities entity instances",
                            )
                        }
                    }
                    i = maxOf(i + 1, j)
                }
                c == '\''.code -> {
                    i++
                    while (i < n && content[i] != '\''.code.toByte()) i++
                    i++
                }
                c == '/'.code && i + 1 < n && content[i + 1] == '*'.code.toByte() -> {
                    i += 2
                    while (i + 1 < n && !(content[i] == '*'.code.toByte() && content[i + 1] == '/'.code.toByte())) i++
                    i += 2
                }
                isKeywordStart(c) -> {
                    sb.setLength(0)
                    while (i < n && isKeywordPart(content[i].toInt() and 0xFF)) {
                        if (sb.length < 128) sb.append(Char((content[i].toInt() and 0xFF)).uppercaseChar())
                        i++
                    }
                    val keyword = sb.toString()
                    if (keyword in EXTERNAL_REFERENCE_KEYWORDS) {
                        throw StepInputException(
                            StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED,
                            "the file references external documents ($keyword); external references are not followed",
                        )
                    }
                    when {
                        keyword == "STYLED_ITEM" || keyword == "OVER_RIDING_STYLED_ITEM" -> colours++
                        keyword == "PRESENTATION_LAYER_ASSIGNMENT" -> layers++
                        keyword.startsWith("GEOMETRIC_TOLERANCE") ||
                            // DIMENSIONAL_EXPONENTS belongs to unit definitions (ADR-0038), not to PMI
                            (keyword.startsWith("DIMENSIONAL_") && keyword != "DIMENSIONAL_EXPONENTS") ||
                            keyword in TOLERANCE_KEYWORDS ||
                            keyword.startsWith("DATUM") -> pmi++
                    }
                }
                else -> i++
            }
        }
        val header = parseHeader(content, start)
        val ignored = linkedMapOf<String, Int>()
        if (colours > 0) ignored["colours"] = colours
        if (layers > 0) ignored["layers"] = layers
        if (pmi > 0) ignored["pmi"] = pmi
        return StepPrescan(header.schemas, header.fileName, header.originatingSystem, ignored)
    }

    private class HeaderInfo(
        val schemas: List<String>,
        val fileName: String?,
        val originatingSystem: String?,
    )

    private fun parseHeader(
        content: ByteArray,
        start: Int,
    ): HeaderInfo {
        val window = String(content, start, minOf(content.size - start, HEADER_WINDOW), StandardCharsets.ISO_8859_1)
        val schemaArgs = headerArguments(window, "FILE_SCHEMA")
        val schemas =
            schemaArgs
                ?.firstOrNull()
                ?.let { stringLiterals(it) }
                .orEmpty()
                .map { sanitize(it) }
        val nameArgs = headerArguments(window, "FILE_NAME")
        val fileName = nameArgs?.getOrNull(0)?.let { stringLiterals(it).firstOrNull() }?.let { sanitize(it) }
        val originating = nameArgs?.getOrNull(5)?.let { stringLiterals(it).firstOrNull() }?.let { sanitize(it) }
        return HeaderInfo(schemas, fileName?.takeIf { it.isNotEmpty() }, originating?.takeIf { it.isNotEmpty() })
    }

    /** The top-level arguments of `KEYWORD( ... );` inside the HEADER window, or null if absent. */
    private fun headerArguments(
        text: String,
        keyword: String,
    ): List<String>? {
        var searchFrom = 0
        while (true) {
            val at = text.indexOf(keyword, searchFrom, ignoreCase = true)
            if (at < 0) return null
            searchFrom = at + keyword.length
            var p = at + keyword.length
            while (p < text.length && text[p].isWhitespace()) p++
            if (p >= text.length || text[p] != '(') continue
            val args = mutableListOf<String>()
            val current = StringBuilder()
            var depth = 0
            var inString = false
            p++
            depth = 1
            while (p < text.length) {
                val ch = text[p]
                if (inString) {
                    current.append(ch)
                    if (ch == '\'') inString = false
                } else {
                    when (ch) {
                        '\'' -> {
                            inString = true
                            current.append(ch)
                        }
                        '(' -> {
                            depth++
                            current.append(ch)
                        }
                        ')' -> {
                            depth--
                            if (depth == 0) {
                                args.add(current.toString())
                                return args
                            }
                            current.append(ch)
                        }
                        ',' ->
                            if (depth == 1) {
                                args.add(current.toString())
                                current.setLength(0)
                            } else {
                                current.append(ch)
                            }
                        else -> current.append(ch)
                    }
                }
                p++
            }
            return null
        }
    }

    // Raw text of the literals, except that `''` and `\X\27` (ADR-0233) are an apostrophe.
    private fun stringLiterals(argument: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < argument.length) {
            if (argument[i] == '\'') {
                val sb = StringBuilder()
                i++
                while (i < argument.length) {
                    if (argument[i] == '\'') {
                        if (i + 1 < argument.length && argument[i + 1] == '\'') {
                            sb.append('\'')
                            i += 2
                            continue
                        }
                        break
                    }
                    if (argument.startsWith("\\\\", i)) {
                        sb.append("\\\\")
                        i += 2
                    } else if (argument.startsWith("\\X\\27", i)) {
                        sb.append('\'')
                        i += 5
                    } else {
                        sb.append(argument[i])
                        i++
                    }
                }
                out.add(sb.toString())
            }
            i++
        }
        return out
    }

    /** Removes control characters and truncates -- everything that reaches text or JSON output passes here. */
    internal fun sanitize(raw: String): String {
        val cleaned = sanitizeImportText(raw)
        return if (cleaned.length > MAX_TEXT_CHARS) cleaned.substring(0, MAX_TEXT_CHARS) else cleaned
    }

    private fun notStepMessage(
        content: ByteArray,
        start: Int,
    ): String {
        val gzip =
            content.size - start >= 2 && content[start] == 0x1f.toByte() && content[start + 1] == 0x8b.toByte()
        val zip =
            content.size - start >= 2 &&
                content[start] == 'P'.code.toByte() &&
                content[start + 1] == 'K'.code.toByte()
        val hint =
            when {
                content.size - start >= 5 && String(content, start, 5, StandardCharsets.ISO_8859_1) == "<?xml" ->
                    " (STEP-XML is not supported)"
                zip || gzip -> " (a compressed STEP file must be named .stpZ)"
                else -> ""
            }
        return "not an ISO 10303-21 STEP file$hint"
    }

    private fun isWhitespace(b: Byte): Boolean =
        b == ' '.code.toByte() || b == '\t'.code.toByte() || b == '\r'.code.toByte() || b == '\n'.code.toByte()

    private fun isKeywordStart(c: Int): Boolean =
        (c >= 'A'.code && c <= 'Z'.code) || (c >= 'a'.code && c <= 'z'.code) || c == '_'.code

    private fun isKeywordPart(c: Int): Boolean = isKeywordStart(c) || (c >= '0'.code && c <= '9'.code)
}
