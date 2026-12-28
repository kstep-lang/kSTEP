package dev.kstep.desktop.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Source checks of the motion wiring (ADR-0225): the moved copy reaches the canvas and the picking only. */
class MotionWiringSourceTest :
    StringSpec({
        val root =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui") }
                .first { Files.isDirectory(it) }
        val app = Files.readString(root.resolve("DesktopApp.kt"))

        fun between(
            from: String,
            to: String,
        ): String {
            val start = app.indexOf(from)
            val end = app.indexOf(to, start + from.length)
            check(start >= 0 && end > start) { "not found: $from .. $to" }
            return app.substring(start, end)
        }

        "selection info, MCP and export never see the moved copy".config(timeout = 60.seconds) {
            val moved = Regex("\\b(movedPose|baseMesh|baseParts)\\b")
            listOf(
                between("val selectedPart: PartInfo?", "// The camera and the fit scale"),
                between("val menuModel: MenuModel?", "val home: () -> Unit"),
                between("val mcpPublisher =", "AutoPreviewDriver("),
                between("val openExport: () -> Unit", "var selectedError by"),
            ).forEach { moved.containsMatchIn(it) shouldBe false }
        }

        "status, inspector note, menu and bar are wired".config(timeout = 60.seconds) {
            app shouldContain "motionStatus(motionFreedom, motionValue, motionPlaying)"
            app.split("note = motionNote(motionMoving)").size - 1 shouldBe 3
            app shouldContain "ViewAction.RESET_MOTION ->"
            app shouldContain "MotionBar("
            app shouldContain "CanvasSection(null, sectionCentre)"
        }

        "playing is wired: per run, minimize, View menu and bar".config(timeout = 60.seconds) {
            app shouldContain "rememberMotionPlayer(openCount, state.generation)"
            app shouldContain "StopOnMinimize("
            app shouldContain "resetMotion(motionHolder, motionPlayer)"
            app shouldContain "player = motionPlayer"
            app shouldContain "motionSet = motionSelection.value != null || motionPlaying"
        }
    })
