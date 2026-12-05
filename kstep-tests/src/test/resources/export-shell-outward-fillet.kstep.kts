// export-shell-outward-fillet.kstep.kts -- the four vertical edges of the new OUTER skin of an OUTWARD shell, named after
// the shell's INPUT (ADR-0110). Box 40x30x20, top face opened, wall 2: outer 44x34x22, wall volume 8912. Rounding the
// four outer vertical edges (L = 22) with r = 1 removes (1 - pi/4) * r^2 * L each: 4 * 0.2146018 * 22 = 18.884962.
// Hand value: 8912 - 18.884962 = 8893.115, 15 faces (11 + 4 rounds), 1 solid.
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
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
    product("SHELL-OUT-NAME-1") {
        name = "Outward shell edges rounded by name"
        frameOfReference = setOf(prodCtx)
    }.getOrThrow()
val prodFormation = productDefinitionFormation("SHELL-OUT-NAME-1-F") { ofProduct = part }.getOrThrow()
val definition =
    productDefinition("SHELL-OUT-NAME-1-D") {
        formation = prodFormation
        frameOfReference = defCtx
    }.getOrThrow()

val history = FeatureHistory()
history.add(BoxFeature(40.0, 30.0, 20.0))
history.add(
    ShellFeature(0, SelectFaces(Faces.atMax(Direction3.Z), expected = 1), 2.0, ShellDirection.OUTWARD),
)
history.add(
    SelectedFilletFeature(
        1,
        GeneratedEdges(1, listOf(ShellOffsetEdges(Edges.parallelTo(Direction3.Z))), GeneratedRole.OFFSET, expected = 4),
        1.0,
    ),
)
// The history holds no shapes; they exist only for the lifetime of the rebuild result.
val shape = history.rebuild().final

stepFile(fileName = "shell-outward-fillet.step") {
    root(definition)
    shape(definition, shape)
}
