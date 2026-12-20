// export-pmi-unknown-datum.kstep.kts -- a parallelism that refers to a datum nobody defines: must fail with KSTEP-S-019 (ADR-0164, wave 6e).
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

val plate = part("PMI-UNKNOWN", "Plate with an unknown datum reference")

stepFile(fileName = "pmi-unknown-datum.step") {
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf("B"))
    }
}
