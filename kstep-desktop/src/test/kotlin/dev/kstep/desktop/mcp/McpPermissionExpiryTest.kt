package dev.kstep.desktop.mcp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

private const val WAIT_S = 30L
private const val WAIT_MS = WAIT_S * 1000
private const val UI = "expiry-ui"

private const val CAMERA_CALL =
    """{"name":"kstep_desktop_set_camera","arguments":{"view":"top"}}"""
private const val CONFIGURATION_CALL = """{"name":"kstep_desktop_get_configuration"}"""

private fun waitUntil(condition: () -> Boolean) {
    val end = System.currentTimeMillis() + WAIT_MS
    while (!condition()) {
        check(System.currentTimeMillis() < end) { "timed out" }
        Thread.sleep(2)
    }
}

/** A port with the next nine free as well. */
private fun freePorts(): Int {
    val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    repeat(50) {
        val base = ServerSocket(0).use { it.localPort }
        if (base + 10 > 65535) return@repeat
        val free =
            (base..base + 10).all { p ->
                try {
                    ServerSocket(p, 1, loopback).use { true }
                } catch (_: BindException) {
                    false
                }
            }
        if (free) return base
    }
    error("no free port range found")
}

/** A server handle without a socket; [stopGate] holds `stop()` back. */
private class FakeHandle(
    private val stopGate: CountDownLatch? = null,
    private val startFails: () -> Exception? = { null },
) : DesktopMcpServerHandle {
    override fun start(port: Int): Int {
        startFails()?.let { throw it }
        return port
    }

    override fun stop() {
        stopGate?.await(WAIT_S, TimeUnit.SECONDS)
    }
}

private fun fakeManager(
    dir: Path,
    handle: () -> DesktopMcpServerHandle,
    host: McpActionHost = McpActionHost(McpUiBridge(kotlinx.coroutines.Dispatchers.Default, { false })),
): DesktopMcpServerManager {
    val prefs = McpPreferencesStore(dir)
    prefs.save(McpSettings(true, McpPreferencesStore.DEFAULT_PORT))
    return DesktopMcpServerManager(
        prefs,
        McpTokenStore(dir),
        FakeHost(snap()),
        McpActivityTracker(),
        host,
        serverFactory = { _, _ -> handle() },
    )
}

private fun DesktopMcpServerManager.grantAll() {
    setAllowActions(true) shouldBe ActionsChange.CHANGED
    setAllowFiles(true) shouldBe FilesChange.CHANGED
    setAllowConfiguration(true) shouldBe ConfigurationChange.CHANGED
}

private fun DesktopMcpServerManager.nothingIsAllowed() {
    grants.value.actions shouldBe false
    grants.value.files shouldBe false
    grants.value.configuration shouldBe false
    allowActions.value shouldBe false
    allowFiles.value shouldBe false
    allowConfiguration.value shouldBe false
}

private fun DesktopMcpServerManager.nothingCanBeAllowed() {
    nothingIsAllowed()
    setAllowActions(true) shouldBe ActionsChange.SERVER_NOT_RUNNING
    setAllowFiles(true) shouldBe FilesChange.ACTIONS_OFF
    setAllowConfiguration(true) shouldBe ConfigurationChange.SERVER_NOT_RUNNING
    nothingIsAllowed()
}

/**
 * The real production wiring ([desktopMcpServer]) with a fake window. With [keepOldServers] a stop leaves the server
 * answering, so that a request that is on its way can be followed over a stop and a restart.
 */
private class LiveRig(
    dir: Path,
    keepOldServers: Boolean = false,
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, UI).apply { isDaemon = true } }
    val port = FakePort()
    private val actions =
        McpActionHost(
            McpUiBridge(executor.asCoroutineDispatcher(), { Thread.currentThread().name == UI }, WAIT_MS),
        ).also { it.port = port }
    val servers = CopyOnWriteArrayList<DesktopMcpHttpServer>()
    private val activity = McpActivityTracker()
    private val host = FakeHost(snap())
    private val base = freePorts()
    val manager: DesktopMcpServerManager =
        DesktopMcpServerManager(
            McpPreferencesStore(dir).also { it.save(McpSettings(true, base)) },
            McpTokenStore(dir),
            host,
            activity,
            actions,
            serverFactory = { token, grants ->
                val server = desktopMcpServer(host, actions, activity, token, grants)
                object : DesktopMcpServerHandle {
                    override fun start(port: Int): Int {
                        val actual = server.start(port)
                        servers += server
                        return actual
                    }

                    override fun stop() {
                        if (!keepOldServers) server.stop()
                    }
                }
            },
        )

    init {
        manager.startFromSettings()
        manager.awaitIdle()
    }

    fun restart() {
        manager.setEnabled(false)
        manager.setEnabled(true)
        manager.awaitIdle()
    }

    override fun close() {
        manager.shutdown()
        servers.forEach { it.stop() }
        executor.shutdownNow()
    }
}

