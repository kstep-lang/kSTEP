// drawing-no-shape.kstep.kts -- ADR-0166 fixture: a product without a shape.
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
    product("DRW-001") {
        name = "Box"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("DRW-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("DRW-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

// No shape registered at all: `kstep drawing` must report drawing_no_shape.

stepFile(fileName = "drawing-no-shape.step") {
    root(definition)
}
