// export-pmi-form-on-wrong-face.kstep.kts -- NEGATIVE example: cylindricity on a planar face is refused with KSTEP-S-019
// (ADR-0164, wave 6d). Expected: export exits non-zero, no file written.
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

val plate = part("PMI-WRONG-FACE", "Plate with a form tolerance on the wrong face")

stepFile(fileName = "pmi-form-wrong-face.step") {
    root(plate)
    shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
    pmi(plate) {
        cylindricity(Faces.atMin(Direction3.Z), zone = 0.02)
    }
}
