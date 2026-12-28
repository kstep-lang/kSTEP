package dev.kstep.cli

import dev.kstep.preview.PreviewMotion
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Limits of the `motion` block of the desktop worker (ADR-0225); the desktop reads the same [VERSION]. */
object DesktopMotionLimits {
    const val VERSION: Int = 1
    const val MAX_MOTION_BYTES: Int = 6 * 1024 * 1024
    const val MAX_DOCUMENT_BYTES: Int = 15 * 1024 * 1024
}

/** [document] with the key `motion`, or unchanged when there is nothing to say or it would be too large. */
internal fun withMotion(
    document: JsonObject,
    motion: PreviewMotion,
): JsonObject {
    if (motion.freedoms.isEmpty() && motion.notDrivable.isEmpty()) return document
    val block = motionJsonObject(motion)
    // The block holds only ASCII (ids, fixed words, numbers), so characters are bytes.
    val size = block.toString().length
    if (size > DesktopMotionLimits.MAX_MOTION_BYTES) return document
    if (document.toString().toByteArray(Charsets.UTF_8).size + size > DesktopMotionLimits.MAX_DOCUMENT_BYTES) {
        return document
    }
    return JsonObject(document + ("motion" to block))
}

private fun motionJsonObject(motion: PreviewMotion): JsonObject =
    buildJsonObject {
        put("version", DesktopMotionLimits.VERSION)
        putJsonArray("freedoms") {
            for (freedom in motion.freedoms) {
                addJsonObject {
                    put("joint", freedom.joint)
                    put("unit", freedom.unit)
                    putJsonArray("joints") {
                        for (joint in freedom.joints) {
                            addJsonObject {
                                put("id", joint.id)
                                put("unit", joint.unit)
                                put("perUnit", joint.perUnit)
                            }
                        }
                    }
                    putJsonArray("held") { freedom.held.forEach { add(it) } }
                    putJsonArray("limited") { freedom.limited.forEach { add(it) } }
                    put("groups", freedom.groups)
                    putJsonArray("partGroup") { freedom.partGroup.forEach { add(it) } }
                    putJsonArray("stops") {
                        for (stop in freedom.stops) {
                            addJsonObject {
                                put("v", stop.v)
                                putJsonArray("m") {
                                    for (matrix in stop.matrices) addJsonArray { matrix.forEach { add(it) } }
                                }
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("notDrivable") {
            for (entry in motion.notDrivable) {
                addJsonObject {
                    put("joint", entry.joint)
                    put("reason", entry.reason.id)
                }
            }
        }
    }
