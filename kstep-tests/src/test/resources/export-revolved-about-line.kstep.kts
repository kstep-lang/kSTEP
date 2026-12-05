// export-revolved-about-line.kstep.kts -- a square revolved about the line y = x (Welle G1, ADR-0107).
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
    product("RING-001") {
        name = "Ring about a line"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("RING-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("RING-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape = 
    OcctKernel.revolveProfile(
        listOf(ProfilePoint(10.0, 0.0), ProfilePoint(12.0, 0.0), ProfilePoint(12.0, 2.0), ProfilePoint(10.0, 2.0)),
        axis = RevolveAxisLine(dirX = 1.0, dirY = 1.0),
    )

stepFile(fileName = "export-revolved-about-line.step") {
    root(definition)
    shape(definition, shape)
}
