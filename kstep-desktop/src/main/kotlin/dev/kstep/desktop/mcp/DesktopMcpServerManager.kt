package dev.kstep.desktop.mcp

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.BindException

private val logger = KotlinLogging.logger {}

/** What the server is doing (ADR-0095). */
sealed interface McpServerStatus {
    data object Off : McpServerStatus

    /** [port] is where it listens, [preferred] what the settings ask for; they differ when the port was busy. */
    data class Running(
        val port: Int,
        val preferred: Int,
    ) : McpServerStatus

    /** `KSTEP-D-050`: none of the ports [from]..[to] could be bound. */
    data class NoFreePort(
        val from: Int,
        val to: Int,
    ) : McpServerStatus

    /** `KSTEP-D-051`: the token could not be stored, so the server is not started. */
    data object TokenUnavailable : McpServerStatus
}

/**
 * The outcome of [DesktopMcpServerManager.setAllowActions]. `SERVER_NOT_RUNNING` also stands for "the server is
 * stopping".
 */
enum class ActionsChange { CHANGED, SERVER_NOT_RUNNING }

/**
 * The outcome of [DesktopMcpServerManager.setAllowFiles] (ADR-0098). `SERVER_NOT_RUNNING` also stands for "the server
 * is stopping".
 */
enum class FilesChange { CHANGED, ACTIONS_OFF, SERVER_NOT_RUNNING }

/**
 * The outcome of [DesktopMcpServerManager.setAllowConfiguration] (ADR-0240). `SERVER_NOT_RUNNING` also stands for "the
 * server is stopping".
 */
enum class ConfigurationChange { CHANGED, SERVER_NOT_RUNNING }

/** The outcome of [DesktopMcpServerManager.setPort]. */
enum class PortChange { CHANGED, OUT_OF_RANGE, SERVER_RUNNING, SAVE_FAILED }

/**
 * Owns the server of one window (ADR-0095): off unless the settings say on, started and stopped off the UI thread (all
 * work runs one after the other on one IO thread), never changes the stored port by itself. When the preferred port is
 * busy it tries the next nine; the dialog then offers to adopt the port that worked.
 */
