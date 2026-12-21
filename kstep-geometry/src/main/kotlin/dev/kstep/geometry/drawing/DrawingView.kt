package dev.kstep.geometry.drawing

/** The view vocabulary of the `drawing { }` block and the `kstep drawing` command (ADR-0166 D3/D4). */
enum class DrawingView(
    val id: String,
) {
    FRONT("front"),
    TOP("top"),
    SIDE("side"),
    ISOMETRIC("isometric"),
    ;

    /**
     * The projection direction that realises this view under [method]. SIDE is the view from the LEFT for first-angle
     * and from the RIGHT for third-angle projection, so that it lands on the correct side of the front view.
     */
    fun direction(method: ProjectionMethod): ViewDirection =
        when (this) {
            FRONT -> ViewDirection.FRONT
            TOP -> ViewDirection.TOP
            ISOMETRIC -> ViewDirection.ISOMETRIC
            SIDE -> if (method == ProjectionMethod.FIRST_ANGLE) ViewDirection.LEFT else ViewDirection.RIGHT
        }

    companion object {
        /** Parses [id] case-insensitively, or `null`. */
        fun parse(id: String): DrawingView? = entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}
