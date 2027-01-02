package dev.kstep.cli

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private fun roundTrip(args: List<String>): List<String>? =
    WorkerArguments.decode(WorkerArguments.encode(args).toTypedArray())?.toList()

private fun decode(vararg args: String) = WorkerArguments.decode(arrayOf(*args))

class WorkerArgumentsTest :
    StringSpec({
        "ASCII arguments travel unchanged" {
            val args = listOf("a.step", "--output", "json", "", "with space", "*")
            WorkerArguments.encode(args) shouldBe args
            roundTrip(args) shouldBe args
            WorkerArguments.encode(emptyList()) shouldBe emptyList()
        }

        "anything else travels as ASCII and comes back exactly" {
            val args = listOf("\u90E8\u54C1.step", "", "\uD840\uDC00", "lone\uD840", "\uDC00", "\u0101", "plain")
            val encoded = WorkerArguments.encode(args)
            encoded.size shouldBe 2
            encoded.joinToString("").all { it.code < 128 } shouldBe true
            roundTrip(args) shouldBe args
        }

        "a first argument that looks like the flag is encoded, so it cannot be misread" {
            val args = listOf(WorkerArguments.FLAG, "x")
            roundTrip(args) shouldBe args
        }

        "an invalid encoded form is refused" {
            decode(WorkerArguments.FLAG).shouldBeNull()
            decode(WorkerArguments.FLAG, "YQA", "YQA").shouldBeNull()
            decode(WorkerArguments.FLAG, "Y Q").shouldBeNull()
            decode(WorkerArguments.FLAG, "YQA=").shouldBeNull()
            decode(WorkerArguments.FLAG, "+/8A").shouldBeNull()
            decode(WorkerArguments.FLAG, "YQ").shouldBeNull() // one byte
            decode(WorkerArguments.FLAG, "Y").shouldBeNull()
            decode(WorkerArguments.FLAG, "A".repeat(WorkerArguments.MAX_ENCODED_LENGTH + 4)).shouldBeNull()
        }

        "arguments that do not fit a command line are refused" {
            shouldThrow<WorkerArgumentsTooLongException> { WorkerArguments.encode(listOf("\u4E2D".repeat(20_000))) }
            shouldThrow<WorkerArgumentsTooLongException> { WorkerArguments.encode(List(100) { "\u4E2D".repeat(100) }) }
            shouldThrow<WorkerArgumentsTooLongException> { WorkerArguments.encode(listOf("\u4E2D".repeat(1_000_000))) }
        }

        "the supervisor reports too long arguments as a start failure" {
            val outcome =
                ImportWorkerSupervisor(1_000).runWith {
                    ImportWorkerLaunch.command(listOf("\u4E2D".repeat(20_000)), 1_000, tmpDir = it)
                }
            (outcome as WorkerOutcome.StartFailed).reason shouldBe "the arguments of the worker process are too long"
        }
    })
