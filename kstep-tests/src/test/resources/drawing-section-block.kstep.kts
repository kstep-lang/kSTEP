// drawing-section-block.kstep.kts -- ADR-0166 fixture: block with a blind hole from the back; `kstep drawing` projects it.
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

// 60x40x20 block with a 10 mm through-hole along z at (30, 20): a full section at y = 20 passes through the hole axis.
val block = OcctKernel.makeBox(60.0, 40.0, 20.0)
val drill = OcctKernel.makeCylinder(5.0, 22.0, 30.0, 20.0, -1.0, 0.0, 0.0, 1.0)
val solid = OcctKernel.cut(block, drill)

stepFile(fileName = "drawing-section-block.step") {
    root(definition)
    shape(definition, solid)
    drawing {
        views(DrawingView.FRONT, DrawingView.TOP)
        section("A", SectionAxis.Y, 20.0)
    }
}
