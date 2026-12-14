package dev.kstep.desktop.mcp

import dev.kstep.desktop.pick.ContourCheck
import dev.kstep.desktop.pick.ContourKeep
import dev.kstep.desktop.pick.ContourRules
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionMachine
import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.Visibility
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

private const val SET = "kstep_desktop_set_section"
private const val VISIBILITY = "kstep_desktop_set_visibility"

private fun portWithModel() =
    FakePort().also {
        it.sceneOf("a", "b", "c")
        val frame = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(10.0, 20.0, 40.0))
        it.section = McpSectionStatus(SectionState.OFF, frame, false, emptyList())
    }

private fun ActionRig.reason(
    name: String,
    args: String,
): String? {
    val r = call(name, args)
    r.code shouldBe "INVALID_ARGUMENTS"
    return r.body["reason"]?.jsonPrimitive?.content
}

class McpSectionToolsTest :
    StringSpec({
        "a number argument takes JSON numbers in range only".config(timeout = 60.seconds) {
            val arg = NumberArg("n", "n", false, 0.0, 100.0, "bad")

            fun read(json: String) = arg.read(Json.parseToJsonElement(json))
            listOf("0", "100", "12.5", "1e1").forEach { read(it) shouldBe it.toDouble() }
            listOf("\"5\"", "1e400", "-0.1", "100.1", "true", "null", "[1]").forEach { read(it) shouldBe null }
            arg.read(JsonPrimitive(Double.NaN)) shouldBe null
        }

        "a box argument takes exactly two triples of numbers".config(timeout = 60.seconds) {
            val arg = PercentBoxArg("box", "box", "bad")

            fun read(json: String) = arg.read(Json.parseToJsonElement(json))
            (read("""{"minPercent":[0,0,0],"maxPercent":[100,50,1]}""") != null) shouldBe true
            listOf(
                """{"minPercent":[0,0,0]}""",
                """{"minPercent":[0,0,0],"maxPercent":[1,1,1],"x":1}""",
                """{"minPercent":[0,0],"maxPercent":[1,1,1]}""",
                """{"minPercent":[0,0,0,0],"maxPercent":[1,1,1]}""",
                """{"minPercent":[0,0,"1"],"maxPercent":[1,1,1]}""",
                """{"minPercent":[0,0,1e999],"maxPercent":[1,1,1]}""",
                """[0,0,0]""",
            ).forEach { read(it) shouldBe null }
        }

        "every rule of set_section has its fixed reason and changes nothing".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                rig.reason(SET, """{"mode":"x","positionPercent":101}""") shouldBe SectionMachine.BAD_POSITION
                rig.reason(SET, """{"mode":"x","positionPercent":"5"}""") shouldBe SectionMachine.BAD_POSITION
                rig.reason(SET, """{"mode":"box","box":{"minPercent":[0,0,0]}}""") shouldBe SectionMachine.BAD_BOX
                rig.reason(
                    SET,
                    """{"mode":"box","box":{"minPercent":[50,0,0],"maxPercent":[50.5,100,100]}}""",
                ) shouldBe SectionMachine.BAD_SPAN
                val planeOnly = "positionPercent and keep are only for mode x, y or z"
                rig.reason(SET, """{"mode":"off","positionPercent":5}""") shouldBe planeOnly
                rig.reason(SET, """{"mode":"box","keep":"above"}""") shouldBe planeOnly
                rig.reason(
                    SET,
                    """{"mode":"y","box":{"minPercent":[0,0,0],"maxPercent":[100,100,100]}}""",
                ) shouldBe "box is only for mode box"
                rig.call(SET, "{}").code shouldBe "INVALID_ARGUMENTS"
                rig.call(SET, """{"mode":"w"}""").code shouldBe "INVALID_ARGUMENTS"
                port.sectionSets shouldBe 0
            }
        }

        "set, read back and clear".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                val set = rig.call(SET, """{"mode":"y","positionPercent":25,"keep":"above"}""").body
                set.getValue("changed").jsonPrimitive.boolean shouldBe true
                set.getValue("status").jsonPrimitive.content shouldBe "computing"
                val section = set.getValue("section").jsonObject
                section.getValue("mode").jsonPrimitive.content shouldBe "y"
                section.getValue("keep").jsonPrimitive.content shouldBe "above"
                section.getValue("worldCoordinate").jsonPrimitive.double shouldBe 5.0
                // the same path as the window: the state equals what the machine gives
                port.section.state shouldBe
                    SectionMachine.apply(
                        SectionState.OFF,
                        SectionMode.Y,
                        25.0,
                        dev.kstep.desktop.pick.SectionKeep.Above,
                    )
                rig
                    .call(SET, """{"mode":"y"}""")
                    .body
                    .getValue("changed")
                    .jsonPrimitive.boolean shouldBe false
                val box =
                    rig
                        .call(SET, """{"mode":"box","box":{"minPercent":[0,10,20],"maxPercent":[50,60,70]}}""")
                        .body
                        .getValue("section")
                        .jsonObject
                        .getValue("box")
                        .jsonObject
                box.getValue("minWorld").jsonArray.map { it.jsonPrimitive.double } shouldBe listOf(0.0, 2.0, 8.0)
                rig
                    .call(SET, """{"mode":"off"}""")
                    .body
                    .getValue("status")
                    .jsonPrimitive.content shouldBe "ready"
                port.section.state.mode shouldBe SectionMode.Off
            }
        }

        "a contour is set, normalised and read back".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                val set =
                    rig
                        .call(SET, """{"mode":"contour","axis":"y","points":[[10,10],[90,10],[50,90],[10,10]]}""")
                        .body
                set.getValue("changed").jsonPrimitive.boolean shouldBe true
                set.getValue("status").jsonPrimitive.content shouldBe "computing"
                val section = set.getValue("section").jsonObject
                section.getValue("mode").jsonPrimitive.content shouldBe "contour"
                section.getValue("keep").jsonPrimitive.content shouldBe "outside"
                section.getValue("positionPercent").jsonPrimitive.double shouldBe 50.0
                section.containsKey("worldCoordinate") shouldBe false
                val contour = section.getValue("contour").jsonObject
                contour.getValue("axis").jsonPrimitive.content shouldBe "y"
                contour.getValue("plane").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("x", "z")

                fun pairs(key: String) =
                    contour.getValue(key).jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
                pairs("pointsPercent") shouldBe
                    listOf(listOf(10.0, 10.0), listOf(90.0, 10.0), listOf(50.0, 90.0))
                // the frame is 10 x 20 x 40
                pairs("pointsWorld") shouldBe listOf(listOf(1.0, 4.0), listOf(9.0, 4.0), listOf(5.0, 36.0))
                contour.getValue("areaPercent").jsonPrimitive.double shouldBe 32.0
                // keep alone keeps the contour; leaving and coming back keeps it too
                rig.call(SET, """{"mode":"contour","keep":"inside"}""")
                port.section.state.contourKeep shouldBe ContourKeep.Inside
                rig.call(SET, """{"mode":"off"}""")
                rig
                    .call(SET, """{"mode":"contour"}""")
                    .body
                    .getValue("changed")
                    .jsonPrimitive.boolean shouldBe true
                port.section.state.contourPointCount shouldBe 3
            }
        }

        "every rule of a contour has its fixed reason and changes nothing".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                fun contour(rest: String) = rig.reason(SET, """{"mode":"contour",$rest}""")
                rig.reason(SET, """{"mode":"contour"}""") shouldBe ContourRules.NEEDED
                val many = List(65) { "[${it % 10},${it / 10}]" }.joinToString(",")
                contour(""""points":[$many]""") shouldBe ContourRules.BAD_COUNT
                contour(""""points":[]""") shouldBe ContourRules.BAD_COUNT
                contour(""""points":[[1,1],[9,1],["5",9]]""") shouldBe ContourRules.BAD_VALUE
                contour(""""points":[[1,1],[9,1],[5,101]]""") shouldBe ContourRules.BAD_VALUE
                contour(""""points":[[1,1],[9,1],[5,9,1]]""") shouldBe ContourRules.BAD_VALUE
                contour(""""points":"all"""") shouldBe ContourRules.BAD_VALUE
                contour(""""keep":"below"""") shouldBe ContourRules.BAD_KEEP
                contour(""""positionPercent":5""") shouldBe "positionPercent is only for mode x, y or z"
                contour(""""box":{"minPercent":[0,0,0],"maxPercent":[100,100,100]}""") shouldBe
                    "box is only for mode box"
                rig.reason(SET, """{"mode":"x","keep":"inside"}""") shouldBe ContourRules.BAD_KEEP
                rig.reason(SET, """{"mode":"off","keep":"outside"}""") shouldBe ContourRules.BAD_KEEP
                val only = "axis and points are only for mode contour"
                rig.reason(SET, """{"mode":"x","axis":"z"}""") shouldBe only
                rig.reason(SET, """{"mode":"box","points":[[1,1],[9,1],[5,9]]}""") shouldBe only
                port.sectionSets shouldBe 0
                port.section.state shouldBe SectionState.OFF
            }
        }

        "the window and the tool say the same about the same points".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                listOf(
                    listOf(1, 1, 9, 9, 9, 1, 1, 9),
                    listOf(0, 0, 9, 0, 9, 9, 0, 9),
                    listOf(10, 10, 10, 10, 90, 10, 50, 90),
                    listOf(10, 10, 90, 10),
                ).forEach { values ->
                    val json = values.chunked(2).joinToString(",") { "[${it[0]},${it[1]}]" }
                    val window = ContourRules.validate(DoubleArray(values.size) { values[it].toDouble() })
                    rig.reason(SET, """{"mode":"contour","points":[$json]}""") shouldBe
                        (window as ContourCheck.Bad).reason
                }
            }
        }

        "a flat face cannot take a contour".config(timeout = 60.seconds) {
            val port = portWithModel()
            val flat = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(10.0, 20.0, 0.0))
            port.section = McpSectionStatus(SectionState.OFF, flat, false, emptyList())
            withRig(port) { rig ->
                rig.reason(SET, """{"mode":"contour","axis":"x","points":[[1,1],[9,1],[5,9]]}""") shouldBe
                    ContourRules.FLAT_FACE
                port.sectionSets shouldBe 0
            }
        }

        "without a model a cut is an error and off changes nothing".config(timeout = 60.seconds) {
            val port = FakePort()
            withRig(port) { rig ->
                val r = rig.call(SET, """{"mode":"x"}""")
                r.code shouldBe "NOT_FOUND"
                r.body
                    .getValue("reason")
                    .jsonPrimitive.content shouldBe "no model is shown"
                rig
                    .call(SET, """{"mode":"off"}""")
                    .body
                    .getValue("changed")
                    .jsonPrimitive.boolean shouldBe false
                port.sectionSets shouldBe 0
            }
        }

        "set_section is refused without the permission".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port, allow = false) { rig ->
                rig.call(SET, """{"mode":"x"}""").code shouldBe "ACTIONS_DISABLED"
                port.sectionSets shouldBe 0
            }
        }

        "transparent and opaque are explicit; the opacity is applied in the same step".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                fun mode(i: Int) = port.visibilityState.leafStates[port.scene!!.visibilityScene.partKey[i]]
                rig.call(VISIBILITY, """{"action":"hide","parts":["a","b"]}""")
                val before = port.log.count { it == "setVisibility" }
                val r =
                    rig
                        .call(VISIBILITY, """{"action":"transparent","parts":["a"],"opacityPercent":40}""")
                        .body
                port.log.count { it == "setVisibility" } shouldBe before + 1
                r.getValue("opacityPercent").jsonPrimitive.int shouldBe 40
                mode(0) shouldBe Visibility.Transparent
                rig.call(VISIBILITY, """{"action":"opaque","parts":["a","b"]}""")
                mode(0) shouldBe null
                mode(1) shouldBe Visibility.Hidden
            }
        }

        "the opacity rules".config(timeout = 60.seconds) {
            val port = portWithModel()
            withRig(port) { rig ->
                val range = "opacityPercent must be 5..60 in steps of 5"
                rig.reason(VISIBILITY, """{"opacityPercent":27}""") shouldBe range
                rig.reason(VISIBILITY, """{"opacityPercent":65}""") shouldBe range
                rig.reason(VISIBILITY, """{"opacityPercent":30}""") shouldBe "no transparent parts"
                rig.reason(
                    VISIBILITY,
                    """{"action":"hide","parts":["a"],"opacityPercent":30}""",
                ) shouldBe "no transparent parts"
                port.log.count { it == "setVisibility" } shouldBe 0
                rig.call(VISIBILITY, "{}").code shouldBe "INVALID_ARGUMENTS"
                rig.call(VISIBILITY, """{"opacityPercent":30,"parts":["a"]}""").code shouldBe "INVALID_ARGUMENTS"
                rig.call(VISIBILITY, """{"action":"transparent","parts":["c"]}""")
                rig
                    .call(VISIBILITY, """{"opacityPercent":30}""")
                    .body
                    .getValue("opacityPercent")
                    .jsonPrimitive.int shouldBe 30
            }
        }

        "the view of a section compares by value and caps the names" {
            val frame = SectionFrame(DoubleArray(3), doubleArrayOf(1.0, 1.0, 1.0))
            val status = McpSectionStatus(SectionState(SectionMode.X), frame, false, List(60) { "p‮$it" })
            McpSectionView.of(status) shouldBe McpSectionView.of(status)
            val view = McpSectionView.of(status)
            view.uncapped.size shouldBe 50
            view.uncappedCount shouldBe 60
            view.uncapped.first().contains('‮') shouldBe false
            view
                .json()
                .getValue("mode")
                .jsonPrimitive.content shouldBe "x"
            McpSectionView.EMPTY.mode shouldBe "off"
        }
    })
