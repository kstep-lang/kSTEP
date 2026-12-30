package dev.kstep.geometry

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Why a compressed STEP file was not accepted. The message never contains anything read from the file. */
class StepContainerException(
    val reason: Reason,
    message: String,
) : Exception(message) {
    enum class Reason {
        /** Not a ZIP or gzip file of exactly one STEP file, damaged, encrypted, nested or otherwise refused. */
        REJECTED,

        /** The compressed or the decompressed bytes are larger than the limit. */
        TOO_LARGE,

        /** The decompression ratio is above the limit (zip bomb protection). */
        RATIO,
    }
}

/**
 * Compressed STEP files (`.stpZ`, ADR-0241): one Part 21 file in a ZIP archive (written and read) or a gzip stream
 * (read only). Reading works on the complete bytes in memory with a strict parser of its own, because
 * `java.util.zip.ZipInputStream` ignores the central directory and `GZIPInputStream` accepts further members and
 * trailing bytes. No file is created while reading, and a name stored in the archive is only checked, never used
 * as a path.
 */
object StepContainer {
    const val COMPRESSED_SUFFIX: String = ".stpz"

    /** The endings of a STEP file kSTEP reads, lower case; every comparison ignores case. */
    val STEP_SUFFIXES: List<String> = listOf(".step", ".stp", COMPRESSED_SUFFIX)

    fun isCompressedName(name: String): Boolean = name.endsWith(COMPRESSED_SUFFIX, ignoreCase = true)

    fun isStepName(name: String): Boolean = STEP_SUFFIXES.any { name.endsWith(it, ignoreCase = true) }

    /**
     * The content of the compressed file [container] (ZIP or gzip, decided by its first bytes).
     *
     * @throws StepContainerException when it is refused, see [StepContainerException.Reason].
     */
    fun decompress(
        container: ByteArray,
        maxBytes: Long = StepImportLimits.MAX_FILE_BYTES,
        maxRatio: Int = StepImportLimits.MAX_COMPRESSION_RATIO,
    ): ByteArray {
        if (container.size > maxBytes) tooLarge(maxBytes)
        val content =
            when {
                isZip(container) -> unzip(container, maxBytes, maxRatio)
                isGzip(container) -> gunzip(container, maxBytes, maxRatio)
                else -> reject("it is neither a ZIP nor a gzip file")
            }
        if (content.isEmpty()) reject("it contains an empty file")
        if (isZip(content) || isGzip(content)) reject("it contains a further compressed file")
        return content
    }

    /** [content] as a ZIP archive with one entry, named after [outputFileName] (see [entryName]). */
    fun compress(
        content: ByteArray,
        outputFileName: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        compress(ByteArrayInputStream(content), out, outputFileName)
        return out.toByteArray()
    }

