package dev.kstep.desktop.run

import dev.kstep.cli.DesktopMotionLimits
import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.MotionJoint
import dev.kstep.desktop.model.MotionModel
import dev.kstep.desktop.model.MotionNotDrivable
import dev.kstep.desktop.model.MotionStop
import dev.kstep.desktop.model.PartTable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.abs

/**
 * Reads the `motion` block of the render worker (ADR-0225). The JSON is hostile input (a script made it): fail closed,
 * the block is accepted as a whole or not at all, every size is checked before anything is allocated, never throws.
 */
object MotionParser {
    private const val MAX_FREEDOMS = 4
    private const val MAX_JOINTS = 64
    private const val MAX_NOT_DRIVABLE = 64
    private const val MAX_GROUPS = 32
    private const val MAX_PARTS = 4096
    private const val MIN_STOPS = 2
    private const val MAX_STOPS = 361
    private const val MATRIX_VALUES = 12
    private const val MAX_VALUE = 1e9
    private const val MAX_TRANSLATION = 1e7
    private const val ORTHONORMAL = 1e-6

    private val id = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")
    private val units = setOf("mm", "deg")
    private val reasons = setOf("no_range", "no_travel", "placement_limit", "no_parts", "too_large")

    private class Invalid : RuntimeException()

    /** The motion of the `motion` element of [json] for [parts]; `null` when there is none or it is not sound. */
    fun parse(
        json: JsonObject,
        parts: PartTable,
    ): MotionModel? =
        try {
            json["motion"]?.let { parseChecked(it, parts.parts.size) }
        } catch (_: RuntimeException) {
            null
        }

    private fun parseChecked(
        element: JsonElement,
        partCount: Int,
    ): MotionModel {
        check(partCount in 1..MAX_PARTS)
        val root = obj(element)
        check(int(root["version"]) == DesktopMotionLimits.VERSION)
        val freedoms = list(root["freedoms"], 0, MAX_FREEDOMS).map { freedom(obj(it), partCount) }
        val refused =
            list(root["notDrivable"], 0, MAX_NOT_DRIVABLE).map {
                val entry = obj(it)
                val reason = string(entry["reason"])
                check(reason in reasons)
                MotionNotDrivable(identifier(entry["joint"]), reason)
            }
        val names = freedoms.map { it.joint } + refused.map { it.joint }
        check(names.size == names.toSet().size)
        check(freedoms.isNotEmpty() || refused.isNotEmpty())
        return MotionModel(freedoms, refused)
    }

    private fun freedom(
        json: JsonObject,
        partCount: Int,
    ): MotionFreedom {
        val joint = identifier(json["joint"])
        val unit = unitOf(json["unit"])
        val joints =
            list(json["joints"], 1, MAX_JOINTS).map {
                val entry = obj(it)
                MotionJoint(identifier(entry["id"]), unitOf(entry["unit"]), finite(entry["perUnit"]))
            }
        check(joints.map { it.id }.toSet().size == joints.size)
        val held = list(json["held"], 0, MAX_JOINTS).map { identifier(it) }
        val limited = list(json["limited"], 0, MAX_JOINTS).map { identifier(it) }
        val groups = int(json["groups"])
        check(groups in 1..MAX_GROUPS)
        val groupList = list(json["partGroup"], partCount, partCount)
        val partGroup = IntArray(partCount)
        for (i in 0 until partCount) {
            partGroup[i] = int(groupList[i])
            check(partGroup[i] in -1 until groups)
        }
        check(partGroup.any { it >= 0 })
        val stops = list(json["stops"], MIN_STOPS, MAX_STOPS).map { stop(obj(it), groups) }
        for (i in 1 until stops.size) check(stops[i].v > stops[i - 1].v)
        check(stops.count { it.v == 0.0 } == 1)
        return MotionFreedom(joint, unit, joints, held, limited, groups, partGroup, stops)
    }

    private fun stop(
        json: JsonObject,
        groups: Int,
    ): MotionStop {
        val v = finite(json["v"])
        check(abs(v) <= MAX_VALUE)
        val matrices = list(json["m"], groups, groups).map { matrix(it) }
        if (v == 0.0) check(matrices.all { isIdentity(it) })
        return MotionStop(v, matrices)
    }

    private fun matrix(element: JsonElement): DoubleArray {
        val values = list(element, MATRIX_VALUES, MATRIX_VALUES)
        val m = DoubleArray(MATRIX_VALUES) { finite(values[it]) }
        // Rows of the rotation: unit length, orthogonal, and no mirror.
        for (a in 0..2) {
            for (b in a..2) {
                val dot = (0..2).sumOf { m[a * 4 + it] * m[b * 4 + it] }
                check(abs(dot - if (a == b) 1.0 else 0.0) <= ORTHONORMAL)
            }
            check(abs(m[a * 4 + 3]) <= MAX_TRANSLATION)
        }
        val det =
            m[0] * (m[5] * m[10] - m[6] * m[9]) -
                m[1] * (m[4] * m[10] - m[6] * m[8]) +
                m[2] * (m[4] * m[9] - m[5] * m[8])
        check(det > 0.0)
        return m
    }

    private fun isIdentity(m: DoubleArray): Boolean =
        m.indices.all { abs(m[it] - if (it % 5 == 0) 1.0 else 0.0) <= ORTHONORMAL }

    private fun check(condition: Boolean) {
        if (!condition) throw Invalid()
    }

    private fun obj(element: JsonElement?): JsonObject = element as? JsonObject ?: throw Invalid()

    private fun list(
        element: JsonElement?,
        min: Int,
        max: Int,
    ): JsonArray {
        val array = element as? JsonArray ?: throw Invalid()
        check(array.size in min..max)
        return array
    }

    private fun string(element: JsonElement?): String {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(p.isString)
        return p.content
    }

    private fun identifier(element: JsonElement?): String = string(element).also { check(id.matches(it)) }

    private fun unitOf(element: JsonElement?): String = string(element).also { check(it in units) }

    private fun finite(element: JsonElement?): Double {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(!p.isString)
        val value = p.doubleOrNull ?: throw Invalid()
        check(value.isFinite())
        return value
    }

    private fun int(element: JsonElement?): Int {
        val p = element as? JsonPrimitive ?: throw Invalid()
        check(!p.isString)
        return p.intOrNull ?: throw Invalid()
    }
}
