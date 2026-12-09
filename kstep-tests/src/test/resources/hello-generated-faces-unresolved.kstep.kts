// hello-generated-faces-unresolved.kstep.kts -- negative case (ADR-0134): a revolve of 360 degrees has no cap
// faces, so the START face of its profile edge names nothing; the failure is KSTEP-S-011, never a guess.
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.ShellFeature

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
val part =
    product("NAMING-L4A-003") {
        name = "Unresolved generated face"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("NAMING-L4A-003-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("NAMING-L4A-003-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val ring = listOf(ProfilePoint(10.0, 0.0), ProfilePoint(30.0, 0.0), ProfilePoint(30.0, 20.0), ProfilePoint(10.0, 20.0))
val features =
    FeatureSequence(
        listOf(
            RevolveFeature(ring, 360.0, RevolveAxis.Y),
            ShellFeature(0, GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.START), 1.0),
        ),
    )
val shape = FeatureRebuilder.rebuild(features).final

stepFile(fileName = "hello-generated-faces-unresolved.step") {
    root(definition)
    shape(definition, shape)
}
