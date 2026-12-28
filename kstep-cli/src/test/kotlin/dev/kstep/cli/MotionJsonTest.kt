package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.preview.MotionRefusal
import dev.kstep.preview.PreviewContentKind
import dev.kstep.preview.PreviewFreedom
import dev.kstep.preview.PreviewJointRatio
import dev.kstep.preview.PreviewMotion
import dev.kstep.preview.PreviewNotDrivable
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewStop
import dev.kstep.preview.RenderFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The `motion` key of the desktop worker (ADR-0225). */
class MotionJsonTest :
    StringSpec({
        fun rendered(motion: PreviewMotion?) =
            PreviewOutcome.Rendered(
                bytes = ByteArray(0),
                format = RenderFormat.GLB,
                contentKind = PreviewContentKind.GEOMETRY,
                fallbackReason = null,
                noticeLines = emptyList(),
                occt = OcctAvailability.Unavailable("test"),
                model = null,
                geometry = null,
                glb = null,
                warnings = emptyList(),
                motion = motion,
            )

        fun motion(
            stops: Int = 2,
            groups: Int = 1,
        ) = PreviewMotion(
            listOf(
                PreviewFreedom(
                    joint = "slide",
                    unit = "mm",
                    joints = listOf(PreviewJointRatio("slide", "mm", 1.0)),
                    held = emptyList(),
                    limited = emptyList(),
                    groups = groups,
                    partGroup = intArrayOf(-1, 0),
                    stops = (0 until stops).map { i -> PreviewStop(i * 1.0, List(groups) { DoubleArray(12) { 0.5 } }) },
                ),
            ),
            listOf(PreviewNotDrivable("x", MotionRefusal.NO_RANGE)),
        )

        "the key is there only for the desktop worker and only when there is something to say" {
            val outcome = rendered(motion())
            val json = successJson("o.glb", outcome, null, includeParts = true)
            val block = json["motion"]!!.jsonObject
            block["version"]!!.jsonPrimitive.content shouldBe "1"
            block["freedoms"]!!.jsonArray.size shouldBe 1
            block["notDrivable"]!!
                .jsonArray[0]
                .jsonObject["reason"]!!
                .jsonPrimitive.content shouldBe "no_range"
            successJson("o.glb", outcome, null).containsKey("motion") shouldBe false
            successJson("o.glb", rendered(null), null, includeParts = true).containsKey("motion") shouldBe false
            val empty = rendered(PreviewMotion(emptyList(), emptyList()))
            successJson("o.glb", empty, null, includeParts = true).containsKey("motion") shouldBe false
        }

        "the public result is the same with and without motion" {
            successJson("o.glb", rendered(motion()), null) shouldBe successJson("o.glb", rendered(null), null)
        }

        "motion that is too large is left out and the rest stays" {
            val large = successJson("o.glb", rendered(motion(stops = 361, groups = 500)), null, includeParts = true)
            large.containsKey("motion") shouldBe false
            large.containsKey("status") shouldBe true
        }
    })
