package dev.kstep.desktop.aiwire

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.ai.extract.Diagnostic
import dev.kstep.desktop.ai.keys.KeySource
import dev.kstep.desktop.ai.keys.NoKeychainBackend
import dev.kstep.desktop.ai.keys.SessionKeyStore
import dev.kstep.desktop.ai.llm.LlmClient
import dev.kstep.desktop.ai.llm.LlmReply
import dev.kstep.desktop.ai.llm.LlmRequest
import dev.kstep.desktop.ai.repair.CandidateCompiler
import dev.kstep.desktop.ai.repair.CompileOutcome
import dev.kstep.desktop.ai.repair.RepairState
import dev.kstep.desktop.ai.settings.SettingsStore
import dev.kstep.desktop.recent.PromptHistoryStore
import dev.kstep.desktop.run.RunResult
import dev.kstep.desktop.run.WorkerRunner
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// Invented data (ADR-0205). The number and the texts are unusual on purpose, so that a leak is found by text search.
private const val VALUE = "91.6875"
private val SECRETS = listOf(VALUE, VALUE.replace('.', ','), "LEAKBY", "LEAKPLACE", "LEAKDOC", "LEAKLICENSEE")

private const val SKELETON =
    """{"schema":"rule-skeleton/0","id":"demo-skel","edition":"2026-03","title":"invented","coverage":"invented",""" +
        """"validFrom":"2026-03-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[{"id":"demo-holes",""" +
        """"keys":["size"],"columns":[{"id":"diameter","unit":"mm"}],"rows":[["A1"]]}]}"""

private val VALUES =
    """{"schema":"rule-values/0","skeleton":{"id":"demo-skel","edition":"2026-03"},""" +
        """"source":{"document":"LEAKDOC","licensee":"LEAKLICENSEE"},"tables":[{"id":"demo-holes","keys":["size"],""" +
        """"columns":[{"id":"diameter","unit":"mm"}],"cells":[{"row":["A1"],"column":"diameter",""" +
        """"status":"verified","value":$VALUE,""" +
        """"origin":{"place":"LEAKPLACE","by":"LEAKBY one","on":"2026-03-02","method":"typed"},""" +
        """"verification":{"by":"LEAKBY two","on":"2026-03-03","method":"double-entry"}}]}]}"""

private fun candidate(
    file: String,
    body: String,
) = "stepFile(fileName = \"v.step\") {\n" +
    "standards(\"DE\", \"machinery\") {\nuse(\"demo-skel\", \"2026-03\", \"$file\")\n}\n$body\n}\n"

private val LOOKUP =
    """val d = standard("demo-skel", "demo-holes", "size" to "A1", column = "diameter", unit = "mm").value"""

/**
 * ADR-0211: the AI flow of the desktop with a values file next to the script. The candidates are compiled by the real
 * render worker; neither a request to the model nor the error list of a run may show anything of the values file.
 */
class AiValueLeakTest :
    StringSpec({
        "no request to the model and no error of a run shows the values file".config(timeout = 300.seconds) {
            val dir = TestSupport.newDir()
            val project = Files.createDirectories(dir.resolve("project"))
            val session = Files.createDirectories(dir.resolve("session"))
            Files.writeString(project.resolve("demo.kstep-skeleton.json"), SKELETON)
            Files.writeString(project.resolve("demo.kstep-values.json"), VALUES)

            val candidates =
                listOf(
                    candidate("demo.kstep-skeleton.json", "$LOOKUP\nprintln(d)"),
                    candidate("demo.kstep-values.json", ""),
                    candidate("demo.kstep-skeleton.json", "try { $LOOKUP } catch (e: Exception) { error(\"x \" + e) }"),
                    candidate("demo.kstep-skeleton.json", "$LOOKUP\nerror(\"d=\" + d)"),
                )
            val requests = CopyOnWriteArrayList<LlmRequest>()
            val llm =
                object : LlmClient {
                    override suspend fun complete(request: LlmRequest): LlmReply {
                        requests += request
                        val answer = candidates[(requests.size - 1).coerceAtMost(candidates.lastIndex)]
                        return LlmReply.Text("```kotlin\n$answer```", 50)
                    }
                }
            val errors = CopyOnWriteArrayList<String>()
            val runner = WorkerRunner(session)
            val count = AtomicInteger()
            val compiler =
                CandidateCompiler { script, onStarted ->
                    val n = count.incrementAndGet()
                    val file = TestSupport.script(project, "candidate-$n", script)
                    when (val result = runner.run(file, n.toLong(), onStarted)) {
                        is RunResult.Failure -> {
                            errors += result.errors.map { it.toString() }
                            CompileOutcome.Errors(
                                result.errors.map { Diagnostic(it.code, it.line, it.column, it.message) },
                            )
                        }
                        else -> CompileOutcome.Ok
                    }
                }
            val keys = SessionKeyStore()
            val controller =
                AiController(
                    SettingsStore(dir),
                    NoKeychainBackend,
                    keys,
                    env = { null },
                    compiler = compiler,
                    clientFactory = { _, _ -> llm },
                    historyStore = PromptHistoryStore(dir),
                )
            try {
                controller.saveKey("sk-test".toCharArray(), KeySource.SESSION)
                TestSupport.await(30_000) { controller.ui.value.keyStatus == KeyStatus.PRESENT } shouldBe true
                controller.grantConsent()
                controller.generate("use the standard hole", "", false)
                TestSupport.await(240_000) {
                    controller.repair.value.let { it is RepairState.Proposal || it is RepairState.Failed }
                } shouldBe true

                requests.size shouldBeGreaterThanOrEqual 2
                errors.shouldNotBeEmpty()
                // Control: the errors of the run really reached the model.
                requests.flatMap { it.messages }.joinToString { it.text } shouldContain "KSTEP-N-015"
                val shown =
                    requests.map { request -> request.system + request.messages.joinToString { it.text } } + errors
                for (text in shown) for (secret in SECRETS) text shouldNotContain secret
            } finally {
                controller.close()
                dir.toFile().deleteRecursively()
            }
        }
    })
