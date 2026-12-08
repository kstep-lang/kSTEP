// export-sketch-handbuilt.kstep.kts -- hand-built curves, no solver (ADR-0130); runs everywhere.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("SKETCH-WF") { name = "Wireframe"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-WF-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("SKETCH-WF-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
stepFile(fileName = "sketch-handbuilt.step") {
    sketchShape(
        SketchAssignment(
            definition,
            listOf(
                SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0)),
                SketchCurve.Circle(ProfilePoint(10.0, 10.0), 5.0),
            ),
            "wire",
        ),
    )
}
