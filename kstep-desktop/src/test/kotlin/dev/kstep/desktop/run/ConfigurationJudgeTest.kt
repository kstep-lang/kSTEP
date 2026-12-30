package dev.kstep.desktop.run

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.pick.TestScenes
import dev.kstep.render.gltf.GlbWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.JsonArray
import java.nio.file.Files

/** A broken configuration block touches nothing else of the model (ADR-0240). */
class ConfigurationJudgeTest :
    StringSpec({
        val a = TestScenes.triangle(0.0, 0.0, 0.0)
        val b = TestScenes.triangle(40.0, 0.0, 0.0)
        val mesh = TestScenes.mesh(a, b)
        val parts = TestScenes.honestJson(a, b)["parts"] as JsonArray
        val identity = "[1,0,0,0,0,1,0,0,0,0,1,0]"
        val motion =
            """{"version":1,"freedoms":[{"joint":"s","unit":"mm","joints":[{"id":"s","unit":"mm","perUnit":1}],""" +
                """"held":[],"limited":[],"groups":1,"partGroup":[-1,0],""" +
                """"stops":[{"v":0,"m":[$identity]},{"v":5,"m":[$identity]}]}],"notDrivable":[]}"""

        fun judge(extra: String): DesktopModel {
            val dir = TestSupport.newDir()
            try {
                val glb = dir.resolve("m.glb").also { Files.write(it, GlbWriter.write(mesh).bytes) }
                val line =
                    """{"status":"success","command":"render","content":"geometry","occt":{"available":true},""" +
                        """"sketchCount":0,"parts":$parts,"motion":$motion$extra}"""
                return WorkerRunner(dir)
                    .judgeReport(line, emptyList(), glb, 1, 0, "")
                    .shouldBeInstanceOf<RunResult.Success>()
                    .model
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "parts and motion stay, without sketches, when the block is broken or missing" {
            for (extra in listOf("", ""","configurationData":{"version":9}""", ""","configurationData":7""")) {
                val model = judge(extra)
                model.parts!!.parts.size shouldBe 2
                model.motion!!.freedoms.size shouldBe 1
                model.sketchCount shouldBe 0
                model.configurationData shouldBe ConfigurationData.Unreadable
            }
        }

        "a sound block is attached next to them" {
            val model = judge(""","configurationData":{"version":1,"status":"none"}""")
            model.configurationData shouldBe ConfigurationData.None
            model.motion!!.freedoms.size shouldBe 1
        }
    })
