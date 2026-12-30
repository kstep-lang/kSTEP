package dev.kstep.cli

import dev.kstep.mcp.ConfigurationReadRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** The child process behind `read_configuration` (ADR-0240): command line, verdicts, bounds; stand-in processes. */
class McpConfigurationDataReaderTest :
    StringSpec({
        fun child(
            vararg childArgs: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ): (Long, Int) -> ImportWorkerSupervisor =
            { timeout, stdout ->
                ImportWorkerSupervisor(
                    timeout,
                    maxStdoutBytes = stdout,
                    start = { command ->
                        seen += command
                        ProcessBuilder(
                            listOf(
                                ImportWorkerLaunch.javaExecutable(),
                                "-Xmx64m",
                                "-cp",
                                System.getProperty("java.class.path"),
                                FakeScriptChild::class.java.name,
                            ) + childArgs,
                        ).start()
                    },
                )
            }

        fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        fun lines(
            vararg text: String,
            seen: MutableList<List<String>> = mutableListOf(),
        ) = child("lines", *text.map(::b64).toTypedArray(), seen = seen)

        val request = ConfigurationReadRequest(Path.of("/w/a.step"))

        "a regular answer is passed through" {
            val ok = """{"status":"success","command":"configuration"}"""
            val r = McpConfigurationDataReader(30_000, supervisorFactory = lines(ok)).read(request)
            r.json!!["status"]!!.jsonPrimitive.content shouldBe "success"
        }

        "the child runs the configuration worker with exactly the path" {
            val seen = mutableListOf<List<String>>()
            McpConfigurationDataReader(30_000, supervisorFactory = lines("""{"status":"success"}""", seen = seen))
                .read(request)
            val command = seen.single()
            command shouldContain ConfigurationWorker.MAIN_CLASS
            command.last() shouldBe request.stepPath.toString()
            command shouldContain "-XX:+ExitOnOutOfMemoryError"
        }

        "garbage on stdout is read_failed" {
            val r = McpConfigurationDataReader(30_000, supervisorFactory = lines("not json")).read(request)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
        }

        "a crash exit is a read failure that names no file" {
            val r =
                McpConfigurationDataReader(30_000, supervisorFactory = child("exit", "134", b64("boom")))
                    .read(request)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
            r.json!!["message"]!!
                .jsonPrimitive.content
                .contains("/w/") shouldBe false
        }

        "a child that outlives the timeout is limit_exceeded".config(timeout = 60.seconds) {
            val r = McpConfigurationDataReader(400, supervisorFactory = child("sleep")).read(request)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "output beyond the bound is limit_exceeded".config(timeout = 60.seconds) {
            val r =
                McpConfigurationDataReader(30_000, maxStdoutBytes = 1024, supervisorFactory = child("flood", "100000"))
                    .read(request)
            r.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "the worker accepts one plain path only" {
            ConfigurationWorker.parse(listOf("a.step")) shouldBe "a.step"
            ConfigurationWorker.parse(emptyList()) shouldBe null
            ConfigurationWorker.parse(listOf("a.step", "b.step")) shouldBe null
            ConfigurationWorker.parse(listOf("--evil")) shouldBe null
        }
    })
