package dev.kstep.shape.importer

/** Whether the configurations of a file were read, none are stated, or they could not be read. Experimental until 1.0. */
enum class ConfigurationReadStatus { READ, NONE, NOT_READ }

/** A product concept as stated in the file; [marketSegment] is `null` if its context cannot be read. Experimental until 1.0. */
class ImportedProductConcept(
    val id: String,
    val name: String,
    val description: String?,
    val marketSegment: String?,
)

/**
 * One design of a configuration: a part or assembly revision. [revision] is `null` when the file states none (an empty
 * id or the placeholder `<productId>-F`). Experimental until 1.0.
 */
class ImportedDesign(
    val productId: String,
    val revision: String?,
)

/**
 * A configuration item as stated in the file (ADR-0238); [concept] is `null` if the file gives none that can be read.
 * Experimental until 1.0.
 */
class ImportedConfigurationItem(
    val id: String,
    val name: String,
    val description: String?,
    val purpose: String?,
    val concept: ImportedProductConcept?,
    val designs: List<ImportedDesign>,
)

/**
 * The configurations of a file (ADR-0238). [notEvaluated] counts complex instances and designs that refer to one,
 * [unrecognised] instances with a shape that is not understood or a reference that does not fit. [reason] is set for
 * `NOT_READ` and holds no file text. Experimental until 1.0.
 */
class ImportedConfigurations(
    val status: ConfigurationReadStatus,
    val items: List<ImportedConfigurationItem>,
    val notEvaluated: Int,
    val unrecognised: Int,
    val truncated: Boolean,
    val reason: String?,
)
