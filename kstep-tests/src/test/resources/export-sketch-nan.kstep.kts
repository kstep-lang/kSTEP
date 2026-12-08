// export-sketch-nan.kstep.kts -- a non-finite coordinate must fail closed (ADR-0130).
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("SKETCH-WF") { name = "Wireframe"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-WF-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("SKETCH-WF-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
stepFile(fileName = "never-written.step") {
    sketchShape(SketchAssignment(definition, listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(Double.NaN, 1.0)))))
}
