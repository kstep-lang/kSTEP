package dev.kstep.cli

import dev.kstep.shape.CheckedPair
import dev.kstep.shape.PairRelation
import dev.kstep.shape.UncheckedPart
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val instances =
    listOf(ReportInstance("U-A", "A-1"), ReportInstance("U-B", "B-\u001b[31m"), ReportInstance("U-C", "Grundkörper"))

private fun result(
    pairs: List<CheckedPair>,
    unchecked: List<UncheckedPart> = emptyList(),
    clearance: Double = 0.0,
) = InterferenceResult(clearance, instances, pairs, 2, 10.0, unchecked)

private fun pair(
    relation: PairRelation,
    finding: Boolean,
) = CheckedPair(0, 1, relation, finding)

/** The report of `kstep interference` (ADR-0216): text, JSON, verdict and exit code. */
class InterferenceReportTest :
    StringSpec({
        val overlap = pair(PairRelation.Overlap(64.0000001), true)
        val contact = pair(PairRelation.Contact, false)
        val notChecked = pair(PairRelation.NotChecked("time_budget"), false)
        val grease = UncheckedPart("U-GREASE", "VIS-900", "no_shape")

        "the verdict: findings before incomplete before clear" {
            result(listOf(contact)).verdict.exitCode shouldBe 0
            result(listOf(overlap)).verdict.exitCode shouldBe 3
            result(listOf(notChecked)).verdict.exitCode shouldBe 4
            result(listOf(contact), listOf(grease)).verdict.exitCode shouldBe 4
            val both = result(listOf(overlap, notChecked), listOf(grease))
            both.verdict.exitCode shouldBe 3
            both.complete shouldBe false
        }

        "no interference found is said only for a complete result without findings, and never free" {
            interferenceText(result(listOf(contact))) shouldContain "Result: no interference found"
            for (r in listOf(
                result(listOf(overlap)),
                result(listOf(notChecked)),
                result(emptyList(), listOf(grease)),
            )) {
                interferenceText(r) shouldNotContain "no interference found"
            }
            interferenceText(result(listOf(overlap), listOf(grease))) shouldContain "1 finding(s); incomplete"
            interferenceText(result(listOf(contact))).lowercase() shouldNotContain "free"
        }

        "text names every pair and unchecked part without control characters" {
            val text = interferenceText(result(listOf(overlap, notChecked), listOf(grease)))
            text shouldContain "FINDING overlap: #1 U-A (A-1) <-> #2 U-B (B-?[31m): volume 64.0 mm^3"
            text shouldContain "not_checked: #1 U-A (A-1) <-> #2 U-B (B-?[31m): time_budget"
            text shouldContain "U-GREASE (VIS-900): no_shape"
            text shouldNotContain "\u001b"
            text shouldContain "Grundkörper"
        }

        "the JSON follows the schema, is ASCII and counts from 1" {
            val text =
                interferenceJson(result(listOf(overlap, pair(PairRelation.Separate(1.5), false)), listOf(grease)))
            text.all { it.code < 128 } shouldBe true
            val json = Json.parseToJsonElement(text).jsonObject
            json.keys.toList() shouldBe
                listOf(
                    "schema",
                    "verdict",
                    "complete",
                    "clearanceMm",
                    "contactToleranceMm",
                    "instanceCount",
                    "pairCount",
                    "instances",
                    "pairs",
                    "boxSeparatedPairs",
                    "boxSeparatedMinimumMm",
                    "uncheckedParts",
                )
            json["schema"]!!.jsonPrimitive.content shouldBe "interference-report/0"
            json["pairCount"]!!.jsonPrimitive.content shouldBe "4"
            text shouldContain "\"clearanceMm\":0.0,\"contactToleranceMm\":0.0001,"
            val first = json["pairs"]!!.jsonArray[0].jsonObject
            first["first"]!!.jsonPrimitive.content shouldBe "1"
            first["second"]!!.jsonPrimitive.content shouldBe "2"
            first["volumeMm3"]!!.jsonPrimitive.content shouldBe "64.0"
            first["distanceMm"].toString() shouldBe "null"
            json["pairs"]!!
                .jsonArray[1]
                .jsonObject["distanceMm"]!!
                .jsonPrimitive.content shouldBe "1.5"
        }

        "a distance below the clearance is never shown as one that meets it" {
            val near = pair(PairRelation.Separate(0.99999999), true)
            val json = interferenceJson(result(listOf(near), clearance = 1.0))
            json shouldContain "\"distanceMm\":0.99999999"
            interferenceText(result(listOf(near), clearance = 1.0)) shouldContain "distance 0.99999999 mm"
        }

        "the length is estimated before anything is built" {
            val long =
                InterferenceResult(
                    0.0,
                    List(2) { ReportInstance("p".repeat(1_000), "n") },
                    emptyList(),
                    0,
                    10.0,
                    emptyList(),
                )
            (estimatedReportLength(long, true) >= 2_000) shouldBe true
            val many =
                InterferenceResult(
                    0.0,
                    long.instances,
                    List(100) { pair(PairRelation.Contact, false) },
                    0,
                    10.0,
                    emptyList(),
                )
            (estimatedReportLength(many, false) > estimatedReportLength(many, true) + 100_000) shouldBe true
        }
    })
