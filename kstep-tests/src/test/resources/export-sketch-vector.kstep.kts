// export-sketch-vector.kstep.kts -- hand-built curves (no solver) with DXF/SVG targets (ADR-0136); runs everywhere.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("SKETCH-VEC") { name = "Vector"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-VEC-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("SKETCH-VEC-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
stepFile(fileName = "sketch-vector.step") {
    export {
        step("sv.step")
        dxf("sv.dxf")
        svg("sv.svg")
    }
    sketchShape(
        SketchAssignment(
            definition,
            listOf(
                SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0)),
                SketchCurve.Circle(ProfilePoint(10.0, 10.0), 5.0),
                SketchCurve.Arc(ProfilePoint(0.0, 0.0), ProfilePoint(10.0, 0.0), ProfilePoint(0.0, 10.0), 10.0, false),
            ),
            "wire",
        ),
    )
}
