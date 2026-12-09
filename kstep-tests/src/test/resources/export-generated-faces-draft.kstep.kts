// export-generated-faces-draft.kstep.kts -- persistent naming of GENERATED FACES (ADR-0134).
// Plate 40x20x10 from a sketch; the draft tilts the lateral face generated from the sketch edge p1-p2 (x = 40) by 5
// degrees about the plane z = 0: V = 8000 - 20 * tan(5 deg) * 10^2 / 2 = 7912.511, 6 faces.
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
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
    product("NAMING-L4A-002") {
        name = "Sketch plate with a draft of a generated lateral face"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("NAMING-L4A-002-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("NAMING-L4A-002-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val plate =
    sketchFeature(mapOf("width" to 40.0), SketchOperation.Extrude(10.0), label = "plate") { p ->
        rectangle(0.0, 0.0, p["width"], 20.0)
    }
val features =
    FeatureSequence(
        listOf(
            plate,
            DraftFeature(
                0,
                GeneratedFaces(0, SketchSources.edges("p1" to "p2"), GeneratedRole.SIDE, expected = 1),
                5.0,
                NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z),
            ),
        ),
    )
val shape = FeatureRebuilder.rebuild(features).final

stepFile(fileName = "export-generated-faces-draft.step") {
    root(definition)
    shape(definition, shape)
}