/** A request whose head is sent at once and whose body is sent by [finish]. */
private class InFlight(
    server: DesktopMcpHttpServer,
    token: String,
    params: String,
) : AutoCloseable {
    private val body = rpc("tools/call", params = params).toByteArray()
    private val socket = Socket()

    init {
        val port = server.port!!
        val opened = server.bodyOpens.get()
        socket.soTimeout = WAIT_MS.toInt()
        socket.connect(java.net.InetSocketAddress("127.0.0.1", port), WAIT_MS.toInt())
        val head =
            "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer $token\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(head.toByteArray())
        socket.getOutputStream().flush()
        // the token has been checked when the body is opened
        waitUntil { server.bodyOpens.get() > opened }
    }

    fun finish(): String {
        socket.getOutputStream().write(body)
        socket.getOutputStream().flush()
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        try {
            while (true) {
                val n = socket.getInputStream().read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.toString(Charsets.UTF_8).contains("\"isError\"")) break
            }
        } catch (e: IOException) {
            if (out.size() == 0) throw e
        }
        return out.toString(Charsets.UTF_8)
    }

    override fun close() = socket.close()
}

private fun LiveRig.call(
    params: String,
    token: String,
) = Raw.mcp(servers.last().port!!, rpc("tools/call", params = params), token)

