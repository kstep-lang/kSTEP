package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

private val isWindows = System.getProperty("os.name").startsWith("Windows")

private const val PATIENCE_MILLIS = 30_000L
private const val SECRET_VARIABLE = "KSTEP_TEST_TOKEN"
private const val HARMLESS_VARIABLE = "KSTEP_TEST_HARMLESS"

private fun newBase(): Path = Files.createTempDirectory("worker-processes").toRealPath()

private fun command(
    tmp: Path,
    vararg args: String,
): List<String> =
    ImportWorkerLaunch.command(
        args.toList(),
        60_000,
        mainClass = FakeImportWorker::class.java.name,
        maxHeap = "64m",
        tmpDir = tmp,
    )

/** Polls: a killed process needs a moment to be gone. */
private fun await(condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + PATIENCE_MILLIS * 1_000_000
    while (!condition()) {
        if (System.nanoTime() > deadline) return false
        Thread.sleep(50)
    }
    return true
}

private fun isAlive(pidFile: Path): Boolean {
    val pid = Files.readString(pidFile).trim().toLong()
    return ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
}

class WorkerProcessesTest :
    StringSpec({
        "a worker started by the supervisor's default start does not see secret-like variables" {
            // Both variables are set for the test JVM by the build (kstep-cli/build.gradle.kts).
            System.getenv().keys shouldContainAll listOf(SECRET_VARIABLE, HARMLESS_VARIABLE)
            val outcome =
                ImportWorkerSupervisor(60_000, tempBase = newBase()).runWith { command(it, "env-names") }
            val names = String(outcome.shouldBeInstanceOf<WorkerOutcome.Exited>().stdout).lines()
            names shouldContain HARMLESS_VARIABLE
            names shouldNotContain SECRET_VARIABLE
        }

        "a program run by BoundedProgramRunner does not see secret-like variables" {
            System.getenv().keys shouldContainAll listOf(SECRET_VARIABLE, HARMLESS_VARIABLE)
            val work = newBase()
            try {
                val runner =
                    BoundedProgramRunner(
                        what = "stand-in",
                        arguments = listOf("env-names"),
                        timeoutMillis = 60_000,
                        maxLogBytes = 1 shl 20,
                        maxFileBytes = 1L shl 20,
                        command = {
                            listOf(
                                ImportWorkerLaunch.javaExecutable(),
                                "-Xmx64m",
                                "-cp",
                                System.getProperty("java.class.path"),
                                FakeImportWorker::class.java.name,
                            )
                        },
                        fail = { error(it) },
                    )
                val names = runner.run(work.resolve("program"), work) {}.log.lines()
                names shouldContain HARMLESS_VARIABLE
                names shouldNotContain SECRET_VARIABLE
            } finally {
                WorkerTempDir.deleteRecursively(work)
            }
        }

        "every secret-like name is removed, a harmless one stays" {
            val env = listOf("X_API_KEY", "MY_TOKEN", "db_password", "KSTEP_HARMLESS").associateWith { "value" }
            val scrubbed = env.toMutableMap().also { WorkerProcessEnvironment.scrub(it) }
            scrubbed.keys shouldBe setOf("KSTEP_HARMLESS")
        }

        "worker, child and grandchild are all gone after the timeout" {
            val base = newBase()
            val child = base.resolve("child")
            val grandchild = base.resolve("grandchild")
            try {
                ImportWorkerSupervisor(PATIENCE_MILLIS, tempBase = base)
                    .runWith { command(it, "spawn-tree", child.toString(), grandchild.toString()) }
                    .shouldBeInstanceOf<WorkerOutcome.TimedOut>()
                listOf(child, grandchild).forEach { file ->
                    await { !isAlive(file) } shouldBe true
                }
            } finally {
                listOf(child, grandchild).filter { Files.exists(it) }.forEach { file ->
                    val pid = Files.readString(file).trim().toLong()
                    ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
                }
            }
        }

        "the worker temporary folder is private, also a file the worker creates in it" {
            val base = newBase()
            val dir = WorkerTempDir.create(base)
            val report = base.resolve("report")
            val process = WorkerProcessEnvironment.start(command(dir, "write-in-tmp", report.toString()))
            try {
                await { Files.exists(report) } shouldBe true
                val made = Path.of(Files.readString(report))
                if (isWindows) {
                    listOf(dir, made).forEach { path ->
                        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                        view.acl.single().principal() shouldBe Files.getOwner(path)
                    }
                } else {
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)) shouldBe "rwx------"
                }
            } finally {
                ImportWorkerSupervisor.kill(process)
                WorkerTempDir.deleteRecursively(base)
            }
        }
    })
