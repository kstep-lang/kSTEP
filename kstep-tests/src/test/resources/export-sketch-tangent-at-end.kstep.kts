// export-sketch-tangent-at-end.kstep.kts -- a stadium profile with tangent joins at the arc ends (ADR-0114).
// Two straight sides of length 20 and two half circles of radius 5, joined with tangentAtEnd, thickness 10.
// Expected: V = (20 * 10 + pi * 25) * 10 = 2785.398, 6 faces. Needs PlaneGCS and OCCT.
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
    product("SKETCH-007") {
        name = "Sketch stadium with tangent arc ends"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("SKETCH-007-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("SKETCH-007-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val shape =
    sketch {
        val b1 = point(0.2, 0.3)
        val b2 = point(19.5, 0.4)
        val c2 = point(20.3, 5.2)
        val t2 = point(19.7, 9.6)
        val t1 = point(0.4, 10.3)
        val c1 = point(-0.2, 4.7)
        val bottom = line(b1, b2)
        val right = arc(c2, b2, t2, 5.0)
        val top = line(t2, t1)
        val left = arc(c1, t1, b1, 5.0)
        coordinateX(b1, 0.0)
        coordinateY(b1, 0.0)
        horizontal(b1, b2)
        distance(b1, b2, 20.0)
        tangentAtEnd(bottom, right)
        tangentAtEnd(top, right)
        tangentAtEnd(top, left)
        tangentAtEnd(bottom, left)
    }.solve().extrude(10.0)

stepFile(fileName = "sketch-tangent-at-end.step") {
    root(definition)
    shape(definition, shape)
}
