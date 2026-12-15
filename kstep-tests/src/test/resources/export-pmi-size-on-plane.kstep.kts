// export-pmi-size-on-plane.kstep.kts -- a diameter on a planar face is refused with KSTEP-S-019 (ADR-0164, wave 6c).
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

stepFile(fileName = "pmi-size-plane.step") {
    root(plate)
    shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
    pmi(plate) {
        diameter(Faces.atMin(Direction3.Z), plus = 0.1, minus = 0.1)
    }
}
