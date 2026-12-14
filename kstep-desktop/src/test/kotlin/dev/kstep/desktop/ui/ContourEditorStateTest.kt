package dev.kstep.desktop.ui

import dev.kstep.desktop.pick.ContourRules
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private val RADIUS = HitRadius(5.0, 5.0)

private class Editor(
    var state: ContourEditorState = ContourEditorState.of(DoubleArray(0)),
) {
    val applied = ArrayList<List<Double>>()
    var closedPanel = 0

    fun send(event: ContourEvent) {
        val (next, effect) = ContourEditor.reduce(state, event)
        state = next
        when (effect) {
            is ContourEffect.Apply -> applied += effect.points.toList()
            ContourEffect.ClosePanel -> closedPanel++
            null -> Unit
        }
    }

    fun click(
        u: Double,
        v: Double,
    ) = send(ContourEvent.Click(Pt(u, v), RADIUS))

    fun triangle() {
        click(10.0, 10.0)
        click(90.0, 10.0)
        click(50.0, 90.0)
    }
}

class ContourEditorStateTest :
    StringSpec({
        "clicks add points, a click on the first one closes and applies once" {
            val e = Editor()
            e.triangle()
            e.state.closed shouldBe false
            e.applied shouldBe emptyList()
            e.click(11.0, 9.0)
            e.state.closed shouldBe true
            e.applied shouldBe listOf(listOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0))
        }

        "enter closes; an invalid contour stays open and says why" {
            val e = Editor()
            e.click(10.0, 10.0)
            e.click(90.0, 10.0)
            e.send(ContourEvent.Enter)
            e.state.closed shouldBe false
            e.state.message shouldBe ContourRules.BAD_COUNT
            e.click(50.0, 90.0)
            e.send(ContourEvent.Enter)
            e.state.closed shouldBe true
            e.state.message shouldBe null
        }

        "escape restores the applied contour, then clears the selection, then closes the panel" {
            val e = Editor()
            e.triangle()
            e.send(ContourEvent.Escape)
            e.state.points shouldBe emptyList()
            e.send(ContourEvent.Escape)
            e.closedPanel shouldBe 1
            e.triangle()
            e.send(ContourEvent.Enter)
            e.click(10.0, 10.0)
            e.state.selected shouldBe 0
            e.send(ContourEvent.Escape)
            e.state.selected shouldBe null
            e.closedPanel shouldBe 1
        }

        "a drag applies once at its end" {
            val e = Editor(ContourEditorState.of(doubleArrayOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0)))
            e.send(ContourEvent.DragStart(2))
            e.send(ContourEvent.DragMove(Pt(50.0, 70.0)))
            e.send(ContourEvent.DragMove(Pt(50.0, 60.0)))
            e.applied shouldBe emptyList()
            e.send(ContourEvent.DragEnd)
            e.applied shouldBe listOf(listOf(10.0, 10.0, 90.0, 10.0, 50.0, 60.0))
        }

        "a click on an edge inserts, delete removes down to three, clear empties" {
            val e = Editor(ContourEditorState.of(doubleArrayOf(10.0, 10.0, 90.0, 10.0, 50.0, 90.0)))
            e.click(50.0, 11.0)
            e.state.points.size shouldBe 4
            e.state.selected shouldBe 1
            e.send(ContourEvent.Delete)
            e.state.points.size shouldBe 3
            e.click(10.0, 10.0)
            e.send(ContourEvent.Delete)
            e.state.points.size shouldBe 3
            e.state.message shouldBe ContourRules.BAD_COUNT
            e.send(ContourEvent.Clear)
            e.applied.last() shouldBe emptyList()
            e.state.closed shouldBe false
        }

        "typed points are applied or explained" {
            val e = Editor()
            e.send(ContourEvent.ApplyText("10 10\n90 10\n50 x"))
            e.state.message shouldBe "line 3: ${ContourRules.BAD_VALUE}"
            e.send(ContourEvent.ApplyText("10 10\n90 10\n50 90"))
            e.applied.single().size shouldBe 6
            e.state.closed shouldBe true
        }

        "a hit needs 12 dp around the point, a target of 24 dp" {
            // a canvas of 240 x 120 dp: 12 dp are 5 percent in u and 10 in v
            val radius = HitRadius(12.0 / 240 * 100, 12.0 / 120 * 100)
            val points = listOf(Pt(50.0, 50.0))
            contourHit(points, toPercent(132f, 60f, 240f, 120f), radius) shouldBe 0
            contourHit(points, toPercent(120f, 48f, 240f, 120f), radius) shouldBe 0
            contourHit(points, toPercent(133f, 60f, 240f, 120f), radius) shouldBe null
            toPercent(-5f, 500f, 240f, 120f) shouldBe Pt(0.0, 0.0)
        }
    })
