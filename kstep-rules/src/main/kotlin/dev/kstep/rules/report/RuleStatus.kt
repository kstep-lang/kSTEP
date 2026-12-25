package dev.kstep.rules.report

/** Result of ONE rule for ONE subject. The [id] values are stored in archived reports and never change. */
enum class RuleStatus(
    val id: String,
) {
    SATISFIED("satisfied"),
    VIOLATED("violated"),
    NOT_APPLICABLE("not_applicable"),
    NOT_CHECKED("not_checked"),
}
