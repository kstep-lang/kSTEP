package dev.kstep.shape.importer

import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import java.nio.charset.StandardCharsets

/**
 * OCCT-free read of the semantic PMI of a STEP file (ADR-0164 wave 6h): the same input hardening, the same reader
 * ([ImportedPmiReader]) and the same limits as `kstep import` (wave 6f), but without the geometry transfer, so it runs
 * wherever the JVM runs. Only the AP242 layout kSTEP writes, in millimetres, is read.
 *
 * Because there is no transfer, the part list is unknown: every [ImportedPmiItem.partIndex] is `null`.
 * Never throws for bad input; every failure is a [StepPmiReadResult.Failure] with a stable [StepImportErrorKind].
 */
object StepPmiReader {
    /** Validates [rawPath] (see [StepInputValidation.readValidated]) and reads the PMI of the file's bytes. */
    fun read(
        rawPath: String,
        options: StepImportOptions = StepImportOptions.DEFAULT,
        maxItems: Int = ImportedPmiReader.MAX_IMPORT_PMI_ITEMS,
    ): StepPmiReadResult =
        try {
            read(StepInputValidation.readValidated(rawPath, options.maxBytes), options, maxItems)
        } catch (e: StepInputException) {
            StepPmiReadResult.Failure(e.kind, e.message.orEmpty())
        }

    /** Reads the PMI of STEP file [content] (the raw bytes). */
    fun read(
        content: ByteArray,
        options: StepImportOptions = StepImportOptions.DEFAULT,
        maxItems: Int = ImportedPmiReader.MAX_IMPORT_PMI_ITEMS,
    ): StepPmiReadResult = read(content, options, maxItems, System::nanoTime)

    /** Test seam: [read] with an injected clock (nanoseconds). */
    internal fun read(
        content: ByteArray,
        options: StepImportOptions,
        maxItems: Int,
        nanoTime: () -> Long,
    ): StepPmiReadResult {
        require(maxItems in 1..ImportedPmiReader.MAX_IMPORT_PMI_ITEMS) {
            "maxItems must be in 1..${ImportedPmiReader.MAX_IMPORT_PMI_ITEMS}, was $maxItems"
        }
        if (content.size > options.maxBytes) {
            return StepPmiReadResult.Failure(
                StepImportErrorKind.FILE_TOO_LARGE,
                "content is larger than ${options.maxBytes} bytes",
            )
        }
        val deadline = ImportDeadline.startOrNull(options.timeout, nanoTime)
        try {
            StepInputValidation.prescan(content, options.maxEntities, deadline)
        } catch (e: StepInputException) {
            return StepPmiReadResult.Failure(e.kind, e.message.orEmpty())
        } catch (e: StepImporter.LimitExceeded) {
            return StepPmiReadResult.Failure(StepImportErrorKind.LIMIT_EXCEEDED, e.message.orEmpty())
        }
        // ISO-8859-1 decoding: one byte is one character, so the reader's length limit is a byte limit here.
        if (content.size > Part21ReadLimits.DEFAULT.maxSourceLength) {
            return success("file exceeds the Part 21 reader size limit")
        }
        return try {
            deadline?.check()
            val doc =
                Part21Reader.readRawDocument(
                    String(content, StandardCharsets.ISO_8859_1),
                    Part21ReadMode.TOLERANT,
                )
            deadline?.check()
            StepPmiReadResult.Success(ImportedPmiReader.read(doc.instances, 0, deadline, maxItems))
        } catch (e: StepImporter.LimitExceeded) {
            StepPmiReadResult.Failure(StepImportErrorKind.LIMIT_EXCEEDED, e.message.orEmpty())
        } catch (e: Exception) {
            success("the file could not be parsed for PMI")
        }
    }

    private fun success(reason: String): StepPmiReadResult =
        StepPmiReadResult.Success(ImportedPmiReader.notRead(reason))
}

/** Result of [StepPmiReader.read]. */
sealed interface StepPmiReadResult {
    /** The PMI could be examined ([ImportedPmi.status] says whether it was read) -- never a failure of the file's PMI alone. */
    class Success(
        val pmi: ImportedPmi,
    ) : StepPmiReadResult

    class Failure(
        val kind: StepImportErrorKind,
        val message: String,
    ) : StepPmiReadResult
}
