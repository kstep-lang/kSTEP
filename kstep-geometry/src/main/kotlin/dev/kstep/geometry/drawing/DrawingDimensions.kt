package dev.kstep.geometry.drawing

/**
 * Which automatic dimensions a drawing carries (ADR-0172). There is a single mode today, the overall width and height
 * of every view; "off" is `null` (the default), so a drawing without this value is unchanged.
 */
data class DrawingDimensions(
    val overall: Boolean,
) {
    companion object {
        /** The overall width and height of each view. */
        val OVERALL: DrawingDimensions = DrawingDimensions(true)

        const val ID_OVERALL: String = "overall"

        /** The ids accepted on the command line and in the MCP schema. */
        val IDS: List<String> = listOf(ID_OVERALL)

        /** `"overall"` is the only valid id; anything else is `null`. */
        fun parse(id: String): DrawingDimensions? = if (id == ID_OVERALL) OVERALL else null
    }
}