class DesktopMcpServerManager(
    private val preferences: McpPreferencesStore,
    private val tokens: McpTokenStore,
    private val host: McpHost,
    private val activity: McpActivityTracker,
    /** The UI link of the action tools (ADR-0097); without a port in it every action answers `UI_BUSY`. */
    private val actions: McpActionHost = McpActionHost(McpUiBridge(Dispatchers.Default, { false })),
    private val serverFactory: (
        token: () -> McpToken?,
        grants: StateFlow<McpGrants>,
    ) -> DesktopMcpServerHandle =
        { token, grants -> DesktopMcpServerHandle.of(desktopMcpServer(host, actions, activity, token, grants)) },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    // Lock order: lock -> tokenLock -> grantLock. saveLock is never held together with one of them (ADR-0242).
    private val lock = Any()
    private val tokenLock = Any()
    private val grantLock = Any()

    /** Stops that were asked for and are not done yet; guarded by [grantLock]. Nothing can be allowed while > 0. */
    private var pendingStops = 0
    private var running: DesktopMcpServerHandle? = null

    @Volatile private var tokenRef: McpToken? = null

    @Volatile private var closed = false

    private val statusFlow = MutableStateFlow<McpServerStatus>(McpServerStatus.Off)
    private val settingsFlow = MutableStateFlow(McpSettings())
    private val saveFailedFlow = MutableStateFlow(false)
    private val hasTokenFlow = MutableStateFlow(false)

    private val grantsFlow = MutableStateFlow(McpGrants())

    // Mirrors of grantsFlow for the window; only publish() writes them.
    private val allowActionsFlow = MutableStateFlow(false)
    private val allowFilesFlow = MutableStateFlow(false)
    private val allowConfigurationFlow = MutableStateFlow(false)

    val status: StateFlow<McpServerStatus> get() = statusFlow
    val settingsState: StateFlow<McpSettings> get() = settingsFlow

    /**
     * What agents may do now. Never saved; a stop of the server, a new token and the end of kSTEP take everything back
     * (ADR-0242).
     */
    val grants: StateFlow<McpGrants> = grantsFlow.asStateFlow()

    /** Agents may change things (ADR-0097); until the server is turned off, a new token is made or kSTEP quits. */
    val allowActions: StateFlow<Boolean> get() = allowActionsFlow

    /** Agents may save, export and open files, each after the user agreed (ADR-0098); ends like [allowActions]. */
    val allowFiles: StateFlow<Boolean> get() = allowFilesFlow

    /** Agents may read the configuration data of the script, which can name people (ADR-0240); ends the same way. */
    val allowConfiguration: StateFlow<Boolean> get() = allowConfigurationFlow

    /** `KSTEP-D-052`: the last attempt to save the settings failed. */
    val lastSaveFailed: StateFlow<Boolean> get() = saveFailedFlow
    val hasToken: StateFlow<Boolean> get() = hasTokenFlow

    /**
     * At app start: loads the settings (a 1 KiB file, read at once so that no click can see stale defaults) and
     * starts the server, off the UI thread, only when they say on.
     */
    fun startFromSettings() {
        val loaded = preferences.load()
        settingsFlow.value = loaded
        revoke()
        scope.launch {
            hasTokenFlow.value = tokens.current() != null
            if (loaded.enabled) doStart(loaded.port)
        }
    }

    // Reading the latest settings and writing them is one step: two saves must not cross (an older value written last).
    private val saveLock = Any()

    private fun saveLatest(): Boolean = synchronized(saveLock) { preferences.save(settingsFlow.value) }

    /** Only under [grantLock]. The state first, then the mirrors. */
    private fun publish(next: McpGrants) {
        grantsFlow.value = next
        allowActionsFlow.value = next.actions
        allowFilesFlow.value = next.files
        allowConfigurationFlow.value = next.configuration
    }

    /**
     * Only under [grantLock]: takes every permission back and ends an open confirmation with `FILES_DISABLED`. The
     * confirmation is cancelled inside the lock, so that it cannot be one that was asked for after a new permission.
     */
    private fun revokeLocked() {
        publish(McpGrants(generation = grantsFlow.value.generation + 1))
        actions.confirmations.cancelAll(McpToolCodes.FILES_DISABLED)
    }

    /** Only under [grantLock]: permissions can be given again, if the server really runs and is to keep running. */
    private fun reopenLocked() {
        if (!closed && pendingStops == 0 && statusFlow.value is McpServerStatus.Running) {
            publish(grantsFlow.value.copy(open = true))
        }
    }

    private fun revoke() = synchronized(grantLock) { revokeLocked() }

    private fun reopen() = synchronized(grantLock) { reopenLocked() }

    /**
     * Switches the permission to read configuration data (ADR-0240). Turning it on needs a running server; turning it
     * off always works. Never saved.
     */
    fun setAllowConfiguration(on: Boolean): ConfigurationChange =
        synchronized(grantLock) {
            val now = grantsFlow.value
            if (on && !now.open) {
                ConfigurationChange.SERVER_NOT_RUNNING
            } else {
                publish(now.copy(configuration = on))
                ConfigurationChange.CHANGED
            }
        }

    /** Turning the server off takes every permission back at once, not only after the queued stop (ADR-0242). */
    fun setEnabled(on: Boolean) {
        val next = settingsFlow.updateAndGet { it.copy(enabled = on) }
        if (!on) {
            synchronized(grantLock) {
                pendingStops++
                revokeLocked()
            }
        }
        scope.launch {
            try {
                // Save the latest snapshot, not the captured one: a setting changed meanwhile must not be overwritten.
                saveFailedFlow.value = !saveLatest()
                if (on) doStart(next.port) else doStop()
            } finally {
                if (!on) synchronized(grantLock) { pendingStops-- }
            }
        }
    }

    /**
     * Switches the permission for agents to make changes (ADR-0097). Turning it on needs a running server; turning it
     * off always works and takes the file permission with it. Never saved (ADR-0186 D3): it lasts until the server is
     * turned off, a new token is made or kSTEP quits (ADR-0242).
     */
    fun setAllowActions(on: Boolean): ActionsChange =
        synchronized(grantLock) {
            val now = grantsFlow.value
            if (!on) {
                // without the permission for changes there is no permission for files (ADR-0098 D1)
                publish(now.copy(actions = false, files = false))
                actions.confirmations.cancelAll(McpToolCodes.FILES_DISABLED)
                ActionsChange.CHANGED
            } else if (!now.open) {
                ActionsChange.SERVER_NOT_RUNNING
            } else {
                publish(now.copy(actions = true))
                ActionsChange.CHANGED
            }
        }

    /**
     * Switches the permission for file actions (ADR-0098). Turning it on needs a running server and the permission to
     * make changes; turning it off always works and ends an open confirmation. Never saved.
     */
    fun setAllowFiles(on: Boolean): FilesChange =
        synchronized(grantLock) {
            val now = grantsFlow.value
            if (!on) {
                publish(now.copy(files = false))
                actions.confirmations.cancelAll(McpToolCodes.FILES_DISABLED)
                FilesChange.CHANGED
            } else if (!now.actions) {
                FilesChange.ACTIONS_OFF
            } else if (!now.open) {
                FilesChange.SERVER_NOT_RUNNING
            } else {
                publish(now.copy(files = true))
                FilesChange.CHANGED
            }
        }

    /** Only while the server does not run. Saves the new port. */
    fun setPort(port: Int): PortChange {
        if (statusFlow.value is McpServerStatus.Running) return PortChange.SERVER_RUNNING
        if (port !in McpPreferencesStore.MIN_PORT..McpPreferencesStore.MAX_PORT) return PortChange.OUT_OF_RANGE
        val saved =
            synchronized(saveLock) {
                settingsFlow.update { it.copy(port = port) }
                saveLatest()
            }
        saveFailedFlow.value = !saved
        return if (saved) PortChange.CHANGED else PortChange.SAVE_FAILED
    }

    /** "Use q from now on": stores the port the server actually runs on. */
    fun adoptActualPort() {
        val current = statusFlow.value as? McpServerStatus.Running ?: return
        val saved =
            synchronized(saveLock) {
                settingsFlow.update { it.copy(port = current.port) }
                saveLatest()
            }
        saveFailedFlow.value = !saved
        // not a plain write: a stop may have happened meanwhile, and Off must not become Running again
        statusFlow.compareAndSet(current, current.copy(preferred = current.port))
    }

    /**
     * A new token; a running server checks it at once. It is a new trust decision: every permission ends (ADR-0242).
     * `false` when it could not be stored (the old token and the permissions stay).
     */
    fun regenerateToken(): Boolean =
        try {
            synchronized(tokenLock) {
                // the token first, then the revocation: a request that still passed with the old one is then refused
                tokenRef = tokens.regenerate()
                synchronized(grantLock) {
                    revokeLocked()
                    reopenLocked()
                }
            }
            hasTokenFlow.value = true
            true
        } catch (_: McpTokenWriteException) {
            false
        }

    /** The whole `claude mcp add` command with the real token, for the clipboard; `null` while there is no token. */
    fun copyCommand(): String? = tokens.current()?.let { McpCommand.text(currentPort(), it) }

    /** The real token, for the clipboard; `null` while there is none. */
    fun copyToken(): String? = tokens.current()?.value

    private fun currentPort(): Int = (statusFlow.value as? McpServerStatus.Running)?.port ?: settingsFlow.value.port

    /** Stops the server now and for good. Idempotent; called from every quit path. */
    fun shutdown() {
        synchronized(grantLock) {
            closed = true
            revokeLocked()
        }
        doStop()
        scope.cancel()
        actions.confirmations.shutdown()
    }

    /** Waits until all queued start and stop work is done (tests). */
    internal fun awaitIdle() {
        runBlocking { scope.launch { }.join() }
    }

    private fun doStop() {
        // before waiting for the lock and for the server to stop
        revoke()
        synchronized(lock) {
            running?.stop()
            running = null
            activity.reset()
            statusFlow.value = McpServerStatus.Off
            revoke()
        }
    }

    private fun doStart(preferred: Int) {
        synchronized(lock) {
            if (closed || running != null) return
            revoke()
            try {
                synchronized(tokenLock) { tokenRef = tokens.getOrCreate() }
            } catch (_: McpTokenWriteException) {
                statusFlow.value = McpServerStatus.TokenUnavailable
                return
            }
            hasTokenFlow.value = true
            val last = minOf(preferred + FALLBACK_PORTS, McpPreferencesStore.MAX_PORT)
            for (candidate in preferred..last) {
                val server = serverFactory({ tokenRef }, grantsFlow.asStateFlow())
                try {
                    val actual = server.start(candidate)
                    running = server
                    statusFlow.value = McpServerStatus.Running(actual, preferred)
                    reopen()
                    return
                } catch (_: BindException) {
                    continue
                } catch (e: IOException) {
                    logger.debug { "mcp server start failed (${e::class.simpleName})" }
                    statusFlow.value = McpServerStatus.Off
                    return
                }
            }
            statusFlow.value = McpServerStatus.NoFreePort(preferred, last)
        }
    }

    companion object {
        /** After the preferred port, this many more are tried. */
        const val FALLBACK_PORTS = 9
    }
}

