// hello-shell-outward-unresolved.kstep.kts -- a name without an image must fail, never guess (ADR-0110).
// Top and front are opened: the edge between them borders only opened faces, so it has no offset copy. Expected: the
// export fails with KSTEP-S-011 and the message "no offset copy".
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature

val history = FeatureHistory()
history.add(BoxFeature(40.0, 30.0, 20.0))
history.add(
    ShellFeature(
        0,
        SelectFaces(Faces.atMax(Direction3.Z) or Faces.atMin(Direction3.Y), expected = 2),
        2.0,
        ShellDirection.OUTWARD,
    ),
)
history.add(
    SelectedFilletFeature(
        1,
        GeneratedEdges(
            1,
            listOf(ShellOffsetEdges(Edges.atMax(Direction3.Z) and Edges.atMin(Direction3.Y))),
            GeneratedRole.OFFSET,
            expected = 1,
        ),
        1.0,
    ),
)
history.rebuild().final
