// export-pmi-ambiguous.kstep.kts -- NEGATIVE example: the selector matches two faces (bottom and top), so the datum is
// refused with KSTEP-S-011 instead of guessing one of them (ADR-0164 D4). Expected: export exits non-zero, no file written.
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

val plate = part("PMI-AMBIG", "Plate with an ambiguous PMI face")

stepFile(fileName = "pmi-ambiguous.step") {
    root(plate)
    shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z) or Faces.atMax(Direction3.Z))
    }
}
