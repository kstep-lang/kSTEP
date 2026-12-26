package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.FILE_NOT_USABLE
import dev.kstep.rules.pack.RulePackageErrorKind.PATH_REFUSED
import dev.kstep.rules.report.InvalidFieldException
import dev.kstep.rules.report.RulePackageRef
import dev.kstep.rules.report.requireRelativeFile
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

// Windows treats these names as devices, also with an extension.
private val DEVICE = Regex("(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(COM|LPT)[0-9\u00b9\u00b2\u00b3])")

/**
 * What a script may name with `use(...)`: a package or a skeleton, together with the SHA-256 (lower-case hex) of the
 * very bytes it was decoded from (ADR-0205).
 */
sealed interface LoadedRuleFile {
    val header: RulePackageHeader
    val sha256: String

    /** The entry of `verify-report/1` for this file. */
    fun ref(): RulePackageRef = RulePackageRef(header.id, header.edition, sha256, header.coverage)
}

/** A package together with the SHA-256 (lower-case hex) of the very bytes it was decoded from. */
class LoadedRulePackage internal constructor(
    val rulePackage: RulePackage,
    override val sha256: String,
) : LoadedRuleFile {
    override val header: RulePackageHeader get() = rulePackage
}

/** A skeleton together with the SHA-256 (lower-case hex) of the very bytes it was decoded from. */
class LoadedRuleSkeleton internal constructor(
    val skeleton: RuleSkeleton,
    override val sha256: String,
) : LoadedRuleFile {
    override val header: RulePackageHeader get() = skeleton
}

/** Loads one rule package, skeleton or values file from a folder that the caller names. */
object RulePackageLoader {
    private const val SKELETON_PREFIX = "rule-skeleton/"
    private const val VALUES_PREFIX = "rule-values/"

    /**
     * Reads exactly one file: [relativePath] (`/` as the separator) below [folder]. There is no default place and no
     * listing of the folder. The folder itself may be reached through links; below it, links and special files are
     * refused. Throws [RulePackageException] only; its message contains no path.
     */
    fun load(
        folder: Path,
        relativePath: String,
    ): RulePackage = loadHashed(folder, relativePath).rulePackage

    /**
     * Like [load], and also the SHA-256 of the file. The file is read once, so the hash covers exactly the bytes that
     * were decoded.
     */
    fun loadHashed(
        folder: Path,
        relativePath: String,
    ): LoadedRulePackage {
        val bytes = readFile(folder, relativePath, PackageDocument.PACKAGE)
        // Decoding first: it refuses a document that is too large before anything is hashed.
        val rulePackage = RulePackageFormat.decode(bytes)
        return LoadedRulePackage(rulePackage, sha256(bytes))
    }

    /**
     * The file a script names: a `rule-package/0` or a `rule-skeleton/0`, told apart by the field `schema` (ADR-0205).
     * The file is read once and hashed after decoding. A `rule-values/0` file is refused without a hash: its location
     * is only given by the user, never by a script. Messages about skeletons and values quote nothing of the input.
     */
    fun loadForScript(
        folder: Path,
        relativePath: String,
    ): LoadedRuleFile {
        val bytes = readFile(folder, relativePath, PackageDocument.PACKAGE)
        val schema =
            try {
                openDocument(bytes, PackageDocument.SKELETON).string("schema")
            } catch (e: RulePackageException) {
                // The package reader may quote duplicate keys; it must not see a skeleton or values file.
                if (contains(bytes, SKELETON_PREFIX) || contains(bytes, VALUES_PREFIX)) throw e
                null
            }
        return when {
            schema != null && schema.startsWith(VALUES_PREFIX) ->
                throw RulePackageException(
                    RulePackageErrorKind.UNSUPPORTED_SCHEMA,
                    "/schema",
                    "a values file cannot be named in a script",
                    PackageDocument.VALUES,
                )
            schema != null && schema.startsWith(SKELETON_PREFIX) -> {
                val skeleton = RuleSkeletonFormat.decode(bytes)
                LoadedRuleSkeleton(skeleton, sha256(bytes))
            }
            else -> {
                val rulePackage = RulePackageFormat.decode(bytes)
                LoadedRulePackage(rulePackage, sha256(bytes))
            }
        }
    }

