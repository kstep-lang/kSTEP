package dev.kstep.desktop

import dev.kstep.desktop.run.DesktopState
import dev.kstep.desktop.run.LiveRunController
import java.nio.file.Files
import java.nio.file.Path

/** Helpers shared by the desktop tests (test sources only). */
object TestSupport {
    fun fixture(name: String): Path = Path.of(System.getProperty("kstep.desktop.fixtures"), name)

    fun newDir(): Path = Files.createTempDirectory("d1-test").toRealPath()

    fun script(
        dir: Path,
        name: String,
        text: String,
    ): Path = dir.resolve("$name.kstep.kts").also { Files.writeString(it, text) }

    fun copyFixture(
        dir: Path,
        name: String,
        target: String = name,
    ): Path = dir.resolve(target).also { Files.copy(fixture(name), it) }

    /** Polls [condition] until it holds or [timeoutMs] passed; returns whether it held. */
    fun await(
        timeoutMs: Long,
        condition: () -> Boolean,
    ): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < end) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    fun awaitState(
        controller: LiveRunController,
        timeoutMs: Long = 90_000,
        predicate: (DesktopState) -> Boolean,
    ): DesktopState {
        check(await(timeoutMs) { predicate(controller.state.value) }) {
            "state did not reach the expected condition; last state: ${controller.state.value::class.simpleName}"
        }
        return controller.state.value
    }

    fun awaitExportState(
        controller: dev.kstep.desktop.export.ExportController,
        timeoutMs: Long = 90_000,
        predicate: (dev.kstep.desktop.export.ExportState) -> Boolean,
    ): dev.kstep.desktop.export.ExportState {
        check(await(timeoutMs) { predicate(controller.state.value) }) {
            "export state did not reach the expected condition; last state: ${controller.state.value}"
        }
        return controller.state.value
    }

    /**
     * Live render workers below this JVM. On Linux `ProcessHandle` cuts the command line at 4096 characters, and the
     * worker class path is longer than that, so the main class name is not reliable there; the worker's own JVM flags
     * come first and survive the cut (only workers start with them below the test JVM).
     *
     * On Windows `ProcessHandle` reports neither command line nor arguments, so there every descendant running this
     * JVM's `java` launcher counts as a worker (broader than on Linux: the tests start no other Java children while
     * they ask).
     */
    fun liveWorkers(): List<ProcessHandle> =
        ProcessHandle
            .current()
            .descendants()
            .filter { handle ->
                val info = handle.info()
                val text = info.commandLine().orElse(info.arguments().map { it.joinToString(" ") }.orElse(""))
                if (text.isEmpty() && TestPlatform.isWindows) {
                    info.command().map { isOwnJava(it) }.orElse(false)
                } else {
                    text.contains("DesktopRenderWorker") ||
                        text.contains("DesktopExportWorker") ||
                        text.contains("-XX:+SuppressFatalErrorMessage")
                }
            }.toList()

    private fun isOwnJava(command: String): Boolean =
        Path
            .of(command)
            .normalize()
            .toString()
            .equals(
                Path
                    .of(System.getProperty("java.home"), "bin", "java.exe")
                    .normalize()
                    .toString(),
                ignoreCase = true,
            )
}
