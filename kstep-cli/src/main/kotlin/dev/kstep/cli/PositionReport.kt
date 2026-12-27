package dev.kstep.cli

import dev.kstep.shape.kinematics.SolvedPosition
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// The position of a mechanism in reports (ADR-0218), shared by `kstep render` and `kstep interference`. Joint ids are
// ASCII by their rule; the mechanism name is a name of the script and is cleaned by the caller's display rules.

private fun unitOf(
    position: SolvedPosition,
    jointId: String,
): String =
    position.mechanism.joints
        .first { it.id == jointId }
        .kind.unit

/**
 * `slide = 250.0 mm, spindle = -18000.0 deg, ...`, every joint in declaration order. A withheld value (ADR-0218 D14)
 * reads `(withheld)`: a converted value can be a number of a values file.
 */
internal fun positionValuesText(position: SolvedPosition): String =
    position.values.entries.joinToString(", ") { (id, value) ->
        val shown = if (id in position.withheld) "(withheld)" else value.toString()
        "$id = $shown ${unitOf(position, id)}"
    }

internal fun positionJson(
    position: SolvedPosition,
    mechanismName: String,
): JsonObject =
    buildJsonObject {
        put("mechanism", mechanismName)
        put("joint", position.requested.jointId)
        put("value", position.requested.value)
        put("unit", unitOf(position, position.requested.jointId))
        putJsonArray("joints") {
            for ((id, value) in position.values) {
                addJsonObject {
                    put("id", id)
                    if (id in position.withheld) put("redacted", true) else put("value", value)
                    put("unit", unitOf(position, id))
                }
            }
        }
    }
