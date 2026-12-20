// export-pmi-forms.kstep.kts -- a 40x30x10 plate with a bore (r = 4): flatness of the bottom face, cylindricity and straightness of the bore (ADR-0164, wave 6d).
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

val plate = part("PMI-FORMS", "Plate with PMI form tolerances")

stepFile(fileName = "pmi-forms.step") {
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    pmi(plate) {
        flatness(Faces.atMin(Direction3.Z), zone = 0.05)
        cylindricity(Faces.ofType(FaceKind.CYLINDER), zone = 0.02)
        straightness(Faces.ofType(FaceKind.CYLINDER), zone = 0.01)
    }
}
