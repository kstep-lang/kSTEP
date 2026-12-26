package dev.kstep.rules.report

import java.time.LocalDate

/**
 * The outcome of one rule for one subject. All checks run in `init`, so `copy` checks too. A waiver never changes
 * [status]: it only matters for the [Verdict].
 */
data class RuleResult(
    /** Opaque rule identifier; `package@edition#rule` is a convention only. */
    val rule: String,
    /** Dotted lower-case name such as `geometry` or `model.erm`; the list is open. */
    val domain: String,
    val subject: Subject,
    val status: RuleStatus,
    /** Mandatory unless [status] is `SATISFIED`. */
    val reason: String? = null,
    val requirement: RequirementRef? = null,
    val measurement: Measurement? = null,
    /** Only for a `VIOLATED` result. */
    val waiver: Waiver? = null,
    /** Only for a `SATISFIED` or `VIOLATED` result. A statement, not a signature. */
    val attestation: Attestation? = null,
) {
    init {
        requireLine("rule", rule)
        requireDomain("domain", domain)
        requireField(status == RuleStatus.SATISFIED || reason != null, "reason") {
            "is required unless the status is 'satisfied'"
        }
        reason?.let { requireText("reason", it) }
        requireField(waiver == null || status == RuleStatus.VIOLATED, "waiver") {
            "is only allowed on a 'violated' result"
        }
        requireField(
            attestation == null || status == RuleStatus.SATISFIED || status == RuleStatus.VIOLATED,
            "attestation",
        ) { "is only allowed on a 'satisfied' or 'violated' result" }
    }
}

/** What a rule was applied to. [path] is a MODEL path (for example `Vehicle::Engine`), [file] a source file. */
data class Subject(
    val kind: String,
    val id: String,
    val name: String? = null,
    val path: String? = null,
    val file: String? = null,
    val line: Int? = null,
) {
    init {
        requireLine("kind", kind, ReportLimits.MAX_KIND_CHARS)
        requireLine("id", id)
        name?.let { requireLine("name", it) }
        path?.let { requireNoLocalPath("path", it) }
        file?.let { requireRelativeFile("file", it) }
        requireField(line == null || line >= 1, "line") { "must be at least 1" }
        requireField(line == null || file != null, "line") { "needs 'file'" }
    }
}

/**
 * The requirement behind a rule. [textHash] is the SHA-256 (lower-case hex) of the UTF-8 requirement text after
 * CRLF and CR became LF, without trimming and without Unicode normalization. Only the format is checked here.
 */
data class RequirementRef(
    val id: String,
    val textHash: String,
    val source: String? = null,
) {
    init {
        requireLine("id", id)
        requireSha256("textHash", textHash)
        source?.let { requireNoLocalPath("source", it) }
    }

    companion object {
        /**
         * Normalizes [text] (see [RequirementText]), checks id, text and source and computes [textHash]. The message of
         * a rejection names the field, never its value.
         */
        fun of(
            id: String,
            text: String,
            source: String? = null,
        ): RequirementRef {
            val normalized = RequirementText.normalize(text)
            requireText("text", normalized)
            return RequirementRef(id, RequirementText.hash(normalized), source)
        }
    }
}

/** A measured value, or the statement that it is withheld. */
sealed interface Measurement {
    val unit: String?

    /** [margin] is the reserve; negative means the limit was missed. It is not checked against the status. */
    data class Values(
        val value: Double,
        val limit: Double? = null,
        val margin: Double? = null,
        override val unit: String? = null,
    ) : Measurement {
        init {
            requireField(value.isFinite(), "value") { "must be finite" }
            requireField(limit?.isFinite() != false, "limit") { "must be finite" }
            requireField(margin?.isFinite() != false, "margin") { "must be finite" }
            unit?.let { requireLine("unit", it, ReportLimits.MAX_UNIT_CHARS) }
        }
    }

    /**
     * Value, limit and margin are withheld (value plus margin would give the limit away). The free text of `reason`
     * cannot be checked: keeping the numbers out of it is the writer's duty.
     */
    data class Redacted(
        override val unit: String? = null,
    ) : Measurement {
        init {
            unit?.let { requireLine("unit", it, ReportLimits.MAX_UNIT_CHARS) }
        }
    }
}

/** A recorded exception for a violated rule. A statement, not a signature. */
data class Waiver(
    val reason: String,
    val by: String,
    val on: LocalDate,
    /** Last day on which the waiver applies; `null` means no end. */
    val until: LocalDate? = null,
) {
    init {
        requireText("reason", reason)
        requireLine("by", by)
        requireDate("on", on)
        until?.let {
            requireDate("until", it)
            requireField(!it.isBefore(on), "until") { "must not be before 'on'" }
        }
    }

    /** `true` if `on <= asOf <= until` (no upper bound without [until]). */
    fun isEffective(asOf: LocalDate): Boolean = !on.isAfter(asOf) && (until == null || !asOf.isAfter(until))
}

/** Somebody's statement, with a file as evidence. Not a signature. */
data class Attestation(
    val by: String,
    val on: LocalDate,
    val evidence: Evidence,
) {
    init {
        requireLine("by", by)
        requireDate("on", on)
    }
}

/** An evidence file, relative to the project, and its SHA-256. */
data class Evidence(
    val path: String,
    val sha256: String,
) {
    init {
        requireRelativeFile("path", path)
        requireSha256("sha256", sha256)
    }
}
