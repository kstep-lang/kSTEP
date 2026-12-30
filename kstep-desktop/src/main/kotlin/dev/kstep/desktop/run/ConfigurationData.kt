package dev.kstep.desktop.run

/**
 * The configuration data of one run as the render worker reported it (ADR-0240). The values are statements of the
 * script, partly personal data; no `toString` here shows any of them.
 */
sealed interface ConfigurationData {
    /** The script declares nothing. */
    data object None : ConfigurationData

    /** The run read a values file (ADR-0210). */
    data object Withheld : ConfigurationData

    data object TooLarge : ConfigurationData

    /** No sound report: the block is missing, broken or failed. It never means "nothing declared". */
    data object Unreadable : ConfigurationData

    class Data(
        val items: ConfigurationList<ConfigurationItemEntry>,
        val usages: ConfigurationList<ConfigurationUsage>,
        val configurations: ConfigurationList<ConfigurationVariant>,
        val requests: ConfigurationList<ConfigurationRequest>,
        val orders: ConfigurationList<ConfigurationOrder>,
        val productIds: ConfigurationList<String>,
        val truncated: Boolean,
    ) : ConfigurationData {
        override fun toString(): String = "ConfigurationData.Data"
    }
}

/** At most the first entries of a list; [total] larger than the size of [entries] means it was cut. */
class ConfigurationList<T>(
    val entries: List<T>,
    val total: Int,
) {
    val cut: Boolean get() = total > entries.size

    override fun toString(): String = "ConfigurationList"
}

/** A formation (a revision of a part). [ref] is one number per formation; [revision] is `null` when none was declared. */
class ConfigurationRef(
    val ref: Int,
    val productId: String?,
    val name: String,
    val revision: String?,
) {
    override fun toString(): String = "ConfigurationRef"
}

class ConfigurationPerson(
    val personId: String,
    val lastName: String?,
    val firstName: String?,
    val organization: String,
    val role: String?,
) {
    override fun toString(): String = "ConfigurationPerson"
}

class ConfigurationEarlier(
    val id: String,
    val description: String?,
) {
    override fun toString(): String = "ConfigurationEarlier"
}

class ConfigurationItemEntry(
    val target: ConfigurationRef,
    val description: String?,
    val status: String?,
    val approver: ConfigurationPerson?,
    val approvalDate: String?,
    val earlier: ConfigurationList<ConfigurationEarlier>,
) {
    override fun toString(): String = "ConfigurationItemEntry"
}

class ConfigurationUsage(
    val usageId: String?,
    val assembly: ConfigurationRef,
    val child: ConfigurationRef,
    val effectivityId: String,
    val range: ConfigurationRange?,
) {
    override fun toString(): String = "ConfigurationUsage"
}

sealed interface ConfigurationRange {
    class Dates(
        val from: String?,
        val until: String?,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Dates"
    }

    class Serial(
        val from: String,
        val to: String?,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Serial"
    }

    class Lot(
        val lot: String,
        val size: Int,
    ) : ConfigurationRange {
        override fun toString(): String = "ConfigurationRange.Lot"
    }
}

class ConfigurationVariant(
    val id: String,
    val name: String,
    val description: String?,
    val purpose: String?,
    val conceptId: String,
    val conceptName: String,
    val conceptDescription: String?,
    val marketSegment: String,
    val designs: ConfigurationList<ConfigurationRef>,
) {
    override fun toString(): String = "ConfigurationVariant"
}

class ConfigurationRequest(
    val id: String,
    val description: String,
    val requester: ConfigurationPerson?,
    val revisions: ConfigurationList<ConfigurationRef>,
) {
    override fun toString(): String = "ConfigurationRequest"
}

class ConfigurationOrder(
    val id: String,
    val description: String?,
    val requests: ConfigurationList<String>,
) {
    override fun toString(): String = "ConfigurationOrder"
}
