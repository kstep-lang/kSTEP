package dev.kstep.geometry

import java.util.TreeMap

/**
 * Maps per-face colours onto a triangulated part (Welle H3, ADR-0123 in docs/adr). Shared by the script preview
 * (ADR-0119) and the import render (`kstep import --render`). It knows no importer or style types: callers hand
 * over `face index -> MeshColor`, with the index as in `OcctShape.faces[i].index`.
 */
object FaceColouring {
    /** A mesh plus its per-face colouring; `coloring == null` means no face colour is drawn. */
    class Mapped(
        val mesh: TriangleMesh,
        val coloring: PartFaceColoring?,
        val warnings: List<String>,
    )

    /**
     * Triangulates [shape] and maps [faceColours] onto the mesh. Without any face colour this is exactly the unchanged
     * [OcctShape.triangulate] call. Indices beyond the shape's faces are dropped with one warning each (ascending); if
     * the per-face counts cannot be mapped to the mesh, no face colour is drawn. Never throws for a mismatch.
     * With [preview] the finer 2D-preview mesh (with a fallback to the export mesh above [previewMaxTriangles], ADR-0165) is used; the default keeps export meshing.
     */
    fun triangulateWithFaceColours(
        shape: OcctShape,
        faceColours: Map<Int, MeshColor>,
        toleranceMm: Double? = null,
        warningPrefix: String = "kstep render: ",
        preview: Boolean = false,
        previewMaxTriangles: Int = PreviewMeshing.MAX_PREVIEW_TRIANGLES,
    ): Mapped {
        if (faceColours.isEmpty()) {
            val mesh =
                if (preview) {
                    shape.triangulateForPreviewOrCoarse(toleranceMm, previewMaxTriangles)
                } else {
                    shape.triangulate(toleranceMm)
                }
            return Mapped(mesh, null, emptyList())
        }
        val triangulated =
            if (preview) {
                shape.triangulateForPreviewWithFaceTriangleCountsOrCoarse(toleranceMm, previewMaxTriangles)
            } else {
                shape.triangulateWithFaceTriangleCounts(toleranceMm)
            }
        return mapFaceColours(triangulated.mesh, triangulated.faceTriangleCounts, faceColours, warningPrefix)
    }

    /** The pure mapping step of [triangulateWithFaceColours], testable without native code. */
    fun mapFaceColours(
        mesh: TriangleMesh,
        counts: IntArray,
        faceColours: Map<Int, MeshColor>,
        warningPrefix: String = "kstep render: ",
    ): Mapped {
        if (faceColours.isEmpty()) return Mapped(mesh, null, emptyList())
        val warnings = mutableListOf<String>()
        val sorted = TreeMap(faceColours)
        for (index in sorted.keys.filter { it < 0 || it >= counts.size }) {
            warnings +=
                "${warningPrefix}face style index $index is outside the shape's ${counts.size} faces and is not drawn."
        }
        val inRange = sorted.filterKeys { it in counts.indices }
        if (inRange.isEmpty()) return Mapped(mesh, null, warnings)
        val coloring =
            try {
                PartFaceColoring(counts, inRange)
            } catch (e: IllegalArgumentException) {
                null
            }
        if (coloring == null || !coloring.isConsistentWith(mesh)) {
            warnings += "${warningPrefix}face colours could not be mapped to the mesh and are not drawn."
            return Mapped(mesh, null, warnings)
        }
        return Mapped(mesh, coloring, warnings)
    }
}
