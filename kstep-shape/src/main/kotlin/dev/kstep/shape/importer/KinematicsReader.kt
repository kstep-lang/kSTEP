package dev.kstep.shape.importer

import dev.kstep.shape.Ap242Units
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.KinematicsLimits
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import kotlin.math.abs

/**
 * Reads the kinematics of an AP242 file (ADR-0224). Pure, linear in the number of instances, no recursion, a fixed
 * reference chain. It keeps book of every kinematic instance it used: what is left over is reported, so a file is never
 * `READ` or `NONE` when something of its kinematics was left out. No number of the file appears in any reason.
 */
internal object KinematicsReader {
    private const val MAX_TEXT = 256
    private const val MAX_TYPE_NAME = 64
    private const val MAX_TYPES = 16
    private const val MAX_TYPE_PARTS = 4
    private const val MAX_LINK_ITEMS = 1024
    private const val CHECKPOINT_MASK = 0xFF
    private const val SAME_POINT_MM = 1e-6
    private const val SAME_DIRECTION = 1e-9

    private const val PRR = "PAIR_REPRESENTATION_RELATIONSHIP"
    private const val RIGID_LINK = "RIGID_LINK_REPRESENTATION"
    private const val FLEXIBLE_LINK = "LINEAR_FLEXIBLE_LINK_REPRESENTATION"
    private const val PROPERTY_MECHANISM = "KINEMATIC_PROPERTY_MECHANISM_REPRESENTATION"
    private const val ASSOCIATION = "KINEMATIC_LINK_REPRESENTATION_ASSOCIATION"

    // Names with "KINEMATIC" are kinematic anyway; these are the others of the kinematics schema. Deliberately no
    // suffix rule: DIMENSION_PAIR, ADJACENT_TRIANGLE_PAIR and the like are not kinematics.
    private val KINEMATIC_NAMES: Set<String> =
        buildSet {
            add("MECHANISM_REPRESENTATION")
            add("MECHANISM_STATE_REPRESENTATION")
            add(RIGID_LINK)
            add(FLEXIBLE_LINK)
            add(PRR)
            add("PAIR_VALUE")
            add("ORIENTED_JOINT")
            add("INTERPOLATED_CONFIGURATION_SEQUENCE")
            add("RESULTING_PATH")
            add("PRESCRIBED_PATH")
            add("ITEM_LINK_MOTION_RELATIONSHIP")
            add("LINK_MOTION_RELATIONSHIP")
            add("LINK_MOTION_REPRESENTATION_ALONG_PATH")
            add("LINK_MOTION_TRANSFORMATION")
            val pairs =
                listOf(
                    "REVOLUTE",
                    "PRISMATIC",
                    "SCREW",
                    "CYLINDRICAL",
                    "SPHERICAL",
                    "PLANAR",
                    "UNIVERSAL",
                    "HOMOKINETIC",
                    "UNCONSTRAINED",
                    "FULLY_CONSTRAINED",
                    "GEAR",
                    "RACK_AND_PINION",
                    "LINEAR_FLEXIBLE_AND_PINION",
                    "LINEAR_FLEXIBLE_AND_PLANAR_CURVE",
                    "POINT_ON_SURFACE",
                    "POINT_ON_PLANAR_CURVE",
                    "PLANAR_CURVE",
                    "SLIDING_CURVE",
                    "ROLLING_CURVE",
                    "SURFACE",
                    "SLIDING_SURFACE",
                    "ROLLING_SURFACE",
                )
            for (pair in pairs) {
                add("${pair}_PAIR")
                add("${pair}_PAIR_WITH_RANGE")
                add("${pair}_PAIR_VALUE")
            }
            add("SPHERICAL_PAIR_WITH_PIN")
            add("SPHERICAL_PAIR_WITH_PIN_AND_RANGE")
            add("PLANAR_CURVE_PAIR_RANGE")
        }

    private class Refused(
        val status: KinematicsReadStatus,
        val reason: String,
    ) : RuntimeException(reason, null, false, false)

