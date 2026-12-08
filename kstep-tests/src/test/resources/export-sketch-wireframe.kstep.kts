// export-sketch-wireframe.kstep.kts -- solved sketch exported as wireframe STEP (ADR-0130). Needs PlaneGCS only.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("SKETCH-WF") { name = "Wireframe"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-WF-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("SKETCH-WF-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
val solved = sketch { rectangle(0.0, 0.0, 40.0, 20.0) }.solve()

stepFile(fileName = "sketch-wireframe.step") {
    sketchShape(definition, solved)
}
