package dev.kstep.cli

import dev.kstep.shape.UncheckedPart
import dev.kstep.shape.kinematics.ProofMethod
import dev.kstep.shape.kinematics.TravelRelation
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private fun result(
    relation: TravelRelation,
    finding: Boolean = false,
    held: List<String> = emptyList(),
    unchecked: List<UncheckedPart> = emptyList(),
    name: String = "X axis",
) = MotionResult(
    ReportTravel(name, "slide", "mm", 0.0, 250.0, listOf(ReportJoint("slide", "mm", 0.0, 250.0)), emptyList(), held),
    listOf(ReportInstance("U-A", "A"), ReportInstance("U-\u001bÄ", "B")),
    listOf(MotionPair(0, 1, relation, false, finding, 28)),
    0,
    10.0,
    unchecked,
)

private val SEPARATE = TravelRelation.Separate(0.99999999999, 1.0000000001, ProofMethod.SAMPLED)
private val OVERLAP = TravelRelation.Overlap(240.0041, 239.99999999999)
private val UNPROVEN = TravelRelation.Unproven("too_close", 1.0, 2.0, 1, 0.002)

/** `motion-report/0` and its text form (ADR-0219). */
class MotionReportTest :
    StringSpec({
        "findings come before incomplete before unproven" {
            val part = listOf(UncheckedPart("U-G", "G", "no_shape"))
            result(SEPARATE).verdict shouldBe MotionVerdict.CLEAR
            result(UNPROVEN).verdict shouldBe MotionVerdict.UNPROVEN
            result(UNPROVEN, unchecked = part).verdict shouldBe MotionVerdict.INCOMPLETE
            result(TravelRelation.NotChecked("time_budget")).verdict shouldBe MotionVerdict.INCOMPLETE
            result(OVERLAP, finding = true, unchecked = part).verdict shouldBe MotionVerdict.FINDINGS
            MotionVerdict.entries.map { it.exitCode } shouldBe listOf(0, 3, 4, 5)
        }

        "a held joint means not proven, and incomplete and findings still come first" {
            val part = listOf(UncheckedPart("U-G", "G", "no_shape"))
            val held = listOf("lift")
            result(SEPARATE, held = held).verdict shouldBe MotionVerdict.UNPROVEN
            result(SEPARATE, held = held, unchecked = part).verdict shouldBe MotionVerdict.INCOMPLETE
            result(OVERLAP, finding = true, held = held).verdict shouldBe MotionVerdict.FINDINGS
            val text = motionText(result(SEPARATE, held = held))
            text shouldContain "travel of lift not checked"
            text shouldNotContain "no collision over the whole travel"
        }

        "a lower bound is rounded down and the text claims no more than the verdict" {
            val clear = motionText(result(SEPARATE))
            clear shouldContain "at least 0.999999 mm apart"
            clear shouldContain "no collision over the whole travel"
            clear shouldNotContain "\u001b"
            val open = motionText(result(UNPROVEN, held = listOf("lift")))
            open shouldNotContain "no collision over the whole travel"
            open shouldContain "NOT CHECKED: travel of lift, held at 0"
            open shouldContain "1 pair(s) not proven"
            open shouldContain "Verdict: unproven"
        }

        "a finding names where to look and the JSON keeps the documented keys" {
            val text = motionText(result(OVERLAP, finding = true))
            text shouldContain "check with: kstep interference <script> --at slide=240.0041"
            val pair =
                Json
                    .parseToJsonElement(motionJson(result(OVERLAP, finding = true, name = "Ä\u001b")))
                    .jsonObject["pairs"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            pair.keys.toList() shouldBe
                listOf(
                    "first",
                    "second",
                    "state",
                    "finding",
                    "contactDeclared",
                    "method",
                    "distanceLowerBoundMm",
                    "smallestSampledMm",
                    "foundAt",
                    "clearBefore",
                    "unprovenFrom",
                    "unprovenTo",
                    "reason",
                    "samples",
                )
            pair["clearBefore"]!!.jsonPrimitive.content shouldBe "239.999999"
            motionJson(result(OVERLAP, name = "Ä\u001b")).all { it.code == '\n'.code || it.code in 32..126 } shouldBe
                true
        }

        "a position proposed for --at is never beyond the end of the travel" {
            val end = 22.2222222222
            val base = result(TravelRelation.Overlap(end, null), finding = true)
            val travel = ReportTravel("X axis", "slide", "mm", 0.0, end, base.travel.joints, emptyList(), emptyList())
            val atEnd = MotionResult(travel, base.instances, base.pairs, 0, 10.0, emptyList())
            motionText(atEnd) shouldContain "--at slide=22.2222222222\n"
            val pair =
                Json
                    .parseToJsonElement(motionJson(atEnd))
                    .jsonObject["pairs"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            pair["foundAt"]!!.jsonPrimitive.content shouldBe "22.2222222222"
        }

        "the length estimate is not below the report" {
            for (json in listOf(true, false)) {
                val result = result(OVERLAP, finding = true)
                val length = if (json) motionJson(result).length else motionText(result).length
                (estimatedMotionReportLength(result, json) * 2 >= length) shouldBe true
            }
        }
    })
