// export-multibody-sketch-fillet.kstep.kts -- generated-edge names across a multi-contour sketch (ADR-0110).
// Two 10x10 bosses (height 10) united with a 40x20x4 plate: V = 3200 + 2 * 100 * 6 = 4400. Rounding the eight vertical
// boss edges (L = 6) with r = 1 removes (1 - pi/4) * r^2 * L each: 8 * 0.2146018 * 6 = 10.300888.
// Hand value: 4389.699, 24 faces, 1 solid.
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.sketch.SketchSources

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
    product("NAMING-MB") {
        name = "Plate with two bosses, edges rounded by name"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("NAMING-MB-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("NAMING-MB-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val names = listOf("a0", "a1", "a2", "a3", "b0", "b1", "b2", "b3")
val bosses =
    sketchFeature(emptyMap(), SketchOperation.Extrude(10.0), label = "bosses") { _ ->
        rectangle(5.0, 5.0, 10.0, 10.0, names = names.take(4))
        rectangle(25.0, 5.0, 10.0, 10.0, names = names.drop(4))
    }
val features =
    FeatureSequence(
        listOf(
            bosses,
            BoxFeature(40.0, 20.0, 4.0),
            BooleanFeature(BooleanOperation.UNION, 1, 0),
            SelectedFilletFeature(2, GeneratedEdges(0, SketchSources.corners(*names.toTypedArray()), expected = 8), 1.0),
        ),
    )
val shape = FeatureRebuilder.rebuild(features).final

stepFile(fileName = "multibody-sketch-fillet.step") {
    root(definition)
    shape(definition, shape)
}
