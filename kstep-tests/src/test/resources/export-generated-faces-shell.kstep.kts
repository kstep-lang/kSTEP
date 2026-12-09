// export-generated-faces-shell.kstep.kts -- persistent naming of GENERATED FACES (ADR-0134).
// Plate 40x20x10 from a sketch; the shell opens the END cap named by the sketch edge p0-p1 (the top face, +Z).
// V = 8000 - 36*16*8 = 3392, 11 faces. A change of "width" moves the geometry but keeps the same logical face.
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.ShellFeature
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
    product("NAMING-L4A-001") {
        name = "Sketch plate with a shell opened at a generated face"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("NAMING-L4A-001-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("NAMING-L4A-001-D") {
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
            ShellFeature(
                0,
                GeneratedFaces(0, SketchSources.edges("p0" to "p1"), GeneratedRole.END, expected = 1),
                2.0,
            ),
        ),
    )
val shape = FeatureRebuilder.rebuild(features).final

stepFile(fileName = "export-generated-faces-shell.step") {
    root(definition)
    shape(definition, shape)
}
