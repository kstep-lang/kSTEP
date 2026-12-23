package dev.kstep.geometry.drawing

import dev.kstep.geometry.RevolutionFace
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI

/** ADR-0180: building and projecting axes of revolution, OCCT-free. */
class RevolutionAxesTest :
    StringSpec({
        fun cyl(
            px: Double = 0.0,
            py: Double = 0.0,
            pz: Double = 0.0,
            d: DoubleArray = doubleArrayOf(0.0, 0.0, 1.0),
            r: Double = 5.0,
            u: Double = PI,
            lo: Double = 0.0,
            hi: Double = 10.0,
        ) = RevolutionFace(RevolutionFace.CYLINDER, px, py, pz, d[0], d[1], d[2], r, r, u, lo, hi)

        fun sphere(
            px: Double,
            py: Double,
            pz: Double,
            r: Double = 4.0,
            u: Double = 2 * PI,
        ) = RevolutionFace(RevolutionFace.SPHERE, px, py, pz, 0.0, 0.0, 1.0, r, r, u, -r, r)

        "two half cylinders of one hole give one axis" {
            val axes = RevolutionAxes.build(listOf(cyl(), cyl()))
            axes.size shouldBe 1
            axes[0].tMin shouldBe 0.0
            axes[0].tMax shouldBe 10.0
            axes[0].rMax shouldBe 5.0
        }

        "an arc below half a turn is dropped, half a turn is kept" {
            RevolutionAxes.build(listOf(cyl(u = PI / 2))).size shouldBe 0
            RevolutionAxes.build(listOf(cyl(u = PI))).size shouldBe 1
            RevolutionAxes.build(listOf(cyl(u = PI - 1e-9))).size shouldBe 1
        }

        "a partial torus is dropped, a full torus is kept" {
            fun torus(u: Double) =
                RevolutionFace(RevolutionFace.TORUS, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 8.0, 12.0, u, -2.0, 2.0)
            RevolutionAxes.build(listOf(torus(PI))).size shouldBe 0
            RevolutionAxes.build(listOf(torus(2 * PI - 0.01))).size shouldBe 0
            RevolutionAxes.build(listOf(torus(2 * PI))).size shouldBe 1
        }

        "coaxial faces merge inside both tolerances and stay apart outside them" {
            RevolutionAxes.build(listOf(cyl(), cyl(px = 0.005))).size shouldBe 1
            RevolutionAxes.build(listOf(cyl(), cyl(px = 0.02))).size shouldBe 2
            val tilt = doubleArrayOf(0.00005, 0.0, 1.0)
            RevolutionAxes.build(listOf(cyl(), cyl(d = tilt))).size shouldBe 1
            val bigTilt = doubleArrayOf(0.001, 0.0, 1.0)
            RevolutionAxes.build(listOf(cyl(), cyl(d = bigTilt))).size shouldBe 2
        }

        "opposite directions are canonicalised and the extent is flipped with them" {
            val up = cyl(lo = 0.0, hi = 10.0)
            val down = cyl(d = doubleArrayOf(0.0, 0.0, -1.0), lo = 0.0, hi = 4.0)
            val axes = RevolutionAxes.build(listOf(up, down))
            axes.size shouldBe 1
            axes[0].dz shouldBe 1.0
            axes[0].tMin shouldBe (-4.0).plusOrMinus(1e-12)
            axes[0].tMax shouldBe 10.0
        }

        "the extent is shifted to a common reference point" {
            val axes = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 10.0), cyl(pz = 20.0, lo = 0.0, hi = 5.0)))
            axes.size shouldBe 1
            axes[0].tMin shouldBe 0.0
            axes[0].tMax shouldBe 25.0
        }

        "a sphere on an axis is absorbed and extends it" {
            val axes = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 10.0), sphere(0.0, 0.0, 12.0, 4.0)))
            axes.size shouldBe 1
            axes[0].isSphereOnly shouldBe false
            axes[0].tMax shouldBe 16.0
        }

        "a sphere off every axis stands alone, equal spheres merge" {
            val axes = RevolutionAxes.build(listOf(cyl(), sphere(50.0, 0.0, 0.0), sphere(50.0, 0.0, 0.0, 6.0)))
            axes.size shouldBe 2
            val s = axes.first { it.isSphereOnly }
            s.px shouldBe 50.0
            s.rMax shouldBe 6.0
            s.tMin shouldBe 0.0
            s.tMax shouldBe 0.0
        }

        "a half sphere stands alone, a quarter sphere does not count" {
            RevolutionAxes.build(listOf(sphere(0.0, 0.0, 0.0, u = PI))).size shouldBe 1
            RevolutionAxes.build(listOf(sphere(0.0, 0.0, 0.0, u = PI / 2))).size shouldBe 0
        }

        "degenerate and non-finite input is skipped" {
            val zero = cyl(d = doubleArrayOf(0.0, 0.0, 0.0))
            val nan = cyl(px = Double.NaN)
            val inf = cyl(hi = Double.POSITIVE_INFINITY)
            RevolutionAxes.build(listOf(zero, nan, inf)).size shouldBe 0
            RevolutionAxes.build(emptyList()).size shouldBe 0
        }

        "the number of axes is capped" {
            val many = (0 until 400).map { cyl(px = it * 20.0) }
            RevolutionAxes.build(many).size shouldBe RevolutionAxes.MAX_AXES
        }

        "projection: an axis along z is a line in the front view and a cross in the top view" {
            val axes = RevolutionAxes.build(listOf(cyl(px = 3.0, py = 4.0, lo = 1.0, hi = 11.0)))
            val front = RevolutionAxes.inView(axes, ViewDirection.FRONT)
            front.size shouldBe 1
            val line = front[0].shouldBeInstanceOf<ViewCenterItem.Line>()
            line.x1 shouldBe 3.0
            line.x2 shouldBe 3.0
            line.y1 shouldBe 1.0
            line.y2 shouldBe 11.0
            val top = RevolutionAxes.inView(axes, ViewDirection.TOP)
            val cross = top.single().shouldBeInstanceOf<ViewCenterItem.Cross>()
            cross.cx shouldBe 3.0
            cross.cy shouldBe 4.0
            cross.rMm shouldBe 5.0
        }

        "projection follows xAxis and yAxis of every orthographic direction" {
            val axes =
                RevolutionAxes.build(
                    listOf(cyl(px = 3.0, py = 4.0, pz = 7.0, d = doubleArrayOf(1.0, 0.0, 0.0), lo = 0.0, hi = 10.0)),
                )
            for (dir in listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.RIGHT, ViewDirection.LEFT)) {
                val item = RevolutionAxes.inView(axes, dir).single()
                val xa = dir.xAxis
                val ya = dir.yAxis()

                fun px(v: DoubleArray) = v[0] * xa[0] + v[1] * xa[1] + v[2] * xa[2]

                fun py(v: DoubleArray) = v[0] * ya[0] + v[1] * ya[1] + v[2] * ya[2]
                if (item is ViewCenterItem.Line) {
                    item.x1 shouldBe px(doubleArrayOf(3.0, 4.0, 7.0)).plusOrMinus(1e-12)
                    item.y1 shouldBe py(doubleArrayOf(3.0, 4.0, 7.0)).plusOrMinus(1e-12)
                    item.x2 shouldBe px(doubleArrayOf(13.0, 4.0, 7.0)).plusOrMinus(1e-12)
                    item.y2 shouldBe py(doubleArrayOf(13.0, 4.0, 7.0)).plusOrMinus(1e-12)
                } else {
                    item.shouldBeInstanceOf<ViewCenterItem.Cross>()
                    (item as ViewCenterItem.Cross).cx shouldBe px(doubleArrayOf(3.0, 4.0, 7.0)).plusOrMinus(1e-12)
                    item.cy shouldBe py(doubleArrayOf(3.0, 4.0, 7.0)).plusOrMinus(1e-12)
                }
            }
        }

        "an oblique axis and the isometric view give nothing" {
            val s = Math.sin(Math.toRadians(10.0))
            val c = Math.cos(Math.toRadians(10.0))
            val oblique = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(0.0, s, c))))
            RevolutionAxes.inView(oblique, ViewDirection.FRONT) shouldBe emptyList()
            RevolutionAxes.inView(oblique, ViewDirection.TOP) shouldBe emptyList()
            val axial = RevolutionAxes.build(listOf(cyl()))
            RevolutionAxes.inView(axial, ViewDirection.ISOMETRIC) shouldBe emptyList()
        }

        "an axis within one degree is still a line, beyond two degrees nothing" {
            val within = Math.sin(Math.toRadians(0.5))
            val beyond = Math.sin(Math.toRadians(2.0))
            val a = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(0.0, within, 1.0))))
            RevolutionAxes.inView(a, ViewDirection.FRONT).single().shouldBeInstanceOf<ViewCenterItem.Line>()
            // along the viewing normal of FRONT (y) the axis is a cross within a degree
            val b = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(0.0, 1.0, 0.0))))
            RevolutionAxes.inView(b, ViewDirection.FRONT).single().shouldBeInstanceOf<ViewCenterItem.Cross>()
            val c = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(beyond, 1.0, 0.0))))
            RevolutionAxes.inView(c, ViewDirection.FRONT).size shouldBe 0
        }

        "a standalone sphere is a cross in every orthographic view" {
            val axes = RevolutionAxes.build(listOf(sphere(1.0, 2.0, 3.0)))
            for (dir in listOf(ViewDirection.FRONT, ViewDirection.TOP, ViewDirection.LEFT, ViewDirection.RIGHT)) {
                RevolutionAxes.inView(axes, dir).single().shouldBeInstanceOf<ViewCenterItem.Cross>()
            }
        }

        "two axes that project onto the same line give one item" {
            val axes = RevolutionAxes.build(listOf(cyl(py = 0.0), cyl(py = 30.0)))
            axes.size shouldBe 2
            RevolutionAxes.inView(axes, ViewDirection.FRONT).size shouldBe 1
            RevolutionAxes.inView(axes, ViewDirection.TOP).size shouldBe 2
        }

        "a section keeps only the axes on the kept side" {
            // plane z = 0 hmm: plane y = 0 with the removed half at -y (FRONT looks along +y, normal -y)
            val cut = CutSide(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0))
            val inPlane = RevolutionAxes.build(listOf(cyl(py = 0.0)))
            RevolutionAxes.inView(inPlane, ViewDirection.FRONT, cut).size shouldBe 1
            val kept = RevolutionAxes.build(listOf(cyl(py = 5.0)))
            RevolutionAxes.inView(kept, ViewDirection.FRONT, cut).size shouldBe 1
            val removed = RevolutionAxes.build(listOf(cyl(py = -5.0)))
            RevolutionAxes.inView(removed, ViewDirection.FRONT, cut).size shouldBe 0
            // an end-on axis along y: drawn while any part of it is on the kept side
            val along = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(0.0, 1.0, 0.0), lo = -3.0, hi = 6.0)))
            RevolutionAxes.inView(along, ViewDirection.FRONT, cut).single().shouldBeInstanceOf<ViewCenterItem.Cross>()
            val gone = RevolutionAxes.build(listOf(cyl(d = doubleArrayOf(0.0, 1.0, 0.0), lo = -9.0, hi = -3.0)))
            RevolutionAxes.inView(gone, ViewDirection.FRONT, cut).size shouldBe 0
        }

        // --- ADR-0180 D10: spokes ---
        val xDir = doubleArrayOf(1.0, 0.0, 0.0)
        val xDirNeg = doubleArrayOf(-1.0, 0.0, 0.0)

        fun host(r: Double = 30.0) = cyl(r = r, lo = 0.0, hi = 100.0)

        fun wallPair(
            py: Double = 0.0,
            r: Double = 2.0,
            lo: Double = 28.5,
            hi: Double = 30.0,
        ) = listOf(
            cyl(py = py, pz = 50.0, d = xDir, r = r, lo = lo, hi = hi),
            cyl(py = py, pz = 50.0, d = xDirNeg, r = r, lo = lo, hi = hi),
        )

        fun spokeOf(faces: List<RevolutionFace>): ViewCenterItem.Line? =
            RevolutionAxes
                .inView(RevolutionAxes.build(faces), ViewDirection.FRONT)
                .filterIsInstance<ViewCenterItem.Line>()
                .firstOrNull { it.y1 == 50.0 && it.y2 == 50.0 }

        "opposite wall faces merge into one long axis with a short material run" {
            val axes = RevolutionAxes.build(wallPair())
            axes.size shouldBe 1
            axes[0].tMin shouldBe (-30.0).plusOrMinus(1e-12)
            axes[0].tMax shouldBe 30.0
            axes[0].maxRun shouldBe 1.5.plusOrMinus(1e-12)
        }

        "one continuous face has the full length as run" {
            val axes = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 10.0)))
            axes[0].maxRun shouldBe 10.0
        }

        "a gap of 0.005 is one run, a gap of 0.02 is two runs" {
            val one = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 4.0), cyl(lo = 4.005, hi = 10.0)))
            one[0].maxRun shouldBe 10.0.plusOrMinus(1e-9)
            val two = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 4.0), cyl(lo = 4.02, hi = 10.0)))
            two[0].maxRun shouldBe 5.98.plusOrMinus(1e-9)
        }

        "a sphere on an axis extends the runs" {
            val axes = RevolutionAxes.build(listOf(cyl(lo = 0.0, hi = 10.0), sphere(0.0, 0.0, 12.0, 4.0)))
            axes[0].maxRun shouldBe 16.0.plusOrMinus(1e-9)
        }

        "a standalone sphere has no run" {
            RevolutionAxes.build(listOf(sphere(1.0, 2.0, 3.0)))[0].maxRun shouldBe 0.0
        }

        "a radial hole axis inside a larger host is a spoke with its material run" {
            val line = spokeOf(listOf(host()) + wallPair()).shouldBeInstanceOf<ViewCenterItem.Line>()
            line.spokeRunMm!! shouldBe 1.5.plusOrMinus(1e-12)
            // geometry of the line itself is unchanged: the full extent
            line.x1 shouldBe (-30.0).plusOrMinus(1e-12)
            line.x2 shouldBe 30.0.plusOrMinus(1e-12)
        }

        "the host axis and a lone axis are no spoke candidates" {
            val items = RevolutionAxes.inView(RevolutionAxes.build(listOf(host()) + wallPair()), ViewDirection.FRONT)
            items.filterIsInstance<ViewCenterItem.Line>().count { it.spokeRunMm == null } shouldBe 1
            spokeOf(wallPair()).shouldBeInstanceOf<ViewCenterItem.Line>().spokeRunMm shouldBe null
        }

        "no spoke: parallel axis, chord offset, host not larger, ends beyond the host" {
            val parallel = cyl(px = 10.0, r = 2.0, lo = 20.0, hi = 60.0)
            val p = RevolutionAxes.inView(RevolutionAxes.build(listOf(host(), parallel)), ViewDirection.FRONT)
            p.filterIsInstance<ViewCenterItem.Line>().all { it.spokeRunMm == null } shouldBe true
            spokeOf(listOf(host()) + wallPair(py = 5.0))!!.spokeRunMm shouldBe null
            spokeOf(listOf(host(r = 2.0)) + wallPair())!!.spokeRunMm shouldBe null
            spokeOf(listOf(host()) + wallPair(lo = 28.5, hi = 31.0))!!.spokeRunMm shouldBe null
        }
    })
