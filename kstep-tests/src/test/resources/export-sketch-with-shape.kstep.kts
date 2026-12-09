// export-sketch-with-shape.kstep.kts -- one product definition bound to both a sketch and a shape fails closed (ADR-0132). Needs OCCT only to build the box.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("SKETCH-WF") { name = "Wireframe"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-WF-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("SKETCH-WF-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
stepFile(fileName = "never-written.step") {
    sketchShape(SketchAssignment(definition, listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(3.0, 4.0)))))
    shape(definition, OcctKernel.makeBox(1.0, 1.0, 1.0))
}
