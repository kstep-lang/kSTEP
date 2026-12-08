package dev.kstep.mcp.tools

import dev.kstep.core.ap242.Ap242ModelValidator
import dev.kstep.core.ap242.ModelValidationResult
import dev.kstep.express.semantic.SemanticModelException
import dev.kstep.express.validation.InstanceGraphException
import dev.kstep.express.validation.UnsupportedInverseException
import dev.kstep.express.validation.UnsupportedUniqueRuleException
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.mcp.EntityStoreEntry

/** Outcome of a population-level check: either a real verdict, or "could not be checked" (never read as valid). */
internal sealed interface ValidationVerdict {
    data class Checked(
        val result: ModelValidationResult,
    ) : ValidationVerdict

    data class Unavailable(
        val message: String?,
    ) : ValidationVerdict
}

/**
 * Runs [Ap242ModelValidator] over [roots] and everything reachable from them. Shared by `validate_model`
 * (population = every stored entity) and `export_part21` with `validate_model=true` (population = the
 * export roots). Any evaluation limit / unsupported construct yields [ValidationVerdict.Unavailable],
 * which callers must treat as a failure, never as success.
 */
internal fun validatePopulation(roots: List<Any>): ValidationVerdict =
    try {
        ValidationVerdict.Checked(Ap242ModelValidator.validate(roots))
    } catch (e: InstanceGraphException) {
        ValidationVerdict.Unavailable(e.message)
    } catch (e: UnsupportedWhereExpressionException) {
        ValidationVerdict.Unavailable(e.message)
    } catch (e: WhereRuleEvaluationException) {
        ValidationVerdict.Unavailable(e.message)
    } catch (e: UnsupportedInverseException) {
        ValidationVerdict.Unavailable(e.message)
    } catch (e: UnsupportedUniqueRuleException) {
        ValidationVerdict.Unavailable(e.message)
    } catch (e: SemanticModelException) {
        ValidationVerdict.Unavailable(e.message)
    }

/** Maps each stored entity (by object identity) to its lowest handle, for naming findings. */
internal fun handlesOf(snapshot: Map<String, EntityStoreEntry>): Map<Any, String> {
    val handles = HashMap<Any, String>()
    for ((id, entry) in snapshot.entries.sortedBy { it.key }) {
        handles.putIfAbsent(IdentityKey(entry.rawValue), id)
    }
    return handles
}

internal fun handleOf(
    handles: Map<Any, String>,
    instance: Any,
): String? = handles[IdentityKey(instance)]

// Identity-keyed wrapper: the generated entities are data classes, so a plain HashMap would merge
// two structurally equal but distinct instances.
private class IdentityKey(
    private val value: Any,
) {
    override fun equals(other: Any?): Boolean = other is IdentityKey && other.value === value

    override fun hashCode(): Int = System.identityHashCode(value)
}
