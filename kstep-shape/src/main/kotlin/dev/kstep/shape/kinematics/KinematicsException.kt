package dev.kstep.shape.kinematics

/** A refused mechanism declaration or position (ADR-0218); [code] is one of [KStepKinematicsCodes]. Experimental. */
class KinematicsException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** The stable codes of the mechanism and position errors (ADR-0218). Experimental until 1.0. */
object KStepKinematicsCodes {
    /** A name or joint id is not usable. */
    const val INVALID_NAME: String = "KSTEP-K-001"

    /** A link name, a joint id or a second mechanism of one assembly is declared twice. */
    const val DUPLICATE: String = "KSTEP-K-002"

    /** A component is not usable in a link: not in the assembly, twice, in no link, not a root, not a part. */
    const val COMPONENT: String = "KSTEP-K-003"

    /** No ground link or more than one. */
    const val GROUND: String = "KSTEP-K-004"

    /** An unusable joint or `drive`. */
    const val INVALID_JOINT: String = "KSTEP-K-005"

    /** An empty, non-finite or too large range, or a range without 0. */
    const val INVALID_RANGE: String = "KSTEP-K-006"

    /** A link is not connected with ground. */
    const val NOT_CONNECTED: String = "KSTEP-K-007"

    /** The structure cannot be solved. */
    const val UNSOLVABLE: String = "KSTEP-K-008"

    /** An unknown joint. */
    const val UNKNOWN_JOINT: String = "KSTEP-K-009"

    /** A position outside the range of a joint. */
    const val OUT_OF_RANGE: String = "KSTEP-K-010"

    /** The assembly of the mechanism is used more than once or in a cycle. */
    const val ASSEMBLY_REUSED: String = "KSTEP-K-011"

    /** A size limit. */
    const val LIMIT: String = "KSTEP-K-012"

    /** The position moves no component with a body. */
    const val NOTHING_MOVES: String = "KSTEP-K-013"

    /** An unusable `contact(...)` declaration (ADR-0219). */
    const val CONTACT: String = "KSTEP-K-014"

    /** The kinematics of a mechanism cannot be written to a STEP file (ADR-0221). */
    const val NOT_EXPORTABLE: String = "KSTEP-K-015"

    /** The kinematics are not written for a run with withheld values (ADR-0221). */
    const val EXPORT_WITHHELD: String = "KSTEP-K-016"
}

/** Limits of mechanisms (ADR-0218). Experimental until 1.0. */
object KinematicsLimits {
    const val MAX_MECHANISMS: Int = 8
    const val MAX_LINKS: Int = 64
    const val MAX_JOINTS: Int = 64
    const val MAX_COMPONENTS: Int = 4096
    const val MAX_TRAVEL_MM: Double = 1e6
    const val MAX_ANGLE_DEG: Double = 1e9
    const val MIN_PITCH_MM: Double = 1e-6
    const val MAX_PITCH_MM: Double = 1e6
    const val MAX_JOINT_ID: Int = 64
    const val MAX_NAME: Int = 200
}

private const val SHOWN_CHARS = 64

/** Echo of a declared name in a message: bounded and without control characters. */
internal fun shownName(text: String): String {
    val cut = text.length > SHOWN_CHARS
    val head = if (cut) text.substring(0, SHOWN_CHARS) else text
    val clean = head.map { if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) '?' else it }
    return clean.joinToString("") + if (cut) "..." else ""
}

internal fun kinematicsError(
    code: String,
    message: String,
): Nothing = throw KinematicsException(code, message)
