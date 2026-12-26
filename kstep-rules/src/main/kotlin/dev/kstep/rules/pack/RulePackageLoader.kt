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

/** A package together with the SHA-256 (lower-case hex) of the very bytes it was decoded from. */
class LoadedRulePackage internal constructor(
    val rulePackage: RulePackage,
    val sha256: String,
) {
    /** The entry of `verify-report/1` for this package. */
    fun ref(): RulePackageRef = RulePackageRef(rulePackage.id, rulePackage.edition, sha256, rulePackage.coverage)
}

/** Loads one rule package, skeleton or values file from a folder that the caller names. */
object RulePackageLoader {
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
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return LoadedRulePackage(rulePackage, HexFormat.of().formatHex(digest))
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
        val options = setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        return Files.newByteChannel(target, options).use {
            Channels.newInputStream(it).readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1)
        }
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
