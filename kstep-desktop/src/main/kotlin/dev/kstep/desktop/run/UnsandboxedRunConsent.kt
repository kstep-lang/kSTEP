package dev.kstep.desktop.run

import dev.kstep.desktop.run.WorkerSandbox.UnavailableKind
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** The message of a run that was not started because the user did not agree to run without a sandbox (ADR-0186 D4). */
const val NO_SANDBOX_CONSENT_MESSAGE: String = "Not run: no sandbox"

/**
 * The user's agreement to run one script file without isolation (ADR-0186 D4). Kept in memory only: never written to
 * disk, no environment variable, flag or file can set it, a new instance (a restart) is empty. The key is the real
 * path, so a symbolic link or `..` cannot make another file look agreed.
 */
class UnsandboxedRunConsent {
    private val granted: MutableSet<Path> = ConcurrentHashMap.newKeySet()

    fun isGranted(script: Path): Boolean = key(script) in granted

    fun grant(script: Path) {
        granted.add(key(script))
    }

    /** Withdraws the agreement for [script], e.g. because an agent changed its content (consent is per file, not per content). */
    fun revoke(script: Path) {
        granted.remove(key(script))
    }

    private fun key(script: Path): Path =
        try {
            if (Files.exists(script)) script.toRealPath() else script.toAbsolutePath().normalize()
        } catch (_: java.io.IOException) {
            script.toAbsolutePath().normalize()
        }
}

/** Where a run comes from; only [MANUAL] and [EXPORT] may open the consent dialog (ADR-0186 D4). */
enum class RunOrigin { MANUAL, PREVIEW, KNOWLEDGE, EXPORT }

/** The result of asking whether a file may run now. */
sealed interface RunGate {
    /** A sandbox is active. */
    data object Sandboxed : RunGate

    /** No sandbox, but the user agreed for this file. */
    data object Consented : RunGate

    /** No sandbox and no agreement: [kind] says why there is none. */
    data class NeedsConsent(
        val kind: UnavailableKind,
    ) : RunGate
}
