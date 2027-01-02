package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.occt.OcctBridge
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

private const val SCHEMA = "AP242DIS"

/** One of the four native functions that write a STEP file. Returns the IFSelect_ReturnStatus (1 = done). */
private class NativeWriter(
    val name: String,
    val write: (handle: Long, path: String, schema: String) -> Int,
)

private val WRITERS =
    listOf(
        NativeWriter("nativeWriteStep") { handle, path, schema ->
            OcctBridge.nativeWriteStep(handle, path, schema)
        },
        NativeWriter("nativeWriteStepStyled") { handle, path, schema ->
            OcctBridge.nativeWriteStepStyled(
                handle,
                path,
                schema,
                null,
                null,
                IntArray(0),
                DoubleArray(0),
                arrayOfNulls(0),
                IntArray(0),
                DoubleArray(0),
            )
        },
        NativeWriter("nativeWriteStepFaceNumbers") { handle, path, schema ->
            OcctBridge.nativeWriteStepFaceNumbers(handle, path, schema, intArrayOf(0))[0]
        },
        NativeWriter("nativeWriteStepStyledFaceNumbers") { handle, path, schema ->
            OcctBridge.nativeWriteStepStyledFaceNumbers(
                handle,
                path,
                schema,
                null,
                null,
                IntArray(0),
                DoubleArray(0),
                arrayOfNulls(0),
                IntArray(0),
                DoubleArray(0),
                intArrayOf(0),
            )[0]
        },
    )

/**
 * The native write paths take Java strings and must hand OCCT real UTF-8 (ADR-0244): `GetStringUTFChars` gives
 * "modified UTF-8", which writes a character outside the BMP as two surrogate halves.
 */
class OcctStepFilePathTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun withBox(block: (Long) -> Unit) {
            val handle = OcctBridge.nativeMakeBox(1.0, 2.0, 3.0)
            try {
                block(handle)
            } finally {
                OcctBridge.nativeReleaseShape(handle)
            }
        }

        // Names as \u escapes: BMP (CJK and a macron letter) and U+20000, a character outside the BMP.
        val names = listOf("\u90E8\u54C1-\u0101.step", "\uD840\uDC00.step")

        for (writer in WRITERS) {
            for (fileName in names) {
                val label = fileName.codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }
                "${writer.name} writes the file with exactly this name: $label".config(enabled = available) {
                    val dir = Files.createTempDirectory("kstep-path-")
                    try {
                        val target: Path = dir.resolve(fileName)
                        withBox { handle -> writer.write(handle, target.toString(), SCHEMA) shouldBe 1 }
                        Files.isRegularFile(target) shouldBe true
                        Files.size(target) shouldNotBe 0L
                        Files.list(dir).use { it.count() } shouldBe 1L
                    } finally {
                        dir.toFile().deleteRecursively()
                    }
                }
            }

            for ((what, bad) in listOf(
                "an unpaired high surrogate" to "a\uD840b",
                "an unpaired low surrogate" to "a\uDC00b",
                "a surrogate at the end" to "ab\uD840",
                "a NUL character" to "a\u0000b",
            )) {
                "${writer.name} refuses a path with $what and the JVM lives on".config(enabled = available) {
                    val dir = Files.createTempDirectory("kstep-path-")
                    try {
                        val path = dir.toString() + "/" + bad + ".step"
                        withBox { handle ->
                            val failure =
                                shouldThrow<IllegalArgumentException> { writer.write(handle, path, SCHEMA) }
                            failure.message.orEmpty() shouldNotContain dir.toString()
                            shouldThrow<IllegalArgumentException> {
                                writer.write(handle, dir.resolve("ok.step").toString(), bad)
                            }
                            writer.write(handle, dir.resolve("after.step").toString(), SCHEMA) shouldBe 1
                        }
                        Files.list(dir).use { it.count() } shouldBe 1L
                    } finally {
                        dir.toFile().deleteRecursively()
                    }
                }
            }
        }
    })
