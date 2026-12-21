package dev.kstep.cli

import dev.kstep.mcp.PmiReadRequest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** The child process behind `read_pmi` (ADR-0164 wave 6h): command line, verdicts, bounds; stand-in processes, no real file. */
class McpPmiReaderTest :
    StringSpec({
        val request = PmiReadRequest(Path.of("/w/a.step"))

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

        fun exiting(
            code: Int,
            vararg text: String,
        ) = child("exit", code.toString(), *text.map(::b64).toTypedArray())

        val success =
            """{"status":"success","command":"pmi","pmi":{"status":"read","items":[],"unrecognised":0,"truncated":false}}"""

        "a regular pmi document of the worker is passed through" {
            val response = McpPmiReader(30_000, supervisorFactory = lines(success)).read(request)
            response.json!!["status"]!!.jsonPrimitive.content shouldBe "success"
            response.json!!["pmi"]!!
                .jsonObject["status"]!!
                .jsonPrimitive.content shouldBe "read"
        }

        "the child runs the PMI worker with exactly the path as its argument" {
            val seen = mutableListOf<List<String>>()
            McpPmiReader(30_000, supervisorFactory = lines(success, seen = seen)).read(request)
            val command = seen.single()
            command shouldContain PmiReadWorker.MAIN_CLASS
            command.last() shouldBe request.stepPath.toString()
            command shouldContain "-Xmx${ImportWorkerLaunch.WORKER_MAX_HEAP}"
            command shouldContain "-XX:+ExitOnOutOfMemoryError"
            command.indexOf(PmiReadWorker.MAIN_CLASS) shouldBe command.size - 2
        }

        "an error document with exit 1 is passed through" {
            val error =
                """{"status":"error","command":"pmi","errorKind":"not_step","code":"KSTEP-I-007","message":"no"}"""
            val response = McpPmiReader(30_000, supervisorFactory = exiting(1, error)).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "not_step"
        }

        "a document of another command is no regular end" {
            val other = success.replace("\"pmi\",", "\"import\",")
            val response = McpPmiReader(30_000, supervisorFactory = lines(other)).read(request)
            response.json!!["status"]!!.jsonPrimitive.content shouldBe "error"
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
        }

        "garbage on stdout is read_failed" {
            val response = McpPmiReader(30_000, supervisorFactory = lines("not json")).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
        }

        "an out-of-memory end of the worker is limit_exceeded" {
            val response =
                McpPmiReader(
                    30_000,
                    supervisorFactory = exiting(3, "Terminating due to java.lang.OutOfMemoryError: Java heap space"),
                ).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "a crash exit is read_failed and the message names no file" {
            val response = McpPmiReader(30_000, supervisorFactory = exiting(134, "boom")).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "read_failed"
            response.json!!["message"]!!.jsonPrimitive.content shouldContain "terminated abnormally"
        }

        "a child that outlives the timeout is killed and reported as limit_exceeded".config(timeout = 60.seconds) {
            val response = McpPmiReader(400, supervisorFactory = child("sleep")).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "a child that prints more than the bound is stopped and reported as limit_exceeded".config(
            timeout = 60.seconds,
        ) {
            val response =
                McpPmiReader(
                    30_000,
                    maxStdoutBytes = 1024,
                    supervisorFactory = child("flood", "3000000"),
                ).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "limit_exceeded"
        }

        "a worker that cannot start is io_error" {
            val response =
                McpPmiReader(
                    30_000,
                    supervisorFactory = { t, s ->
                        ImportWorkerSupervisor(t, maxStdoutBytes = s, start = { throw java.io.IOException("no java") })
                    },
                ).read(request)
            response.json!!["errorKind"]!!.jsonPrimitive.content shouldBe "io_error"
        }
    })
