// muffler.kstep.kts -- Wave 7i (ADR-0177) showcase: a muffler built from a revolved shell, baffles with offset holes, a
// perforated inner tube, inlet/outlet pipes and torus rims, with a 4-view drawing (front, top, side, isometric) and a
// longitudinal section A-A and a cross section B-B. This is the full part and the drawing; muffler-cutaway.kstep.kts is the cut-open variant.
// Illustrative geometry only: not an engineering-validated muffler, no acoustic or flow claims.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx =
    productContext {
        name = "engineering"
        frameOfReference = appCtx
        disciplineType = "mechanical"
    }.getOrThrow()
val defCtx =
    productDefinitionContext {
        name = "engineering"
        frameOfReference = appCtx
        lifeCycleStage = "design"
    }.getOrThrow()

val part =
    product("MUF-001") {
        name = "Muffler (showcase)"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("MUF-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("MUF-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

// ---- Parameters (all mm, illustrative only) ----
val bodyLength = 300.0
val bodyRadius = 60.0
val wallThickness = 2.0
val capThickness = 3.0
val pipeRadius = 15.0
val pipeWall = 1.5
val pipeLength = 100.0 // reaches 40 mm outside and 60 mm inside the shell
val capOpeningRadius = pipeRadius - 0.5 // overlaps the pipe wall so the union has no tangent faces
val baffleCount = 3
val baffleThickness = 3.0
val baffleHoleRadius = 10.0
val baffleHoleOffset = 45.0 // alternates between +z and -z
val tubeRadius = 30.0
val tubeWall = 1.5
val tubeStart = 20.0
val tubeEnd = 280.0
val tubeHoleRadius = 2.0
val tubeHoleRowsX = listOf(100.0, 180.0, 200.0)
val holesPerRow = 8
val torusMajorRadius = pipeRadius + 1.0
val torusMinorRadius = 2.0

// ---- Shell with end caps: one revolve about the X axis (profile y is the radius) ----
val innerRadius = bodyRadius - wallThickness
val shell =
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

// ---- Baffles: discs slightly larger than the inner wall (overlap, no tangent faces), each with one offset hole and a
// ---- central opening that overlaps the tube wall. Holes are cut before the parts are fused, otherwise the baffles
// ---- would enclose internal voids, which the kernel rejects.
val baffleXs = (1..baffleCount).map { it * bodyLength / (baffleCount + 1) }
val baffles =
    baffleXs.mapIndexed { i, x ->
        val x0 = x - baffleThickness / 2
        val z = if (i % 2 == 0) baffleHoleOffset else -baffleHoleOffset
        val disc = OcctKernel.makeCylinder(innerRadius + 0.5, baffleThickness, x0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val centre = OcctKernel.makeCylinder(tubeRadius - tubeWall / 2, baffleThickness + 2.0, x0 - 1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val offset = OcctKernel.makeCylinder(baffleHoleRadius, baffleThickness + 2.0, x0 - 1.0, 0.0, z, 1.0, 0.0, 0.0)
        OcctKernel.cut(OcctKernel.cut(disc, centre), offset)
    }

// ---- Perforated inner tube: a hollow cylinder, one radial hole per cut (rows along x, holes around the axis) ----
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
val tube = perforation.fold(tubeBlank) { acc, h -> OcctKernel.cut(acc, h) }

// Every fuse must stay one solid, so the parts are fused to the shell one at a time.
val body = (baffles + tube).fold(shell) { acc, p -> OcctKernel.union(acc, p) }

// ---- Inlet and outlet pipes, rounded with a torus at each cap ----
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
val muffler =
    listOf(inlet, outlet, rimIn, rimOut).fold(body) { acc, s -> OcctKernel.union(acc, s) }

stepFile(fileName = "muffler.step") {
    root(definition)
    shape(definition, muffler)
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
        section("B", SectionAxis.X, 150.0) // cross plane through the middle baffle; shown as B-B
        centerlines() // axis of the shell, the pipes and the perforations; the section line wins over it in the parents
        autoScale()
    }
}
