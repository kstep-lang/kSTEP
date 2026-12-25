package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.time.Duration.Companion.seconds

/** The file that carries the overrides of `set_parameters` to the export worker (ADR-0193). */
class ParameterFileTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-parameter-file").toRealPath()
        var counter = 0

        fun folder(): Path = Files.createDirectory(root.resolve("d${counter++}"))

        fun readText(text: String): Map<String, Double>? =
            ParameterFile.read(Files.writeString(folder().resolve("p.json"), text))

        "512 keys of 265 characters with odd characters come back unchanged".config(timeout = 60.seconds) {
            val odd = listOf("\u00e4\u00f6\u00fc", "\"", "\\", "\ud800", "\u2028", "a.b")
            val values =
                (0 until 512).associate { i ->
                    val tail = ".w$i"
                    val key = (odd[i % odd.size] + "x".repeat(265)).take(265 - tail.length) + tail
                    key to i * 1.5e-7
                }
            val path = ParameterFile.write(folder(), values)
            Files.readAllBytes(path).all { it >= 0 } shouldBe true
            (Files.size(path) <= ParameterFile.MAX_BYTES) shouldBe true
            ParameterFile.read(path) shouldBe values
        }

        "extreme finite numbers come back unchanged".config(timeout = 30.seconds) {
            val values = mapOf("a.a" to Double.MAX_VALUE, "a.b" to -Double.MIN_VALUE, "a.c" to -0.0, "a.d" to 1e10)
            ParameterFile.read(ParameterFile.write(folder(), values)) shouldBe values
        }

        "an existing file is never overwritten".config(timeout = 30.seconds) {
            val dir = folder()
            ParameterFile.write(dir, mapOf("a.b" to 1.0))
            runCatching { ParameterFile.write(dir, mapOf("a.b" to 2.0)) }.isFailure shouldBe true
        }

        "anything but a flat object of finite numbers is refused".config(timeout = 30.seconds) {
            for (text in listOf(
                "",
                "not json",
                "[1]",
                "1",
                """{"a.b":"1"}""",
                """{"a.b":true}""",
                """{"a.b":null}""",
                """{"a.b":NaN}""",
                """{"a.b":1e999}""",
                """{"a.b":{"c":1}}""",
                """{"a.b":[1]}""",
                "[".repeat(200_000),
                "{\"a\":".repeat(100_000),
            )) {
                readText(text).shouldBeNull()
            }
            readText("""{"a.{[":1}""") shouldBe mapOf("a.{[" to 1.0)
        }

        "a too large file, a folder and a missing file are refused".config(timeout = 30.seconds) {
            readText("{\"a.b\":1}" + " ".repeat(ParameterFile.MAX_BYTES)).shouldBeNull()
            ParameterFile.read(folder()).shouldBeNull()
            ParameterFile.read(root.resolve("missing.json")).shouldBeNull()
        }

        "a link is refused".config(timeout = 30.seconds) {
            val dir = folder()
            val target = Files.writeString(dir.resolve("real.json"), """{"a.b":1}""")
            val link = dir.resolve("link.json")
            val linked = runCatching { Files.createSymbolicLink(link, target) }.isSuccess
            if (linked) {
                Files.readAttributes(link, BasicFileAttributes::class.java).isRegularFile shouldBe true
                ParameterFile.read(link).shouldBeNull()
            }
        }
    })
