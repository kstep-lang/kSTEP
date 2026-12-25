// part-collision.kstep.kts -- a script function with the name `part` keeps working: the member part(id, name, block)
// of the builder is not applicable without a block, so the call below reaches the script function (ADR-0191).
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

fun part(
    id: String,
    name: String,
): ProductDefinition {
    val madeHere =
        product(id) {
            this.name = "script function: $name"
            frameOfReference = setOf(prodCtx)
        }.getOrThrow()
    val madeFormation = productDefinitionFormation("$id-F") { ofProduct = madeHere }.getOrThrow()
    return productDefinition("$id-D") {
        formation = madeFormation
        frameOfReference = defCtx
    }.getOrThrow()
}

stepFile(fileName = "collision.step") {
    root(part("C-1", "Collision"))
}
