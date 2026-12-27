package dev.kstep.tests

import io.github.oshai.kotlinlogging.KotlinLogging
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files

private val logger = KotlinLogging.logger {}

/**
 * What a child JVM receives when a command line argument is not representable in its platform encoding (ADR-0217, the
 * open `outside WinAnsi` failure on Windows). Runs everywhere, without a skip: the expectation follows the encoding the
 * child reports.
 */
class ChildProcessArgumentEncodingTest :
    StringSpec({
        "a child JVM receives a non ANSI argument exactly when its platform encoding can represent it" {
            val workDir = Files.createTempDirectory("kstep-argument-encoding").toFile()
            try {
                val result =
                    CliProcessRunner(File(workDir, "run"))
                        .run("\u4E2D", "\u00E4", mainClass = "dev.kstep.tests.ArgumentEchoMain")
                val output = result.stdout + result.stderr
                logger.info { "child argument encoding: ${output.replace('\n', ' ')}" }
                withClue(output) {
                    result.exitCode shouldBe 0
                    val lines = result.stdout.lines().map { it.trim() }
                    val encoding = lines.first { it.startsWith("encoding=") }.removePrefix("encoding=")
                    val first = lines.first { it.startsWith("arg=") }.removePrefix("arg=")
                    if (Charset.forName(encoding).newEncoder().canEncode('\u4E2D')) {
                        first shouldBe "U+4E2D"
                    } else {
                        first shouldNotBe "U+4E2D"
                    }
                }
            } finally {
                workDir.deleteRecursively()
            }
        }
    })
