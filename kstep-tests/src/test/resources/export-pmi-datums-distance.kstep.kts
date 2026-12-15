// export-pmi-datums-distance.kstep.kts -- a 40x30x10 plate with semantic PMI (ADR-0164, wave 6a): datum A on the bottom face,
// datum B on the left face, and the distance between bottom and top face (the thickness) with the tolerance +0.1 / -0.1.
// The faces are chosen by what they are (Faces.atMin/atMax), so the PMI stays on the right faces when a dimension changes.
// Expected: nominal distance 10.0, lower -0.1, upper 0.1, two datums, A on the plane z = 0.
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

val plate = part("PMI-PLATE", "Plate with PMI")

stepFile(fileName = "pmi-datums-distance.step") {
    root(plate)
    shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        datum("B", Faces.atMin(Direction3.X))
        distance(from = Faces.atMin(Direction3.Z), to = Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)
    }
}
