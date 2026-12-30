package dev.kstep.geometry

import dev.kstep.geometry.StepContainerException.Reason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private val STEP =
    (
        "ISO-10303-21;\nHEADER;\nENDSEC;\nDATA;\n" +
            (1..200).joinToString("\n") { "#$it=CARTESIAN_POINT('',(0.,0.,$it.));" } +
            "\nENDSEC;\nEND-ISO-10303-21;\n"
    ).toByteArray()

private fun zipOf(
    vararg entries: Pair<String, ByteArray>,
    stored: Boolean = false,
): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((name, content) in entries) {
            val entry = ZipEntry(name)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = content.size.toLong()
                entry.compressedSize = content.size.toLong()
                entry.crc = CRC32().apply { update(content) }.value
            }
            zip.putNextEntry(entry)
            zip.write(content)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

private fun gzipOf(
    content: ByteArray,
    name: String? = null,
): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(content) }
    val plain = out.toByteArray()
    if (name == null) return plain
    val header = plain.copyOfRange(0, 10).also { it[3] = 8 }
    return header + name.toByteArray(Charsets.ISO_8859_1) + 0 + plain.copyOfRange(10, plain.size)
}

private fun le16(
    data: ByteArray,
    at: Int,
    value: Int,
) {
    data[at] = value.toByte()
    data[at + 1] = (value shr 8).toByte()
}

private fun le32(
    data: ByteArray,
    at: Int,
    value: Long,
) {
    le16(data, at, value.toInt())
    le16(data, at + 2, (value shr 16).toInt())
}

private fun centralOffset(zip: ByteArray): Int =
    (zip.size - 22 downTo 0).first {
        zip[it] == 'P'.code.toByte() &&
            zip[it + 1] == 'K'.code.toByte() &&
            zip[it + 2] == 1.toByte()
    }

private fun endOffset(zip: ByteArray): Int = zip.size - 22

private fun reasonOf(
    data: ByteArray,
    maxBytes: Long = StepImportLimits.MAX_FILE_BYTES,
): Reason = shouldThrow<StepContainerException> { StepContainer.decompress(data, maxBytes) }.reason

/** A zero stream of [size] bytes, produced on the fly. */
private fun zeros(size: Long): InputStream =
    object : InputStream() {
        private var left = size

        override fun read(): Int = if (left-- > 0) 0 else -1

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (left <= 0) return -1
            val n = minOf(len.toLong(), left).toInt()
            b.fill(0, off, off + n)
            left -= n
            return n
        }
    }