class McpPermissionExpiryTest :
    StringSpec({
        "turning the server off takes everything back at once, before the server has stopped".config(
            timeout = 90.seconds,
        ) {
            withDir { dir ->
                val release = CountDownLatch(1)
                val manager = fakeManager(dir, { FakeHandle(release) })
                try {
                    manager.startFromSettings()
                    manager.awaitIdle()
                    manager.grantAll()
                    manager.setEnabled(false)
                    manager.nothingCanBeAllowed()
                    // switched on again while the stop still hangs
                    manager.setEnabled(true)
                    manager.nothingCanBeAllowed()
                    release.countDown()
                    manager.awaitIdle()
                    (manager.status.value is McpServerStatus.Running) shouldBe true
                    manager.nothingIsAllowed()
                    manager.grantAll()
                } finally {
                    release.countDown()
                    manager.shutdown()
                }
            }
        }

        "a generation from before or during a stop is gone after the restart" {
            withDir { dir ->
                val release = CountDownLatch(1)
                val manager = fakeManager(dir, { FakeHandle(release) })
                try {
                    manager.startFromSettings()
                    manager.awaitIdle()
                    val before = manager.grants.value.generation
                    manager.setEnabled(false)
                    val during = manager.grants.value.generation
                    release.countDown()
                    manager.setEnabled(true)
                    manager.awaitIdle()
                    val after = manager.grants.value.generation
                    after shouldNotBe before
                    after shouldNotBe during
                } finally {
                    release.countDown()
                    manager.shutdown()
                }
            }
        }

        "after shutdown nothing is allowed" {
            withDir { dir ->
                val manager = fakeManager(dir, { FakeHandle() })
                manager.startFromSettings()
                manager.awaitIdle()
                manager.grantAll()
                manager.shutdown()
                manager.nothingCanBeAllowed()
            }
        }

        "without a free port nothing can be allowed" {
            withDir { dir ->
                val manager = fakeManager(dir, { FakeHandle(startFails = { BindException("busy") }) })
                try {
                    manager.startFromSettings()
                    manager.awaitIdle()
                    (manager.status.value is McpServerStatus.NoFreePort) shouldBe true
                    manager.nothingCanBeAllowed()
                } finally {
                    manager.shutdown()
                }
            }
        }

        "without a token nothing can be allowed, and a token that cannot be replaced keeps the permissions" {
            withDir { dir ->
                if ("posix" in dir.fileSystem.supportedFileAttributeViews() &&
                    System.getProperty("user.name") != "root"
                ) {
                    val readOnly = PosixFilePermissions.fromString("r-x------")
                    val writable = PosixFilePermissions.fromString("rwx------")
                    val manager = fakeManager(dir, { FakeHandle() })
                    try {
                        Files.setPosixFilePermissions(dir, readOnly)
                        manager.startFromSettings()
                        manager.awaitIdle()
                        manager.status.value shouldBe McpServerStatus.TokenUnavailable
                        manager.nothingCanBeAllowed()
                        Files.setPosixFilePermissions(dir, writable)
                        manager.setEnabled(true)
                        manager.awaitIdle()
                        manager.grantAll()
                        val token = manager.copyToken()
                        val grants = manager.grants.value
                        Files.setPosixFilePermissions(dir, readOnly)
                        manager.regenerateToken() shouldBe false
                        manager.copyToken() shouldBe token
                        manager.grants.value shouldBe grants
                    } finally {
                        Files.setPosixFilePermissions(dir, writable)
                        manager.shutdown()
                    }
                }
            }
        }

        "no permission reaches the settings file, and a file edited by hand gives none" {
            withDir { dir ->
                val file = dir.resolve(McpPreferencesStore.FILE_NAME)
                val manager = fakeManager(dir, { FakeHandle() })
                try {
                    manager.startFromSettings()
                    manager.awaitIdle()
                    manager.grantAll()
                    manager.setEnabled(false)
                    manager.awaitIdle()
                    manager.setPort(McpPreferencesStore.DEFAULT_PORT + 1) shouldBe PortChange.CHANGED
                    Files.readString(file) shouldContain "\"allowActions\":false"
                } finally {
                    manager.shutdown()
                }
                Files.writeString(file, """{"version":1,"enabled":false,"port":7391,"allowActions":true}""")
                val again = fakeManager(dir, { FakeHandle() })
                Files.writeString(file, """{"version":1,"enabled":true,"port":7391,"allowActions":true}""")
                try {
                    again.startFromSettings()
                    again.awaitIdle()
                    again.nothingIsAllowed()
                } finally {
                    again.shutdown()
                }
            }
        }

        "a request on its way with the old token gets no permission that was given for the new one".config(
            timeout = 90.seconds,
        ) {
            withDir { dir ->
                LiveRig(dir).use { rig ->
                    val server = rig.servers.single()
                    val old = rig.manager.copyToken()!!
                    rig.manager.grantAll()
                    for (
                    (params, code) in
                    listOf(
                        CAMERA_CALL to McpToolCodes.ACTIONS_DISABLED,
                        CONFIGURATION_CALL to McpToolCodes.CONFIGURATION_DISABLED,
                    )
                    ) {
                        val token = rig.manager.copyToken()!!
                        InFlight(server, token, params).use { request ->
                            rig.manager.regenerateToken() shouldBe true
                            rig.manager.grantAll()
                            request.finish() shouldContain code
                        }
                        rig.port.cameraSets shouldBe 0
                    }
                    rig.call(CAMERA_CALL, old).status shouldBe 401
                    val fresh = rig.manager.copyToken()!!
                    rig.call(CAMERA_CALL, fresh).body shouldNotContain McpToolCodes.ACTIONS_DISABLED
                    rig.port.cameraSets shouldBe 1
                    rig.call(CONFIGURATION_CALL, fresh).body shouldNotContain McpToolCodes.CONFIGURATION_DISABLED
                }
            }
        }

        "a request on its way over a stop and a restart gets no new permission".config(timeout = 90.seconds) {
            withDir { dir ->
                LiveRig(dir, keepOldServers = true).use { rig ->
                    val old = rig.servers.single()
                    val token = rig.manager.copyToken()!!
                    rig.manager.grantAll()
                    InFlight(old, token, CAMERA_CALL).use { request ->
                        rig.restart()
                        rig.manager.grantAll()
                        request.finish() shouldContain McpToolCodes.ACTIONS_DISABLED
                    }
                    rig.port.cameraSets shouldBe 0
                }
            }
        }

        "a bound context needs the ticket for every permission and shares the limits" {
            val host = McpActionHost(McpUiBridge(kotlinx.coroutines.Dispatchers.Default, { false }))
            val context =
                McpActionContext(
                    host,
                    allowActions = { true },
                    allowFiles = { true },
                    allowConfiguration = { true },
                )
            val dead = context.boundTo { false }
            dead.allowActions() shouldBe false
            dead.allowFiles() shouldBe false
            dead.allowConfiguration() shouldBe false
            dead.window shouldBeSameInstanceAs context.window
            dead.runSpacing shouldBeSameInstanceAs context.runSpacing
            dead.waiter shouldBeSameInstanceAs context.waiter
            context.boundTo { true }.allowActions() shouldBe true
        }

        "a revocation with a new permission between the two checks is refused" {
            var generation = 0
            val host = McpActionHost(McpUiBridge(kotlinx.coroutines.Dispatchers.Default, { false }))
            // reading the permission is the moment at which it is taken back and given again
            val context =
                McpActionContext(
                    host,
                    allowActions = {
                        generation++
                        true
                    },
                )
            context.boundTo { generation == 0 }.allowActions() shouldBe false
        }

        "a request that waits for the UI is refused when its ticket ends, with the switch on again".config(
            timeout = 90.seconds,
        ) {
            val executor = Executors.newSingleThreadExecutor { r -> Thread(r, UI).apply { isDaemon = true } }
            val release = CountDownLatch(1)
            try {
                val port = FakePort()
                val host =
                    McpActionHost(
                        McpUiBridge(executor.asCoroutineDispatcher(), { Thread.currentThread().name == UI }, WAIT_MS),
                    ).also { it.port = port }
                val registry =
                    McpToolRegistry(FakeHost(snap()), actions = McpActionContext(host, { true }))
                executor.execute { release.await(WAIT_S, TimeUnit.SECONDS) }
                val valid = AtomicBoolean(true)
                val asked = AtomicBoolean(false)
                val answer = AtomicReference<String>()
                val caller =
                    Thread {
                        val args = Json.parseToJsonElement("""{"view":"top"}""").jsonObject
                        answer.set(
                            registry
                                .call("kstep_desktop_set_camera", args, McpProtocol.STRUCTURED_VERSION) {
                                    asked.set(true)
                                    valid.get()
                                }.code,
                        )
                    }
                caller.start()
                waitUntil {
                    asked.get() &&
                        (caller.state == Thread.State.TIMED_WAITING || caller.state == Thread.State.WAITING)
                }
                valid.set(false)
                release.countDown()
                caller.join(WAIT_MS)
                answer.get() shouldBe McpToolCodes.ACTIONS_DISABLED
                port.cameraSets shouldBe 0
            } finally {
                release.countDown()
                executor.shutdownNow()
            }
        }

        "a confirmation of an ended request never stays open and does not block the next one".config(
            timeout = 90.seconds,
        ) {
            val gate = McpConfirmationGate(FakeConfirmScheduler(), System::currentTimeMillis)

            fun ask(id: Long) = McpConfirmRequest(id, McpFileAction.SAVE, "a", "b", "c", 0)
            val ended = gate.request({ false }, ::ask)
            (ended as McpConfirmOutcome.Cancelled).code shouldBe McpToolCodes.FILES_DISABLED
            gate.pending.value shouldBe null
            val next = CompletableFuture.supplyAsync { gate.request({ true }, ::ask) }
            waitUntil { gate.pending.value != null }
            gate.resolve(gate.pending.value!!.id, McpConfirmDecision.ALLOW)
            next.get(WAIT_S, TimeUnit.SECONDS) shouldBe McpConfirmOutcome.Allowed
        }

        "an open confirmation ends when the server is turned off and on a new token".config(timeout = 90.seconds) {
            withDir { dir ->
                val gate = McpConfirmationGate(FakeConfirmScheduler(), System::currentTimeMillis)
                val host = McpActionHost(McpUiBridge(kotlinx.coroutines.Dispatchers.Default, { false }), gate)
                val manager = fakeManager(dir, { FakeHandle() }, host)
                try {
                    manager.startFromSettings()
                    manager.awaitIdle()
                    for (end in listOf<() -> Unit>({ manager.regenerateToken() }, { manager.setEnabled(false) })) {
                        manager.grantAll()
                        val answer =
                            CompletableFuture.supplyAsync {
                                gate.request({ true }) { McpConfirmRequest(it, McpFileAction.SAVE, "a", "b", "c", 0) }
                            }
                        waitUntil { gate.pending.value != null }
                        end()
                        val outcome = answer.get(WAIT_S, TimeUnit.SECONDS)
                        (outcome as McpConfirmOutcome.Cancelled).code shouldBe McpToolCodes.FILES_DISABLED
                        gate.pending.value shouldBe null
                    }
                } finally {
                    manager.shutdown()
                }
            }
        }
    })
