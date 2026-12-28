// linear-axis.kstep.kts -- a linear axis with a screw drive (ADR-0218): bed, stop block, spindle and carriage.
// Units are mm, the timestamp is fixed. The mechanism block at the end is cut off by the tests that compare without it.
//   kstep render linear-axis.kstep.kts --at slide=250 -o axis.glb
//   kstep interference linear-axis.kstep.kts --at slide=250
//   kstep motion linear-axis.kstep.kts
import dev.kstep.geometry.OcctKernel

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

fun part(id: String, name: String): ProductDefinition {
    val p = product(id) { this.name = name; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}

val axis = part("AXIS", "Linear axis")
val bed = part("BED", "Bed")
val block = part("BLOCK", "Stop block")
val spindle = part("SPINDLE", "Spindle")
val carriage = part("CARRIAGE", "Carriage")

fun usage(id: String, child: ProductDefinition) =
    nextAssemblyUsageOccurrence(id) {
        name = id
        relatingProductDefinition = axis
        relatedProductDefinition = child
    }.getOrThrow()

val uBed = usage("U-BED", bed)
val uBlock = usage("U-BLOCK", block)
val uSpindle = usage("U-SPINDLE", spindle)
val uCarriage = usage("U-CARRIAGE", carriage)

stepFile(fileName = "linear-axis.step", timestamp = "2026-01-01T00:00:00") {
    roots(uBed, uBlock, uSpindle, uCarriage)

    shape(bed, OcctKernel.makeBox(400.0, 80.0, 20.0))
    shape(block, OcctKernel.makeBox(20.0, 10.0, 20.0))
    // Along X from x = 10 to 390, axis at y = 40, z = 40.
    shape(spindle, OcctKernel.makeCylinder(5.0, 380.0, 10.0, 40.0, 40.0, 1.0, 0.0, 0.0))
    // 80 x 60 x 40 with a bore of radius 6 around the spindle (1 mm of play).
    val body = OcctKernel.makeBox(80.0, 60.0, 40.0)
    val bore = OcctKernel.makeCylinder(6.0, 82.0, -1.0, 30.0, 19.0, 1.0, 0.0, 0.0)
    shape(carriage, OcctKernel.cut(body, bore))
    body.close()
    bore.close()

    place(uBlock, translation = vec(340.0, 10.0, 20.0))
    place(uCarriage, translation = vec(20.0, 10.0, 21.0))

    // --- mechanism ---
    mechanism(of = axis, name = "X axis") {
        val frame = ground(uBed, uBlock)
        val rod = link("spindle", uSpindle)
        val sled = link("carriage", uCarriage)
        val onAxis = vec(10.0, 40.0, 40.0)
        prismatic("slide", frame, sled, at = onAxis, axis = Vec3.X, rangeMm = 0.0..250.0)
        val motor = revolute("spindle", frame, rod, at = onAxis, axis = Vec3.X, rangeDeg = -18000.0..0.0)
        // Right-hand thread of 5 mm: the carriage moves +5 mm per turn of the spindle of -360 degrees.
        screw("nut", rod, sled, at = onAxis, axis = Vec3.X, pitchMm = 5.0)
        drive(motor)
    }
    // The stop block sits on the bed: that contact is meant (ADR-0219).
    contact(uBed, uBlock)
    // --- end mechanism ---
}
