package dev.kstep.shape.importer

import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.step21.Part21EntityInstance

/** Whether the PMI of an imported file could be examined. */
enum class ImportedPmiStatus { READ, NOT_READ }

/**
 * Semantic PMI read back by `kstep import` (ADR-0164 wave 6f). Only the AP242 layout kSTEP writes, in millimetres, is read.
 * Face ids inside the items are STEP entity numbers (`#n` of an `ADVANCED_FACE` in the file), not OCCT face indices.
 */
class ImportedPmi(
    val status: ImportedPmiStatus,
    val items: List<ImportedPmiItem>,
    /** PMI root instances in the file that were not read (foreign layout, other unit, unsupported kind, beyond the cap). */
    val unrecognised: Int,
    val truncated: Boolean,
    /** A fixed, sanitised reason, only for [ImportedPmiStatus.NOT_READ]. */
    val reason: String? = null,
) {
    /**
     * Whether the prescan saw [prescanPmi] PMI entities although nothing was read and nothing was counted as
     * unrecognised: such PMI would vanish without a trace, so the importer still warns about it.
     */
    internal fun droppedSilently(prescanPmi: Int): Boolean =
        status == ImportedPmiStatus.READ && prescanPmi > 0 && items.isEmpty() && unrecognised == 0
}

class ImportedPmiItem(
    /** The item; its labels are sanitised. */
    val item: PmiRead,
    /** Index into [ImportedStepModel.parts] when the file has exactly one part, else `null` (attribution is wave 6f-2). */
    val partIndex: Int?,
)

internal object ImportedPmiReader {
    const val MAX_IMPORT_PMI_ITEMS = 10_000

    fun notRead(reason: String): ImportedPmi = ImportedPmi(ImportedPmiStatus.NOT_READ, emptyList(), 0, false, reason)

    /**
     * Reads the PMI of [instances]. Never throws except [StepImporter.LimitExceeded] from [deadline]; any other failure
     * gives [notRead] with a fixed reason (no text of the file reaches it).
     */
    fun read(
        instances: List<Part21EntityInstance>,
        partCount: Int,
        deadline: ImportDeadline?,
        maxItems: Int = MAX_IMPORT_PMI_ITEMS,
    ): ImportedPmi =
        try {
            val report =
                Ap242Pmi.readDetailed(
                    instances,
                    maxItems = maxItems,
                    requireMillimetre = true,
                    checkpoint = { deadline?.check() },
                )
            val partIndex = if (partCount == 1) 0 else null
            ImportedPmi(
                ImportedPmiStatus.READ,
                report.items.map { ImportedPmiItem(sanitized(it), partIndex) },
                report.unrecognised,
                report.truncated,
            )
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            notRead("the PMI could not be read")
        }

    private fun sanitized(item: PmiRead): PmiRead =
        when (item) {
            is PmiRead.Datum -> item.copy(label = StepInputValidation.sanitize(item.label))
            is PmiRead.DatumTolerance -> item.copy(datums = item.datums.map(StepInputValidation::sanitize))
            else -> item
        }
}
