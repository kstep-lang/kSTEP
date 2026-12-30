package dev.kstep.tests

import dev.kstep.mcp.BomFailureKind
import dev.kstep.mcp.BomRunResponse
import dev.kstep.mcp.BomRunner
import dev.kstep.mcp.ConfigurationDataReader
import dev.kstep.mcp.ConfigurationReadResponse
import dev.kstep.mcp.DrawingRunResponse
import dev.kstep.mcp.DrawingRunner
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.InterferenceCheckRunner
import dev.kstep.mcp.InterferenceFailureKind
import dev.kstep.mcp.InterferenceRunResponse
import dev.kstep.mcp.JointListResponse
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.MeasureResponse
import dev.kstep.mcp.MotionCheckRunner
import dev.kstep.mcp.MotionFailureKind
import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionRunResponse
import dev.kstep.mcp.MotionVideoFailureKind
import dev.kstep.mcp.MotionVideoRunRequest
import dev.kstep.mcp.MotionVideoRunResponse
import dev.kstep.mcp.MotionVideoRunner
import dev.kstep.mcp.PmiReadResponse
import dev.kstep.mcp.PmiReader
import dev.kstep.mcp.RenderRunResponse
import dev.kstep.mcp.ScriptRunResponse
import dev.kstep.mcp.ScriptRunner
import dev.kstep.mcp.VerifyFailureKind
import dev.kstep.mcp.VerifyRunResponse
import dev.kstep.mcp.VerifyRunner
import dev.kstep.mcp.buildServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path

