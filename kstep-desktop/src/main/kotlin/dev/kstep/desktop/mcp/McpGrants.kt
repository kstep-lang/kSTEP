package dev.kstep.desktop.mcp

/**
 * What agents may do now. Memory only, never saved (ADR-0242). Only [DesktopMcpServerManager] makes new values; a
 * revocation is always a new object with the next [generation], never a `copy`.
 */
data class McpGrants(
    /** Counts up at every revocation by a stop, a start or a new token. */
    val generation: Long = 0,
    /** Permissions can be given: the server runs and no stop is pending. */
    val open: Boolean = false,
    val actions: Boolean = false,
    val files: Boolean = false,
    val configuration: Boolean = false,
) {
    init {
        require(open || !(actions || files || configuration))
        require(actions || !files)
    }
}
