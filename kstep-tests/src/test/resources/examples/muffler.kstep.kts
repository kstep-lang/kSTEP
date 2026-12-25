// muffler.kstep.kts -- Wave 7i (ADR-0177) showcase: a muffler built from a revolved shell, baffles with offset holes, a
// perforated inner tube, inlet/outlet pipes and torus rims, with a 4-view drawing (front, top, side, isometric) and a
// longitudinal section A-A and a cross section B-B. This is the full part and the drawing; muffler-cutaway.kstep.kts is the cut-open variant.
// Illustrative geometry only: not an engineering-validated muffler, no acoustic or flow claims.
var middleX = 0.0 // set by the part block, used by section B

stepFile(fileName = "muffler.step") {
    part("MUF-001", "Muffler (showcase)") {
        // ---- Parameters (all mm, illustrative only) ----
        // The five "by param" values can be overridden by the host, e.g. kstep export --set MUF-001.bodyLength=400 (ADR-0192).
        // Each range is checked on its own and each end was built with the other values at their defaults; a combination of
        // values can still fail in the geometry kernel.
        val bodyLength by param(300.0, range = 240.0..600.0)
        val bodyRadius by param(60.0, range = 60.0..120.0) // the baffle holes reach 45 + 10 mm
        val wallThickness by param(2.0, range = 1.0..3.0)
        val capThickness = 3.0
        val pipeRadius = 15.0
        val pipeWall = 1.5
        val pipeLength = 100.0 // reaches 40 mm outside and 60 mm inside the shell
        val capOpeningRadius = pipeRadius - 0.5 // overlaps the pipe wall so the union has no tangent faces
        val baffleCount by param(3, range = 1..6) // without a baffle the tube would hang free
        val baffleThickness = 3.0
        val baffleHoleRadius = 10.0
        val baffleHoleOffset = 45.0 // alternates between +z and -z
        val tubeRadius = 30.0
        val tubeWall = 1.5
        val tubeStart = 20.0
        val tubeEnd = bodyLength - 20.0
        val tubeHoleRadius = 2.0
        val tubeHoleRowsX = listOf(100.0, 180.0, 200.0)
        val holesPerRow by param(8, range = 4..12)
        val torusMajorRadius = pipeRadius + 1.0
        val torusMinorRadius = 2.0

        // ---- Shell with end caps: one revolve about the X axis (profile y is the radius) ----
        val innerRadius = bodyRadius - wallThickness
        val shell =
            feature("shell") {
                OcctKernel.revolveProfile(
                    listOf(
                        ProfilePoint(0.0, capOpeningRadius),
                        ProfilePoint(0.0, bodyRadius),
                        ProfilePoint(bodyLength, bodyRadius),
                        ProfilePoint(bodyLength, capOpeningRadius),
                        ProfilePoint(bodyLength - capThickness, capOpeningRadius),
                        ProfilePoint(bodyLength - capThickness, innerRadius),
                        ProfilePoint(capThickness, innerRadius),
                        ProfilePoint(capThickness, capOpeningRadius),
                    ),
                    angleDegrees = 360.0,
                    axis = RevolveAxis.X,
                )
            }

        // ---- Baffles: discs slightly larger than the inner wall (overlap, no tangent faces), each with one offset hole and a
        // ---- central opening that overlaps the tube wall. Holes are cut before the parts are fused, otherwise the baffles
        // ---- would enclose internal voids, which the kernel rejects.
        val baffles =
            feature("baffles") {
                val baffleXs = (1..baffleCount).map { it * bodyLength / (baffleCount + 1) }
                baffleXs.mapIndexed { i, x ->
                    val x0 = x - baffleThickness / 2
                    val z = if (i % 2 == 0) baffleHoleOffset else -baffleHoleOffset
                    val disc = OcctKernel.makeCylinder(innerRadius + 0.5, baffleThickness, x0, 0.0, 0.0, 1.0, 0.0, 0.0)
                    val centre = OcctKernel.makeCylinder(tubeRadius - tubeWall / 2, baffleThickness + 2.0, x0 - 1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                    val offset = OcctKernel.makeCylinder(baffleHoleRadius, baffleThickness + 2.0, x0 - 1.0, 0.0, z, 1.0, 0.0, 0.0)
                    OcctKernel.cut(OcctKernel.cut(disc, centre), offset)
                }
            }

        // ---- Perforated inner tube: a hollow cylinder, one radial hole per cut (rows along x, holes around the axis) ----
        val tube =
            feature("tube") {
                val tubeBlank =
                    OcctKernel.cut(
                        OcctKernel.makeCylinder(tubeRadius, tubeEnd - tubeStart, tubeStart, 0.0, 0.0, 1.0, 0.0, 0.0),
                        OcctKernel.makeCylinder(tubeRadius - tubeWall, tubeEnd - tubeStart + 2.0, tubeStart - 1.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                    )
                val perforation =
                    tubeHoleRowsX.flatMap { x ->
                        (0 until holesPerRow).map { k ->
                            val angle = 2.0 * Math.PI * k / holesPerRow
                            val dy = Math.cos(angle)
                            val dz = Math.sin(angle)
                            val r0 = tubeRadius - tubeWall - 2.0 // starts inside the bore, ends outside the tube wall
                            OcctKernel.makeCylinder(tubeHoleRadius, 6.0, x, r0 * dy, r0 * dz, 0.0, dy, dz)
                        }
                    }
                perforation.fold(tubeBlank) { acc, h -> OcctKernel.cut(acc, h) }
            }

        // Every fuse must stay one solid, so the parts are fused to the shell one at a time.
        val body = feature("body") { (baffles + tube).fold(shell) { acc, p -> OcctKernel.union(acc, p) } }

        // ---- Inlet and outlet pipes, rounded with a torus at each cap ----
        val muffler =
            feature("pipes") {
                val pipeBore = pipeRadius - pipeWall
                fun pipe(x: Double): OcctShape =
                    OcctKernel.cut(
                        OcctKernel.makeCylinder(pipeRadius, pipeLength, x, 0.0, 0.0, 1.0, 0.0, 0.0),
                        OcctKernel.makeCylinder(pipeBore, pipeLength + 2.0, x - 1.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                    )
                val inlet = pipe(-40.0)
                val outlet = pipe(bodyLength - 60.0)
                val rimIn = torus(majorRadius = torusMajorRadius, minorRadius = torusMinorRadius, center = Point3(0.0, 0.0, 0.0), axis = Direction3.X)
                val rimOut = torus(majorRadius = torusMajorRadius, minorRadius = torusMinorRadius, center = Point3(bodyLength, 0.0, 0.0), axis = Direction3.X)
                listOf(inlet, outlet, rimIn, rimOut).fold(body) { acc, s -> OcctKernel.union(acc, s) }
            }
        // ---- End of the shared geometry ----
        result(muffler)
        middleX = bodyLength / 2
    }
    drawing {
        views(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE)
        isometric()
        sheet(SheetSize.A2)
        titleBlock {
            title = "Muffler (showcase)"
            drawingNumber = "MUF-001"
            owner = "kSTEP"
            creator = "Irakli Betchvaia"
            revision = "A"
            date = today() // the ISO date of the run; the showcase is deliberately not byte-deterministic
            documentType = "Showcase drawing"
        }
        section("A", SectionAxis.Y, 0.0) // longitudinal plane through the axis; shown as A-A
        section("B", SectionAxis.X, middleX) // cross plane through the middle baffle; shown as B-B
        centerlines() // axis of the shell, the pipes and the perforations; the section line wins over it in the parents
        autoScale()
    }
}