/** ADR-0186 D2: each opt-in flag registers exactly its own tool family. */
@OptIn(ExperimentalMcpApi::class)
class McpToolFamiliesTest :
    StringSpec({
        val scripts = ScriptRunner { ScriptRunResponse(null) }
        val pmi = PmiReader { PmiReadResponse(null) }
        val drawing = DrawingRunner { DrawingRunResponse(null, null) }
        val verify = VerifyRunner { VerifyRunResponse.Failed(VerifyFailureKind.WORKER_FAILED, "unused") }

        val bom = BomRunner { BomRunResponse.Failed(BomFailureKind.WORKER_FAILED, "unused") }
        val interference =
            InterferenceCheckRunner {
                InterferenceRunResponse.Failed(InterferenceFailureKind.WORKER_FAILED, "unused")
            }

        val motion =
            object : MotionCheckRunner {
                override suspend fun check(request: MotionRunRequest): MotionRunResponse =
                    MotionRunResponse.Failed(MotionFailureKind.WORKER_FAILED, "unused")

                override suspend fun joints(scriptPath: Path): JointListResponse =
                    JointListResponse.Failed(MotionFailureKind.WORKER_FAILED, "unused")
            }

        val motionVideo =
            object : MotionVideoRunner {
                override val makesVideo = false

                override suspend fun export(request: MotionVideoRunRequest): MotionVideoRunResponse =
                    MotionVideoRunResponse.Failed(MotionVideoFailureKind.WORKER_FAILED, "unused")
            }

        val configuration = ConfigurationDataReader { ConfigurationReadResponse(null) }

        suspend fun toolsOf(server: Server) =
            run {
                val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
                server.createSession(serverTransport)
                val client = Client(clientInfo = Implementation(name = "families-test", version = "test"))
                client.connect(clientTransport)
                client.listTools().tools
            }

        "only the script runner: run_script without include_pmi, no read_pmi, no drawing" {
            val tools = toolsOf(buildServer(EntityStore(), scripts, null, null))
            val names = tools.map { it.name }
            names shouldContain "run_script"
            names shouldNotContain "read_pmi"
            names shouldNotContain "drawing"
            val props =
                tools
                    .single { it.name == "run_script" }
                    .inputSchema.properties!!
                    .jsonObject
            props.containsKey("include_pmi") shouldBe false
        }

        "only the PMI reader: just read_pmi" {
            val names = toolsOf(buildServer(EntityStore(), null, pmi, null)).map { it.name }
            names shouldContain "read_pmi"
            names shouldNotContain "run_script"
            names shouldNotContain "drawing"
        }

        "only the drawing runner: just drawing" {
            val names = toolsOf(buildServer(EntityStore(), null, null, drawing)).map { it.name }
            names shouldContain "drawing"
            names shouldNotContain "run_script"
            names shouldNotContain "read_pmi"
        }

        "only measure: just measure" {
            val caps = McpCapabilities(measureReader = { MeasureResponse(null) })
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "measure"
            names shouldNotContain "render"
            names shouldNotContain "run_script"
        }

        "only render: just render" {
            val caps = McpCapabilities(renderRunner = { RenderRunResponse(null, null) })
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "render"
            names shouldNotContain "measure"
            names shouldNotContain "run_script"
        }

        "scripts alone give neither measure nor render" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "measure"
            names shouldNotContain "render"
        }

        "all five capabilities give all five families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            for (n in listOf(
                "run_script",
                "list_parameters",
                "set_parameters",
                "read_pmi",
                "drawing",
                "measure",
                "render",
            )) {
                names shouldContain n
            }
            names.size shouldBe 27
        }

        "only the verify runner: just verify" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(verifyRunner = verify))).map { it.name }
            names shouldContain "verify"
            names shouldNotContain "run_script"
            names.size shouldBe 21
        }

        "scripts alone give no verify" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "verify"
        }

        "only standards_list: just standards_list" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(standardsList = true))).map { it.name }
            names shouldContain "standards_list"
            names shouldNotContain "run_script"
            names shouldNotContain "verify"
            names.size shouldBe 21
        }

        "scripts alone give no standards_list" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "standards_list"
        }

        "only the bom runner: just bill_of_materials" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(bomRunner = bom))).map { it.name }
            names shouldContain "bill_of_materials"
            names shouldNotContain "run_script"
            names shouldNotContain "verify"
            names.size shouldBe 21
        }

        "scripts alone give no bill_of_materials" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "bill_of_materials"
        }

        "only the interference runner: just interference" {
            val capabilities = McpCapabilities(interferenceRunner = interference)
            val names = toolsOf(buildServer(EntityStore(), capabilities)).map { it.name }
            names shouldContain "interference"
            names shouldNotContain "run_script"
            names shouldNotContain "bill_of_materials"
            names.size shouldBe 21
        }

        "only the motion runner: just motion and list_joints" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(motionRunner = motion))).map { it.name }
            names shouldContain "motion"
            names shouldContain "list_joints"
            names shouldNotContain "run_script"
            names shouldNotContain "interference"
            names.size shouldBe 22
        }

        "only the motion video runner: just motion_video" {
            val caps = McpCapabilities(motionVideoRunner = motionVideo)
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "motion_video"
            names shouldNotContain "motion"
            names shouldNotContain "run_script"
            names.size shouldBe 21
        }

        "scripts alone give no motion_video" {
            val caps = McpCapabilities(scriptRunner = scripts, motionRunner = motion)
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldNotContain "motion_video"
        }

        "all eleven capabilities give all eleven families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                    bom,
                    interference,
                    motion,
                    motionVideo,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "motion_video"
            names.size shouldBe 34
        }

        "only the configuration reader: just read_configuration" {
            val caps = McpCapabilities(configurationReader = configuration)
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "read_configuration"
            names shouldNotContain "measure"
            names shouldNotContain "run_script"
            names.size shouldBe 21
        }

        "scripts alone give no read_configuration" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "read_configuration"
        }

        "all twelve capabilities give all twelve families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                    bom,
                    interference,
                    motion,
                    motionVideo,
                    configuration,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "read_configuration"
            names.size shouldBe 35
        }

        "scripts alone give no motion" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "motion"
            names shouldNotContain "list_joints"
        }

        "all ten capabilities give all ten families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                    bom,
                    interference,
                    motion,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "motion"
            names.size shouldBe 33
        }

        "scripts alone give no interference" {
            val names = toolsOf(buildServer(EntityStore(), McpCapabilities(scriptRunner = scripts))).map { it.name }
            names shouldNotContain "interference"
        }

        "all nine capabilities give all nine families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                    bom,
                    interference,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "interference"
            names.size shouldBe 31
        }

        "all eight capabilities give all eight families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                    bom,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "bill_of_materials"
            names.size shouldBe 30
        }

        "all seven capabilities give all seven families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                    true,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "standards_list"
            names.size shouldBe 29
        }

        "all six capabilities give all six families" {
            val caps =
                McpCapabilities(
                    scripts,
                    pmi,
                    drawing,
                    { MeasureResponse(null) },
                    { RenderRunResponse(null, null) },
                    verify,
                )
            val names = toolsOf(buildServer(EntityStore(), caps)).map { it.name }
            names shouldContain "verify"
            names.size shouldBe 28
        }
    })
