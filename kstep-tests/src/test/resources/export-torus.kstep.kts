// export-torus.kstep.kts -- a ring torus, major radius 10, minor radius 2 (Wave 8a, ADR-0174).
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
    product("TORUS-001") {
        name = "Torus"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("TORUS-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("TORUS-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape = OcctKernel.makeTorus(majorRadius = 10.0, minorRadius = 2.0)

stepFile(fileName = "export-torus.step") {
    root(definition)
    shape(definition, shape)
}
