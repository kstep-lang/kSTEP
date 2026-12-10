// export-generated-faces-draft-shell.kstep.kts -- persistent naming of GENERATED FACES through a DRAFT (ADR-0138).
// Plate 40x20x10 from a sketch; the draft tilts the lateral face generated from the sketch edge p1-p2 (x = 40) by 5
// degrees about the plane z = 0, then the shell opens the END cap named p0-p1, which the draft modified (spike H).
// The expected volume and face count are pinned in OcctGeneratedFaceScriptTest.
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ShellFeature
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
    product("NAMING-L7-001") {
        name = "Sketch plate drafted, then shelled through a generated face name"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("NAMING-L7-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("NAMING-L7-001-D") {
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
            ShellFeature(
                1,
                GeneratedFaces(0, SketchSources.edges("p0" to "p1"), GeneratedRole.END, expected = 1),
                2.0,
            ),
        ),
    )
val shape = FeatureRebuilder.rebuild(features).final

stepFile(fileName = "export-generated-faces-draft-shell.step") {
    root(definition)
    shape(definition, shape)
}
