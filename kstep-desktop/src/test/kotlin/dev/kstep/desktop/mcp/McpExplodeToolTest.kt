package dev.kstep.desktop.mcp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

private const val EXPLODE = "kstep_desktop_set_explode"
private const val OPTIONS = "kstep_desktop_set_view_options"

/** `set_explode` and `set_view_options` (ADR-0157). */
class McpExplodeToolTest :
    StringSpec({
        "percent is set in steps of five".config(timeout = 60.seconds) {
            withRig { rig ->
                for ((percent, step) in listOf(50 to 10, 100 to 20, 0 to 0)) {
                    val r = rig.call(EXPLODE, """{"percent":$percent}""")
                    r.body
                        .getValue("changed")
                        .jsonPrimitive.boolean shouldBe true
                    r.body
                        .getValue("percent")
                        .jsonPrimitive.int shouldBe percent
                    rig.port.explodeStep shouldBe step
                }
                rig
                    .call(EXPLODE, """{"percent":0}""")
                    .body
                    .getValue("changed")
                    .jsonPrimitive.boolean shouldBe false
                rig.port.explodeSets shouldBe 3
                rig.port.cameraSets shouldBe 0
            }
        }

        "a value outside the steps is refused with the reason".config(timeout = 60.seconds) {
            withRig { rig ->
                for (args in listOf("""{"percent":52}""", """{"percent":105}""", """{"percent":-5}""")) {
                    val r = rig.call(EXPLODE, args)
                    r.code shouldBe "INVALID_ARGUMENTS"
                    r.body
                        .getValue("reason")
                        .jsonPrimitive.content shouldBe "percent must be 0..100 in steps of 5"
                }
                rig.call(EXPLODE, "{}").code shouldBe "INVALID_ARGUMENTS"
                rig.port.explodeSets shouldBe 0
            }
        }

        "a model that cannot be exploded allows 0 only, no model is not found".config(timeout = 60.seconds) {
            withRig(FakePort().also { it.explodeReason = "Needs an assembly" }) { rig ->
                rig.call(EXPLODE, """{"percent":55}""").code shouldBe "NOT_AVAILABLE"
                rig.call(EXPLODE, """{"percent":0}""").isError shouldBe false
                rig.port.explodeSets shouldBe 0
            }
            withRig(FakePort().also { it.modelShown = false }) { rig ->
                rig.call(EXPLODE, """{"percent":5}""").code shouldBe "NOT_FOUND"
                rig.port.explodeSets shouldBe 0
            }
        }

        "explode and the view options need the permission".config(timeout = 60.seconds) {
            withRig(allow = false) { rig ->
                rig.call(EXPLODE, """{"percent":5}""").code shouldBe "ACTIONS_DISABLED"
                rig.call(OPTIONS, """{"softWrap":"on"}""").code shouldBe "ACTIONS_DISABLED"
                rig.port.log.shouldBeEmpty()
            }
        }

        "a view option left out stays as it is".config(timeout = 60.seconds) {
            withRig { rig ->
                rig.call(OPTIONS, """{"softWrap":"on"}""").isError shouldBe false
                rig.call(OPTIONS, """{"treePanel":"off"}""").isError shouldBe false
                rig.port.optionSets shouldBe listOf(true to null, null to false)
                val same = rig.call(OPTIONS, """{"softWrap":"on","treePanel":"off"}""")
                same.body
                    .getValue("changed")
                    .jsonPrimitive.boolean shouldBe false
                rig.port.optionSets.size shouldBe 2
                for (args in listOf("{}", """{"softWrap":true}""", """{"softWrap":"yes"}""")) {
                    rig.call(OPTIONS, args).code shouldBe "INVALID_ARGUMENTS"
                }
            }
        }

        "the tree panel needs a tree, and nothing changes without one".config(timeout = 60.seconds) {
            val port = FakePort().also { it.options = McpViewOptions(false, true, treeAvailable = false) }
            withRig(port) { rig ->
                val r = rig.call(OPTIONS, """{"softWrap":"on","treePanel":"off"}""")
                r.code shouldBe "NOT_AVAILABLE"
                r.body
                    .getValue("reason")
                    .jsonPrimitive.content shouldBe "the model has no assembly tree"
                rig.port.optionSets.shouldBeEmpty()
                rig.call(OPTIONS, """{"softWrap":"on"}""").isError shouldBe false
            }
        }
    })
