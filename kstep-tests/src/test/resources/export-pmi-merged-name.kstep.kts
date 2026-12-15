// export-pmi-merged-name.kstep.kts -- NEGATIVE example: a flush union merges the top cap with the top of the second box, so
// the name "END cap of feature 0" would refer to a merged face. It is refused with KSTEP-S-011 instead of being written
// (ADR-0159, ADR-0164 wave 6b). Expected: export exits non-zero, no file written.
import dev.kstep.geometry.feature.*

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

val plate = part("PMI-MERGED", "Plate whose named PMI face was merged")

val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
val features =
    FeatureSequence(
        listOf(
            ExtrudeFeature(rect, 10.0),
            BoxFeature(20.0, 30.0, 10.0),
            TranslateFeature(1, 40.0, 0.0, 0.0),
            BooleanFeature(BooleanOperation.UNION, 0, 2),
        ),
    )

stepFile(fileName = "pmi-merged-name.step") {
    root(plate)
    shape(plate, FeatureRebuilder.rebuild(features).final)
    pmi(plate) {
        datum("A", GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END), of = features)
    }
}
