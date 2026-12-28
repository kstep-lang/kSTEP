package dev.kstep.tests

import dev.kstep.cli.McpMotionRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.JointListResponse
import dev.kstep.mcp.MotionFailureKind
import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionRunResponse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** `kstep motion` (ADR-0219) in real processes on the linear axis. */
class OcctMotionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-motion-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val axis = OcctMotionTest::class.java.getResource("/linear-axis.kstep.kts")!!.readText()

        afterSpec { workDir.deleteRecursively() }

        fun replaced(
            text: String,
            old: String,
            new: String,
        ): String {
            text shouldContain old
            return text.replace(old, new)
        }

        val contact = "    contact(uBed, uBlock)\n"
        val slideRange = "rangeMm = 0.0..250.0"
        val shortAxis = replaced(axis, slideRange, "rangeMm = 0.0..230.0")

        class Run(
            val exitCode: Int,
            val stdout: String,
            val stderr: String,
        ) {
            val json: JsonObject by lazy { Json.parseToJsonElement(stdout).jsonObject }

            fun pairs(): List<JsonObject> = json["pairs"]!!.jsonArray.map { it.jsonObject }

            /** The pair of two instance paths. */
            fun pair(
                a: String,
                b: String,
            ): JsonObject {
                val index =
                    json["instances"]!!.jsonArray.associate {
                        it.jsonObject["path"]!!.jsonPrimitive.content to
                            it.jsonObject["index"]!!.jsonPrimitive.content
                    }
                val wanted = setOf(index.getValue(a), index.getValue(b))
                return pairs().single {
                    setOf(it["first"]!!.jsonPrimitive.content, it["second"]!!.jsonPrimitive.content) == wanted
                }
            }
        }

        fun cli(
            command: String,
            script: String,
            vararg args: String,
        ): Run {
            File(workDir, "m.kstep.kts").writeText(script)
            val result = runner.run(command, "m.kstep.kts", *args, timeoutSeconds = 170)
            return Run(result.exitCode, result.stdout, result.stderr)
        }

        fun motion(
            script: String,
            vararg args: String,
        ): Run = cli("motion", script, "--format", "json", *args)

        fun JsonObject.value(key: String): String = this[key]!!.jsonPrimitive.content

        "the whole axis finds only the block and the carriage".config(enabled = available, timeout = limit) {
            val run = motion(axis)
            run.exitCode shouldBe 3
            val finding = run.pairs().single { it.value("finding") == "true" }
            finding shouldBe run.pair("U-BLOCK", "U-CARRIAGE")
            finding.value("state") shouldBe "overlap"
            (finding.value("foundAt").toDouble() in 240.0..240.02) shouldBe true
            (finding.value("clearBefore").toDouble() in 239.9..240.0) shouldBe true
            val spindle = run.pair("U-SPINDLE", "U-CARRIAGE")
            spindle.value("state") shouldBe "separate"
            (spindle.value("distanceLowerBoundMm").toDouble() in 1e-9..1.0) shouldBe true
            (spindle.value("samples").toInt() <= 200) shouldBe true
            cli("motion", axis).stdout shouldContain "--at slide="
        }

        "a range that stops before the block is clear and names the limited joint"
            .config(enabled = available, timeout = limit) {
                val run = motion(shortAxis)
                run.exitCode shouldBe 0
                run.json.value("verdict") shouldBe "clear"
                run.json["travel"]!!.jsonObject["limitedJoints"].toString() shouldContain "spindle"
            }

        "without the declaration the block on the bed is a finding".config(enabled = available, timeout = limit) {
            val run = motion(replaced(shortAxis, contact, ""))
            run.exitCode shouldBe 3
            run.pair("U-BED", "U-BLOCK").value("finding") shouldBe "true"
            run.pair("U-BED", "U-BLOCK").value("state") shouldBe "contact"
        }

        "a declaration never excuses an overlap".config(enabled = available, timeout = limit) {
            val run = motion(replaced(axis, contact, contact + "    contact(uBlock, uCarriage)\n"))
            run.exitCode shouldBe 3
            run.pair("U-BLOCK", "U-CARRIAGE").value("state") shouldBe "overlap"
            run.pair("U-BLOCK", "U-CARRIAGE").value("finding") shouldBe "true"
        }

        "a declared carriage gliding on the bed is proven by the slab".config(enabled = available, timeout = limit) {
            // The carriage sits 1 mm lower, on the bed; the spindle keeps play in the bore.
            val lowered = replaced(shortAxis, "vec(20.0, 10.0, 21.0)", "vec(20.0, 10.0, 20.0)")
            val gliding = replaced(lowered, "82.0, -1.0, 30.0, 19.0", "82.0, -1.0, 30.0, 20.0")
            val run = motion(replaced(gliding, contact, contact + "    contact(uBed, uCarriage)\n"))
            run.exitCode shouldBe 0
            val pair = run.pair("U-BED", "U-CARRIAGE")
            pair.value("state") shouldBe "contact"
            pair.value("method") shouldBe "slab"
        }

        // The stop block gets its own freedom.
        fun withFeed(text: String): String =
            replaced(
                replaced(text, "ground(uBed, uBlock)", "ground(uBed)"),
                "        drive(motor)\n",
                "        drive(motor)\n" +
                    "        val stop = link(\"stop\", uBlock)\n" +
                    "        prismatic(\"feed\", frame, stop, at = onAxis, axis = Vec3.Y, rangeMm = 0.0..10.0)\n",
            )

        "a second freedom needs --joint and is named as not checked".config(enabled = available, timeout = limit) {
            val two = withFeed(shortAxis)
            val without = motion(two)
            without.exitCode shouldBe 1
            without.stdout shouldBe ""
            without.stderr shouldContain "KSTEP-T-002"
            without.stderr shouldContain "feed"
            val chosen = motion(two, "--joint", "feed")
            chosen.json["travel"]!!.jsonObject.value("joint") shouldBe "feed"
            chosen.json["travel"]!!.jsonObject["heldJoints"].toString() shouldContain "slide"
            cli("motion", two, "--joint", "feed").stdout shouldContain "NOT CHECKED: travel of slide"
            // The 5 comes from the held joint: no pair is unproven.
            chosen.exitCode shouldBe 5
            chosen.json.value("verdict") shouldBe "unproven"
            chosen.pairs().none { it.value("state") == "unproven" } shouldBe true
        }

        "a finding comes before a held joint, and one freedom with --joint is a pass"
            .config(enabled = available, timeout = limit) {
                motion(withFeed(axis), "--joint", "slide").exitCode shouldBe 3
                motion(shortAxis, "--joint", "slide").exitCode shouldBe 0
            }

        "a joint without a declared range is checked at both ends of the travel"
            .config(enabled = available, timeout = limit) {
                // 1e-6 mm per turn: the spindle angle is 3.6e9 degrees at -10 (over the limit of 1e9), 3.6e8 at 1.
                val fine =
                    replaced(
                        replaced(axis, "pitchMm = 5.0", "pitchMm = 1e-6"),
                        ", rangeDeg = -18000.0..0.0",
                        "",
                    )
                val run = motion(replaced(fine, slideRange, "rangeMm = -10.0..1.0"))
                run.exitCode shouldBe 1
                run.stdout shouldBe ""
                run.stderr shouldContain "KSTEP-K-010"
                run.stderr shouldNotContain "KSTEP-X-006"
            }

        "a flat on the spindle needs more positions than the round spindle"
            .config(enabled = available, timeout = limit) {
                val shortSlide = replaced(axis, slideRange, "rangeMm = 0.0..10.0")
                val round = motion(shortSlide)
                val flattened =
                    replaced(
                        shortSlide,
                        "    shape(spindle, OcctKernel.makeCylinder(5.0, 380.0, 10.0, 40.0, 40.0, 1.0, 0.0, 0.0))\n",
                        "    val rod = OcctKernel.makeCylinder(5.0, 380.0, 10.0, 40.0, 40.0, 1.0, 0.0, 0.0)\n" +
                            "    val flat = OcctKernel.makeBox(400.0, 10.0, 10.0)\n" +
                            "    val placedFlat = OcctKernel.transformed(flat, " +
                            "dev.kstep.geometry.Placement.translation(0.0, 35.0, 44.0))\n" +
                            "    shape(spindle, OcctKernel.cut(rod, placedFlat))\n",
                    )
                val run = motion(flattened)
                run.exitCode shouldBe 0
                val pair = run.pair("U-SPINDLE", "U-CARRIAGE")
                (
                    pair
                        .value(
                            "samples",
                        ).toInt() > round.pair("U-SPINDLE", "U-CARRIAGE").value("samples").toInt()
                ) shouldBe
                    true
            }

        "a declared fit without a flat face stays unproven".config(enabled = available, timeout = limit) {
            // The bore of the carriage gets the radius of the spindle: the parts glide on a curved face.
            val fitting = replaced(shortAxis, "makeCylinder(6.0, 82.0", "makeCylinder(5.0, 82.0")
            val run = motion(replaced(fitting, contact, contact + "    contact(uSpindle, uCarriage)\n"))
            run.exitCode shouldBe 5
            run.pair("U-SPINDLE", "U-CARRIAGE").value("state") shouldBe "unproven"
        }

        fun mcp(
            script: String,
            joint: String? = null,
        ): MotionRunResponse {
            val file = File(workDir, "mcp.kstep.kts")
            file.writeText(script)
            return runBlocking { McpMotionRunner().check(MotionRunRequest(file.toPath().toAbsolutePath(), joint)) }
        }

        "the MCP report of the linear axis is that of the command line"
            .config(enabled = available, timeout = limit) {
                val checked = mcp(axis).shouldBeInstanceOf<MotionRunResponse.Checked>()
                checked.document shouldBe motion(axis).json
            }

        "over MCP a second movement is an error without joint, else unproven"
            .config(enabled = available, timeout = limit) {
                val two = withFeed(shortAxis)
                val failed = mcp(two).shouldBeInstanceOf<MotionRunResponse.Failed>()
                failed.kind shouldBe MotionFailureKind.MOTION_ERROR
                failed.code shouldBe "KSTEP-T-002"
                val chosen = mcp(two, "feed").shouldBeInstanceOf<MotionRunResponse.Checked>()
                chosen.document.value("verdict") shouldBe "unproven"
            }

        "list_joints names slide, spindle and nut with kind and range".config(enabled = available, timeout = limit) {
            val file = File(workDir, "joints.kstep.kts")
            file.writeText(axis)
            val listed =
                runBlocking { McpMotionRunner().joints(file.toPath().toAbsolutePath()) }
                    .shouldBeInstanceOf<JointListResponse.Listed>()
            val joints =
                listed.document["mechanisms"]!!
                    .jsonArray
                    .single()
                    .jsonObject["joints"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .associateBy { it.value("id") }
            joints.keys shouldBe setOf("slide", "spindle", "nut")
            joints.getValue("slide").value("kind") shouldBe "prismatic"
            joints.getValue("slide").value("to") shouldBe "250.0"
            joints.getValue("spindle").value("kind") shouldBe "revolute"
            joints.getValue("nut").value("kind") shouldBe "screw"
            joints.filterValues { it.value("freedom") == "true" }.keys shouldBe setOf("slide")
        }

        "two runs give the same bytes and interference shows the declaration"
            .config(enabled = available, timeout = limit) {
                motion(axis).stdout shouldBe motion(axis).stdout
                val declared = cli("interference", axis, "--format", "json", "--clearance", "0.5")
                declared.exitCode shouldBe 0
                declared.pair("U-BED", "U-BLOCK").value("contactDeclared") shouldBe "true"
                val undeclared =
                    cli("interference", replaced(axis, contact, ""), "--format", "json", "--clearance", "0.5")
                undeclared.exitCode shouldBe 3
                undeclared.stdout shouldNotContain "contactDeclared"
            }
    })
