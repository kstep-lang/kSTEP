package dev.kstep.desktop.export

import dev.kstep.desktop.TestSupport
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class ExportOutputValidatorTest :
    StringSpec({
        fun check(
            format: ExportFormat,
            bytes: ByteArray,
            max: Long = ExportOutputValidator.DEFAULT_MAX_BYTES,
        ): ValidationResult {
            val dir = TestSupport.newDir()
            try {
                val file = Files.write(dir.resolve("out"), bytes)
                return ExportOutputValidator.validate(file, format, max)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        fun binaryStl(triangles: Int): ByteArray {
            val body = ByteArray(84 + 50 * triangles)
            ByteBuffer.wrap(body, 80, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(triangles)
            return body
        }

        "STEP needs the Part 21 magic, a byte order mark and leading blanks are allowed" {
            check(ExportFormat.STEP, "ISO-10303-21;\nHEADER;".toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(
                ExportFormat.STEP,
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  ISO-10303-21;".toByteArray(),
            ).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.STEP, "hello world".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "GLB needs the glTF magic" {
            check(ExportFormat.GLB, "glTF....".toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.GLB, "PK\u0003\u0004".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "3MF needs the zip magic" {
            check(ExportFormat.THREE_MF, byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0))
                .shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.THREE_MF, "glTF".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "binary STL needs a matching triangle count, ASCII STL starts with solid" {
            check(ExportFormat.STL, binaryStl(3)).shouldBeInstanceOf<ValidationResult.Ok>()
            val wrong = binaryStl(3).also { ByteBuffer.wrap(it, 80, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(99) }
            check(ExportFormat.STL, wrong).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(
                ExportFormat.STL,
                "  solid cube\nendsolid cube\n".toByteArray(),
            ).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.STL, "garbage".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "an empty file and a file over the cap are refused" {
            check(ExportFormat.STEP, ByteArray(0)).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.STEP, "ISO-10303-21;".toByteArray() + ByteArray(100), max = 50)
                .shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "a missing file and a symbolic link are refused" {
            val dir = TestSupport.newDir()
            try {
                ExportOutputValidator
                    .validate(dir.resolve("none"), ExportFormat.STEP)
                    .shouldBeInstanceOf<ValidationResult.Invalid>()
                val real = Files.write(dir.resolve("real"), "ISO-10303-21;".toByteArray())
                try {
                    val link = Files.createSymbolicLink(dir.resolve("link"), real)
                    ExportOutputValidator
                        .validate(
                            link,
                            ExportFormat.STEP,
                        ).shouldBeInstanceOf<ValidationResult.Invalid>()
                } catch (_: UnsupportedOperationException) {
                    // no links on this platform
                } catch (_: IOException) {
                    // no permission for links
                }
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the size of a valid file is reported" {
            (check(ExportFormat.GLB, "glTF".toByteArray() + ByteArray(10)) as ValidationResult.Ok).bytes shouldBe 14L
        }

        fun dxf(eol: String = "\r\n") = "0${eol}SECTION${eol}2${eol}ENTITIES${eol}0${eol}ENDSEC${eol}0${eol}EOF$eol"

        "a DXF needs SECTION at the start and EOF at the end, with CRLF or LF" {
            check(ExportFormat.DXF, dxf().toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.DXF, dxf("\n").toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.DXF, ("  \n" + dxf()).toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
        }

        "a DXF without EOF, STEP bytes in a DXF and an empty file are invalid" {
            check(ExportFormat.DXF, dxf().removeSuffix("0\r\nEOF\r\n").toByteArray())
                .shouldBeInstanceOf<ValidationResult.Invalid>()
            check(
                ExportFormat.DXF,
                "ISO-10303-21;\nHEADER;".toByteArray(),
            ).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.DXF, ByteArray(0)).shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        "a long DXF is judged by its tail, not only its head" {
            val body = "0\r\nSECTION\r\n" + "999\r\n" + "x".repeat(2000) + "\r\n0\r\nENDSEC\r\n0\r\nEOF\r\n"
            check(ExportFormat.DXF, body.toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.DXF, body.removeSuffix("EOF\r\n").toByteArray())
                .shouldBeInstanceOf<ValidationResult.Invalid>()
        }

        val svgBody = "<svg xmlns=\"http://www.w3.org/2000/svg\" version=\"1.1\"></svg>"

        "an SVG may have an XML prolog and a byte order mark" {
            check(ExportFormat.SVG, svgBody.toByteArray()).shouldBeInstanceOf<ValidationResult.Ok>()
            check(ExportFormat.SVG, ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$svgBody").toByteArray())
                .shouldBeInstanceOf<ValidationResult.Ok>()
            check(
                ExportFormat.SVG,
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  $svgBody".toByteArray(),
            ).shouldBeInstanceOf<ValidationResult.Ok>()
        }

        "an HTML page, a DOCTYPE or a late svg tag is not an SVG" {
            check(ExportFormat.SVG, "<html><body><svg></svg></body></html>".toByteArray())
                .shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.SVG, "<!DOCTYPE svg [<!ENTITY x \"y\">]>$svgBody".toByteArray())
                .shouldBeInstanceOf<ValidationResult.Invalid>()
            check(
                ExportFormat.SVG,
                "<!DOCTYPE svg>$svgBody".toByteArray(),
            ).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.SVG, (" ".repeat(600) + svgBody).toByteArray())
                .shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.SVG, "<svgx></svgx>".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
            check(ExportFormat.SVG, "ISO-10303-21;".toByteArray()).shouldBeInstanceOf<ValidationResult.Invalid>()
        }
    })
