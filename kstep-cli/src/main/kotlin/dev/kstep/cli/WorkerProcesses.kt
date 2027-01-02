package dev.kstep.cli

/**
 * The environment of a worker process (ADR-0056, ADR-0246). A script is arbitrary Kotlin; it must not find a key or a
 * password in its environment. This removes variables by the look of their NAME only: a secret under an unusual name
 * stays, and the script still runs with the rights of the user.
 *
 * Not API: kstep-cli is unpublished (ADR-0043); public only for kstep-desktop.
 */
object WorkerProcessEnvironment {
    private val exactNames = setOf("ANTHROPIC_API_KEY", "OPENAI_API_KEY")
    private val patterns = listOf("_API_KEY", "_TOKEN", "_SECRET", "PASSWORD")

    fun isSecretLike(name: String): Boolean {
        val n = name.uppercase()
        return n.startsWith("KSTEP_AI_") ||
            n in exactNames ||
            n.endsWith("_API_KEY") ||
            n.endsWith("_TOKEN") ||
            patterns.any { n.contains(it) }
    }

    /** Removes every secret-like variable from [env] (the map of a [ProcessBuilder]). */
    fun scrub(env: MutableMap<String, String>) {
        env.keys.filter { isSecretLike(it) }.forEach { env.remove(it) }
    }

    /** A plain [ProcessBuilder] start with a scrubbed environment. */
    fun start(command: List<String>): Process = ProcessBuilder(command).also { scrub(it.environment()) }.start()
}

/**
 * Ends a worker and the processes it started (ADR-0038, ADR-0246). Best effort: a process whose parent had already
 * ended before it was seen is not found and can go on running.
 *
 * Not API: kstep-cli is unpublished (ADR-0043); public only for kstep-desktop.
 */
object ProcessTree {
    private const val ROUNDS = 3

    /**
     * Takes a snapshot of the descendants, ends the root, then up to [ROUNDS] times adds the descendants of every known
     * process and ends them all. Does not wait for any of them.
     */
    fun destroy(process: Process) {
        val known = LinkedHashSet<ProcessHandle>()
        try {
            process.descendants().forEach { known.add(it) }
        } catch (_: UnsupportedOperationException) {
            // no process tree support: only the process itself is ended
        }
        process.destroyForcibly()
        repeat(ROUNDS) {
            val found = ArrayList<ProcessHandle>()
            for (handle in known) {
                try {
                    handle.descendants().forEach { found.add(it) }
                } catch (_: UnsupportedOperationException) {
                    // only the known processes
                }
            }
            known.addAll(found)
            known.forEach { it.destroyForcibly() }
        }
    }
}
