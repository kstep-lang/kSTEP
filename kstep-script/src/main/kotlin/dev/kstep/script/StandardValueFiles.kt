package dev.kstep.script

import dev.kstep.rules.pack.RulePackageException
import dev.kstep.rules.pack.RulePackageLoader
import dev.kstep.rules.pack.RuleValues
import java.io.IOError
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

// Values files of rule skeletons (ADR-0205). Their place is only ever given by the user; a script never names one.

/**
 * The `rule-values/0` files of one run, read and checked once before any script is evaluated (ADR-0205). Deliberately
 * not a data class: nothing of them may be printed. Messages name a file only by its 1-based number, never by path.
 * Experimental until 1.0.
 */
class StandardValueFiles private constructor(
    private val entries: List<Entry>,
) {
    private class Entry(
        val path: Path,
        val values: RuleValues,
    )

    /** The number of loaded files. */
    val size: Int get() = entries.size

    /**
     * The 1-based numbers of the files that lie below the script folder or its Git work tree (the nearest parent with
     * `.git`, a folder or a file). Real paths are compared. Empty if a folder cannot be resolved.
     */
    fun numbersInProject(scriptFolder: Path): List<Int> {
        val root =
            try {
                val real = scriptFolder.toRealPath()
                generateSequence(real) { it.parent }.firstOrNull { Files.exists(it.resolve(".git")) } ?: real
            } catch (_: IOException) {
                return emptyList()
            } catch (_: SecurityException) {
                return emptyList()
            }
        return entries.withIndex().filter { it.value.path.startsWith(root) }.map { it.index + 1 }
    }

    /** Whether [file] is one of the loaded files, also through a hard link. */
    fun contains(file: Path): Boolean =
        entries.any {
            try {
                Files.isSameFile(it.path, file)
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

    internal fun find(
        id: String,
        edition: String,
    ): RuleValues? = entries.firstOrNull { it.values.skeletonId == id && it.values.skeletonEdition == edition }?.values

    companion object {
        const val MAX_FILES: Int = 16

        /** No values file: every value of a skeleton is missing. */
        val NONE: StandardValueFiles = StandardValueFiles(emptyList())

        /**
         * Reads and checks every file. The rules of [RulePackageLoader] apply: no link as the file, no device name, at
         * most 4 MiB. Throws only [StandardsException] (`KSTEP-N-001` to `006`, `010`, `016`), without a cause and
         * without a path.
         */
        fun load(files: List<Path>): StandardValueFiles {
            requireOutsideEvaluation()
            if (files.size > MAX_FILES) {
                throw valueFilesError("at most $MAX_FILES values files can be given")
            }
            val entries = ArrayList<Entry>()
            files.forEachIndexed { index, file ->
                val entry = read(index + 1, file)
                val twice =
                    entries.any {
                        it.values.skeletonId == entry.values.skeletonId &&
                            it.values.skeletonEdition == entry.values.skeletonEdition
                    }
                if (twice) {
                    throw valueFilesError(
                        "values file ${index + 1} is for the same skeleton and edition as an earlier one",
                    )
                }
                entries += entry
            }
            return StandardValueFiles(entries)
        }

        /** A script may not bring its own values file, also not through a nested evaluation (ADR-0205). */
        internal fun requireOutsideEvaluation() {
            if (KStepScriptHost.insideEvaluation()) {
                throw StandardsException(
                    KStepStandardsCodes.INVALID,
                    "${KStepStandardsCodes.INVALID}: values files cannot be loaded while a script is evaluated",
                )
            }
        }

        private fun valueFilesError(message: String) =
            StandardsException(
                KStepStandardsCodes.VALUE_FILES,
                "${KStepStandardsCodes.VALUE_FILES}: $message",
            )

        private fun read(
            number: Int,
            file: Path,
        ): Entry {
            fun refuse(
                code: String,
                problem: String,
            ): Nothing = throw StandardsException(code, "values file $number: $problem")

            val absolute: Path
            val folder: Path
            val name: String
            try {
                absolute = file.toAbsolutePath().normalize()
                folder = absolute.parent ?: refuse("KSTEP-N-001", "KSTEP-N-001 the path names no file")
                name = absolute.fileName?.toString() ?: refuse("KSTEP-N-001", "KSTEP-N-001 the path names no file")
            } catch (_: IOError) {
                refuse("KSTEP-N-002", "KSTEP-N-002 the file cannot be read")
            } catch (_: SecurityException) {
                refuse("KSTEP-N-002", "KSTEP-N-002 the file may not be read")
            }
            val values =
                try {
                    RulePackageLoader.loadValues(folder, name)
                } catch (e: RulePackageException) {
                    // The loader message starts with the code and holds no path and no content.
                    refuse(e.code, e.message.orEmpty())
                }
            val real =
                try {
                    folder.toRealPath().resolve(name)
                } catch (_: IOException) {
                    refuse("KSTEP-N-002", "KSTEP-N-002 the file cannot be read")
                }
            return Entry(real, values)
        }
    }
}
