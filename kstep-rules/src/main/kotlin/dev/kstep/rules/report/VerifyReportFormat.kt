package dev.kstep.rules.report

import dev.kstep.rules.report.VerifyReportErrorKind.INVALID_VALUE
import dev.kstep.rules.report.VerifyReportErrorKind.MALFORMED_JSON
import dev.kstep.rules.report.VerifyReportErrorKind.TOO_LARGE
import dev.kstep.rules.report.VerifyReportErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.report.VerifyReportErrorKind.VERDICT_MISMATCH
import dev.kstep.rules.report.VerifyReportErrorKind.WRONG_TYPE
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Hand-written codec of `verify-report/1` (ADR-0196). Reading ignores unknown fields (they are lost when the report
 * is written again), refuses unknown status and verdict values, and compares the stored verdict with the computed one.
 * [decode] and [read] throw [VerifyReportFormatException] only.
 */
object VerifyReportFormat {
    /** Class path resource of the JSON Schema. The schema is looser than this reader (see ADR-0196). */
    const val SCHEMA_RESOURCE: String = "/dev/kstep/rules/verify-report-1.schema.json"

    private val PRETTY = Json { prettyPrint = true }

    /**
     * Fixed key order, four-space indentation, LF and a final newline. Throws [VerifyReportFormatException] if the
     * result would exceed a limit of the reader.
     */
    fun encode(report: VerifyReport): String {
        val text = PRETTY.encodeToString(JsonElement.serializer(), toJson(report)) + "\n"
        requireSize(text)
        ReportJsonGuard.check(text)
        return text
    }

    fun decode(text: String): VerifyReport {
        requireSize(text)
        ReportJsonGuard.check(text)
        val root =
            try {
                Json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                // No cause and no parser message: both quote the input.
                throw VerifyReportFormatException(MALFORMED_JSON, "", "not a JSON document")
            }
        val o =
            root as? JsonObject
                ?: throw VerifyReportFormatException(WRONG_TYPE, "", "the document must be an object")
        return report(ReportValueReader(o, ""))
    }

    /** Reads strict UTF-8 up to the size limit. Does not close [input]; I/O errors pass through. */
    fun read(input: InputStream): VerifyReport {
        val bytes = input.readNBytes(ReportLimits.MAX_DOCUMENT_BYTES + 1)
        if (bytes.size > ReportLimits.MAX_DOCUMENT_BYTES) throw tooLarge()
        val decoder =
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text =
            try {
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                throw VerifyReportFormatException(MALFORMED_JSON, "", "not valid UTF-8")
            }
        return decode(text)
    }

    private fun tooLarge() =
        VerifyReportFormatException(
            TOO_LARGE,
            "",
            "document has more than ${ReportLimits.MAX_DOCUMENT_BYTES} bytes",
        )

    private fun requireSize(text: String) {
        if (text.length > ReportLimits.MAX_DOCUMENT_BYTES) throw tooLarge()
        var bytes = 0L
        for (ch in text) {
            bytes +=
                when {
                    ch.code < 0x80 -> 1
                    ch.code < 0x800 -> 2
                    // A surrogate pair takes four bytes in UTF-8.
                    ch.isSurrogate() -> 2
                    else -> 3
                }
        }
        if (bytes > ReportLimits.MAX_DOCUMENT_BYTES) throw tooLarge()
    }

    // ---- reading ----------------------------------------------------------------------------

    private fun report(r: ReportValueReader): VerifyReport {
        if (r.string("schema") != VerifyReport.SCHEMA_ID) {
            r.fail(UNSUPPORTED_SCHEMA, "only '${VerifyReport.SCHEMA_ID}' is supported", "schema")
        }
        val t = r.child("tool")
        val tool = t.guard { ToolInfo(t.string("name"), t.string("version")) }
        val asOf = r.date("asOf")
        val inputs =
            r.objects("inputs", ReportLimits.MAX_INPUTS) { e ->
                e.guard { ReportInput(e.string("role"), e.string("path"), e.string("sha256")) }
            }
        val packages =
            r.objects("packages", ReportLimits.MAX_PACKAGES) { e ->
                e.guard {
                    RulePackageRef(e.string("id"), e.string("edition"), e.string("sha256"), e.string("coverage"))
                }
            }
        val results = r.objects("results", ReportLimits.MAX_RESULTS) { result(it) }
        val outOfScope =
            r.objects("outOfScope", ReportLimits.MAX_OUT_OF_SCOPE) { e ->
                e.guard { OutOfScopeRule(e.string("rule"), e.string("domain"), e.string("reason")) }
            }
        val stated = r.oneOf("verdict", Verdict.entries) { it.id }
        val notice = r.string("notice")
        results.forEachIndexed { i, result ->
            if (result.attestation?.on?.isAfter(asOf) == true) {
                r.fail(INVALID_VALUE, "an attestation is dated after 'asOf'", "results/$i/attestation/on")
            }
        }
        val report = r.guard { VerifyReport.of(tool, asOf, inputs, packages, results, outOfScope, notice) }
        if (report.verdict != stated) {
            r.fail(VERDICT_MISMATCH, "the results give the verdict '${report.verdict.id}'", "verdict")
        }
        return report
    }

