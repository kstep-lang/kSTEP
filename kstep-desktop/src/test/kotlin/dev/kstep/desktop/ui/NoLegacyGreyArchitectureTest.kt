package dev.kstep.desktop.ui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * The failing grey #8A8A8A (ADR-0189 D3) must not come back as a text colour: secondary text goes through
 * [secondaryText] / `DIM`, which is measured by [SecondaryTextContrastTest].
 */
class NoLegacyGreyArchitectureTest :
    StringSpec({
        val root =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin") }
                .first { Files.isDirectory(it) }

        "no desktop source defines or uses the grey 0xFF8A8A8A".config(timeout = 30.seconds) {
            val offenders =
                Files.walk(root).use { stream ->
                    stream
                        .filter { it.toString().endsWith(".kt") }
                        .filter { Files.readString(it).contains("0xFF8A8A8A", ignoreCase = true) }
                        .map { root.relativize(it).toString() }
                        .toList()
                }
            withClue("use secondaryText(dark) or DIM instead") { offenders.shouldBeEmpty() }
        }

        "no panel declares its own LABEL grey" {
            val offenders =
                Files.walk(root).use { stream ->
                    stream
                        .filter { it.toString().endsWith(".kt") }
                        .filter { Regex("""\bval LABEL\b""").containsMatchIn(Files.readString(it)) }
                        .map { root.relativize(it).toString() }
                        .toList()
                }
            offenders.shouldBeEmpty()
        }
    })
