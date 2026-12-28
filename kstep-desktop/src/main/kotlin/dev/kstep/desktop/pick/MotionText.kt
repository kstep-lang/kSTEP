package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionNotDrivable
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/** The texts of the motion bar, the status line and the screen reader (ADR-0225); numbers independent of the locale. */
object MotionText {
    const val VIEW_ONLY = "View only. Collisions are not checked."
    const val PAUSED = "Paused · start position shown"
    const val AT_START = "Values at the start position"
    const val PLAY = "Play motion"
    const val PAUSE_PLAY = "Pause motion"
    const val PLAYING = "Playing"
    const val NOT_PLAYING = "Not playing"

    private const val DECIMALS = 3
    private const val ID_CHARS = 16
    private const val COUPLED_SHOWN = 3
    private const val TURN = 360.0
    private const val QUARTER = 90.0

    fun number(value: Double): String {
        val rounded = BigDecimal.valueOf(value).setScale(DECIMALS, RoundingMode.HALF_UP)
        if (rounded.signum() == 0) return "0"
        val text = rounded.abs().stripTrailingZeros().toPlainString()
        return if (rounded.signum() < 0) "−$text" else text
    }

    fun id(name: String): String = if (name.length <= ID_CHARS) name else name.take(ID_CHARS - 1) + "…"

    private fun amount(
        value: Double,
        unit: String,
    ): String =
        when {
            unit != "deg" -> "${number(value)} $unit"
            abs(value) >= TURN -> "${number(value)}° (${number(value / TURN)} rev)"
            else -> "${number(value)}°"
        }

    /** The value of the freedom without its name; `null` is the start position. */
    fun position(
        freedom: MotionFreedom,
        value: Double?,
    ): String = amount(value ?: 0.0, freedom.unit)

    /** The value of the freedom: the value shown in the status line and the compact bar. */
    fun driver(
        freedom: MotionFreedom,
        value: Double?,
        cut: Boolean = true,
    ): String = "${if (cut) id(freedom.joint) else freedom.joint} ${position(freedom, value)}"

    /** The value line: the freedom, then the joints that move with it. */
    fun valueLine(
        freedom: MotionFreedom,
        value: Double?,
        cut: Boolean = true,
    ): String {
        val coupled = freedom.joints.filter { it.id != freedom.joint }
        val shown = if (cut) coupled.take(COUPLED_SHOWN) else coupled
        val parts =
            shown.map { "${if (cut) id(it.id) else it.id} ${amount((value ?: 0.0) * it.perUnit, it.unit)}" }
        val more = coupled.size - shown.size
        return (listOf(driver(freedom, value, cut)) + parts + listOfNotNull("+$more more".takeIf { more > 0 }))
            .joinToString(" · ")
    }

    fun range(freedom: MotionFreedom): String =
        "range ${number(freedom.from)} to ${number(freedom.to)} ${spokenUnit(freedom.unit)}"

    /** The status line while playing: constant, so it is not read out at every position. */
    fun playingStatus(freedom: MotionFreedom): String = "Playing motion: ${id(freedom.joint)}"

    /** What the screen reader says about the slider while it moves by itself. */
    fun playingSliderState(freedom: MotionFreedom): String = "Playing, ${range(freedom)}"

    private fun spokenUnit(unit: String): String = if (unit == "deg") "degrees" else unit

    /** What the screen reader says about the slider. */
    fun sliderState(
        freedom: MotionFreedom,
        value: Double?,
        pause: MotionPause?,
    ): String {
        val here = "${number(value ?: 0.0)} ${spokenUnit(freedom.unit)}"
        val coupled =
            freedom.joints.filter { it.id != freedom.joint }.map {
                "${it.id} ${number((value ?: 0.0) * it.perUnit)} ${spokenUnit(it.unit)}"
            }
        val state =
            if (value == null) {
                listOf("Start position", here, range(freedom))
            } else {
                listOf(here, range(freedom)) + coupled
            }
        return (state + listOfNotNull(pause?.reason)).joinToString(", ")
    }

    private fun ids(
        names: List<String>,
        cut: Boolean,
    ): String {
        if (!cut) return names.joinToString(", ")
        val more = names.size - COUPLED_SHOWN
        return names.take(COUPLED_SHOWN).joinToString(", ") { id(it) } + if (more > 0) " +$more more" else ""
    }

    private fun words(reason: String): String = reason.replace('_', ' ')

    /** The hint lines of a freedom; they do not change with the value. */
    fun hints(
        freedom: MotionFreedom,
        notDrivable: List<MotionNotDrivable>,
        cut: Boolean = true,
    ): List<String> {
        var step = 0.0
        for (i in 1 until freedom.stops.size) step = maxOf(step, freedom.stops[i].v - freedom.stops[i - 1].v)
        val turns = freedom.joints.any { it.unit == "deg" && abs(it.perUnit) * step > QUARTER }
        val refused =
            notDrivable.map { "${if (cut) id(it.joint) else it.joint} (${words(it.reason)})" }
        val shownRefused =
            if (cut && refused.size > COUPLED_SHOWN) {
                refused.take(COUPLED_SHOWN) + "+${refused.size - COUPLED_SHOWN} more"
            } else {
                refused
            }
        return listOfNotNull(
            "Others stay at 0: ${ids(freedom.held, cut)}".takeIf { freedom.held.isNotEmpty() },
            "Range partly unused: ${ids(freedom.limited, cut)}".takeIf { freedom.limited.isNotEmpty() },
            "Turns >90° per step; may look wrong.".takeIf { turns },
            "Not movable: ${shownRefused.joinToString(", ")}".takeIf { refused.isNotEmpty() },
        )
    }
}
