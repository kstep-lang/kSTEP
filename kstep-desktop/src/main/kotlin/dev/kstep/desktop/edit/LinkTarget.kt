package dev.kstep.desktop.edit

import dev.kstep.cli.okf.DisplayName
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

private const val NAME_MAX = 120
private const val PATH_MAX = 240

/** Where a file that is about to be overwritten really is (ADR-0153). Only the file itself counts as a link. */
sealed interface LinkTarget {
    data object NotALink : LinkTarget

    data class Resolved(
        val real: Path,
    ) : LinkTarget

    /** A dangling link: saving replaces the link with a regular file. */
    data object Missing : LinkTarget

    /** A link loop or no permission. */
    data object Unresolvable : LinkTarget
}

fun linkTargetOf(p: Path): LinkTarget {
    if (!Files.isSymbolicLink(p)) return LinkTarget.NotALink
    return try {
        LinkTarget.Resolved(p.toRealPath())
    } catch (_: NoSuchFileException) {
        LinkTarget.Missing
    } catch (_: IOException) {
        LinkTarget.Unresolvable
    } catch (_: SecurityException) {
        LinkTarget.Unresolvable
    }
}

/** The question before overwriting; names and paths are escaped (control and bidi characters) and shortened. */
fun overwriteMessage(
    fileName: String,
    link: LinkTarget,
): String {
    val name = "\"${DisplayName.escaped(fileName, NAME_MAX)}\""
    return when (link) {
        LinkTarget.NotALink -> "$name already exists. Replace it?"
        is LinkTarget.Resolved -> {
            val real = DisplayName.escaped(link.real.toString(), PATH_MAX)
            "$name is a link to:\n$real\n\nThe linked file will be replaced. Replace it?"
        }
        LinkTarget.Missing ->
            "$name is a link to a file that does not exist. The link will be replaced by a regular file. Replace it?"
        LinkTarget.Unresolvable -> "$name is a link whose target cannot be determined. Replace it?"
    }
}