    private fun invalid(reason: String): Nothing = throw Refused(KinematicsReadStatus.INVALID, reason)

    private fun unsupported(reason: String): Nothing = throw Refused(KinematicsReadStatus.UNSUPPORTED, reason)

    fun read(
        instances: List<Part21EntityInstance>,
        checkpoint: () -> Unit = {},
    ): ImportedKinematics {
        var steps = 0
        val tick = { if ((steps++ and CHECKPOINT_MASK) == 0) checkpoint() }
        val kinematic = ArrayList<Part21EntityInstance>()
        for (i in instances) {
            tick()
            if (isKinematic(i)) kinematic.add(i)
        }
        // nothing kinematic: no map of all instances
        if (kinematic.isEmpty()) {
            return ImportedKinematics(KinematicsReadStatus.NONE, emptyList(), 0, emptyList(), null)
        }
        return Reading(instances, kinematic, tick).read()
    }

    private fun isKinematicName(name: String): Boolean = name in KINEMATIC_NAMES || "KINEMATIC" in name

    private fun isKinematic(instance: Part21EntityInstance): Boolean =
        when (instance) {
            is Part21SimpleInstance -> isKinematicName(instance.entityName)
            is Part21ComplexInstance -> instance.parts.any { isKinematicName(it.entityName) }
        }

    // the copy is bounded: one long text may be shared by very many references
    private fun shown(raw: String): String {
        val cleaned = StepInputValidation.sanitize(raw.take(MAX_TEXT))
        return if (cleaned.isNotEmpty() && cleaned.last().isHighSurrogate()) cleaned.dropLast(1) else cleaned
    }

    private fun typeName(instance: Part21EntityInstance): String {
        val name =
            when (instance) {
                is Part21SimpleInstance -> instance.entityName.take(MAX_TYPE_NAME)
                is Part21ComplexInstance ->
                    instance.parts.take(MAX_TYPE_PARTS).joinToString("+") { it.entityName.take(MAX_TYPE_NAME) }
            }
        return shown(name.take(MAX_TYPE_NAME))
    }

    private fun ref(
        instance: Part21SimpleInstance?,
        index: Int,
    ): Int? = (instance?.args?.getOrNull(index) as? Part21Value.Ref)?.id

    private fun text(
        instance: Part21SimpleInstance?,
        index: Int,
    ): String? = (instance?.args?.getOrNull(index) as? Part21Value.Str)?.text

    private fun worst(
        a: KinematicsReadStatus,
        b: KinematicsReadStatus,
    ): KinematicsReadStatus =
        when {
            a == KinematicsReadStatus.INVALID || b == KinematicsReadStatus.INVALID -> KinematicsReadStatus.INVALID
            a == KinematicsReadStatus.UNSUPPORTED || b == KinematicsReadStatus.UNSUPPORTED ->
                KinematicsReadStatus.UNSUPPORTED
            else -> KinematicsReadStatus.READ
        }

    /** One component association of a link; [usageId] is `null` if the chain to the assembly usage is broken. */
    private class Association(
        val instanceIds: IntArray,
        val usageInstanceId: Int?,
        val usageId: String?,
    )

    /** A joint while it is read; kept also when reading stops with a [Refused]. */
    private class Draft {
        var name: String? = null
        var pairEntity: String? = null
        var kind: JointKind? = null
        var jointId: Int? = null
        var fromLinkId: Int? = null
        var toLinkId: Int? = null
        var at: Vec3? = null
        var axis: Vec3? = null
        var lower: Double? = null
        var upper: Double? = null
        var pitch: Double? = null
        var status = KinematicsReadStatus.READ
        var reason: String? = null
    }

    private class Frame(
        val origin: Vec3,
        val z: Vec3,
        val x: Vec3,
    ) {
        fun sameAs(other: Frame): Boolean =
            (origin - other.origin).norm() <= SAME_POINT_MM &&
                (z - other.z).norm() <= SAME_DIRECTION &&
                (x - other.x).norm() <= SAME_DIRECTION
    }

