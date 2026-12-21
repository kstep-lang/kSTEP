// export-pmi-mcp-all.kstep.kts -- a 40x30x10 plate with a bore and every semantic PMI kind kSTEP writes (ADR-0164), used by
// the MCP tests of read_pmi / run_script include_pmi (wave 6h): 3 datums, a distance, a diameter, a width, flatness,
// cylindricity, parallelism and position = 10 PMI items.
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

val plate = part("PMI-MCP", "Plate with every PMI kind")

stepFile(fileName = "pmi-mcp-all.step") {
    root(plate)
    shape(plate, OcctKernel.cut(OcctKernel.makeBox(40.0, 30.0, 10.0), OcctKernel.makeCylinder(4.0, 20.0, 20.0, 15.0, -5.0)))
    pmi(plate) {
        datum("A", Faces.atMin(Direction3.Z))
        datum("B", Faces.atMin(Direction3.X))
        datum("C", Faces.atMin(Direction3.Y))
        distance(Faces.atMin(Direction3.Z), Faces.atMax(Direction3.Z), plus = 0.1, minus = 0.1)
        diameter(Faces.ofType(FaceKind.CYLINDER), plus = 0.05, minus = 0.05)
        width(Faces.atMin(Direction3.X), Faces.atMax(Direction3.X), plus = 0.1, minus = 0.1)
        flatness(Faces.atMin(Direction3.Z), zone = 0.05)
        cylindricity(Faces.ofType(FaceKind.CYLINDER), zone = 0.02)
        parallelism(Faces.atMax(Direction3.Z), zone = 0.05, datums = listOf("A"))
        position(Faces.ofType(FaceKind.CYLINDER), zone = 0.1, datums = listOf("A", "B", "C"))
    }
}
