package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

/** A print job is approved by a person at a terminal: no agent interface may reach it (ADR-0222). */
class PrintJobMcpArchitectureTest :
    StringSpec({
        "no MCP, desktop or AI source mentions print jobs" {
            val mcpOfCli =
                File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.startsWith("Mcp") }.toList()
            (mcpOfCli.size > 5) shouldBe true
            val others =
                listOf("kstep-mcp", "kstep-desktop", "kstep-desktop-ai").flatMap { module ->
                    val root = File("../$module/src/main")
                    root.isDirectory shouldBe true
                    root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
                }
            val forbidden = Regex("print-job|PrintJob|approvePrintJob")
            (mcpOfCli + others)
                .filter { forbidden.containsMatchIn(it.readText()) }
                .map { it.name }
                .shouldBeEmpty()
        }
    })
