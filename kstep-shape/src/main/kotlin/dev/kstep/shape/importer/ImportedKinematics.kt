package dev.kstep.shape.importer

import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.step21.Part21EntityInstance

/** How much of the kinematics of an imported file was read. Experimental until 1.0. */
enum class KinematicsReadStatus { READ, NONE, UNSUPPORTED, INVALID, NOT_READ }

/** A link of an imported mechanism; [components] are the ids of its assembly usages. Experimental until 1.0. */
class ImportedLink(
    val index: Int,
    val name: String,
    val isGround: Boolean,
    val components: List<String>,
)

/**
 * A joint of an imported mechanism (ADR-0224). Its value is the motion of the link [toLink] relative to [fromLink].
 * [at] and [axis] are in the coordinates of the link representations (for files written by kSTEP: the assembly
 * coordinates of the reference position). [at], [axis], [lower], [upper] and [pitchMm] are `null` unless [status] is
 * [KinematicsReadStatus.READ]. Experimental until 1.0.
 */
class ImportedJoint(
    val name: String?,
    val status: KinematicsReadStatus,
    /** Name of the pair entity in the file; `null` if it could not be resolved. */
    val pairEntity: String?,
    val kind: JointKind?,
    /** Index in [ImportedMechanism.links]. */
    val fromLink: Int?,
    /** Index in [ImportedMechanism.links]. */
    val toLink: Int?,
    val at: Vec3?,
    val axis: Vec3?,
    /** mm for a prismatic joint, else degrees. */
    val lower: Double?,
    val upper: Double?,
    val pitchMm: Double?,
    val reason: String?,
)

/** A mechanism of an imported file; [assembly] is the product name of the assembly. Experimental until 1.0. */
class ImportedMechanism(
    val name: String,
    val assembly: String?,
    val status: KinematicsReadStatus,
    val links: List<ImportedLink>,
    val joints: List<ImportedJoint>,
    val reason: String?,
)

/** The kinematics of an imported file (ADR-0224). Experimental until 1.0. */
class ImportedKinematics(
    val status: KinematicsReadStatus,
    val mechanisms: List<ImportedMechanism>,
    /** Kinematic instances of the file that belong to nothing that was read. */
    val unrecognised: Int,
    /** Entity names of them, without duplicates and bounded in number. */
    val unrecognisedTypes: List<String>,
    val reason: String?,
    /** More entity names exist than [unrecognisedTypes] holds. */
    val unrecognisedTypesTruncated: Boolean = false,
)

internal object ImportedKinematicsReader {
    fun notRead(reason: String): ImportedKinematics =
        ImportedKinematics(KinematicsReadStatus.NOT_READ, emptyList(), 0, emptyList(), reason)

    /** Throws only [StepImporter.LimitExceeded] from [deadline]; any other failure gives `INVALID`. */
    fun examine(
        instances: List<Part21EntityInstance>,
        deadline: ImportDeadline?,
    ): ImportedKinematics =
        try {
            KinematicsReader.read(instances) { deadline?.check() }
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            ImportedKinematics(
                KinematicsReadStatus.INVALID,
                emptyList(),
                0,
                emptyList(),
                "the kinematics of the file could not be read",
            )
        }
}
