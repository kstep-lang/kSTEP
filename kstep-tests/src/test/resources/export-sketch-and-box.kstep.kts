// export-sketch-and-box.kstep.kts -- a box and a sketch, two products in one file (ADR-0132). Needs OCCT for the box.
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
val solid = part("BOX-001")
stepFile(fileName = "sketch-and-box.step") {
    root(solid)
    shape(solid, OcctKernel.makeBox(10.0, 20.0, 30.0))
    sketchShape(SketchAssignment(part("SK-A"), listOf(lineA, circleB), "outline"))
}
