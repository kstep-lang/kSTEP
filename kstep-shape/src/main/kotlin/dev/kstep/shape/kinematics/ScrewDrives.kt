package dev.kstep.shape.kinematics

// The axes of the mechanisms of a model that a driven spindle moves (ADR-0220). Pure: no OCCT call.

/** One axis moved by a driven spindle (ADR-0220). Experimental until 1.0. */
class ScrewDriveAxis internal constructor(
    /** The prismatic joint: the position of the axis. */
    val slide: Joint,
    /** The revolute joint that is driven. */
    val spindle: Joint,
    /** Travel per turn of the spindle, > 0. */
    val leadMm: Double,
    /** Smallest position of [slide] in mm that all declared ranges allow. */
    val minMm: Double,
    /** Largest position of [slide] in mm that all declared ranges allow. */
    val maxMm: Double,
)

/** Mechanisms or an output that cannot be used (ADR-0220); [code] is one of [KStepMachineCodes]. Experimental. */
class ScrewDriveException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** The stable codes of the machine configuration errors (ADR-0220). Experimental until 1.0. */
object KStepMachineCodes {
    /** A freedom that is not a driven screw axis. */
    const val NOT_MAPPABLE: String = "KSTEP-G-001"

    /** The declared range is empty after rounding. */
    const val RANGE: String = "KSTEP-G-002"

    /** The run read values that are withheld. */
    const val WITHHELD: String = "KSTEP-G-003"

    /** The output file exists or cannot be written. */
    const val OUTPUT: String = "KSTEP-G-004"
}

/** Maps mechanisms to driven screw axes, fail closed (ADR-0220). Experimental until 1.0. */
object ScrewDrives {
    /**
     * Every freedom of [mechanisms] as a driven screw axis, in declaration order. No freedom is left out: one that is
     * not a screw coupling with a driven revolute joint refuses the whole model.
     *
     * @throws ScrewDriveException with [KStepMachineCodes.NOT_MAPPABLE].
     * @throws TravelException without a joint, without a declared range and without travel.
     */
    fun of(mechanisms: List<Mechanism>): List<ScrewDriveAxis> {
        if (mechanisms.all { it.treeJoints.isEmpty() }) {
            throw TravelException(KStepTravelCodes.NO_MECHANISM, "the model declares no mechanism with a joint")
        }
        val names = HashSet<String>()
        val axes = ArrayList<ScrewDriveAxis>()
        for (mechanism in mechanisms) {
            for (joint in mechanism.treeJoints) {
                val coupling =
                    mechanism.couplings.firstOrNull { it.contains(joint) }
                        ?: notMappable("joint '${joint.id}' is a freedom without a screw coupling")
                // One axis per coupling, at its prismatic joint.
                if (coupling.prismatic !== joint) continue
                axes += axis(mechanism, coupling)
                // The slide names the axis, so it must be unique over all mechanisms.
                if (!names.add(joint.id)) notMappable("two axes have a sliding joint with the id '${joint.id}'")
            }
        }
        return axes
    }

    private fun axis(
        mechanism: Mechanism,
        coupling: ScrewCoupling,
    ): ScrewDriveAxis {
        val spindle = coupling.revolute
        if (mechanism.driven.none { it === spindle }) {
            notMappable(
                "the screw coupling of joint '${coupling.prismatic.id}' has no driven spindle: " +
                    "declare drive(<${spindle.id}>)",
            )
        }
        // Only this mechanism: joint ids are unique within a mechanism, not over all of them.
        val travel = Travel.of(listOf(mechanism), coupling.prismatic.id)
        val pitch = requireNotNull(coupling.screw.pitchMm)
        return ScrewDriveAxis(coupling.prismatic, spindle, kotlin.math.abs(pitch), travel.from, travel.to)
    }

    private fun notMappable(message: String): Nothing =
        throw ScrewDriveException(KStepMachineCodes.NOT_MAPPABLE, message)
}
