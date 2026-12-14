package dev.kstep.desktop.ui

import androidx.compose.ui.graphics.vector.PathBuilder
import dev.kstep.desktop.menu.MenuIconId

/** The icons of the section view (ADR-0155) on the 16 px grid of [KstepMenuIcons]. */
internal object KstepSectionIcons {
    fun shapesOf(id: MenuIconId): List<PathBuilder.() -> Unit> =
        when (id) {
            // a body with the cutting line through it
            MenuIconId.SECTION ->
                listOf(
                    { body() },
                    {
                        moveTo(1.5f, 10.5f)
                        lineTo(14.5f, 5.5f)
                    },
                )
            // the whole body
            MenuIconId.SECTION_OFF -> listOf({ body() })
            MenuIconId.SECTION_X ->
                listOf(
                    { body() },
                    {
                        moveTo(8.5f, 1.5f)
                        verticalLineTo(14.5f)
                    },
                )
            MenuIconId.SECTION_Y ->
                listOf(
                    { body() },
                    {
                        moveTo(1.5f, 8.5f)
                        horizontalLineTo(14.5f)
                    },
                )
            MenuIconId.SECTION_Z ->
                listOf(
                    { body() },
                    {
                        moveTo(2.5f, 13.5f)
                        lineTo(13.5f, 2.5f)
                    },
                )
            // a box inside the body
            MenuIconId.SECTION_BOX ->
                listOf(
                    { body() },
                    {
                        moveTo(6.5f, 6.5f)
                        horizontalLineTo(10.5f)
                        verticalLineTo(10.5f)
                        horizontalLineTo(6.5f)
                        close()
                    },
                )
            // a bent outline inside the body
            MenuIconId.SECTION_CONTOUR ->
                listOf(
                    { body() },
                    {
                        moveTo(5.5f, 5.5f)
                        horizontalLineTo(10.5f)
                        verticalLineTo(8.5f)
                        horizontalLineTo(8.5f)
                        verticalLineTo(10.5f)
                        horizontalLineTo(5.5f)
                        close()
                    },
                )
            // a cutting line with an arrow to either side
            MenuIconId.SECTION_FLIP ->
                listOf(
                    {
                        moveTo(8.5f, 1.5f)
                        verticalLineTo(14.5f)
                    },
                    {
                        moveTo(5.5f, 5.5f)
                        lineTo(2.5f, 8.5f)
                        lineTo(5.5f, 11.5f)
                        moveTo(11.5f, 5.5f)
                        lineTo(14.5f, 8.5f)
                        lineTo(11.5f, 11.5f)
                    },
                )
            else -> error("not a section icon: $id")
        }

    private fun PathBuilder.body() {
        moveTo(3.5f, 3.5f)
        horizontalLineTo(12.5f)
        verticalLineTo(12.5f)
        horizontalLineTo(3.5f)
        close()
    }
}