class StepContainerTest :
    StringSpec({
        "endings are recognised in any case" {
            listOf("a.stpz", "a.stpZ", "A.STPZ").forEach { StepContainer.isCompressedName(it).shouldBeTrue() }
            StepContainer.isCompressedName("a.stp").shouldBeFalse()
            StepContainer.isCompressedName("a.stpz.stp").shouldBeFalse()
            listOf("a.step", "a.STP", "a.stpZ").forEach { StepContainer.isStepName(it).shouldBeTrue() }
            StepContainer.isStepName("a.stpx").shouldBeFalse()
        }

        "what compress writes is read back, also by ZipInputStream" {
            val zip = StepContainer.compress(STEP, "/some/folder/part.stpZ")
            StepContainer.decompress(zip) shouldBe STEP
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                val entry = input.nextEntry!!
                entry.name shouldBe "part.stp"
                entry.timeLocal shouldBe LocalDateTime.of(1980, 1, 1, 0, 0, 2)
                input.readBytes() shouldBe STEP
                input.nextEntry shouldBe null
            }
        }

        "the written bytes do not depend on the time zone" {
            val before = TimeZone.getDefault()
            try {
                TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
                val first = StepContainer.compress(STEP, "a.stpz")
                TimeZone.setDefault(TimeZone.getTimeZone("America/Adak"))
                StepContainer.compress(STEP, "a.stpz") shouldBe first
            } finally {
                TimeZone.setDefault(before)
            }
        }

        "the entry name is a plain ASCII file name" {
            StepContainer.entryName("part.stpZ") shouldBe "part.stp"
            StepContainer.entryName("x/y\\my part.v2.stpz") shouldBe "my part.v2.stp"
            listOf("Gehäuse.stpz", "a:b.stpz", "a\u0001.stpz", ".stpz", ".hidden.stpz").forEach {
                StepContainer.entryName(it) shouldBe "model.stp"
            }
        }

        "streaming compress stops when cancelled and leaves the streams open" {
            var closed = false
            val target =
                object : ByteArrayOutputStream() {
                    override fun close() {
                        closed = true
                    }
                }
            StepContainer.compress(ByteArrayInputStream(STEP), target, "a.stpz") { true }.shouldBeFalse()
            target.reset()
            StepContainer.compress(ByteArrayInputStream(STEP), target, "a.stpz").shouldBeTrue()
            closed.shouldBeFalse()
            StepContainer.decompress(target.toByteArray()) shouldBe STEP
        }

        "ZIP deflated, stored, and with sizes in the local header are read" {
            StepContainer.decompress(zipOf("a.stp" to STEP)) shouldBe STEP
            StepContainer.decompress(zipOf("A.STEP" to STEP, stored = true)) shouldBe STEP
            StepContainer.decompress(zipOf("a.p21" to STEP, stored = true)) shouldBe STEP
            // a deflated entry without data descriptor: clear bit 3, fill the local header, drop the descriptor
            val zip = zipOf("a.stp" to STEP)
            val central = centralOffset(zip)
            val patched = zip.copyOfRange(0, central - 16) + zip.copyOfRange(central, zip.size)
            val newCentral = central - 16
            le16(patched, 6, 0x0800)
            le16(patched, newCentral + 8, 0x0800)
            patched.copyInto(patched, 14, newCentral + 16, newCentral + 28)
            le32(patched, endOffset(patched) + 16, newCentral.toLong())
            StepContainer.decompress(patched) shouldBe STEP
        }

        "gzip with and without a stored name is read" {
            StepContainer.decompress(gzipOf(STEP)) shouldBe STEP
            StepContainer.decompress(gzipOf(STEP, "part.stp")) shouldBe STEP
            StepContainer.decompress(gzipOf(STEP, "part")) shouldBe STEP
        }

        "plain text and empty data are rejected" {
            reasonOf(STEP) shouldBe Reason.REJECTED
            reasonOf(ByteArray(0)) shouldBe Reason.REJECTED
            reasonOf(zipOf("a.stp" to ByteArray(0))) shouldBe Reason.REJECTED
            reasonOf(gzipOf(ByteArray(0))) shouldBe Reason.REJECTED
        }

        "a bomb is stopped by the ratio" {
            val zip = ByteArrayOutputStream()
            StepContainer.compress(zeros(40_000_000), zip, "a.stpz")
            reasonOf(zip.toByteArray()) shouldBe Reason.RATIO
            val gzip = ByteArrayOutputStream()
            GZIPOutputStream(gzip).use { zeros(40_000_000).copyTo(it) }
            reasonOf(gzip.toByteArray()) shouldBe Reason.RATIO
        }

        "the size limit counts the decompressed and the compressed bytes" {
            reasonOf(zipOf("a.stp" to STEP), maxBytes = STEP.size - 1L) shouldBe Reason.TOO_LARGE
            reasonOf(zipOf("a.stp" to STEP, stored = true), maxBytes = STEP.size - 1L) shouldBe Reason.TOO_LARGE
            reasonOf(gzipOf(STEP), maxBytes = STEP.size - 1L) shouldBe Reason.TOO_LARGE
            reasonOf(zipOf("a.stp" to STEP), maxBytes = 100) shouldBe Reason.TOO_LARGE
            StepContainer.decompress(zipOf("a.stp" to STEP), STEP.size.toLong()) shouldBe STEP
        }

        "wrong sizes in the headers are rejected" {
            for (stored in listOf(false, true)) {
                for (value in listOf(0L, 1L, STEP.size + 1L, 0x7FFFFFFFL, 0xFFFFFFFEL, 0xFFFFFFFFL)) {
                    for (field in listOf(20, 24)) {
                        val zip = zipOf("a.stp" to STEP, stored = stored)
                        le32(zip, centralOffset(zip) + field, value)
                        withClue("stored=$stored field=$field value=$value") { reasonOf(zip) shouldBe Reason.REJECTED }
                    }
                }
            }
        }

        "names that are not a plain STEP file name are rejected" {
            val names =
                listOf(
                    "../a.stp",
                    "/a.stp",
                    "C:\\a.stp",
                    "a\\b.stp",
                    "dir/a.stp",
                    "a\u0000.stp",
                    "a.txt",
                    "a.stpz",
                    ".a.stp",
                )
            for (name in names) {
                val error = shouldThrow<StepContainerException> { StepContainer.decompress(zipOf(name to STEP)) }
                withClue(name) { error.reason shouldBe Reason.REJECTED }
                error.message.orEmpty() shouldNotContain "a."
            }
            for (name in listOf("../a.stp", "dir/a.stp", "..", ".", "")) {
                withClue("gzip $name") { reasonOf(gzipOf(STEP, name)) shouldBe Reason.REJECTED }
            }
        }

        "archives with other than one entry, differing headers or foreign bytes are rejected" {
            reasonOf(zipOf("a.stp" to STEP, "b.stp" to STEP)) shouldBe Reason.REJECTED
            reasonOf(zipOf()) shouldBe Reason.REJECTED

            val two = zipOf("a.stp" to STEP, "b.stp" to STEP)
            le16(two, endOffset(two) + 8, 1)
            le16(two, endOffset(two) + 10, 1)
            reasonOf(two) shouldBe Reason.REJECTED

            val otherName = zipOf("a.stp" to STEP)
            otherName[30] = 'b'.code.toByte()
            reasonOf(otherName) shouldBe Reason.REJECTED

            val good = zipOf("a.stp" to STEP)
            reasonOf(byteArrayOf(0) + good) shouldBe Reason.REJECTED
            reasonOf(good + 0) shouldBe Reason.REJECTED
            reasonOf(gzipOf(STEP) + 0) shouldBe Reason.REJECTED
            reasonOf(gzipOf(STEP) + gzipOf(STEP)) shouldBe Reason.REJECTED
        }

        "encryption, unknown methods and ZIP64 are rejected" {
            for (bit in listOf(0, 6, 13)) {
                val zip = zipOf("a.stp" to STEP)
                val central = centralOffset(zip)
                le16(zip, central + 8, 0x0808 or (1 shl bit))
                le16(zip, 6, 0x0808 or (1 shl bit))
                withClue("bit $bit") { reasonOf(zip) shouldBe Reason.REJECTED }
            }
            for (method in listOf(12, 99)) {
                val zip = zipOf("a.stp" to STEP)
                le16(zip, centralOffset(zip) + 10, method)
                le16(zip, 8, method)
                withClue("method $method") { reasonOf(zip) shouldBe Reason.REJECTED }
            }
            val zip64 = zipOf("a.stp" to STEP)
            le32(zip64, endOffset(zip64) + 16, 0xFFFFFFFFL)
            reasonOf(zip64) shouldBe Reason.REJECTED
        }

        "a wrong CRC or length in the gzip trailer is rejected" {
            for (back in listOf(8, 4)) {
                val gzip = gzipOf(STEP)
                gzip[gzip.size - back] = (gzip[gzip.size - back] + 1).toByte()
                reasonOf(gzip) shouldBe Reason.REJECTED
            }
        }

        "a compressed file inside a compressed file is rejected" {
            reasonOf(zipOf("a.stp" to zipOf("a.stp" to STEP))) shouldBe Reason.REJECTED
            reasonOf(zipOf("a.stp" to gzipOf(STEP))) shouldBe Reason.REJECTED
            reasonOf(gzipOf(gzipOf(STEP))) shouldBe Reason.REJECTED
        }

        "every truncation is rejected" {
            val small = STEP.copyOfRange(0, 120)
            for (whole in listOf(
                zipOf("a.stp" to small),
                zipOf("a.stp" to small, stored = true),
                gzipOf(small, "a.stp"),
            )) {
                for (length in 0 until whole.size) {
                    withClue("length $length of ${whole.size}") {
                        reasonOf(whole.copyOf(length)) shouldBe
                            Reason.REJECTED
                    }
                }
            }
        }

        "every flipped byte is rejected or leaves the content as it was" {
            val small = STEP.copyOfRange(0, 120)
            for (whole in listOf(
                zipOf("a.stp" to small),
                zipOf("a.stp" to small, stored = true),
                gzipOf(small, "a.stp"),
            )) {
                for (at in whole.indices) {
                    for (mask in listOf(0x01, 0x80, 0xFF)) {
                        val damaged = whole.copyOf().also { it[at] = (it[at].toInt() xor mask).toByte() }
                        val content =
                            try {
                                StepContainer.decompress(damaged)
                            } catch (e: StepContainerException) {
                                e.reason shouldBeIn Reason.entries
                                continue
                            }
                        withClue("byte $at mask $mask") { content shouldBe small }
                    }
                }
            }
        }
    })
