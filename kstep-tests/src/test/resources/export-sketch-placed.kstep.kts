// export-sketch-placed.kstep.kts -- a sketch product under an assembly usage is placed and coloured next to a placed box (ADR-0144). Needs OCCT for the box.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
fun part(id: String): ProductDefinition {
    val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}
fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
    nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow()
val lineA = SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0))
val circleB = SketchCurve.Circle(ProfilePoint(10.0, 10.0), 5.0)
val asm = part("ASM")
val sk = part("SK-A")
val box = part("BOX-001")
val nSketch = usage("NAUO-SK", asm, sk)
val nBox = usage("NAUO-BOX", asm, box)
stepFile(fileName = "placed.step") {
    roots(nSketch, nBox)
    shape(box, OcctKernel.makeBox(10.0, 20.0, 30.0))
    sketchShape(SketchAssignment(sk, listOf(lineA)))
    place(nSketch, translation = vec(5.0, 0.0, 0.0))
    place(nBox, translation = vec(0.0, 0.0, 9.0))
    styleInstance(nSketch, StepColours.RED)
}
