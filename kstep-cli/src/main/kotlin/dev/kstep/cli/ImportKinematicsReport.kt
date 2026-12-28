package dev.kstep.cli

import dev.kstep.shape.Vec3
import dev.kstep.shape.importer.ImportedJoint
import dev.kstep.shape.importer.ImportedKinematics
import dev.kstep.shape.importer.ImportedMechanism
import dev.kstep.shape.importer.KinematicsReadStatus
import dev.kstep.shape.kinematics.JointKind
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode

// The kinematics block of `kstep import` (ADR-0224), text and JSON.

private const val MAX_TEXT_COMPONENTS = 16
private const val DECIMALS = 6
private const val NOT_EXAMINED = "not examined"

private fun statusId(status: KinematicsReadStatus): String =
    when (status) {
        KinematicsReadStatus.READ -> "read"
        KinematicsReadStatus.NONE -> "none"
        KinematicsReadStatus.UNSUPPORTED -> "unsupported"
        KinematicsReadStatus.INVALID -> "invalid"
        KinematicsReadStatus.NOT_READ -> "not_read"
    }

private fun unitOf(kind: JointKind): String = if (kind == JointKind.PRISMATIC) "mm" else "deg"

// locale independent, without trailing zeros and without -0
private fun number(v: Double): String {
    val rounded = BigDecimal.valueOf(v).setScale(DECIMALS, RoundingMode.HALF_UP)
    return if (rounded.signum() == 0) "0" else rounded.stripTrailingZeros().toPlainString()
}

private fun vector(v: Vec3): String = "(${number(v.x)}, ${number(v.y)}, ${number(v.z)})"

/** The text block: one summary line, then the mechanisms with their links and joints. */
internal fun kinematicsText(kinematics: ImportedKinematics?): String {
    if (kinematics == null) return "Kinematics: not read ($NOT_EXAMINED)"
    when (kinematics.status) {
        KinematicsReadStatus.NONE -> return "Kinematics: none in the file"
        KinematicsReadStatus.NOT_READ -> return "Kinematics: not read (${kinematics.reason})"
        KinematicsReadStatus.READ, KinematicsReadStatus.UNSUPPORTED, KinematicsReadStatus.INVALID -> Unit
    }
    val joints = kinematics.mechanisms.sumOf { it.joints.size }
    val lines =
        mutableListOf(
            "Kinematics: ${statusId(kinematics.status)} " +
                "(${kinematics.mechanisms.size} mechanism(s), $joints joint(s))",
        )
    kinematics.reason?.let { lines += "  $it" }
    for (mechanism in kinematics.mechanisms) mechanismLines(mechanism, lines)
    if (kinematics.unrecognised > 0) {
        val more = if (kinematics.unrecognisedTypesTruncated) " and more" else ""
        lines +=
            "  not read: ${kinematics.unrecognised} other kinematic instance(s): " +
            "${kinematics.unrecognisedTypes.joinToString(", ")}$more"
    }
    return lines.joinToString("\n")
}

private fun mechanismLines(
    mechanism: ImportedMechanism,
    lines: MutableList<String>,
) {
    val assembly = mechanism.assembly?.let { " (assembly $it)" }.orEmpty()
    val problem =
        if (mechanism.status == KinematicsReadStatus.READ) {
            ""
        } else {
            "  ${statusId(mechanism.status)}: ${mechanism.reason}"
        }
    lines += "  ${mechanism.name}$assembly$problem"
    for (link in mechanism.links) {
        val ground = if (link.isGround) " (ground)" else ""
        val rest = link.components.size - MAX_TEXT_COMPONENTS
        val more = if (rest > 0) ", and $rest more" else ""
        lines += "    link ${link.name}$ground: ${link.components.take(MAX_TEXT_COMPONENTS).joinToString(", ")}$more"
    }
    for (joint in mechanism.joints) lines += "    " + jointLine(mechanism, joint)
}

private fun jointLine(
    mechanism: ImportedMechanism,
    joint: ImportedJoint,
): String {
    fun linkName(index: Int?): String = index?.let { mechanism.links.getOrNull(it)?.name } ?: "?"
    val kind = joint.kind
    val type =
        if (joint.status == KinematicsReadStatus.READ && kind != null) kind.id else joint.pairEntity ?: "?"
    val parts =
        mutableListOf("joint ${joint.name ?: "?"}", type, "${linkName(joint.fromLink)} -> ${linkName(joint.toLink)}")
    if (joint.status != KinematicsReadStatus.READ) {
        parts += "${statusId(joint.status)}: ${joint.reason}"
    } else {
        joint.at?.let { parts += "at ${vector(it)}" }
        joint.axis?.let { parts += "axis ${vector(it)}" }
        joint.pitchMm?.let { parts += "pitch ${number(it)} mm" }
        if (kind != null && (joint.lower != null || joint.upper != null)) {
            val lower = joint.lower?.let(::number).orEmpty()
            val upper = joint.upper?.let(::number).orEmpty()
            parts += "range $lower..$upper ${unitOf(kind)}"
        }
    }
    return parts.joinToString("  ")
}

private fun jsonText(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

private fun jsonIndex(value: Int?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

private fun jsonVector(v: Vec3?): JsonElement =
    if (v == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("x", jsonNum(v.x))
            put("y", jsonNum(v.y))
            put("z", jsonNum(v.z))
        }
    }

/** The `kinematics` object of the JSON report; always present. */
internal fun jsonKinematics(kinematics: ImportedKinematics?): JsonObject =
    buildJsonObject {
        put("status", statusId(kinematics?.status ?: KinematicsReadStatus.NOT_READ))
        (if (kinematics == null) NOT_EXAMINED else kinematics.reason)?.let { put("reason", it) }
        put("unrecognised", kinematics?.unrecognised ?: 0)
        put(
            "unrecognisedTypes",
            buildJsonArray { kinematics?.unrecognisedTypes.orEmpty().forEach { add(JsonPrimitive(it)) } },
        )
        put(
            "mechanisms",
            buildJsonArray { kinematics?.mechanisms.orEmpty().forEach { add(jsonMechanism(it)) } },
        )
    }

private fun jsonMechanism(mechanism: ImportedMechanism): JsonObject =
    buildJsonObject {
        put("name", mechanism.name)
        put("assembly", jsonText(mechanism.assembly))
        put("status", statusId(mechanism.status))
        mechanism.reason?.let { put("reason", it) }
        put(
            "links",
            buildJsonArray {
                for (link in mechanism.links) {
                    add(
                        buildJsonObject {
                            put("index", link.index)
                            put("name", link.name)
                            put("ground", link.isGround)
                            put("components", buildJsonArray { link.components.forEach { add(JsonPrimitive(it)) } })
                        },
                    )
                }
            },
        )
        put("joints", buildJsonArray { mechanism.joints.forEach { add(jsonJoint(it)) } })
    }

private fun jsonJoint(joint: ImportedJoint): JsonObject =
    buildJsonObject {
        put("name", jsonText(joint.name))
        put("status", statusId(joint.status))
        put("entity", jsonText(joint.pairEntity))
        put("kind", jsonText(joint.kind?.id))
        put("from", jsonIndex(joint.fromLink))
        put("to", jsonIndex(joint.toLink))
        put("at", jsonVector(joint.at))
        put("axis", jsonVector(joint.axis))
        put("unit", jsonText(joint.kind?.let(::unitOf)))
        put("lower", jsonNum(joint.lower))
        put("upper", jsonNum(joint.upper))
        put("pitchMm", jsonNum(joint.pitchMm))
        joint.reason?.let { put("reason", it) }
    }
