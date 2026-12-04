// export-large-prism.kstep.kts -- a prism over 300 alternating line/arc segments (302 faces), whose OCCT STEP output
// is well above the former Part 21 reader cap of 10 000 instances (ADR-0104).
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
    product("PRISM-001") {
        name = "Large prism"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("PRISM-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("PRISM-001-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val segments = 300
val radius = 100.0
val step = 2 * Math.PI / segments

fun at(angle: Double, r: Double) = ProfilePoint(r * kotlin.math.cos(angle), r * kotlin.math.sin(angle))

val outline =
    (0 until segments).map { i ->
        val a = i * step
        // the last segment closes exactly on the first point
        val b = if (i == segments - 1) 0.0 else (i + 1) * step
        if (i % 2 == 0) {
            ProfileSegment.Line(at(a, radius), at(b, radius))
        } else {
            ProfileSegment.Arc(at(a, radius), at(a + step / 2, radius * 1.002), at(b, radius))
        }
    }
val shape = OcctKernel.extrudeRegion(ProfileRegion(ProfileLoop(outline)), 10.0)

stepFile(fileName = "large-prism.step") {
    root(definition)
    shape(definition, shape)
}