    /**
     * Streaming form of [compress]. Returns `false` when [isCancelled] stopped it; [target] then holds an unusable
     * rest. Neither [source] nor [target] is closed.
     */
    fun compress(
        source: InputStream,
        target: OutputStream,
        outputFileName: String,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val keepOpen =
            object : FilterOutputStream(target) {
                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) = out.write(b, off, len)

                override fun close() = flush()
            }
        // close() releases the deflater; it does not close the target
        ZipOutputStream(keepOpen).use { zip ->
            val entry = ZipEntry(entryName(outputFileName))
            // A local time without a time zone, so that the bytes do not depend on where they were written. Two
            // seconds after midnight, because the JDK takes 1980-01-01 00:00:00 for "before 1980" and then adds an
            // extended timestamp in the system time zone.
            entry.setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0, 2))
            zip.putNextEntry(entry)
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                if (isCancelled()) return false
                val n = source.read(buffer)
                if (n < 0) break
                zip.write(buffer, 0, n)
            }
            zip.closeEntry()
        }
        return true
    }

    /**
     * The name inside the archive: the stem of [outputFileName] plus `.stp`, never a path. A stem that is not plain
     * printable ASCII (or is empty or hidden) gives `model.stp`.
     */
    internal fun entryName(outputFileName: String): String {
        val name = outputFileName.substringAfterLast('/').substringAfterLast('\\')
        val stem = name.substringBeforeLast('.')
        val plain =
            stem.isNotEmpty() &&
                !stem.startsWith(".") &&
                stem.all { it.code in PRINTABLE_ASCII && it != ':' }
        return (if (plain) stem else FALLBACK_ENTRY_STEM) + ".stp"
    }

    private fun isZip(b: ByteArray): Boolean =
        b.size >= 4 &&
            b[0] == 'P'.code.toByte() &&
            b[1] == 'K'.code.toByte() &&
            (
                (b[2] == 3.toByte() && b[3] == 4.toByte()) ||
                    (b[2] == 5.toByte() && b[3] == 6.toByte()) ||
                    (b[2] == 7.toByte() && b[3] == 8.toByte())
            )

    private fun isGzip(b: ByteArray): Boolean = b.size >= 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()

    // --- ZIP ---------------------------------------------------------------------------------------------------------

    private fun unzip(
        zip: ByteArray,
        maxBytes: Long,
        maxRatio: Int,
    ): ByteArray {
        val end = findEndOfCentralDirectory(zip)
        if (u16(zip, end + 4) != 0 || u16(zip, end + 6) != 0) reject("multi-disk archives are not accepted")
        if (u16(zip, end + 8) != 1 || u16(zip, end + 10) != 1) reject("the archive must contain exactly one file")
        val directorySize = u32(zip, end + 12)
        val directoryOffset = u32(zip, end + 16)
        if (directorySize == ZIP64_MARKER || directoryOffset == ZIP64_MARKER) reject("ZIP64 is not accepted")
        if (directoryOffset + directorySize != end.toLong() || directorySize < CENTRAL_HEADER_BYTES) damaged()

        val central = directoryOffset.toInt()
        if (u32(zip, central) != CENTRAL_SIGNATURE) damaged()
        val flags = u16(zip, central + 8)
        val method = u16(zip, central + 10)
        val crc = u32(zip, central + 16)
        val compressedSize = u32(zip, central + 20)
        val size = u32(zip, central + 24)
        val nameLength = u16(zip, central + 28)
        val extraLength = u16(zip, central + 30)
        val commentLength = u16(zip, central + 32)
        if (CENTRAL_HEADER_BYTES + nameLength + extraLength + commentLength != directorySize) {
            reject("the archive must contain exactly one file")
        }
        if (u16(zip, central + 34) != 0) reject("multi-disk archives are not accepted")
        val localOffset = u32(zip, central + 42)
        if (compressedSize == ZIP64_MARKER || size == ZIP64_MARKER || localOffset == ZIP64_MARKER) {
            reject("ZIP64 is not accepted")
        }
        if (flags and ENCRYPTION_FLAGS != 0 || method == METHOD_AES) reject("encrypted archives are not accepted")
        if (method != ZipEntry.STORED && method != ZipEntry.DEFLATED) reject("unsupported compression method")
        if (localOffset != 0L) damaged()

        if (directoryOffset < LOCAL_HEADER_BYTES || u32(zip, 0) != LOCAL_SIGNATURE) damaged()
        if (u16(zip, 6) != flags || u16(zip, 8) != method) damaged()
        val localNameLength = u16(zip, 26)
        val dataStart = LOCAL_HEADER_BYTES + localNameLength.toLong() + u16(zip, 28)
        val dataEnd = dataStart + compressedSize
        if (localNameLength != nameLength || dataEnd > directoryOffset) damaged()
        val nameStart = central + CENTRAL_HEADER_BYTES.toInt()
        for (i in 0 until nameLength) if (zip[LOCAL_HEADER_BYTES.toInt() + i] != zip[nameStart + i]) damaged()
        checkName(String(zip, nameStart, nameLength, Charsets.ISO_8859_1), requireStepEnding = true)

        val gap = directoryOffset - dataEnd
        if (flags and DATA_DESCRIPTOR_FLAG == 0) {
            if (u32(zip, 14) != crc || u32(zip, 18) != compressedSize || u32(zip, 22) != size) damaged()
            if (gap != 0L) damaged()
        } else {
            checkDataDescriptor(zip, dataEnd.toInt(), gap, crc, compressedSize, size)
        }

        val content =
            if (method == ZipEntry.STORED) {
                if (compressedSize != size) damaged()
                if (size > maxBytes) tooLarge(maxBytes)
                zip.copyOfRange(dataStart.toInt(), dataEnd.toInt())
            } else {
                val inflated =
                    inflate(zip, dataStart.toInt(), compressedSize.toInt(), compressedSize, maxBytes, maxRatio)
                if (inflated.consumed != compressedSize) damaged()
                inflated.bytes
            }
        if (content.size.toLong() != size || crc32(content) != crc) damaged()
        return content
    }

    /** The only position whose end record reaches exactly to the end of the file; more than one is ambiguous. */
    private fun findEndOfCentralDirectory(zip: ByteArray): Int {
        var found = -1
        var at = zip.size - END_RECORD_BYTES
        val lowest = maxOf(0, at - MAX_COMMENT_BYTES)
        while (at >= lowest) {
            if (u32(zip, at) == END_SIGNATURE && u16(zip, at + 20) == zip.size - at - END_RECORD_BYTES) {
                if (found >= 0) reject("the end of the archive is ambiguous")
                found = at
            }
            at--
        }
        if (found < 0) damaged()
        return found
    }

    /** The data descriptor after the data: 32 or 64 bit sizes, with or without signature, equal to the directory. */
    private fun checkDataDescriptor(
        zip: ByteArray,
        start: Int,
        gap: Long,
        crc: Long,
        compressedSize: Long,
        size: Long,
    ) {
        val signed = gap == 16L || gap == 24L
        val wide = gap == 20L || gap == 24L
        if (!signed && !wide && gap != 12L) damaged()
        var at = start
        if (signed) {
            if (u32(zip, at) != DESCRIPTOR_SIGNATURE) damaged()
            at += 4
        }
        if (u32(zip, at) != crc) damaged()
        at += 4
        if (wide) {
            if (u32(zip, at) != compressedSize || u32(zip, at + 4) != 0L) damaged()
            if (u32(zip, at + 8) != size || u32(zip, at + 12) != 0L) damaged()
        } else if (u32(zip, at) != compressedSize || u32(zip, at + 4) != size) {
            damaged()
        }
    }

    // --- gzip --------------------------------------------------------------------------------------------------------

    private fun gunzip(
        gzip: ByteArray,
        maxBytes: Long,
        maxRatio: Int,
    ): ByteArray {
        if (gzip.size < GZIP_HEADER_BYTES + GZIP_TRAILER_BYTES) damaged()
        if (gzip[2] != ZipEntry.DEFLATED.toByte()) reject("unsupported compression method")
        val flags = gzip[3].toInt() and 0xFF
        if (flags and GZIP_RESERVED_FLAGS != 0) reject("unsupported gzip flags")
        var at = GZIP_HEADER_BYTES
        if (flags and GZIP_EXTRA != 0) {
            if (at + 2 > gzip.size) damaged()
            at += 2 + u16(gzip, at)
            if (at > gzip.size) damaged()
        }
        if (flags and GZIP_NAME != 0) {
            val end = zeroTerminator(gzip, at)
            checkName(String(gzip, at, end - at, Charsets.ISO_8859_1), requireStepEnding = false)
            at = end + 1
        }
        if (flags and GZIP_COMMENT != 0) at = zeroTerminator(gzip, at) + 1
        if (flags and GZIP_HEADER_CRC != 0) at += 2
        val compressed = gzip.size - at - GZIP_TRAILER_BYTES
        if (compressed <= 0) damaged()

        val inflated = inflate(gzip, at, gzip.size - at, compressed.toLong(), maxBytes, maxRatio)
        val trailer = at + inflated.consumed
        if (trailer + GZIP_TRAILER_BYTES != gzip.size.toLong()) reject("data is missing or follows the compressed file")
        val content = inflated.bytes
        if (u32(gzip, trailer.toInt()) != crc32(content)) damaged()
        if (u32(gzip, trailer.toInt() + 4) != (content.size.toLong() and ZIP64_MARKER)) damaged()
        return content
    }

    private fun zeroTerminator(
        data: ByteArray,
        from: Int,
    ): Int {
        var i = from
        while (i < data.size && data[i] != 0.toByte()) i++
        if (i >= data.size) damaged()
        return i
    }

    // --- shared ------------------------------------------------------------------------------------------------------

    private class Inflated(
        val bytes: ByteArray,
        val consumed: Long,
    )

    /**
     * Inflates the raw deflate stream starting at [offset]. Sizes are counted on the bytes really produced, never
     * taken from a header; [compressedLength] is the length of the stream the ratio refers to.
     */
    private fun inflate(
        data: ByteArray,
        offset: Int,
        length: Int,
        compressedLength: Long,
        maxBytes: Long,
        maxRatio: Int,
    ): Inflated {
        val inflater = Inflater(true)
        try {
            inflater.setInput(data, offset, length)
            val buffer = ByteArray(BUFFER_BYTES)
            val out = ByteArrayOutputStream()
            var produced = 0L
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                // no output and not finished means missing input or a preset dictionary: looping would never end
                if (n == 0 && !inflater.finished()) damaged()
                produced += n
                if (produced > maxBytes) tooLarge(maxBytes)
                if (produced >= StepImportLimits.COMPRESSION_RATIO_FLOOR_BYTES &&
                    produced > maxRatio * compressedLength
                ) {
                    throw StepContainerException(
                        StepContainerException.Reason.RATIO,
                        "the compressed file expands more than $maxRatio times",
                    )
                }
                out.write(buffer, 0, n)
            }
            return Inflated(out.toByteArray(), inflater.bytesRead)
        } catch (_: DataFormatException) {
            damaged()
        } finally {
            inflater.end()
        }
    }

    /** A stored name must be a plain file name; it is only judged, never used. */
    private fun checkName(
        name: String,
        requireStepEnding: Boolean,
    ) {
        val plain =
            name.isNotEmpty() &&
                !name.startsWith(".") &&
                name.none { it == '/' || it == '\\' || it == ':' || Character.isISOControl(it) }
        if (!plain) reject("the stored file name is not a plain file name")
        if (requireStepEnding && ENTRY_SUFFIXES.none { name.endsWith(it, ignoreCase = true) }) {
            reject("the file in the archive is not a .stp, .step or .p21 file")
        }
    }

    private fun crc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    /** Callers check the bounds; an offset outside the data is reported as damage all the same. */
    private fun u16(
        data: ByteArray,
        at: Int,
    ): Int {
        if (at < 0 || at > data.size - 2) damaged()
        return (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(
        data: ByteArray,
        at: Int,
    ): Long {
        if (at < 0 || at > data.size - 4) damaged()
        return u16(data, at).toLong() or (u16(data, at + 2).toLong() shl 16)
    }

    private fun reject(detail: String): Nothing =
        throw StepContainerException(StepContainerException.Reason.REJECTED, detail)

    private fun damaged(): Nothing = reject("the compressed data is damaged or cut off")

    private fun tooLarge(maxBytes: Long): Nothing =
        throw StepContainerException(
            StepContainerException.Reason.TOO_LARGE,
            "the file is larger than $maxBytes bytes",
        )

    private const val BUFFER_BYTES = 64 * 1024
    private const val FALLBACK_ENTRY_STEM = "model"
    private val PRINTABLE_ASCII = 0x20..0x7E
    private val ENTRY_SUFFIXES = listOf(".stp", ".step", ".p21")

    private const val LOCAL_SIGNATURE = 0x04034b50L
    private const val CENTRAL_SIGNATURE = 0x02014b50L
    private const val END_SIGNATURE = 0x06054b50L
    private const val DESCRIPTOR_SIGNATURE = 0x08074b50L
    private const val LOCAL_HEADER_BYTES = 30L
    private const val CENTRAL_HEADER_BYTES = 46L
    private const val END_RECORD_BYTES = 22
    private const val MAX_COMMENT_BYTES = 0xFFFF
    private const val ZIP64_MARKER = 0xFFFFFFFFL
    private const val ENCRYPTION_FLAGS = (1 shl 0) or (1 shl 6) or (1 shl 13)
    private const val DATA_DESCRIPTOR_FLAG = 1 shl 3
    private const val METHOD_AES = 99

    private const val GZIP_HEADER_BYTES = 10
    private const val GZIP_TRAILER_BYTES = 8
    private const val GZIP_HEADER_CRC = 0x02
    private const val GZIP_EXTRA = 0x04
    private const val GZIP_NAME = 0x08
    private const val GZIP_COMMENT = 0x10
    private const val GZIP_RESERVED_FLAGS = 0xE0
}
