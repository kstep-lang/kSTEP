// export-pmi-persistent-names.kstep.kts -- PMI targets named by what generated them (ADR-0164, wave 6b): datum A on the
// bottom cap, datum B on the lateral face swept from profile edge 0 (y = 0), and the distance between bottom and top cap.
// The names follow the faces through a fillet and a translation. Expected: nominal 10.0, +-0.1, datum A on the plane z = 3.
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

val plate = part("PMI-NAMED", "Plate with PMI on persistent face names")

val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
val features =
    FeatureSequence(
        listOf(
            ExtrudeFeature(rect, 10.0),
            FilletFeature(0, listOf(0), 2.0),
            TranslateFeature(1, 0.0, 0.0, 3.0),
        ),
    )

fun face(edge: Int, role: GeneratedRole) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role)

stepFile(fileName = "pmi-persistent-names.step") {
    root(plate)
    shape(plate, FeatureRebuilder.rebuild(features).final)
    pmi(plate) {
        datum("A", face(0, GeneratedRole.START), of = features)
        datum("B", face(0, GeneratedRole.SIDE), of = features)
        distance(
            from = face(0, GeneratedRole.START),
            to = face(0, GeneratedRole.END),
            of = features,
            plus = 0.1,
            minus = 0.1,
        )
    }
}