    /**
     * Whether [file] looks like a `rule-values/0` document: a regular file (no link) within the size limit that names
     * the schema. Used to keep values files out of the inputs of a report (ADR-0205). `false` if it cannot be read.
     */
    fun isValuesDocument(file: Path): Boolean =
        try {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attributes.isRegularFile || attributes.size() > RulePackageLimits.MAX_DOCUMENT_BYTES) {
                false
            } else {
                val bytes = readBytes(file)
                // Also the escaped spelling `rule-values\/0`, which the reader accepts.
                contains(bytes, RuleValues.SCHEMA_ID) ||
                    contains(bytes, RuleValues.SCHEMA_ID.replace("/", "\\/")) ||
                    schemaOf(bytes) == RuleValues.SCHEMA_ID
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

    private fun schemaOf(bytes: ByteArray): String? =
        try {
            openDocument(bytes, PackageDocument.VALUES).string("schema")
        } catch (_: RulePackageException) {
            null
        }

    private fun contains(
        bytes: ByteArray,
        text: String,
    ): Boolean = String(bytes, Charsets.ISO_8859_1).contains(text)

    private fun sha256(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun readBytes(file: Path): ByteArray {
        val options = setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        return Files.newByteChannel(file, options).use {
            Channels.newInputStream(it).readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1)
        }
    }

    /**
     * Like [load] for one `rule-skeleton/0` file (ADR-0204): the same path rules, and the message quotes nothing.
     */
    fun loadSkeleton(
        folder: Path,
        relativePath: String,
    ): RuleSkeleton = RuleSkeletonFormat.decode(readFile(folder, relativePath, PackageDocument.SKELETON))

    /**
     * Like [load] for one `rule-values/0` file (ADR-0204). No hash of the file is returned: values come from a small
     * set of numbers and could be guessed from it.
     */
    fun loadValues(
        folder: Path,
        relativePath: String,
    ): RuleValues = RuleValuesFormat.decode(readFile(folder, relativePath, PackageDocument.VALUES))

    private fun readFile(
        folder: Path,
        relativePath: String,
        document: PackageDocument,
    ): ByteArray {
        requireSafeName(relativePath, document)
        return try {
            readBelow(folder, relativePath.split('/'), document)
        } catch (_: InvalidPathException) {
            refuse(document, PATH_REFUSED, "the path is not valid on this system")
        } catch (_: IOException) {
            // No cause: the message of an I/O error holds the path.
            refuse(document, FILE_NOT_USABLE, "the file cannot be read")
        } catch (_: SecurityException) {
            refuse(document, FILE_NOT_USABLE, "the file may not be read")
        }
    }

    /** String checks only, so that every operating system judges alike. */
    private fun requireSafeName(
        relativePath: String,
        document: PackageDocument,
    ) {
        try {
            requireRelativeFile("path", relativePath)
        } catch (_: InvalidFieldException) {
            refuse(document, PATH_REFUSED, "the path must be relative, with '/' and without '.', '..' or ':'")
        }
        for (segment in relativePath.split('/')) {
            if (segment.endsWith('.') || segment.endsWith(' ')) {
                refuse(document, PATH_REFUSED, "a name must not end with a dot or a space")
            }
            val stem = segment.substringBefore('.').trimEnd(' ').uppercase()
            if (DEVICE.matches(stem)) refuse(document, PATH_REFUSED, "a device name is not allowed")
        }
    }

    private fun readBelow(
        folder: Path,
        segments: List<String>,
        document: PackageDocument,
    ): ByteArray {
        val base = folder.toRealPath()
        if (!Files.isDirectory(base)) refuse(document, FILE_NOT_USABLE, "the folder is not a folder")
        var target = base
        segments.forEachIndexed { i, segment ->
            target = target.resolve(segment)
            val attributes = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            when (refusalOf(attributes, last = i == segments.lastIndex)) {
                null -> Unit
                PATH_REFUSED -> refuse(document, PATH_REFUSED, "the path goes through a link or a special file")
                else -> refuse(document, FILE_NOT_USABLE, "not a regular file below folders")
            }
        }
        if (!target.toRealPath().startsWith(base)) refuse(document, PATH_REFUSED, "the path leaves the folder")
        return readBytes(target)
    }

    private fun refuse(
        document: PackageDocument,
        kind: RulePackageErrorKind,
        message: String,
    ): Nothing = throw RulePackageException(kind, "", message, document)
}

/**
 * Why a path element with [attributes] is not accepted, or null. [last] is the file itself; the others must be
 * folders. `isOther` covers devices, pipes and Windows reparse points such as junctions.
 */
internal fun refusalOf(
    attributes: BasicFileAttributes,
    last: Boolean,
): RulePackageErrorKind? =
    when {
        attributes.isSymbolicLink || attributes.isOther -> PATH_REFUSED
        last && !attributes.isRegularFile -> FILE_NOT_USABLE
        !last && !attributes.isDirectory -> FILE_NOT_USABLE
        else -> null
    }
