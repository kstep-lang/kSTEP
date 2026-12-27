// parts-list-vise.kstep.kts -- demo assembly for the parts list on a drawing (ADR-0215). All names, numbers,
// materials and designations are invented demo values.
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

fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
    nextAssemblyUsageOccurrence(id) {
        name = id
        relatingProductDefinition = parent
        relatedProductDefinition = child
    }.getOrThrow()

val vise = assembly("VIS-000", "Machine vice")
val spindleUnit = assembly("VIS-400", "Spindle unit")
// Listed in the parts list, but without a shape: it is not drawn, which the drawing reports.
val grease = assembly("VIS-900", "Grease")

stepFile(fileName = "parts-list-vise.step", timestamp = "2026-01-01T00:00:00") {
    fun box(id: String, name: String, x: Double, y: Double, z: Double, material: String) =
        part(id, name) {
            material(material, 7850.0)
            result(OcctKernel.makeBox(x, y, z))
        }

    val body = box("VIS-100", "Grundkörper", 200.0, 80.0, 30.0, "Demo cast iron")
    val jaw = box("VIS-200", "Movable jaw", 30.0, 80.0, 40.0, "Demo cast iron")
    val plate = box("VIS-300", "Jaw plate", 8.0, 80.0, 30.0, "Demo tool steel, gehärtet")
    val spindle = box("VIS-410", "Spindle", 100.0, 12.0, 12.0, "Demo steel")
    val bar = box("VIS-420", "Tommy bar", 8.0, 8.0, 60.0, "Demo steel")
    val knob = box("VIS-430", "Knob", 10.0, 10.0, 10.0, "Demo steel")
    val screw =
        part("VIS-800", "Socket head screw") {
            purchased(designation = "Demo screw M6 x 16", supplier = "Demo Supplier", orderNumber = "DEMO-0001")
            result(OcctKernel.makeBox(6.0, 6.0, 12.0))
        }

    val uBody = usage("U-BODY", vise, body.productDefinition)
    val uPlate1 = usage("U-PLATE1", vise, plate.productDefinition)
    val uPlate2 = usage("U-PLATE2", vise, plate.productDefinition)
    val uJaw = usage("U-JAW", vise, jaw.productDefinition)
    val uScrews = (1..4).map { usage("U-SCREW$it", vise, screw.productDefinition) }
    val uUnit = usage("U-UNIT", vise, spindleUnit)
    val uGrease = usage("U-GREASE", vise, grease)
    val uSpindle = usage("U-SPINDLE", spindleUnit, spindle.productDefinition)
    val uBar = usage("U-BAR", spindleUnit, bar.productDefinition)
    val uKnob1 = usage("U-KNOB1", spindleUnit, knob.productDefinition)
    val uKnob2 = usage("U-KNOB2", spindleUnit, knob.productDefinition)
    val uUnitScrew = usage("U-UNIT-SCREW", spindleUnit, screw.productDefinition)

    roots(uBody, uPlate1, uPlate2, uJaw, *uScrews.toTypedArray(), uUnit, uGrease)
    roots(uSpindle, uBar, uKnob1, uKnob2, uUnitScrew)

    for (handle in listOf(body, jaw, plate, spindle, bar, knob, screw)) {
        shape(handle.productDefinition, handle.shape)
    }

    place(uPlate1, translation = vec(20.0, 0.0, 30.0))
    place(uPlate2, translation = vec(62.0, 0.0, 30.0))
    place(uJaw, translation = vec(70.0, 0.0, 30.0))
    val screwAt = listOf(vec(74.0, 8.0, 70.0), vec(74.0, 66.0, 70.0), vec(90.0, 8.0, 70.0), vec(90.0, 66.0, 70.0))
    uScrews.zip(screwAt).forEach { (u, at) -> place(u, translation = at) }
    place(uUnit, translation = vec(101.0, 34.0, 42.0))
    place(uBar, translation = vec(100.0, 2.0, -24.0))
    place(uKnob1, translation = vec(99.0, 1.0, -34.0))
    place(uKnob2, translation = vec(99.0, 1.0, 36.0))
    place(uUnitScrew, translation = vec(108.0, 3.0, 0.0))
}
