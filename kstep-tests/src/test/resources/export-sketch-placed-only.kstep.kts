// export-sketch-placed-only.kstep.kts -- a placed and coloured sketch product without any shape: pure Kotlin, no OCCT (ADR-0144).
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
val nSketch = usage("NAUO-SK", asm, sk)
stepFile(fileName = "placed-only.step") {
    root(nSketch)
    sketchShape(SketchAssignment(sk, listOf(lineA, circleB)))
    place(nSketch, translation = vec(5.0, 0.0, 0.0))
    styleInstance(nSketch, StepColours.RED)
}
