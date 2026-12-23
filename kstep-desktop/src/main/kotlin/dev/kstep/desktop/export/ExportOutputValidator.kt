package dev.kstep.desktop.export

import dev.kstep.render.RenderLimits
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

sealed interface ValidationResult {
    data class Ok(
        val bytes: Long,
    ) : ValidationResult

    data class Invalid(
        val reason: String,
    ) : ValidationResult
}

/**
 * Checks the worker's output before it is moved to the user's target (ADR-0057): a regular file (no link), not empty,
 * not larger than [DEFAULT_MAX_BYTES], and the magic bytes of the format (DXF: the opening `SECTION` and the closing
 * `EOF`; SVG: an `<svg` start tag in the first 512 bytes, no DOCTYPE, no `<html`, ADR-0137). The worker evaluated an arbitrary script, so
 * its output is checked, not trusted.
 */
object ExportOutputValidator {
    const val DEFAULT_MAX_BYTES: Long = 512L shl 20
    private const val HEAD_BYTES = 84
    private const val SKETCH_HEAD_BYTES = 512
    private const val DXF_TAIL_BYTES = 64
    private const val STL_HEADER = 80
    private const val STL_TRIANGLE = 50L
    private val step = "ISO-10303-21;".toByteArray(Charsets.US_ASCII)
    private val pdfHeader = "%PDF-1.4\n".toByteArray(Charsets.US_ASCII)
    private val pdfTail = "%%EOF\n".toByteArray(Charsets.US_ASCII)
    private val glb = "glTF".toByteArray(Charsets.US_ASCII)
    private val zip = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    fun validate(
        file: Path,
        format: ExportFormat,
        requestedMaxBytes: Long = DEFAULT_MAX_BYTES,
    ): ValidationResult {
        // a drawing is never larger than the renderer's own limit (ADR-0168)
        val maxBytes =
            if (format == ExportFormat.DRAWING_SVG) {
                minOf(requestedMaxBytes, RenderLimits.DRAWING_MAX_SVG_BYTES.toLong())
            } else if (format == ExportFormat.DRAWING_PDF) {
                minOf(requestedMaxBytes, RenderLimits.DRAWING_MAX_PDF_BYTES.toLong())
            } else if (format == ExportFormat.DRAWING_DXF) {
                minOf(requestedMaxBytes, RenderLimits.DRAWING_MAX_DXF_BYTES.toLong())
            } else {
                requestedMaxBytes
            }
        val attrs =
            try {
                Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: IOException) {
                return ValidationResult.Invalid("the worker wrote no file")
            }
        if (!attrs.isRegularFile) return ValidationResult.Invalid("the worker output is not a regular file")
        val size = attrs.size()
        if (size <= 0) return ValidationResult.Invalid("the worker output is empty")
        if (size > maxBytes) return ValidationResult.Invalid("the file is larger than ${maxBytes shr 20} MiB")
        val head =
            try {
                readHead(file)
            } catch (_: IOException) {
                return ValidationResult.Invalid("the worker output cannot be read")
            }
        val ok =
            when (format) {
                ExportFormat.STEP -> isStep(head)
                ExportFormat.GLB -> head.startsWith(glb)
                ExportFormat.THREE_MF -> head.startsWith(zip)
                ExportFormat.STL -> isBinaryStl(head, size) || isAsciiStl(head)
                ExportFormat.DXF, ExportFormat.DRAWING_DXF -> isDxf(head) && dxfTailOk(file, size)
                ExportFormat.SVG, ExportFormat.DRAWING_SVG -> isSvg(head)
                ExportFormat.DRAWING_PDF -> isPdf(head) && pdfTailOk(file, size)
            }
        return if (ok) {
            ValidationResult.Ok(
                size,
            )
        } else {
            ValidationResult.Invalid("the file is not a valid ${format.label} file")
        }
    }

    private fun readHead(file: Path): ByteArray =
        Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val buffer = ByteBuffer.allocate(maxOf(HEAD_BYTES, SKETCH_HEAD_BYTES))
            while (buffer.hasRemaining() && channel.read(buffer) > 0) {
                // fill up to the head size
            }
            buffer.array().copyOf(buffer.position())
        }

    private fun ByteArray.startsWith(
        prefix: ByteArray,
        from: Int = 0,
    ): Boolean = size >= from + prefix.size && prefix.indices.all { this[from + it] == prefix[it] }

    private fun isStep(head: ByteArray): Boolean {
        var i = if (head.startsWith(bom)) bom.size else 0
        while (i < head.size && head[i].toInt().toChar().isWhitespace()) i++
        return head.startsWith(step, i)
    }

    private fun isDxf(head: ByteArray): Boolean {
        val text = String(head, Charsets.ISO_8859_1)
        return DXF_START.containsMatchIn(text)
    }

    private fun dxfTailOk(
        file: Path,
        size: Long,
    ): Boolean =
        try {
            Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val length = minOf(size, DXF_TAIL_BYTES.toLong()).toInt()
                channel.position(size - length)
                val buffer = ByteBuffer.allocate(length)
                while (buffer.hasRemaining() && channel.read(buffer) > 0) {
                    // fill the tail
                }
                DXF_END.containsMatchIn(String(buffer.array(), 0, buffer.position(), Charsets.ISO_8859_1))
            }
        } catch (_: IOException) {
            false
        }

    private fun isPdf(head: ByteArray): Boolean = head.startsWith(pdfHeader)

    /** A drawing PDF ends with `%%EOF` and a line feed (ADR-0169): a truncated file does not. */
    private fun pdfTailOk(
        file: Path,
        size: Long,
    ): Boolean =
        try {
            Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                if (size < pdfTail.size) return false
                channel.position(size - pdfTail.size)
                val buffer = ByteBuffer.allocate(pdfTail.size)
                while (buffer.hasRemaining() && channel.read(buffer) > 0) {
                    // fill the tail
                }
                buffer.position() == pdfTail.size && buffer.array().contentEquals(pdfTail)
            }
        } catch (_: IOException) {
            false
        }

    private fun isSvg(head: ByteArray): Boolean {
        val text = String(head, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<html", ignoreCase = true)) return false
        val afterProlog = if (text.startsWith("<?xml")) text.substringAfter("?>", "").trimStart() else text
        return afterProlog.startsWith("<svg") &&
            afterProlog.length > "<svg".length &&
            (afterProlog["<svg".length].isWhitespace() || afterProlog["<svg".length] == '>')
    }

    private fun isBinaryStl(
        head: ByteArray,
        size: Long,
    ): Boolean {
        if (head.size < HEAD_BYTES) return false
        val count =
            ByteBuffer
                .wrap(head, STL_HEADER, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .toLong() and 0xFFFFFFFFL
        return HEAD_BYTES + STL_TRIANGLE * count == size
    }

    private fun isAsciiStl(head: ByteArray): Boolean {
        var i = 0
        while (i < head.size && head[i].toInt().toChar().isWhitespace()) i++
        return head.startsWith("solid".toByteArray(Charsets.US_ASCII), i)
    }

    // after optional whitespace: group code 0, a line break, SECTION (the writer's first pair)
    private val DXF_START = Regex("^\\s*0\\r?\\n\\s*SECTION\\s*(\\r?\\n|$)")

    // the closing pair of the file: group code 0, then EOF, then at most whitespace
    private val DXF_END = Regex("(^|\\n)\\s*0\\r?\\nEOF\\s*$")
}
