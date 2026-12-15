// export-pmi-sizes.kstep.kts -- a 40x30x10 plate with a bore (r = 4): datum A, the bore diameter (8.0) and the width between the left and right face (40.0) (ADR-0164, wave 6c).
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

val plate = part("PMI-PLATE", "Plate with PMI sizes")

stepFile(fileName = "pmi-sizes.step") {
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.02, minus = 0.02)
        width(Faces.atMin(Direction3.X), Faces.atMax(Direction3.X), plus = 0.1, minus = 0.1)
    }
}
