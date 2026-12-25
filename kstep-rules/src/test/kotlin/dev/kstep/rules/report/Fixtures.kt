package dev.kstep.rules.report

import java.time.LocalDate

internal val AS_OF: LocalDate = LocalDate.of(2027, 1, 15)
internal val HASH = "a".repeat(64)
internal val TOOL = ToolInfo("kstep", "0.11.0")
internal val SUBJECT = Subject(kind = "part", id = "bracket")

internal fun result(
    status: RuleStatus,
    reason: String? = if (status == RuleStatus.SATISFIED) null else "reason",
    waiver: Waiver? = null,
    attestation: Attestation? = null,
): RuleResult =
    RuleResult(
        rule = "demo#rule",
        domain = "geometry",
        subject = SUBJECT,
        status = status,
        reason = reason,
        waiver = waiver,
        attestation = attestation,
    )

internal fun report(results: List<RuleResult>): VerifyReport = VerifyReport.of(TOOL, AS_OF, results = results)

internal fun resourceText(path: String): String =
    checkNotNull(Fixtures::class.java.getResourceAsStream(path)) { "missing resource $path" }
        .use { it.readBytes().toString(Charsets.UTF_8) }

internal object Fixtures
