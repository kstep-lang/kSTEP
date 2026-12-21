// drawing-third-angle.kstep.kts -- ADR-0166 fixture: the same block, third-angle projection declared in the script.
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

// 10x20x30 block with a 4 mm blind hole drilled from the back (+Y face): hidden in the front view.
val block = OcctKernel.makeBox(10.0, 20.0, 30.0)
val drill = OcctKernel.makeCylinder(2.0, 8.0, 5.0, 20.0, 15.0, 0.0, -1.0, 0.0)
val solid = OcctKernel.cut(block, drill)

stepFile(fileName = "drawing-third-angle.step") {
    root(definition)
    shape(definition, solid)
    drawing {
        projection = ProjectionMethod.THIRD_ANGLE
    }
}
