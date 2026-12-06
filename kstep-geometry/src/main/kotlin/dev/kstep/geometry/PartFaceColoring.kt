package dev.kstep.geometry

/**
 * Per-face colours of ONE part's mesh (Welle G11, docs/adr/ADR-0119-face-colours-in-the-preview.adoc).
 *
 * [faceTriangleCounts] says how many consecutive triangles each face (index = `OcctShape.faces[i].index`) owns, in face
 * order, as reported by `OcctShape.triangulateWithFaceTriangleCounts`; [faceColors] maps a face index to its colour.
 * Display-independent: it carries no OCCT or StepColour types, so it is testable without native code.
 */
class PartFaceColoring(
    faceTriangleCounts: IntArray,
    faceColors: Map<Int, MeshColor>,
) {
    private val counts: IntArray = faceTriangleCounts.copyOf()
    private val colors: Map<Int, MeshColor> = LinkedHashMap(faceColors)

    init {
        require(counts.all { it >= 0 }) { "face triangle counts must be >= 0" }
        require(colors.keys.all { it >= 0 }) { "face indices must be >= 0" }
    }

    /** Number of faces the counts describe. */
    val faceCount: Int get() = counts.size

    /** Triangle count of face [faceIndex]. */
    fun triangleCountOf(faceIndex: Int): Int = counts[faceIndex]

    /** Colour of face [faceIndex], or `null` if it has none. */
    fun colorOf(faceIndex: Int): MeshColor? = colors[faceIndex]

    /** `true` if no face has a colour, so the part keeps its single part colour. */
    val isEmpty: Boolean get() = colors.isEmpty()

    /** `true` if the counts add up to the triangle count of [mesh]. */
    fun isConsistentWith(mesh: TriangleMesh): Boolean = counts.sumOf { it.toLong() } == mesh.triangleCount.toLong()

    /** Colour keys that name a face beyond [faceCount], ascending. */
    fun outOfRangeFaceIndices(): List<Int> = colors.keys.filter { it >= counts.size }.sorted()
}
