package dev.kstep.cli

import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.PartSummary
import dev.kstep.script.StandardValue
import dev.kstep.script.StandardValueFiles
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** The provenance of standard values in the worker report and the output of export (ADR-0203). Invented values. */
class StandardsReportTest :
    StringSpec({
        fun value(): StandardValue {
            val folder = Files.createTempDirectory("kstep-report").toFile()
            try {
                File(folder, "p.json").writeText(
                    """{"schema":"rule-package/0","id":"demo","edition":"1","title":"t","coverage":"c",""" +
                        """"validFrom":"2026-01-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
                        """{"id":"t","keys":["size"],"columns":[{"id":"d","unit":"mm"}],""" +
                        """"rows":[{"size":"a","d":12.5}]}]}""",
                )
                val script =
                    "stepFile(fileName = \"v.step\") {\n" +
                        "standards(\"DE\", \"machinery\") { use(\"demo\", \"1\", \"p.json\") }\n" +
                        "standard(\"demo\", \"t\", \"size\" to \"a\", column = \"d\", unit = \"mm\")\n}\n"
                return KStepScriptHost
                    .evalRecording(script, "v.kstep.kts", folder, asOf = LocalDate.of(2026, 6, 1))
                    .outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
                    .standardValues
                    .single()
            } finally {
                folder.deleteRecursively()
            }
        }

        fun parameter(
            standard: StandardValue,
            name: String,
            used: Double = 13.0,
            part: String = "P",
        ) = ParamInfo(part, name, ParamType.DOUBLE, used, 12.5, null, null, "mm", used != 12.5, standard)

        fun JsonObject.parameters() =
            this["parts"]!!
                .jsonArray
                .flatMap { it.jsonObject["parameters"]!!.jsonArray }
                .map { it.jsonObject }

        "a bound parameter has standard and deviates".config(timeout = 180.seconds) {
            val report = partReportJson(listOf(PartSummary("P", "p", emptyList())), listOf(parameter(value(), "d")))
            val p = report.parameters().single()
            p["deviates"]!!.jsonPrimitive.content shouldBe "true"
            val standard = p["standard"]!!.jsonObject
            standard.keys shouldBe
                setOf(
                    "package",
                    "edition",
                    "sha256",
                    "table",
                    "row",
                    "column",
                    "value",
                    "unit",
                    "applies",
                    "openPoints",
                )
        }

        "an exhausted budget keeps deviates".config(timeout = 180.seconds) {
            val standard = value()
            val parts = (1..16).map { PartSummary("P$it", "p", emptyList()) }
            val parameters = parts.flatMap { part -> (1..64).map { parameter(standard, "d$it", part = part.id) } }
            val report = partReportJson(parts, parameters)
            val listed = report.parameters()
            listed.size shouldBe 1024
            listed.all { it["deviates"]!!.jsonPrimitive.content == "true" } shouldBe true
            val last = listed.last()["standard"]!!.jsonObject
            last["omitted"]!!.jsonPrimitive.content shouldBe "true"
            last["deviates"]!!.jsonPrimitive.content shouldBe "true"
            last["applies"]!!.jsonPrimitive.content shouldBe "true"
            val full = listed.sumOf { it["standard"].toString().length }
            full shouldBeLessThan MAX_REPORTED_STANDARD_BYTES + 512 * 100
        }

        "the export object keeps the deviation count within its budget".config(timeout = 180.seconds) {
            val standard = value()
            val parameters = (1..2000).map { parameter(standard, "d$it") }
            val json = standardsJson(listOf(standard), parameters)!!
            json["deviationCount"]!!.jsonPrimitive.int shouldBe 2000
            val listed = json["deviations"]!!.jsonArray.size
            listed shouldBeGreaterThan 0
            listed shouldBeLessThan 2000
            asciiJson(json.toString()).length shouldBeLessThan MAX_EXPORT_STANDARD_BYTES + 512
            standardsJson(emptyList(), parameters) shouldBe null
        }

        "text lines are bounded and hold no format characters".config(timeout = 180.seconds) {
            val standard = value()
            val parameters = (1..100).map { parameter(standard, "d$it", part = "P\u202E\u0007") }
            val lines = standardLines(listOf(standard), parameters)
            lines.size shouldBe 1 + 64 + 1
            lines.last() shouldBe "... and 36 more deviation(s)"
            lines.forEach { it shouldNotContain "\u202E" }
            lines[1] shouldContain "Deviation: P.d1 = 13.0 mm, standard 12.5 mm from demo@1#t"
        }

        // ADR-0205.
        "a value of a values file is written without any number".config(timeout = 180.seconds) {
            val folder = Files.createTempDirectory("kstep-report-skeleton").toFile()
            try {
                val shape = """"keys":["size"],"columns":[{"id":"d","unit":"mm"}]"""
                File(folder, "s.json").writeText(
                    """{"schema":"rule-skeleton/0","id":"demo","edition":"1","title":"t","coverage":"c",""" +
                        """"validFrom":"2026-01-01","jurisdictions":["DE"],"sectors":["machinery"],""" +
                        """"tables":[{"id":"t",$shape,"rows":[["a"]]}]}""",
                )
                val data =
                    File(folder, "v.json").apply {
                        writeText(
                            """{"schema":"rule-values/0","skeleton":{"id":"demo","edition":"1"},""" +
                                """"source":{"document":"x"},"tables":[{"id":"t",$shape,"cells":[""" +
                                """{"row":["a"],"column":"d","status":"verified","value":73.125,""" +
                                """"origin":{"place":"p","by":"a","on":"2026-01-02","method":"typed"},""" +
                                """"verification":{"by":"b","on":"2026-01-03","method":"double-entry"}}]}]}""",
                        )
                    }
                val source =
                    "stepFile(fileName = \"v.step\") {\n" +
                        "standards(\"DE\", \"machinery\") { use(\"demo\", \"1\", \"s.json\") }\n" +
                        "standard(\"demo\", \"t\", \"size\" to \"a\", column = \"d\", unit = \"mm\")\n}\n"
                val model =
                    KStepScriptHost
                        .evalRecording(
                            source,
                            "v.kstep.kts",
                            folder,
                            asOf = LocalDate.of(2026, 6, 1),
                            standardValues = StandardValueFiles.load(listOf(data.toPath())),
                        ).outcome
                        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                        .model
                val used = model.standardValues.single()
                val info = ParamInfo("P", "d", ParamType.DOUBLE, 12.25, used.value, used.value, 90.5, "mm", true, used)
                val report = partReportJson(listOf(PartSummary("P", "p", emptyList())), listOf(info))
                val standards = standardsJson(model.standardValues, listOf(info))
                val text = standardLines(model.standardValues, listOf(info)).joinToString("\n")
                for (shown in listOf(report.toString(), standards.toString(), text, info.toString())) {
                    shown shouldNotContain "73.125"
                    shown shouldNotContain "12.25"
                    shown shouldNotContain "90.5"
                }
                val parameter = report.parameters().single()
                // ADR-0210: both limits, also the one that is not the value itself.
                parameter["min"] shouldBe JsonNull
                parameter["max"] shouldBe JsonNull
                report
                    .parameters()
                    .single()["redacted"]!!
                    .jsonPrimitive.content shouldBe "true"
                text shouldContain "value withheld, verified by double-entry"
            } finally {
                folder.deleteRecursively()
            }
        }
    })