/**
 * The one production wiring of the server (ADR-0242), used by the manager and by tests. Every request draws a ticket
 * of the current generation before its token is checked; a permission counts for it only while that generation lasts.
 */
internal fun desktopMcpServer(
    host: McpHost,
    actions: McpActionHost,
    activity: McpActivityTracker,
    token: () -> McpToken?,
    grants: StateFlow<McpGrants>,
): DesktopMcpHttpServer {
    // the permissions are read at every call, never copied at start (ADR-0097 D1, ADR-0098 D1)
    val context =
        McpActionContext(
            actions,
            allowActions = { grants.value.actions },
            allowFiles = { grants.value.files },
            allowConfiguration = { grants.value.configuration },
        )
    val ticket = {
        val generation = grants.value.generation
        val stillValid = { grants.value.generation == generation }
        stillValid
    }
    return DesktopMcpHttpServer(
        McpProtocol(McpToolRegistry(host, actions = context), host.appVersion),
        token,
        activity,
        ticket,
    )
}

/** What the manager needs of a server (a seam for tests). */
interface DesktopMcpServerHandle {
    fun start(port: Int): Int

    fun stop()

    companion object {
        fun of(server: DesktopMcpHttpServer): DesktopMcpServerHandle =
            object : DesktopMcpServerHandle {
                override fun start(port: Int): Int = server.start(port)

                override fun stop() = server.stop()
            }
    }
}
