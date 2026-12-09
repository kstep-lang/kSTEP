// export-sketch-duplicate-pd.kstep.kts -- the same product definition in two sketches fails closed (ADR-0132).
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
val shared = part("SK-DUP")
stepFile(fileName = "never-written.step") {
    sketchShape(SketchAssignment(shared, listOf(lineA)))
    sketchShape(SketchAssignment(shared, listOf(circleB)))
}
