// export-sketch-direction-coordinates.kstep.kts -- a triangle placed by coordinates and directions (ADR-0113).
// a is placed with coordinateX/coordinateY, b and c by a direction from a plus a distance. Expected:
// V = 0.5 * 40 * 20 * sin(60 deg) * 10 = 3464.102, 5 faces. Needs PlaneGCS and OCCT.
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
    product("SKETCH-006") {
        name = "Sketch triangle from directions and coordinates"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-006-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("SKETCH-006-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape =
    sketch {
        val a = point(1.0, 1.0)
        val b = point(30.0, 2.0)
        val c = point(9.0, 15.0)
        coordinateX(a, 0.0)
        coordinateY(a, 0.0)
        angle(a, b, 0.0)
        distance(a, b, 40.0)
        angle(a, c, 60.0)
        distance(a, c, 20.0)
        line(a, b)
        line(b, c)
        line(c, a)
    }.solve().extrude(10.0)

stepFile(fileName = "sketch-direction-coordinates.step") {
    root(definition)
    shape(definition, shape)
}
