// linear-axis-assembly.kstep.kts -- example assembly of a small linear axis with a screw drive, with the parts, the
// parts list, a drawing and a travel check. See docs/usage-linear-axis.adoc for the commands.
// It is an example, not an engineered machine: every name, number, dimension, material and density is an invented
// example value, and the bought parts are placeholders with no standard or catalogue reference.
// Units are mm, travel along X, spindle axis at y = 50, z = 40. The timestamp is fixed.
import dev.kstep.geometry.OcctKernel

val travelMm = 200.0 // set to 260.0 to see the collision
val pitchMm = 5.0
val clearanceMm = 1.0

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

fun assembly(id: String, name: String): ProductDefinition {
    val p = product(id) { this.name = name; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}

val linearAxis = assembly("LAX-000", "Linear axis")

fun usage(id: String, child: ProductDefinition) =
    nextAssemblyUsageOccurrence(id) {
        name = id
        relatingProductDefinition = linearAxis
        relatedProductDefinition = child
    }.getOrThrow()

stepFile(fileName = "linear-axis.step", timestamp = "2026-01-01T00:00:00") {
    // --- made parts (assumed density of an example aluminium) ---
    val plate =
        part("LAX-100", "Base plate") {
            material("Example aluminium", 2700.0)
            result(OcctKernel.makeBox(360.0, 100.0, 12.0))
        }
    val block =
        part("LAX-200", "End block") {
            material("Example aluminium", 2700.0)
            val body = OcctKernel.makeBox(20.0, 80.0, 50.0)
            // Along X: the bore of the bushing (spindle axis) and the two bores of the guide rods.
            val bushingBore = OcctKernel.makeCylinder(8.0, 22.0, -1.0, 40.0, 28.0, 1.0, 0.0, 0.0)
            val rodBoreLeft = OcctKernel.makeCylinder(4.0, 22.0, -1.0, 15.0, 28.0, 1.0, 0.0, 0.0)
            val rodBoreRight = OcctKernel.makeCylinder(4.0, 22.0, -1.0, 65.0, 28.0, 1.0, 0.0, 0.0)
            val bored = OcctKernel.cut(body, bushingBore)
            val boredLeft = OcctKernel.cut(bored, rodBoreLeft)
            result(OcctKernel.cut(boredLeft, rodBoreRight))
            boredLeft.close()
            bored.close()
            rodBoreRight.close()
            rodBoreLeft.close()
            bushingBore.close()
            body.close()
        }
    val carriage =
        part("LAX-300", "Carriage") {
            material("Example aluminium", 2700.0)
            val body = OcctKernel.makeBox(60.0, 80.0, 30.0)
            val rodBoreLeft = OcctKernel.makeCylinder(4.0 + clearanceMm, 62.0, -1.0, 15.0, 14.0, 1.0, 0.0, 0.0)
            val rodBoreRight = OcctKernel.makeCylinder(4.0 + clearanceMm, 62.0, -1.0, 65.0, 14.0, 1.0, 0.0, 0.0)
            val spindleBore = OcctKernel.makeCylinder(5.0 + clearanceMm, 62.0, -1.0, 40.0, 14.0, 1.0, 0.0, 0.0)
            val boredLeft = OcctKernel.cut(body, rodBoreLeft)
            val boredRight = OcctKernel.cut(boredLeft, rodBoreRight)
            result(OcctKernel.cut(boredRight, spindleBore))
            boredRight.close()
            boredLeft.close()
            spindleBore.close()
            rodBoreRight.close()
            rodBoreLeft.close()
            body.close()
        }

    // --- bought parts: placeholders without a material, choose your own ---
    val rod =
        part("LAX-400", "Guide rod") {
            purchased(designation = "Example guide rod (placeholder, choose your own)")
            result(OcctKernel.makeCylinder(4.0, 360.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0))
        }
    val bushing =
        part("LAX-500", "Bushing") {
            purchased(designation = "Example bearing bushing (placeholder, choose your own)")
            val outer = OcctKernel.makeCylinder(8.0, 20.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            val inner = OcctKernel.makeCylinder(5.5, 22.0, -1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            result(OcctKernel.cut(outer, inner))
            inner.close()
            outer.close()
        }
    val spindle =
        part("LAX-600", "Spindle") {
            purchased(designation = "Example spindle without thread (placeholder, choose your own)")
            result(OcctKernel.makeCylinder(5.0, 356.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0))
        }
    val nut =
        part("LAX-700", "Nut") {
            purchased(designation = "Example spindle nut (placeholder, choose your own)")
            val outer = OcctKernel.makeCylinder(12.0, 8.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            val inner = OcctKernel.makeCylinder(6.0, 10.0, -1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            result(OcctKernel.cut(outer, inner))
            inner.close()
            outer.close()
        }
    val motor =
        part("LAX-800", "Motor") {
            purchased(designation = "Example motor (placeholder, choose your own)")
            result(OcctKernel.makeBox(40.0, 40.0, 40.0))
        }

    // --- structure ---
    val uPlate = usage("U-PLATE", plate.productDefinition)
    val uBlockDrive = usage("U-BLOCK-DRIVE", block.productDefinition)
    val uBlockFar = usage("U-BLOCK-FAR", block.productDefinition)
    val uRodLeft = usage("U-ROD-LEFT", rod.productDefinition)
    val uRodRight = usage("U-ROD-RIGHT", rod.productDefinition)
    val uBushingDrive = usage("U-BUSHING-DRIVE", bushing.productDefinition)
    val uBushingFar = usage("U-BUSHING-FAR", bushing.productDefinition)
    val uCarriage = usage("U-CARRIAGE", carriage.productDefinition)
    val uSpindle = usage("U-SPINDLE", spindle.productDefinition)
    val uNut = usage("U-NUT", nut.productDefinition)
    val uMotor = usage("U-MOTOR", motor.productDefinition)

    roots(uPlate, uBlockDrive, uBlockFar, uRodLeft, uRodRight, uBushingDrive, uBushingFar)
    roots(uCarriage, uSpindle, uNut, uMotor)

    place(uBlockDrive, translation = vec(0.0, 10.0, 12.0))
    place(uBlockFar, translation = vec(340.0, 10.0, 12.0))
    place(uRodLeft, translation = vec(0.0, 25.0, 40.0))
    place(uRodRight, translation = vec(0.0, 75.0, 40.0))
    place(uBushingDrive, translation = vec(0.0, 50.0, 40.0))
    place(uBushingFar, translation = vec(340.0, 50.0, 40.0))
    place(uCarriage, translation = vec(35.0, 10.0, 26.0))
    place(uSpindle, translation = vec(2.0, 50.0, 40.0))
    place(uNut, translation = vec(27.0, 50.0, 40.0))
    place(uMotor, translation = vec(-40.0, 30.0, 20.0))

    // --- mechanism ---
    mechanism(of = linearAxis, name = "X axis") {
        val frame =
            ground(uPlate, uBlockDrive, uBlockFar, uRodLeft, uRodRight, uBushingDrive, uBushingFar, uMotor)
        val screwShaft = link("spindle", uSpindle)
        val sled = link("carriage", uCarriage, uNut)
        val onAxis = vec(0.0, 50.0, 40.0)
        prismatic("slide", frame, sled, at = onAxis, axis = Vec3.X, rangeMm = 0.0..travelMm)
        // The range of the spindle follows from the travel, so that only the travel limits the carriage.
        val turning =
            revolute(
                "spindle",
                frame,
                screwShaft,
                at = onAxis,
                axis = Vec3.X,
                rangeDeg = -(travelMm / pitchMm * 360.0)..0.0,
            )
        // Right-hand thread: the carriage moves +pitchMm per turn of the spindle of -360 degrees.
        screw("nut", screwShaft, sled, at = onAxis, axis = Vec3.X, pitchMm = pitchMm)
        drive(turning)
    }

    // --- intended contacts (ADR-0219); any other touching pair is a finding ---
    contact(uPlate, uBlockDrive)
    contact(uPlate, uBlockFar)
    contact(uRodLeft, uBlockDrive)
    contact(uRodLeft, uBlockFar)
    contact(uRodRight, uBlockDrive)
    contact(uRodRight, uBlockFar)
    contact(uBushingDrive, uBlockDrive)
    contact(uBushingFar, uBlockFar)
    contact(uMotor, uBlockDrive)
    contact(uMotor, uBushingDrive)
    contact(uNut, uCarriage)

    export {
        step("linear-axis.step")
        stl("linear-axis.stl")
        threeMf("linear-axis.3mf")
    }
    drawing {
        sheet(SheetSize.A3)
        views(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE)
        isometric()
        titleBlock {
            title = "Linear axis (example)"
            drawingNumber = "LAX-000"
            date = "2026-12-27"
        }
        dimensions { overall() }
        centerlines()
        partsList()
    }
}
