// export-truncated-cone.kstep.kts -- a truncated cone, volume 700*pi (Welle G1, ADR-0107).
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
    product("CONE-001") {
        name = "Truncated cone"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("CONE-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("CONE-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape = OcctKernel.makeCone(radius1 = 10.0, radius2 = 5.0, height = 12.0)

stepFile(fileName = "export-truncated-cone.step") {
    root(definition)
    shape(definition, shape)
}
