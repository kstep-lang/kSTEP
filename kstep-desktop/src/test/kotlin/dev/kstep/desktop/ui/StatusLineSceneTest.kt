package dev.kstep.desktop.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.run.SandboxNotice
import dev.kstep.desktop.status.FittedStatus
import dev.kstep.desktop.status.PreviewOriginLabel
import dev.kstep.desktop.status.StatusLineText
import dev.kstep.desktop.status.StatusSegment
import dev.kstep.desktop.status.StatusSegments
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

/** The status line composed headlessly at a window width of 900 dp: nothing overlaps, the sandbox notice is whole. */
class StatusLineSceneTest :
    StringSpec({
        val sandbox = SandboxNotice("Script runs without sandbox", "no bubblewrap")

        fun measure(
            widthDp: Int,
            fileName: String?,
            export: String?,
            sandboxNotice: SandboxNotice?,
            status: List<StatusSegment>,
            fitted: MutableList<FittedStatus> = mutableListOf(),
            previewLabel: PreviewOriginLabel? = null,
            leadingDp: Int = 0,
        ): Map<String, Rect> {
            val bounds = HashMap<String, Rect>()
            val scene = ImageComposeScene(width = widthDp, height = 40, density = Density(1f))
            try {
                scene.setContent {
                    Row(Modifier.width(widthDp.dp).height(40.dp)) {
                        if (leadingDp > 0) Spacer(Modifier.width(leadingDp.dp))
                        StatusLine(
                            fileName = fileName,
                            exportText = export,
                            onShowInFolder = {},
                            sandboxNotice = sandboxNotice,
                            statusSegments = status,
                            fitProbe = { fitted += it },
                            probe = { tag, rect -> bounds[tag] = rect },
                            previewLabel = previewLabel,
                        )
                    }
                }
                scene.render()
                scene.render(400_000_000)
            } finally {
                scene.close()
            }
            return bounds
        }

        fun noOverlap(bounds: Map<String, Rect>) {
            val rects = bounds.entries.toList()
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    val a = rects[i].value
                    val b = rects[j].value
                    val overlap = a.left < b.right - 0.5f && b.left < a.right - 0.5f
                    check(!overlap) { "${rects[i].key} $a overlaps ${rects[j].key} $b" }
                }
            }
        }

        val longName = "a-very-long-script-name-for-a-bracket-assembly-of-many-parts.kstep.kts"
        val statusText =
            StatusSegments.build(null, "● Running…", 12L, 4312, null, null, null, null, 0, 0, false)
        val exportText = "Exported bracket.step (12.4 KB)"

        "export line, sandbox notice, long name and status do not overlap and stay inside the row".config(
            timeout = 60.seconds,
        ) {
            // 900 dp window minus the sidebar (240 dp) and the toolbar buttons is not simulated: 660 dp is a hard case.
            val bounds = measure(660, longName, exportText, sandbox, statusText)
            bounds.keys shouldBe setOf("status.file", "status.export", "status.sandbox", "status.run")
            noOverlap(bounds)
            bounds.values.forEach { (it.left >= 0f && it.right <= 660f) shouldBe true }
        }

        "without a workspace at 900 dp everything fits and the sandbox notice has its full width".config(
            timeout = 60.seconds,
        ) {
            val wide = measure(900, longName, exportText, sandbox, statusText)
            val narrow = measure(520, longName, exportText, sandbox, statusText)
            noOverlap(wide)
            noOverlap(narrow)
            val natural = measure(2000, longName, exportText, sandbox, statusText)
            // the sandbox notice is never cut: same width at every row width
            wide.getValue("status.sandbox").width shouldBe natural.getValue("status.sandbox").width
            narrow.getValue("status.sandbox").width shouldBe natural.getValue("status.sandbox").width
            narrow.getValue("status.file").width shouldBeGreaterThanOrEqual 63f
        }

        "without an export line there is no export node" {
            val bounds = measure(900, "a.kstep.kts", null, sandbox, statusText)
            bounds.containsKey("status.export") shouldBe false
        }

        val busy =
            StatusSegments.build(null, "● Ok", 1234L, 12345, "Large model", null, "Saved", null, 2, 3, true)

        "a wide toolbar shows the whole status, with hidden and unsaved changes, and no ellipsis".config(
            timeout = 60.seconds,
        ) {
            val fitted = mutableListOf<FittedStatus>()
            val wide = StatusSegments.build(null, "● Ok", 1234L, 12345, null, null, null, null, 2, 0, true)
            measure(1200, "a.kstep.kts", null, null, wide, fitted)
            val last = fitted.last()
            last.droppedCount shouldBe 0
            last.shown shouldContain "2 hidden"
            last.shown shouldContain "unsaved changes"
            last.shown shouldNotContain "…"
        }

        "a narrow toolbar keeps unsaved changes, drops duration and triangles first, and keeps the full text".config(
            timeout = 60.seconds,
        ) {
            val fitted = mutableListOf<FittedStatus>()
            measure(500, "a.kstep.kts", null, null, busy, fitted)
            val last = fitted.last()
            last.shown shouldContain "unsaved changes"
            last.shown shouldContain "2 hidden"
            last.shown shouldNotContain "ms"
            last.shown shouldNotContain "triangles"
            last.full shouldContain "1234 ms"
            last.full shouldContain "12,345 triangles"
        }

        "nothing to show right of the name leaves no separator or run node".config(timeout = 60.seconds) {
            val bounds = measure(900, "a.kstep.kts", null, null, emptyList())
            bounds.keys shouldBe setOf("status.file")
        }

        "at 1200 px the run status is whole next to the preview label and the two do not overlap".config(
            timeout = 60.seconds,
        ) {
            val fitted = mutableListOf<FittedStatus>()
            val full = StatusSegments.build(null, "● Ok", 123L, 12345, null, null, null, null, 0, 0, true)
            // 1184 dp = 1200 - 2 * 8; the leading spacer stands in for the toolbar buttons (assumption: 360 dp).
            val bounds =
                measure(1184, "assembly.kstep.kts", null, null, full, fitted, PreviewOriginLabel.SAVED, leadingDp = 360)
            fitted.last().droppedCount shouldBe 0
            noOverlap(bounds)
        }

        "the preview label is never cut and unsaved changes stays at 800 dp" {
            val fitted = mutableListOf<FittedStatus>()
            val full = StatusSegments.build(null, "● Ok", 123L, 12345, null, null, null, null, 0, 0, true)
            // preview label unweighted (ADR-0094 Update)
            val wide = measure(2000, "a.kstep.kts", null, null, full, mutableListOf(), PreviewOriginLabel.UNSAVED_OLDER)
            val bounds =
                measure(
                    800,
                    "assembly.kstep.kts",
                    null,
                    null,
                    full,
                    fitted,
                    PreviewOriginLabel.UNSAVED_OLDER,
                    leadingDp = 360,
                )
            bounds.getValue("status.origin").width shouldBe wide.getValue("status.origin").width
            fitted.last().shown shouldContain "unsaved changes"
        }

        "a narrow line cuts the export text before the essential run status".config(timeout = 60.seconds) {
            val long = "Exported " + "a".repeat(100) + ".step (12.4 KB)"
            val status =
                StatusSegments.build(null, "● Error", 12L, 4312, null, null, "Saved the file", null, 0, 0, true)
            val essential = listOf("● Error", "unsaved changes")
            // the right group is 2/3 of what the separator leaves: width = 1.5 * group + separator
            var separatorWidth = 0
            var shownText = ""
            var overflow = false
            var exportWidth = 0f
            var sandboxWidth = 0f
            var linkWidth = 0

            fun shot(widthDp: Int) {
                val bounds = HashMap<String, Rect>()
                val fitted = mutableListOf<FittedStatus>()
                val scene = ImageComposeScene(width = widthDp, height = 40, density = Density(1f))
                try {
                    scene.setContent {
                        Row(Modifier.width(widthDp.dp).height(40.dp)) {
                            StatusLine(
                                fileName = longName,
                                exportText = long,
                                onShowInFolder = {},
                                sandboxNotice = sandbox,
                                statusSegments = status,
                                fitProbe = { fitted += it },
                                probe = { tag, rect -> bounds[tag] = rect },
                            )
                        }
                    }
                    val clock = SceneClock(scene)
                    clock.advance(400)
                    val nodes = clock.nodes()
                    separatorWidth =
                        nodes
                            .first { n ->
                                n.config.getOrNull(SemanticsProperties.Text)?.any {
                                    it.text == StatusLineText.SEPARATOR
                                } == true
                            }.size.width
                    val run =
                        nodes.single {
                            it.config
                                .getOrNull(SemanticsProperties.ContentDescription)
                                ?.contains(fitted.last().full) == true
                        }
                    val layouts = mutableListOf<TextLayoutResult>()
                    checkNotNull(run.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action).invoke(layouts)
                    shownText = fitted.last().shown
                    overflow = layouts.single().hasVisualOverflow
                    exportWidth = bounds.getValue(TAG_STATUS_EXPORT).width
                    sandboxWidth = bounds.getValue(TAG_STATUS_SANDBOX).width
                    linkWidth = checkNotNull(clock.nodeWithText("Show in Folder")).size.width
                } finally {
                    scene.close()
                }
            }

            shot(2000)
            val naturalSandbox = sandboxWidth
            val naturalLink = linkWidth
            // wide enough for the sandbox notice besides the 360 dp the other parts share
            shot(540 + separatorWidth + naturalSandbox.toInt() * 3 / 2)
            sandboxWidth shouldBe naturalSandbox
            linkWidth shouldBe naturalLink
            essential.forEach { shownText shouldContain it }
            withClue("the essential run status is cut while the export line is $exportWidth dp wide") {
                overflow shouldBe false
            }
        }

        class Shot(
            val bounds: Map<String, Rect>,
            val separators: List<Float>,
        )

        fun shoot(
            widthDp: Int,
            export: String?,
            sandboxNotice: SandboxNotice?,
            agent: AgentEditPart?,
            status: List<StatusSegment>,
            previewLabel: PreviewOriginLabel?,
        ): Shot {
            val bounds = HashMap<String, Rect>()
            val scene = ImageComposeScene(width = widthDp, height = 40, density = Density(1f))
            try {
                scene.setContent {
                    Row(Modifier.width(widthDp.dp).height(40.dp)) {
                        StatusLine(
                            fileName = "a.kstep.kts",
                            exportText = export,
                            onShowInFolder = {},
                            sandboxNotice = sandboxNotice,
                            statusSegments = status,
                            probe = { tag, rect -> bounds[tag] = rect },
                            previewLabel = previewLabel,
                            agentEdit = agent,
                        )
                    }
                }
                val clock = SceneClock(scene)
                clock.advance(400)
                val separators =
                    clock
                        .nodes()
                        .filter { n ->
                            n.config.getOrNull(SemanticsProperties.Text)?.any {
                                it.text == StatusLineText.SEPARATOR
                            } == true
                        }.map { it.boundsInRoot.left }
                return Shot(bounds, separators)
            } finally {
                scene.close()
            }
        }

        val agentPart = AgentEditPart("Edited by agent") {}

        "separators stand exactly between the shown parts, in all 32 combinations".config(timeout = 60.seconds) {
            for (mask in 0 until 32) {
                fun on(bit: Int) = mask and (1 shl bit) != 0
                val shot =
                    shoot(
                        1600,
                        exportText.takeIf { on(0) },
                        sandbox.takeIf { on(1) },
                        agentPart.takeIf { on(2) },
                        if (on(3)) statusText else emptyList(),
                        PreviewOriginLabel.UNSAVED_OLDER.takeIf { on(4) },
                    )
                val parts = shot.bounds.values.map { it.left to "part" }
                val sorted = (parts + shot.separators.map { it to "sep" }).sortedBy { it.first }.map { it.second }
                withClue("combination $mask: $sorted") {
                    parts.size shouldBe 1 + Integer.bitCount(mask)
                    sorted shouldBe List(2 * parts.size - 1) { if (it % 2 == 0) "part" else "sep" }
                }
            }
        }

        "with an export line and a preview label the label keeps its natural width".config(timeout = 60.seconds) {
            val long = "Exported " + "a".repeat(100) + ".step (12.4 KB)"
            val label = PreviewOriginLabel.UNSAVED_OLDER
            val wide = shoot(2000, long, null, null, statusText, label)
            val narrow = shoot(600, long, null, null, statusText, label)
            val natural = wide.bounds.getValue(TAG_STATUS_ORIGIN).width
            narrow.bounds.getValue(TAG_STATUS_ORIGIN).width shouldBe natural
            (natural > 0f) shouldBe true
        }

        "wide, the export line and the run status are whole".config(timeout = 60.seconds) {
            val long = "Exported " + "a".repeat(100) + ".step (12.4 KB)"
            val wide = shoot(3000, long, sandbox, agentPart, statusText, PreviewOriginLabel.SAVED)
            val wider = shoot(4000, long, sandbox, agentPart, statusText, PreviewOriginLabel.SAVED)
            for (tag in listOf(TAG_STATUS_EXPORT, TAG_STATUS_RUN, TAG_STATUS_SANDBOX, TAG_STATUS_AGENT)) {
                withClue(tag) { wide.bounds.getValue(tag).width shouldBe wider.bounds.getValue(tag).width }
            }
        }
    })
