package dev.kstep.desktop.pick

import dev.kstep.desktop.pick.TestScenes.triangle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class ExplodePickingTest :
    StringSpec({
        fun alongZ(x: Double) = Ray(doubleArrayOf(x, 2.0, -100.0), doubleArrayOf(0.0, 0.0, 1.0))

        val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
        val shown = explodedScene(mesh, table, explodeVectors(table), 1.0)
        val index = PickIndex(shown.mesh, shown.pickParts)

        "a ray hits a moved part at its new place and not at the old one".config(timeout = 60.seconds) {
            index.pick(alongZ(-18.0)) shouldBe 0
            index.pick(alongZ(62.0)) shouldBe 1
            index.pick(alongZ(2.0)).shouldBeNull()
            index.pick(alongZ(42.0)).shouldBeNull()
        }

        "a hidden moved part is not hit".config(timeout = 60.seconds) {
            val mode = byteArrayOf(PartMode.HIDDEN, PartMode.VISIBLE)
            index.pick(alongZ(-18.0), mode).shouldBeNull()
            index.pick(alongZ(62.0), mode) shouldBe 1
        }
    })
