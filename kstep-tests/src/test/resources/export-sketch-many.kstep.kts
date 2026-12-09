// export-sketch-many.kstep.kts -- 65 hand-built sketches: the report lists at most 64 (ADR-0133). Runs everywhere.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
fun part(id: String): ProductDefinition {
    val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}
val line = SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0))
stepFile(fileName = "sketch-many.step") {
    for (i in 1..65) {
        sketchShape(SketchAssignment(part("MANY-$i"), listOf(line), "s$i"))
    }
}