    private class Reading(
        private val instances: List<Part21EntityInstance>,
        private val kinematic: List<Part21EntityInstance>,
        private val tick: () -> Unit,
    ) {
        private val byId = HashMap<Int, Part21EntityInstance>(instances.size * 2)
        private val consumed = HashSet<Int>()
        private val consumedLinks = HashSet<Int>()
        private val properties = HashMap<Int, MutableList<Part21SimpleInstance>>()
        private val associations = HashMap<Int, MutableList<Association>>()
        private val lengthFactors = HashMap<Int, Double?>()
        private val angleFactors = HashMap<Int, Double?>()

        fun read(): ImportedKinematics {
            for (i in instances) {
                tick()
                byId[i.id] = i
            }
            index()
            val representations =
                kinematic.filterIsInstance<Part21SimpleInstance>().filter {
                    it.entityName == "MECHANISM_REPRESENTATION"
                }
            val mechanisms = representations.take(KinematicsLimits.MAX_MECHANISMS).map { mechanism(it) }
            consumeLinkRepresentations()
            return result(mechanisms, representations.size > KinematicsLimits.MAX_MECHANISMS)
        }

        private fun index() {
            for (i in kinematic) {
                tick()
                if (i !is Part21SimpleInstance) continue
                when (i.entityName) {
                    PROPERTY_MECHANISM -> ref(i, 1)?.let { properties.getOrPut(it) { ArrayList(1) }.add(i) }
                    "CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION" -> association(i)
                }
            }
        }

        private fun simple(id: Int?): Part21SimpleInstance? = id?.let { byId[it] } as? Part21SimpleInstance

        // CONTEXT_DEPENDENT... -> association -> link representation -> link, and -> relation -> assembly usage.
        private fun association(dependent: Part21SimpleInstance) {
            val associationId = ref(dependent, 0) ?: return
            val representationId =
                when (val association = byId[associationId]) {
                    is Part21SimpleInstance ->
                        if (association.entityName == ASSOCIATION) ref(association, 2) else null
                    is Part21ComplexInstance -> {
                        val parts = Ap242Units.boundedParts(association)
                        val relationship = parts?.firstOrNull { it.entityName == "REPRESENTATION_RELATIONSHIP" }
                        if (parts?.any { it.entityName == ASSOCIATION } == true) {
                            (relationship?.args?.getOrNull(2) as? Part21Value.Ref)?.id
                        } else {
                            null
                        }
                    }
                    null -> null
                } ?: return
            val representation = simple(representationId)?.takeIf { it.entityName == RIGID_LINK } ?: return
            val linkId = ref(representation, 3) ?: return
            val relation =
                simple(ref(dependent, 1))?.takeIf { it.entityName == "PRODUCT_DEFINITION_RELATIONSHIP_KINEMATICS" }
            val usage = simple(ref(relation, 2))?.takeIf { it.entityName == "NEXT_ASSEMBLY_USAGE_OCCURRENCE" }
            val usageId = text(usage, 0)
            val ids = listOfNotNull(dependent.id, associationId, relation?.id).toIntArray()
            associations
                .getOrPut(linkId) { ArrayList(1) }
                .add(Association(ids, usage?.id, usageId?.let(::shown)))
        }

        private fun mechanism(representation: Part21SimpleInstance): ImportedMechanism {
            consumed.add(representation.id)
            val name = text(representation, 0)?.let(::shown).orEmpty()
            var status = KinematicsReadStatus.READ
            var reason: String? = null

            fun defect(
                s: KinematicsReadStatus,
                why: String,
            ) {
                // the first reason of the worst status is kept
                if (worst(status, s) != status) reason = why
                status = worst(status, s)
            }

            fun broken(why: String) = ImportedMechanism(name, null, status, emptyList(), emptyList(), why)

            val items = (representation.args.getOrNull(1) as? Part21Value.ListValue)?.items
            if (representation.args.size != 4 || items == null || items.isEmpty()) {
                status = KinematicsReadStatus.INVALID
                return broken("the mechanism has a wrong form")
            }
            // the size is checked before the list is walked
            if (items.size > KinematicsLimits.MAX_JOINTS) {
                status = KinematicsReadStatus.UNSUPPORTED
                return broken("more than ${KinematicsLimits.MAX_JOINTS} joints")
            }
            val contextId = ref(representation, 2)

            val drafts = ArrayList<Draft>(items.size)
            val seenItems = HashSet<Int>()
            val seenJoints = HashSet<Int>()
            for (entry in items) {
                tick()
                val itemId = (entry as? Part21Value.Ref)?.id
                val draft = Draft()
                try {
                    joint(draft, itemId, contextId)
                } catch (e: Refused) {
                    draft.status = e.status
                    draft.reason = e.reason
                }
                drafts.add(draft)
                if (itemId != null && !seenItems.add(itemId)) {
                    defect(KinematicsReadStatus.INVALID, "a joint is listed twice")
                }
                val jointId = draft.jointId
                if (jointId != null && !seenJoints.add(jointId)) {
                    defect(KinematicsReadStatus.INVALID, "a joint is listed twice")
                }
            }

            // links in the order of their first appearance
            val linkIndex = LinkedHashMap<Int, Int>()
            for (draft in drafts) {
                for (linkId in listOfNotNull(draft.fromLinkId, draft.toLinkId)) {
                    if (linkId in linkIndex) continue
                    if (linkIndex.size >= KinematicsLimits.MAX_LINKS) {
                        defect(KinematicsReadStatus.UNSUPPORTED, "more than ${KinematicsLimits.MAX_LINKS} links")
                        continue
                    }
                    linkIndex[linkId] = linkIndex.size
                }
            }

            topology(ref(representation, 3), drafts.map { it.jointId }, ::defect)

            var ground: Int? = null
            var assembly: String? = null
            val own = properties[representation.id].orEmpty()
            own.forEach { consumed.add(it.id) }
            val property = own.singleOrNull()
            if (property == null) {
                defect(KinematicsReadStatus.INVALID, "the mechanism needs exactly one ground statement")
            } else {
                val base = simple(ref(property, 2))
                val baseLink =
                    ref(base, 3)?.takeIf { base?.entityName == RIGID_LINK || base?.entityName == FLEXIBLE_LINK }
                if (baseLink == null || baseLink !in linkIndex) {
                    defect(KinematicsReadStatus.INVALID, "the ground is not a link of the mechanism")
                } else {
                    ground = baseLink
                }
                val kinematics =
                    simple(ref(property, 0))?.takeIf { it.entityName == "PRODUCT_DEFINITION_KINEMATICS" }
                val definition = ref(kinematics, 2)
                assembly =
                    definition?.let { ValidationPropertyReader.nameOfDefinition(byId, it) }?.let(::shown)
                if (kinematics != null) consumed.add(kinematics.id)
                if (assembly == null) {
                    defect(KinematicsReadStatus.INVALID, "the assembly of the mechanism cannot be resolved")
                }
            }

            val links = links(linkIndex, ground, ::defect)

            for (draft in drafts) {
                if (draft.status != KinematicsReadStatus.READ) {
                    defect(draft.status, "not every joint could be read")
                }
            }
            val joints = drafts.map { it.toJoint(linkIndex) }
            return ImportedMechanism(name, assembly, status, links, joints, reason)
        }

        private fun Draft.toJoint(linkIndex: Map<Int, Int>): ImportedJoint {
            val read = status == KinematicsReadStatus.READ
            val from = fromLinkId?.let { linkIndex[it] }
            val to = toLinkId?.let { linkIndex[it] }
            // a joint whose links were cut off by the limit is not read
            val cut = read && (from == null || to == null)
            val keep = read && !cut
            return ImportedJoint(
                name,
                if (cut) KinematicsReadStatus.UNSUPPORTED else status,
                pairEntity,
                kind,
                from,
                to,
                at.takeIf { keep },
                axis.takeIf { keep },
                lower.takeIf { keep },
                upper.takeIf { keep },
                pitch.takeIf { keep },
                if (cut) "more than ${KinematicsLimits.MAX_LINKS} links" else reason,
            )
        }

        private fun links(
            linkIndex: Map<Int, Int>,
            ground: Int?,
            defect: (KinematicsReadStatus, String) -> Unit,
        ): List<ImportedLink> {
            val usages = HashSet<Int>()
            var components = 0
            return linkIndex.entries.map { (linkId, index) ->
                tick()
                val link = simple(linkId)?.takeIf { it.entityName == "KINEMATIC_LINK" }
                if (link == null) {
                    defect(KinematicsReadStatus.INVALID, "a link reference does not resolve to a link")
                } else {
                    consumed.add(linkId)
                    consumedLinks.add(linkId)
                }
                val names = ArrayList<String>()
                for (association in associations[linkId].orEmpty()) {
                    tick()
                    if (components >= KinematicsLimits.MAX_COMPONENTS) {
                        defect(
                            KinematicsReadStatus.UNSUPPORTED,
                            "more than ${KinematicsLimits.MAX_COMPONENTS} components",
                        )
                        break
                    }
                    val usage = association.usageInstanceId
                    val name = association.usageId
                    if (usage == null || name == null) {
                        defect(KinematicsReadStatus.INVALID, "a component of a link cannot be resolved")
                        continue
                    }
                    association.instanceIds.forEach { consumed.add(it) }
                    if (!usages.add(usage)) {
                        defect(KinematicsReadStatus.INVALID, "a component is assigned more than once")
                        continue
                    }
                    components++
                    names.add(name)
                }
                ImportedLink(index, text(link, 0)?.let(::shown).orEmpty(), linkId == ground, names)
            }
        }

        private fun topology(
            id: Int?,
            joints: List<Int?>,
            defect: (KinematicsReadStatus, String) -> Unit,
        ) {
            val instance = id?.let { byId[it] }
            if (instance !is Part21SimpleInstance || instance.entityName != "KINEMATIC_TOPOLOGY_STRUCTURE") {
                val other =
                    when (instance) {
                        is Part21SimpleInstance -> instance.entityName.startsWith("KINEMATIC_TOPOLOGY")
                        is Part21ComplexInstance ->
                            instance.parts.any { it.entityName.startsWith("KINEMATIC_TOPOLOGY") }
                        null -> false
                    }
                if (other) {
                    defect(KinematicsReadStatus.UNSUPPORTED, "this kind of topology is not supported")
                } else {
                    defect(KinematicsReadStatus.INVALID, "the topology of the mechanism cannot be resolved")
                }
                return
            }
            consumed.add(instance.id)
            val items = (instance.args.getOrNull(1) as? Part21Value.ListValue)?.items
            if (items == null || items.size > KinematicsLimits.MAX_JOINTS) {
                defect(KinematicsReadStatus.INVALID, "the topology does not match the joints of the mechanism")
                return
            }
            val listed = HashSet<Int>()
            var twice = false
            for (item in items) {
                val jointId = (item as? Part21Value.Ref)?.id
                if (jointId == null) {
                    defect(KinematicsReadStatus.INVALID, "the topology of the mechanism cannot be resolved")
                    return
                }
                if (!listed.add(jointId)) twice = true
            }
            if (twice) defect(KinematicsReadStatus.INVALID, "a joint is listed twice")
            // without every joint of the pairs the sets cannot be compared; that joint is reported itself
            val known = joints.filterNotNull()
            val mismatch = if (known.size == joints.size) listed != known.toSet() else !listed.containsAll(known)
            if (mismatch) {
                defect(KinematicsReadStatus.INVALID, "the topology does not match the joints of the mechanism")
            }
        }

        private fun joint(
            draft: Draft,
            itemId: Int?,
            mechanismContext: Int?,
        ) {
            val item = itemId?.let { byId[it] } ?: invalid("a joint reference does not resolve")
            if (item is Part21ComplexInstance && item.parts.any { it.entityName == PRR }) {
                unsupported("a combined pair relationship is not supported")
            }
            if (item !is Part21SimpleInstance || item.entityName != PRR) invalid("an item of the mechanism is no pair")
            consumed.add(item.id)
            draft.name = text(item, 0)?.let(::shown)
            if (item.args.size != 6) invalid("a pair relationship has a wrong number of attributes")

            val pair = ref(item, 5)?.let { byId[it] }
            var first: Part21SimpleInstance? = null
            var second: Part21SimpleInstance? = null
            var firstProblem: Refused? = null

            fun linkRepresentation(index: Int): Part21SimpleInstance? {
                val representation = simple(ref(item, index))
                if (representation == null ||
                    representation.args.size != 4 ||
                    (representation.entityName != RIGID_LINK && representation.entityName != FLEXIBLE_LINK)
                ) {
                    firstProblem =
                        firstProblem ?: Refused(KinematicsReadStatus.INVALID, "a link representation is not usable")
                    return null
                }
                consumed.add(representation.id)
                if (representation.entityName == FLEXIBLE_LINK) {
                    firstProblem =
                        firstProblem ?: Refused(KinematicsReadStatus.UNSUPPORTED, "a flexible link is not supported")
                }
                return representation
            }
            first = linkRepresentation(3)
            second = linkRepresentation(4)
            draft.fromLinkId = ref(first, 3)
            draft.toLinkId = ref(second, 3)

            if (pair == null) invalid("the pair of a joint does not resolve")
            consumed.add(pair.id)
            val entity = typeName(pair)
            draft.pairEntity = entity
            val kind =
                if (pair is Part21SimpleInstance) {
                    when (pair.entityName) {
                        "REVOLUTE_PAIR", "REVOLUTE_PAIR_WITH_RANGE" -> JointKind.REVOLUTE
                        "PRISMATIC_PAIR", "PRISMATIC_PAIR_WITH_RANGE" -> JointKind.PRISMATIC
                        "SCREW_PAIR", "SCREW_PAIR_WITH_RANGE" -> JointKind.SCREW
                        else -> null
                    }
                } else {
                    null
                }
            draft.kind = kind

            val jointRef =
                when (pair) {
                    is Part21SimpleInstance -> pair.args.getOrNull(5)
                    is Part21ComplexInstance ->
                        Ap242Units
                            .boundedParts(pair)
                            ?.firstOrNull { it.entityName == "KINEMATIC_PAIR" }
                            ?.args
                            ?.getOrNull(0)
                } as? Part21Value.Ref
            val joint = simple(jointRef?.id)?.takeIf { it.entityName == "KINEMATIC_JOINT" }
            if (joint != null) {
                consumed.add(joint.id)
                draft.jointId = joint.id
                val ownName = text(joint, 0)?.let(::shown)
                draft.name = ownName?.takeIf { it.isNotEmpty() } ?: draft.name
            }
            firstProblem?.let { throw it }
            if (joint == null) invalid("the joint of a pair does not resolve")
            if (kind == null) unsupported("this kind of pair is not supported")

            pair as Part21SimpleInstance
            val screw = kind == JointKind.SCREW
            val ranged = pair.entityName.endsWith("_WITH_RANGE")
            val expected = (if (screw) 7 else 12) + (if (ranged) 2 else 0)
            if (pair.args.size != expected) invalid("a pair has a wrong number of attributes")
            if (joint.args.size != 3) invalid("the joint of a pair does not resolve")
            val start = ref(joint, 1)
            val end = ref(joint, 2)
            if (start == null || end == null || start == end) invalid("a joint needs two different links")
            if (draft.fromLinkId != start || draft.toLinkId != end) {
                invalid("the link representations do not belong to the links of the joint")
            }
            val from = first ?: invalid("a link representation is not usable")
            val to = second ?: invalid("a link representation is not usable")
            if (!screw) freedoms(pair, kind)

            val t1 = transformItem(pair, 3, from)
            val t2 = transformItem(pair, 4, to)
            val mechanismLength = lengthFactor(mechanismContext)
            val fromLength = lengthFactor(ref(from, 2))
            val toLength = lengthFactor(ref(to, 2))
            if (mechanismLength == null || fromLength == null || toLength == null) {
                invalid("the length unit of a context cannot be resolved")
            }
            if (mechanismLength != fromLength || mechanismLength != toLength) {
                unsupported("the contexts use different length units")
            }
            val frame1 = frame(t1, fromLength)
            val frame2 = frame(t2, toLength)
            if (!frame1.sameAs(frame2)) unsupported("the two frames of the joint differ")

            var lower: Double? = null
            var upper: Double? = null
            if (ranged) {
                val at = if (screw) 7 else 12
                val rawLower = limit(pair.args[at])
                val rawUpper = limit(pair.args[at + 1])
                if (rawLower != null && rawUpper != null && !(rawLower < rawUpper)) invalid("a range is empty")
                if (rawLower != null || rawUpper != null) {
                    val factor =
                        if (kind == JointKind.PRISMATIC) {
                            mechanismLength
                        } else {
                            angleFactor(mechanismContext) ?: invalid("the angle unit of a context cannot be resolved")
                        }
                    lower = rawLower?.let { converted(it, factor) }
                    upper = rawUpper?.let { converted(it, factor) }
                    if (lower != null && upper != null && !(lower < upper)) invalid("a range is empty")
                }
            }
            if (screw) {
                val raw = limit(pair.args[6]) ?: invalid("a screw needs a pitch")
                val pitch = converted(raw, mechanismLength)
                if (pitch == 0.0) invalid("the pitch of a screw is zero")
                draft.pitch = pitch
            }
            draft.lower = lower
            draft.upper = upper
            draft.at = frame1.origin
            draft.axis = if (kind == JointKind.PRISMATIC) frame1.x else frame1.z
        }

        // `*`, or explicitly exactly the pattern of the pair kind.
        private fun freedoms(
            pair: Part21SimpleInstance,
            kind: JointKind,
        ) {
            val free = if (kind == JointKind.PRISMATIC) 0 else 5
            for (i in 0 until 6) {
                val value = pair.args[6 + i]
                val fits =
                    value == Part21Value.Derived ||
                        value == Part21Value.Enumeration(if (i == free) "T" else "F")
                if (!fits) invalid("the degrees of freedom contradict the kind of the pair")
            }
        }

        private fun transformItem(
            pair: Part21SimpleInstance,
            index: Int,
            representation: Part21SimpleInstance,
        ): Int {
            val id = ref(pair, index) ?: invalid("a frame of a pair is missing")
            val items = (representation.args.getOrNull(1) as? Part21Value.ListValue)?.items
            if (items == null || items.size > MAX_LINK_ITEMS || items.none { (it as? Part21Value.Ref)?.id == id }) {
                invalid("a frame of a pair is not an item of its link representation")
            }
            return id
        }

        private fun lengthFactor(contextId: Int?): Double? {
            val id = contextId ?: return null
            if (id !in lengthFactors) lengthFactors[id] = Ap242Units.contextLengthFactorToMm(byId, id)
            return lengthFactors[id]
        }

        private fun angleFactor(contextId: Int?): Double? {
            val id = contextId ?: return null
            if (id !in angleFactors) angleFactors[id] = Ap242Units.contextAngleFactorToDegrees(byId, id)
            return angleFactors[id]
        }

        private fun number(value: Part21Value?): Double? =
            (value as? Part21Value.Num)?.let(Ap242Units::number)?.takeIf { it.isFinite() }

        // `$` is allowed and gives null
        private fun limit(value: Part21Value): Double? =
            if (value == Part21Value.Unset) null else number(value) ?: invalid("a value of a pair is not usable")

        private fun converted(
            value: Double,
            factor: Double,
        ): Double {
            val result = value * factor + 0.0
            if (!result.isFinite()) invalid("a value of a pair is not usable")
            return result
        }

        private fun triple(
            id: Int?,
            entity: String,
        ): Vec3 {
            val point = simple(id)?.takeIf { it.entityName == entity }
            val list = (point?.args?.getOrNull(1) as? Part21Value.ListValue)?.items
            if (list == null || list.size != 3) invalid("a frame of a pair is not usable")
            val values = list.map { number(it) ?: invalid("a frame of a pair is not usable") }
            return Vec3(values[0], values[1], values[2])
        }

        private fun unit(v: Vec3): Vec3 {
            val length = v.norm()
            if (!(length > 0.0) || !length.isFinite()) invalid("a direction of a frame is not usable")
            val result = v * (1.0 / length)
            if (abs(result.norm() - 1.0) > SAME_DIRECTION) invalid("a direction of a frame is not usable")
            return result
        }

        private fun frame(
            id: Int,
            factor: Double,
        ): Frame {
            val placement = simple(id) ?: invalid("a frame of a pair is not usable")
            if (placement.entityName == "SU_PARAMETERS") unsupported("this kind of frame is not supported")
            if (placement.entityName != "AXIS2_PLACEMENT_3D" || placement.args.size != 4) {
                invalid("a frame of a pair is not usable")
            }
            val location = triple(ref(placement, 1), "CARTESIAN_POINT") * factor
            val inRange =
                listOf(location.x, location.y, location.z).all {
                    it.isFinite() && abs(it) <= RigidPlacement.MAX_TRANSLATION_MM
                }
            if (!inRange) invalid("a frame of a pair is too far from the origin")

            fun direction(index: Int): Vec3? =
                if (placement.args[index] == Part21Value.Unset) {
                    null
                } else {
                    unit(triple(ref(placement, index), "DIRECTION"))
                }
            val z = direction(2) ?: Vec3.Z
            val given = direction(3)

            fun projected(v: Vec3): Vec3 = v - z * (v dot z)
            val side =
                when {
                    given != null -> projected(given)
                    projected(Vec3.X).norm() > SAME_DIRECTION -> projected(Vec3.X)
                    else -> projected(Vec3.Y)
                }
            if (!(side.norm() > SAME_DIRECTION)) invalid("a direction of a frame is not usable")
            return Frame(location.withoutNegativeZero(), z.withoutNegativeZero(), unit(side).withoutNegativeZero())
        }

        private fun Vec3.withoutNegativeZero(): Vec3 = Vec3(x + 0.0, y + 0.0, z + 0.0)

        // every representation of a link that was read, also the ones of its components
        private fun consumeLinkRepresentations() {
            for (i in kinematic) {
                tick()
                if (i is Part21SimpleInstance && i.entityName == RIGID_LINK && ref(i, 3) in consumedLinks) {
                    consumed.add(i.id)
                }
            }
        }

        private fun result(
            mechanisms: List<ImportedMechanism>,
            tooMany: Boolean,
        ): ImportedKinematics {
            var unrecognised = 0
            val types = LinkedHashSet<String>()
            var truncated = false
            for (i in kinematic) {
                tick()
                if (i.id in consumed) continue
                unrecognised++
                val type = typeName(i)
                if (type in types) continue
                if (types.size < MAX_TYPES) types.add(type) else truncated = true
            }
            var status = mechanisms.fold(KinematicsReadStatus.READ) { a, m -> worst(a, m.status) }
            if (unrecognised > 0 || tooMany || mechanisms.isEmpty()) {
                status = worst(status, KinematicsReadStatus.UNSUPPORTED)
            }
            val reason =
                when {
                    tooMany -> "more than ${KinematicsLimits.MAX_MECHANISMS} mechanisms"
                    mechanisms.isEmpty() -> "there are kinematic entities, but no mechanism that could be read"
                    status != KinematicsReadStatus.READ -> "not all of the kinematics of the file could be read"
                    else -> null
                }
            return ImportedKinematics(status, mechanisms, unrecognised, types.toList(), reason, truncated)
        }
    }
}
