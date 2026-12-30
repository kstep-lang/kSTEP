package dev.kstep.shape.importer

import dev.kstep.geometry.StepContainer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val MINIMAL_HEADER =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((),'2;1');\n" +
        "FILE_NAME('part.step','2026-01-01T00:00:00',('me'),('org'),'pre','CAD Tool','');\n" +
        "FILE_SCHEMA(('AUTOMOTIVE_DESIGN { 1 0 10303 214 1 1 1 1 }'));\nENDSEC;\nDATA;\n"
private const val FOOTER = "ENDSEC;\nEND-ISO-10303-21;\n"

private fun step(data: String): ByteArray = (MINIMAL_HEADER + data + FOOTER).toByteArray(Charsets.ISO_8859_1)

/** OCCT-free coverage of the import input hardening (ADR-0030). */
class StepInputValidationTest :
    StringSpec({
        val dir = File("build/step-input-validation").apply { mkdirs() }

        fun kindOf(block: () -> Unit): StepImportErrorKind = shouldThrow<StepInputException> { block() }.kind

        "a missing file is file_not_found" {
            kindOf { StepInputValidation.readValidated(File(dir, "nope.step").path) } shouldBe
                StepImportErrorKind.FILE_NOT_FOUND
        }

        "a directory is not a regular file" {
            kindOf { StepInputValidation.readValidated(dir.path) } shouldBe StepImportErrorKind.NOT_A_REGULAR_FILE
        }

        "a symbolic link to a valid file is rejected" {
            val target = File(dir, "link-target.step").apply { writeBytes(step("#1=PRODUCT('a','b',\$,());\n")) }
            val link = File(dir, "link.step")
            Files.deleteIfExists(link.toPath())
            val created =
                try {
                    Files.createSymbolicLink(link.toPath(), target.toPath().toAbsolutePath())
                    true
                } catch (e: Exception) {
                    false
                }
            // Creating a link must work on POSIX; a silent skip would let this guard rot unnoticed (ADR-0038).
            if (!System.getProperty("os.name").lowercase().contains("windows")) created shouldBe true
            if (created) {
                kindOf { StepInputValidation.readValidated(link.path) } shouldBe StepImportErrorKind.SYMLINK_REJECTED
            }
        }

        // Windows has no FIFOs (a mkfifo from Git Bash creates a file the JVM cannot see).
        "a FIFO is not a regular file (skipped on Windows)".config(
            enabled = !System.getProperty("os.name").orEmpty().startsWith("Windows"),
        ) {
            val fifo = File(dir, "fifo.step")
            fifo.delete()
            ProcessBuilder("mkfifo", fifo.path).start().waitFor() shouldBe 0
            kindOf { StepInputValidation.readValidated(fifo.path) } shouldBe StepImportErrorKind.NOT_A_REGULAR_FILE
            fifo.delete()
        }

        "an empty file is rejected" {
            val file = File(dir, "empty.step").apply { writeBytes(ByteArray(0)) }
            kindOf { StepInputValidation.readValidated(file.path) } shouldBe StepImportErrorKind.EMPTY_FILE
        }

        "a file above the limit is rejected, at the limit it is accepted" {
            val file = File(dir, "limit.step").apply { writeBytes(ByteArray(100) { 'a'.code.toByte() }) }
            kindOf { StepInputValidation.readValidated(file.path, maxBytes = 99) } shouldBe
                StepImportErrorKind.FILE_TOO_LARGE
            StepInputValidation.readValidated(file.path, maxBytes = 100).size shouldBe 100
        }

        "a sparse file above the default limit is rejected without reading it" {
            val file = File(dir, "sparse.step")
            file.delete()
            RandomAccessFile(file, "rw").use { it.setLength(dev.kstep.geometry.StepImportLimits.MAX_FILE_BYTES + 1) }
            try {
                kindOf { StepInputValidation.readValidated(file.path) } shouldBe StepImportErrorKind.FILE_TOO_LARGE
            } finally {
                file.delete()
            }
        }

        "a NUL byte in the path is an invalid path" {
            kindOf { StepInputValidation.readValidated("a\u0000b.step") } shouldBe StepImportErrorKind.INVALID_PATH
        }

        "an unreadable file (mode 000) is io_error (KSTEP-I-012)".config(
            enabled =
                !System.getProperty("os.name").lowercase().contains("windows") &&
                    System.getProperty("user.name") != "root",
        ) {
            val file = File(dir, "unreadable.step").apply { writeBytes(step("#1=PRODUCT('a','b',\$,());\n")) }
            try {
                file.setReadable(false, false) shouldBe true
                kindOf { StepInputValidation.readValidated(file.path) } shouldBe StepImportErrorKind.IO_ERROR
            } finally {
                file.setReadable(true, false)
                file.delete()
            }
        }

        "DIMENSIONAL_EXPONENTS (a unit entity) is not counted as PMI, DIMENSIONAL_SIZE is" {
            val exponents = StepInputValidation.prescan(step("#1=DIMENSIONAL_EXPONENTS(1.,0.,0.,0.,0.,0.,0.);\n"))
            exponents.ignoredCategories shouldBe emptyMap()
            val size = StepInputValidation.prescan(step("#1=DIMENSIONAL_SIZE(#2,'x');\n"))
            size.ignoredCategories shouldBe mapOf("pmi" to 1)
        }

        "the form tolerance entities are counted as PMI" {
            val data =
                "#1=FLATNESS_TOLERANCE('','',#2,#3);\n#4=CYLINDRICITY_TOLERANCE('','',#2,#3);\n" +
                    "#5=STRAIGHTNESS_TOLERANCE('','',#2,#3);\n"
            StepInputValidation.prescan(step(data)).ignoredCategories shouldBe mapOf("pmi" to 3)
        }

        "the datum system tolerances are counted as PMI, one per keyword occurrence" {
            val simple =
                "#1=PARALLELISM_TOLERANCE('','',#2,#3,(#4));\n#5=PERPENDICULARITY_TOLERANCE('','',#2,#3,(#4));\n"
            StepInputValidation.prescan(step(simple)).ignoredCategories shouldBe mapOf("pmi" to 2)
            // a position is one complex instance of three keywords, so it counts 3
            val position =
                "#1=(GEOMETRIC_TOLERANCE('','',#2,#3) GEOMETRIC_TOLERANCE_WITH_DATUM_REFERENCE((#4)) " +
                    "POSITION_TOLERANCE());\n"
            StepInputValidation.prescan(step(position)).ignoredCategories shouldBe mapOf("pmi" to 3)
        }

        "error messages name only the given path" {
            val e = shouldThrow<StepInputException> { StepInputValidation.readValidated("does/not/exist.step") }
            e.message shouldBe "file not found: does/not/exist.step"
        }

        "non-STEP content is not_step, with hints for STEP-XML and ZIP" {
            kindOf { StepInputValidation.prescan("hello world".toByteArray()) } shouldBe StepImportErrorKind.NOT_STEP
            kindOf {
                StepInputValidation.prescan(
                    byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()),
                )
            } shouldBe
                StepImportErrorKind.NOT_STEP
            shouldThrow<StepInputException> { StepInputValidation.prescan("<?xml version=\"1.0\"?><x/>".toByteArray()) }
                .message!! shouldContain "STEP-XML"
            shouldThrow<StepInputException> {
                StepInputValidation.prescan(
                    byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4),
                )
            }.message!! shouldContain "stpZ"
        }

        "a UTF-8 BOM and leading white space before the header are accepted" {
            val bytes =
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), '\n'.code.toByte(), ' '.code.toByte()) +
                    step("")
            StepInputValidation.prescan(bytes).schemas.size shouldBe 1
        }

        "DOCUMENT_FILE as an entity is rejected as an external reference" {
            val e =
                shouldThrow<StepInputException> {
                    StepInputValidation.prescan(
                        step("#1=DOCUMENT_FILE('x','y',\$,\$,\$,\$);\n"),
                    )
                }
            e.kind shouldBe StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED
        }

        "the other external-reference entities are rejected too, in any letter case" {
            val names =
                listOf(
                    "APPLIED_DOCUMENT_REFERENCE",
                    "product_definition_with_associated_documents",
                    "PDWAD",
                    "apdcrf",
                    "DCMFL",
                    "DCMNT",
                )
            for (name in names) {
                kindOf { StepInputValidation.prescan(step("#1=$name('x');\n")) } shouldBe
                    StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED
            }
        }

        "DOCUMENT_FILE inside a string literal or a comment is not an external reference" {
            val data = "#1=PRODUCT('DOCUMENT_FILE','it''s DOCUMENT_FILE',\$,());\n/* DOCUMENT_FILE */\n"
            StepInputValidation.prescan(step(data)).schemas.size shouldBe 1
        }

        "ignored categories are counted" {
            val data =
                "#1=STYLED_ITEM('',(#2),#3);\n#4=STYLED_ITEM('',(#2),#3);\n" +
                    "#5=PRESENTATION_LAYER_ASSIGNMENT('a','b',(#2));\n" +
                    "#6=GEOMETRIC_TOLERANCE('t','',#7,#8);\n#9=DATUM('d','',#7,.F.,'A');\n"
            StepInputValidation.prescan(step(data)).ignoredCategories shouldBe
                mapOf("colours" to 2, "layers" to 1, "pmi" to 2)
        }

        "header info is extracted" {
            val scan = StepInputValidation.prescan(step(""))
            scan.schemas shouldBe listOf("AUTOMOTIVE_DESIGN { 1 0 10303 214 1 1 1 1 }")
            scan.headerFileName shouldBe "part.step"
            scan.originatingSystem shouldBe "CAD Tool"
        }

        "header strings are truncated and stripped of control characters" {
            val longName = "n".repeat(1000)
            val text =
                MINIMAL_HEADER.replace("'part.step'", "'$longName\u0007x'") + FOOTER
            val scan = StepInputValidation.prescan(text.toByteArray(Charsets.ISO_8859_1))
            scan.headerFileName!!.length shouldBe 256
            scan.headerFileName!! shouldNotContain "\u0007"
        }

        "an apostrophe written as \\X\\27 is read as one in header strings, a literal backslash is not (ADR-0233)" {
            fun fileName(literal: String): String? {
                val text = MINIMAL_HEADER.replace("'part.step'", "'$literal'") + FOOTER
                return StepInputValidation.prescan(text.toByteArray(Charsets.ISO_8859_1)).headerFileName
            }
            fileName("a\\X\\27,b") shouldBe "a',b"
            fileName("a''b\\X\\27)") shouldBe "a'b')"
            // the text `a\X\27` itself: its backslashes are doubled, and the raw form stays as it was
            fileName("a\\\\X\\\\27") shouldBe "a\\\\X\\\\27"
        }

        "a .stpZ file in any case is decompressed, ZIP and gzip (ADR-0241)" {
            val content = step("#1=PRODUCT('a','b',$,());\n")
            val gzip = java.io.ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(content) } }
            listOf("a.stpz", "b.stpZ", "C.STPZ").forEach { name ->
                val file = File(dir, name).apply { writeBytes(StepContainer.compress(content, name)) }
                StepInputValidation.readValidated(file.path) shouldBe content
                file.writeBytes(gzip.toByteArray())
                StepInputValidation.readValidated(file.path) shouldBe content
            }
        }

        "plain text named .stpz and a ZIP named .step are rejected" {
            val content = step("")
            val plain = File(dir, "plain.stpz").apply { writeBytes(content) }
            kindOf { StepInputValidation.readValidated(plain.path) } shouldBe StepImportErrorKind.ARCHIVE_REJECTED
            val zipped = File(dir, "zipped.step").apply { writeBytes(StepContainer.compress(content, "zipped.stpz")) }
            val bytes = StepInputValidation.readValidated(zipped.path)
            val error = shouldThrow<StepInputException> { StepInputValidation.prescan(bytes) }
            error.kind shouldBe StepImportErrorKind.NOT_STEP
            error.message!! shouldContain "must be named .stpZ"
        }

        "the limits apply to the compressed file and to its content, the ratio is limit_exceeded" {
            val content = step("/* " + "x".repeat(5_000) + " */\n")
            val file = File(dir, "size.stpz").apply { writeBytes(StepContainer.compress(content, "size.stpz")) }
            val compressed = file.length()
            kindOf { StepInputValidation.readValidated(file.path, maxBytes = compressed - 1) } shouldBe
                StepImportErrorKind.FILE_TOO_LARGE
            kindOf { StepInputValidation.readValidated(file.path, maxBytes = content.size - 1L) } shouldBe
                StepImportErrorKind.FILE_TOO_LARGE
            StepInputValidation.readValidated(file.path, maxBytes = content.size.toLong()) shouldBe content

            val bomb = File(dir, "bomb.stpz")
            bomb.writeBytes(StepContainer.compress(ByteArray(20_000_000), "bomb.stpz"))
            kindOf { StepInputValidation.readValidated(bomb.path) } shouldBe StepImportErrorKind.LIMIT_EXCEEDED
        }

        "a refused archive is archive_rejected with KSTEP-I-014 and a message without the entry name" {
            val out = java.io.ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("../SECRET-NAME.stp"))
                zip.write(step(""))
            }
            val file = File(dir, "evil.stpz").apply { writeBytes(out.toByteArray()) }
            val error = shouldThrow<StepInputException> { StepInputValidation.readValidated(file.path) }
            error.kind shouldBe StepImportErrorKind.ARCHIVE_REJECTED
            error.kind.code shouldBe "KSTEP-I-014"
            error.kind.jsonKind shouldBe "archive_rejected"
            error.message!! shouldNotContain "SECRET"
            error.message!! shouldContain "evil.stpz"
        }

        "a symbolic link to a .stpz file is rejected" {
            val target = File(dir, "linked.stpz").apply { writeBytes(StepContainer.compress(step(""), "linked.stpz")) }
            val link = File(dir, "link.stpz")
            Files.deleteIfExists(link.toPath())
            val created = runCatching { Files.createSymbolicLink(link.toPath(), target.toPath().toAbsolutePath()) }
            if (!System.getProperty("os.name").lowercase().contains("windows")) created.isSuccess shouldBe true
            if (created.isSuccess) {
                kindOf { StepInputValidation.readValidated(link.path) } shouldBe StepImportErrorKind.SYMLINK_REJECTED
            }
        }
    })
