package dev.kstep.core.ap242

import dev.kstep.express.semantic.ResolvedEntity
import java.util.concurrent.ConcurrentHashMap

/**
 * A schema-known entity that can be read through one of its supertypes: the subtype's Part 21
 * argument list starts with exactly the supertype's arguments, so a typed reader may build the
 * supertype value from the first [supertypeAttributeCount] arguments (ADR-0185).
 */
data class Ap242V1SubtypeView(
    /** UPPERCASE Part 21 spelling of the subtype. */
    val subtypeName: String,
    /** UPPERCASE Part 21 spelling of the supertype. */
    val supertypeName: String,
    /** Part 21 arity of the subtype (`flattenedAttributes.size`). */
    val subtypeAttributeCount: Int,
    /** Part 21 arity of the supertype. */
    val supertypeAttributeCount: Int,
)

/**
 * Answers, from the embedded AP242 V1 schema excerpt, which entity names are subtypes of which (ADR-0185).
 * The first call loads and resolves the schema (an ANTLR parse), so callers should ask only for names they
 * do not already know. Results are memoised and thread-safe.
 */
object Ap242V1SubtypeViews {
    private val viewCache = ConcurrentHashMap<String, java.util.Optional<Ap242V1SubtypeView>>()
    private val ancestorCache = ConcurrentHashMap<String, List<String>>()

    private val byUpperName: Map<String, ResolvedEntity> by lazy {
        Ap242V1SchemaContext.resolvedEntities.values.associateBy { it.entity.name.uppercase() }
    }

    /**
     * The projection of [subtypeName] onto [supertypeName], or `null` when [subtypeName] is not a projectable
     * subtype of [supertypeName] in the embedded schema. Projectable means: instantiable, [supertypeName] among
     * its ancestors, its flattened attributes begin with exactly the supertype's, and it adds no WHERE, UNIQUE,
     * DERIVE or INVERSE of its own (otherwise projecting would silently discard a rule).
     */
    fun view(
        subtypeName: String,
        supertypeName: String,
    ): Ap242V1SubtypeView? {
        val sub = subtypeName.uppercase()
        val sup = supertypeName.uppercase()
        // Only schema-known names are memoised: the set is bounded by the excerpt, whatever the caller asks.
        if (sub !in byUpperName || sup !in byUpperName) return null
        return viewCache.computeIfAbsent("$sub>$sup") { java.util.Optional.ofNullable(compute(sub, sup)) }.orElse(null)
    }

    /** All schema-known ancestors of [entityName] (UPPERCASE, nearest first); empty when unknown. */
    fun ancestorsOf(entityName: String): List<String> {
        val key = entityName.uppercase()
        // Unknown names are answered without memoising: the caches stay bounded by the excerpt, not by the input.
        val entity = byUpperName[key] ?: return emptyList()
        return ancestorCache.computeIfAbsent(key) { entity.ancestorChain.map { it.uppercase() }.asReversed() }
    }

    /** `true` when the embedded schema excerpt defines [entityName] (case-insensitive). Never memoises. */
    fun isSchemaKnown(entityName: String): Boolean = entityName.uppercase() in byUpperName

    /** Diagnostic: total memoised entries; bounded by the size of the schema excerpt. */
    fun cachedEntryCount(): Int = viewCache.size + ancestorCache.size

    private fun compute(
        sub: String,
        sup: String,
    ): Ap242V1SubtypeView? {
        val subEntity = byUpperName[sub] ?: return null
        val supEntity = byUpperName[sup] ?: return null
        if (!subEntity.isInstantiable || sup !in ancestorsOf(sub)) return null

        val subAttrs = subEntity.flattenedAttributes
        val supAttrs = supEntity.flattenedAttributes
        if (subAttrs.size < supAttrs.size) return null
        for (i in supAttrs.indices) {
            if (subAttrs[i].declaringEntity != supAttrs[i].declaringEntity ||
                subAttrs[i].attribute.name != supAttrs[i].attribute.name ||
                subAttrs[i].redeclaredAsDerived != null
            ) {
                return null
            }
        }

        // Rules may be inherited only from the projection target and its own ancestors: anything declared on
        // `sub` or on an entity between `sub` and `sup` would be silently dropped by the projection.
        val ancestors = ancestorsOf(sub)
        val allowed = (listOf(sup) + ancestorsOf(sup)).toSet()
        val path = listOf(sub) + ancestors.takeWhile { it != sup }

        fun inherited(declaring: String) = declaring.uppercase() in allowed
        if (!subEntity.flattenedWhereRules.all { inherited(it.declaringEntity) }) return null
        if (!subEntity.flattenedUniqueRules.all { inherited(it.declaringEntity) }) return null
        if (!subEntity.flattenedDerivedAttributes.all {
                inherited(it.declaringEntity) && inherited(it.originalDeclaringEntity)
            }
        ) {
            return null
        }
        if (path.any { Ap242V1SchemaContext.inverseAttributes.containsKey(it.lowercase()) }) return null

        return Ap242V1SubtypeView(sub, sup, subAttrs.size, supAttrs.size)
    }
}
