package dev.kstep.desktop.run

import dev.kstep.desktop.pick.TestScenes
import dev.kstep.desktop.pick.TestScenes.triangle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The motion block is hostile input: it is taken as a whole or not at all (ADR-0225). */
class MotionParserTest :
    StringSpec({
        val (_, table) = TestScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
        val identity = "[1,0,0,0,0,1,0,0,0,0,1,0]"
        val shifted = "[1,0,0,5,0,1,0,0,0,0,1,0]"

        fun block(
            version: String = "1",
            joint: String = "\"slide\"",
            unit: String = "\"mm\"",
            joints: String = """[{"id":"slide","unit":"mm","perUnit":1}]""",
            groups: String = "1",
            partGroup: String = "[-1,0]",
            stops: String = """[{"v":0,"m":[$identity]},{"v":5,"m":[$shifted]}]""",
            notDrivable: String = "[]",
        ) = """{"motion":{"version":$version,"freedoms":[{"joint":$joint,"unit":$unit,"joints":$joints,
            "held":[],"limited":[],"groups":$groups,"partGroup":$partGroup,"stops":$stops}],
            "notDrivable":$notDrivable}}"""

        fun parse(text: String) = MotionParser.parse(Json.parseToJsonElement(text).jsonObject, table)

        fun stops(
            v: String,
            matrix: String,
        ) = """[{"v":0,"m":[$identity]},{"v":$v,"m":[$matrix]}]"""

        "a sound block is read" {
            val motion = parse(block()).shouldNotBeNull()
            motion.freedoms
                .single()
                .stops.size shouldBe 2
            motion.freedoms
                .single()
                .partGroup
                .toList() shouldBe listOf(-1, 0)
        }

        "anything else is dropped as a whole" {
            val giant = List(100_000) { "0" }.joinToString(",", "[", "]")
            val bad =
                listOf(
                    "{}",
                    """{"motion":3}""",
                    block(version = "2"),
                    block(version = "\"1\""),
                    block(joint = "\"1x\""),
                    block(joint = "\"a b\""),
                    block(unit = "\"m\""),
                    block(joints = "[]"),
                    block(joints = """[{"id":"slide","unit":"mm","perUnit":"NaN"}]"""),
                    block(groups = "0"),
                    block(groups = "33"),
                    block(partGroup = "[-1]"),
                    block(partGroup = "[-1,1]"),
                    block(partGroup = "[-1,-1]"),
                    block(partGroup = giant),
                    block(stops = """[{"v":0,"m":[$identity]}]"""),
                    block(stops = stops("0", identity)),
                    block(stops = """[{"v":1,"m":[$identity]},{"v":5,"m":[$identity]}]"""),
                    block(stops = stops("-1", shifted)),
                    block(stops = stops("1e10", shifted)),
                    block(stops = stops("\"5\"", shifted)),
                    block(stops = stops("5", "[1,0,0,5]")),
                    block(stops = stops("5", "[-1,0,0,5,0,1,0,0,0,0,1,0]")),
                    block(stops = stops("5", "[2,0,0,5,0,1,0,0,0,0,1,0]")),
                    block(stops = stops("5", "[1,0,0,2e7,0,1,0,0,0,0,1,0]")),
                    block(stops = """[{"v":0,"m":[$shifted]},{"v":5,"m":[$shifted]}]"""),
                    block(stops = """[{"v":0,"m":$giant},{"v":5,"m":[$shifted]}]"""),
                    block(notDrivable = """[{"joint":"x","reason":"boom"}]"""),
                    block(notDrivable = """[{"joint":"slide","reason":"no_range"}]"""),
                )
            bad.forEach { parse(it).shouldBeNull() }
        }
    })
