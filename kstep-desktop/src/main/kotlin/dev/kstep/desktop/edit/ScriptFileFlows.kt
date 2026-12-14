package dev.kstep.desktop.edit

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** The names of new script files (File > New and Save As, ADR-0153). */
object ScriptFileNames {
    const val SUFFIX = ".kstep.kts"
    private const val MAX_UNTITLED = 1_000

    /** [path] with the script suffix: `a`, `a.kstep` and `a.kts` become `a.kstep.kts`. */
    fun withSuffix(path: Path): Path {
        val name = path.fileName?.toString() ?: return path
        if (name.endsWith(SUFFIX, ignoreCase = true)) return path
        val stem =
            when {
                name.endsWith(".kstep", ignoreCase = true) -> name.dropLast(".kstep".length)
                name.endsWith(".kts", ignoreCase = true) -> name.dropLast(".kts".length)
                else -> name
            }
        return path.resolveSibling(stem + SUFFIX)
    }

    /** `Untitled.kstep.kts`, else `Untitled-2.kstep.kts` and so on: the first one not taken in [dir]. */
    fun untitledName(
        dir: Path,
        exists: (Path) -> Boolean,
    ): String {
        var name = "Untitled$SUFFIX"
        var n = 1
        while (n < MAX_UNTITLED && exists(dir.resolve(name))) {
            n++
            name = "Untitled-$n$SUFFIX"
        }
        return name
    }
}

/** The text of a new script: the smallest model that evaluates without OCCT (a single comment would be an error). */
object NewScriptTemplate {
    const val TEXT: String =
        "// New kSTEP script\n" +
            "val appCtx = applicationContext { application = \"configuration control\" }.getOrThrow()\n" +
            "val prodCtx = productContext { name = \"engineering\"; frameOfReference = appCtx; " +
            "disciplineType = \"mechanical\" }.getOrThrow()\n" +
            "val part = product(\"PRT-001\") { name = \"Part\"; frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
            "stepFile(fileName = \"part.step\") { root(part) }\n"
}

private fun fileExists(path: Path): Boolean = Files.exists(path, LinkOption.NOFOLLOW_LINKS)

/**
 * File > New (ADR-0153). Everything that touches the window is injected. A cancel or a failure leaves the editor and
 * the disk as they are. The unsaved question is asked once, and again only if the buffer changed while a modal dialog
 * was open (an agent can edit then).
 */
class NewScriptFlow(
    private val confirmDiscard: () -> Boolean,
    private val bufferText: () -> String,
    private val chooseTarget: (startDir: Path, suggested: String) -> Path?,
    private val confirmOverwrite: (Path) -> Boolean,
    private val write: (Path, ByteArray, overwrite: Boolean) -> AtomicSaver.Result,
    private val openWithoutAsking: (Path) -> Unit,
    private val report: (String) -> Unit,
) {
    /** `true` if the new script was written and opened. */
    fun run(startDir: Path): Boolean {
        if (!confirmDiscard()) return false
        var confirmedText = bufferText()
        val chosen = chooseTarget(startDir, ScriptFileNames.untitledName(startDir, ::fileExists)) ?: return false
        val target = ScriptFileNames.withSuffix(chosen).toAbsolutePath().normalize()
        val exists = fileExists(target)
        if (exists && !confirmOverwrite(target)) return false
        while (bufferText() != confirmedText) {
            if (!confirmDiscard()) return false
            confirmedText = bufferText()
        }
        return when (val result = write(target, NewScriptTemplate.TEXT.toByteArray(Charsets.UTF_8), exists)) {
            is AtomicSaver.Result.Saved -> {
                openWithoutAsking(target)
                true
            }
            is AtomicSaver.Result.Conflict -> {
                report(TARGET_APPEARED)
                false
            }
            is AtomicSaver.Result.Failed -> {
                report("New failed: ${result.reason.message}")
                false
            }
        }
    }
}

private const val TARGET_APPEARED = "The file appeared meanwhile and was not overwritten"

/** File > Save As (ADR-0153). Saving to the open file itself is a plain save. */
class SaveAsFlow(
    private val currentPath: () -> Path?,
    private val chooseTarget: (startDir: Path, suggested: String) -> Path?,
    private val confirmOverwrite: (Path) -> Boolean,
    private val save: () -> Unit,
    private val saveAs: (Path, Boolean) -> SaveAsResult,
    private val retarget: (Path) -> Unit,
    private val report: (String) -> Unit,
) {
    /** `true` if the text was saved (to the new file or, for the open file itself, a save was requested). */
    fun run(): Boolean {
        val current = currentPath() ?: return false
        val startDir = current.toAbsolutePath().parent ?: return false
        val chosen = chooseTarget(startDir, current.fileName.toString()) ?: return false
        // the open file itself may carry any name: check before the suffix is added
        if (isSame(chosen, current)) {
            save()
            return true
        }
        val target = ScriptFileNames.withSuffix(chosen).toAbsolutePath().normalize()
        if (isSame(target, current)) {
            save()
            return true
        }
        val exists = fileExists(target)
        if (exists && !confirmOverwrite(target)) return false
        return when (val result = saveAs(target, exists)) {
            SaveAsResult.Saved -> {
                retarget(target)
                true
            }
            is SaveAsResult.Failed -> {
                report("Save As failed: ${result.reason.message}")
                false
            }
            SaveAsResult.TargetExists -> {
                report(TARGET_APPEARED)
                false
            }
            SaveAsResult.Unavailable -> {
                report("Save As is not possible now")
                false
            }
        }
    }

    /** `Files.isSameFile` catches links and the case-insensitive file system of macOS. */
    private fun isSame(
        a: Path,
        b: Path,
    ): Boolean {
        if (a.toAbsolutePath().normalize() == b.toAbsolutePath().normalize()) return true
        return try {
            Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b)
        } catch (_: IOException) {
            false
        }
    }
}
