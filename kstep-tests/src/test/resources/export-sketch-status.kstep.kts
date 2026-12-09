// export-sketch-status.kstep.kts -- one fully and one under-constrained sketch (ADR-0133). Needs PlaneGCS.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
fun part(id: String): ProductDefinition {
    val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}
val full = sketch { rectangle(0.0, 0.0, 40.0, 20.0) }.solve()
val loose = sketch { rectangle(0.0, 0.0, 10.0, 10.0, fixCorner = false) }.solve(requireFullyConstrained = false)
stepFile(fileName = "sketch-status.step") {
    sketchShape(part("ST-A"), full, "full")
    sketchShape(part("ST-B"), loose, "loose")
}
