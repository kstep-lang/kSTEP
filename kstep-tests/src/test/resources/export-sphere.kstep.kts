// export-sphere.kstep.kts -- a sphere of radius 5 (Welle G1, ADR-0107).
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
    product("SPHERE-001") {
        name = "Sphere"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("SPHERE-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("SPHERE-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape = OcctKernel.makeSphere(radius = 5.0)

stepFile(fileName = "export-sphere.step") {
    root(definition)
    shape(definition, shape)
}
