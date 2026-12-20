// export-pmi-datum-tolerances.kstep.kts -- a 40x30x10 plate with a bore: datums A, B, C, parallelism of the top, perpendicularity of a side and the position of the bore (ADR-0164, wave 6e).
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

fun part(id: String, name: String): ProductDefinition {
    val p = product(id) { this.name = name; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
    return productDefinition("$id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
}

val plate = part("PMI-SYSTEMS", "Plate with PMI datum tolerances")

stepFile(fileName = "pmi-datum-tolerances.step") {
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        datum("B", Faces.atMin(Direction3.X))
        datum("C", Faces.atMin(Direction3.Y))
        parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf("A"))
        perpendicularity(Faces.atMax(Direction3.X), zone = 0.04, datums = listOf("A"))
        position(Faces.ofType(FaceKind.CYLINDER), zone = 0.1, datums = listOf("A", "B", "C"))
    }
}