    private fun result(r: ReportValueReader): RuleResult {
        val rule = r.string("rule")
        val domain = r.string("domain")
        val subject = subject(r.child("subject"))
        val requirement =
            r.optionalChild("requirement")?.let { q ->
                q.guard { RequirementRef(q.string("id"), q.string("textHash"), q.optionalString("source")) }
            }
        val status = r.oneOf("status", RuleStatus.entries) { it.id }
        val reason = r.optionalString("reason")
        val measurement = r.optionalChild("measurement")?.let { measurement(it) }
        val waiver =
            r.optionalChild("waiver")?.let { w ->
                w.guard { Waiver(w.string("reason"), w.string("by"), w.date("on"), w.optionalDate("until")) }
            }
        val attestation =
            r.optionalChild("attestation")?.let { a ->
                val e = a.child("evidence")
                val evidence = e.guard { Evidence(e.string("path"), e.string("sha256")) }
                a.guard { Attestation(a.string("by"), a.date("on"), evidence) }
            }
        return r.guard {
            RuleResult(rule, domain, subject, status, reason, requirement, measurement, waiver, attestation)
        }
    }

    private fun subject(s: ReportValueReader): Subject =
        s.guard {
            Subject(
                kind = s.string("kind"),
                id = s.string("id"),
                name = s.optionalString("name"),
                path = s.optionalString("path"),
                file = s.optionalString("file"),
                line = if (s.has("line")) s.positiveInt("line") else null,
            )
        }

    private fun measurement(m: ReportValueReader): Measurement {
        val unit = m.optionalString("unit")
        if (m.has("redacted") && m.boolean("redacted")) {
            for (key in listOf("value", "limit", "margin")) {
                if (m.has(key)) m.fail(INVALID_VALUE, "'$key' is not allowed in a redacted measurement", key)
            }
            return m.guard { Measurement.Redacted(unit) }
        }
        val value = m.finiteDouble("value")
        val limit = if (m.has("limit")) m.finiteDouble("limit") else null
        val margin = if (m.has("margin")) m.finiteDouble("margin") else null
        return m.guard { Measurement.Values(value, limit, margin, unit) }
    }

    // ---- writing ----------------------------------------------------------------------------

    private fun toJson(report: VerifyReport): JsonObject =
        buildJsonObject {
            put("schema", VerifyReport.SCHEMA_ID)
            putJsonObject("tool") {
                put("name", report.tool.name)
                put("version", report.tool.version)
            }
            put("asOf", report.asOf.toString())
            putJsonArray("inputs") {
                report.inputs.forEach {
                    addJsonObject {
                        put("role", it.role)
                        put("path", it.path)
                        put("sha256", it.sha256)
                    }
                }
            }
            putJsonArray("packages") {
                report.packages.forEach {
                    addJsonObject {
                        put("id", it.id)
                        put("edition", it.edition)
                        put("sha256", it.sha256)
                        put("coverage", it.coverage)
                    }
                }
            }
            putJsonArray("results") { report.results.forEach { add(resultJson(it)) } }
            putJsonArray("outOfScope") {
                report.outOfScope.forEach {
                    addJsonObject {
                        put("rule", it.rule)
                        put("domain", it.domain)
                        put("reason", it.reason)
                    }
                }
            }
            put("verdict", report.verdict.id)
            put("notice", report.notice)
        }

    private fun resultJson(result: RuleResult): JsonObject =
        buildJsonObject {
            put("rule", result.rule)
            put("domain", result.domain)
            putJsonObject("subject") {
                put("kind", result.subject.kind)
                put("id", result.subject.id)
                putIfPresent("name", result.subject.name)
                putIfPresent("path", result.subject.path)
                putIfPresent("file", result.subject.file)
                result.subject.line?.let { put("line", it) }
            }
            result.requirement?.let {
                putJsonObject("requirement") {
                    put("id", it.id)
                    put("textHash", it.textHash)
                    putIfPresent("source", it.source)
                }
            }
            put("status", result.status.id)
            putIfPresent("reason", result.reason)
            result.measurement?.let { measurement ->
                putJsonObject("measurement") {
                    when (measurement) {
                        is Measurement.Values -> {
                            put("value", measurement.value)
                            measurement.limit?.let { put("limit", it) }
                            measurement.margin?.let { put("margin", it) }
                        }
                        is Measurement.Redacted -> put("redacted", true)
                    }
                    putIfPresent("unit", measurement.unit)
                }
            }
            result.waiver?.let {
                putJsonObject("waiver") {
                    put("reason", it.reason)
                    put("by", it.by)
                    put("on", it.on.toString())
                    putIfPresent("until", it.until?.toString())
                }
            }
            result.attestation?.let {
                putJsonObject("attestation") {
                    put("by", it.by)
                    put("on", it.on.toString())
                    putJsonObject("evidence") {
                        put("path", it.evidence.path)
                        put("sha256", it.evidence.sha256)
                    }
                }
            }
        }

    private fun JsonObjectBuilder.putIfPresent(
        key: String,
        value: String?,
    ) {
        if (value != null) put(key, value)
    }
}
