package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.shape.kinematics.KStepKinematicsCodes
import dev.kstep.shape.kinematics.kinematicsError
import dev.kstep.shape.kinematics.shownName
import java.util.IdentityHashMap

/** Two components that are meant to touch, declared with `contact(a, b)` (ADR-0219). Experimental until 1.0. */
class DeclaredContact(
    val first: NextAssemblyUsageOccurrence,
    val second: NextAssemblyUsageOccurrence,
)

/** The declared contacts of a model, applied to the usage paths of placed instances (identity). Experimental. */
class ContactRules(
    contacts: List<DeclaredContact>,
) {
    private val partners = IdentityHashMap<NextAssemblyUsageOccurrence, IdentityHashMap<Any, Boolean>>()

    init {
        for (contact in contacts) {
            partners.getOrPut(contact.first) { IdentityHashMap() }[contact.second] = true
            partners.getOrPut(contact.second) { IdentityHashMap() }[contact.first] = true
        }
    }

    /**
     * `true` if one path holds the first usage of a declared contact, the other one the second, and both sit in the
     * same placed instance of the deepest assembly they share. A contact declared inside a sub-assembly that is used
     * twice therefore holds within each use, never between the two.
     */
    fun allows(
        a: List<NextAssemblyUsageOccurrence>,
        b: List<NextAssemblyUsageOccurrence>,
    ): Boolean {
        if (partners.isEmpty()) return false
        return a.indices.any { i ->
            val others = partners[a[i]] ?: return@any false
            b.indices.any { j -> others.containsKey(b[j]) && sameCommonInstance(a, i, b, j) }
        }
    }

    // The deepest assembly above both usages has to be one and the same placed instance (identical path before it).
    private fun sameCommonInstance(
        a: List<NextAssemblyUsageOccurrence>,
        i: Int,
        b: List<NextAssemblyUsageOccurrence>,
        j: Int,
    ): Boolean {
        for (k in i downTo 0) {
            val assembly: Any = a[k].relatingProductDefinition
            val l = (j downTo 0).firstOrNull { b[it].relatingProductDefinition === assembly } ?: continue
            return k == l && (0 until k).all { a[it] === b[it] }
        }
        return true
    }
}

/** Checks the declared contacts of a model against its registered assembly usages. Experimental until 1.0. */
object ContactStructure {
    const val MAX_CONTACTS: Int = 2_000

    fun validate(
        contacts: List<DeclaredContact>,
        roots: List<Any>,
    ) {
        if (contacts.isEmpty()) return
        if (contacts.size > MAX_CONTACTS) error("more than $MAX_CONTACTS declared contacts")
        val registered = IdentityHashMap<Any, Boolean>()
        for (root in roots) if (root is NextAssemblyUsageOccurrence) registered[root] = true
        val seen = IdentityHashMap<NextAssemblyUsageOccurrence, IdentityHashMap<Any, Boolean>>()
        for (contact in contacts) {
            val first = contact.first
            val second = contact.second
            if (first === second) error("contact of component '${shownName(first.id)}' with itself")
            for (usage in listOf(first, second)) {
                if (!registered.containsKey(usage)) {
                    error("contact: component '${shownName(usage.id)}' is not registered with root(...)")
                }
            }
            if (seen[first]?.containsKey(second) == true || seen[second]?.containsKey(first) == true) {
                error("contact of '${shownName(first.id)}' and '${shownName(second.id)}' is declared twice")
            }
            seen.getOrPut(first) { IdentityHashMap() }[second] = true
        }
    }

    private fun error(message: String): Nothing = kinematicsError(KStepKinematicsCodes.CONTACT, message)
}
