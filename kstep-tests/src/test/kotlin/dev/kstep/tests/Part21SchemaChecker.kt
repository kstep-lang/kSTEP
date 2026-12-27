package dev.kstep.tests

import dev.kstep.express.semantic.AggregationKind
import dev.kstep.express.semantic.AggregationType
import dev.kstep.express.semantic.BooleanType
import dev.kstep.express.semantic.DefinedTypeRef
import dev.kstep.express.semantic.EntityTypeRef
import dev.kstep.express.semantic.ExpressAttribute
import dev.kstep.express.semantic.ExpressDefinedType
import dev.kstep.express.semantic.ExpressDerivedAttribute
import dev.kstep.express.semantic.ExpressEntity
import dev.kstep.express.semantic.ExpressSchema
import dev.kstep.express.semantic.ExpressSelectItem
import dev.kstep.express.semantic.ExpressType
import dev.kstep.express.semantic.IntegerType
import dev.kstep.express.semantic.LogicalType
import dev.kstep.express.semantic.NumberType
import dev.kstep.express.semantic.RealType
import dev.kstep.express.semantic.StringType
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/** One violation of the schema by one instance. */
internal class SchemaFinding(
    val instanceId: Int,
    val entity: String,
    val message: String,
) {
    override fun toString(): String = "#$instanceId $entity: $message"
}

internal class SchemaCheckResult(
    val findings: List<SchemaFinding>,
    /** Number of instances looked at. */
    val checked: Int,
    /** Types this checker cannot judge: nothing of such a type counts as checked. */
    val uncheckedTypes: Set<String>,
)

/**
 * A structural check of Part 21 instances against a parsed EXPRESS schema (ADR-0221): known and instantiable entity,
 * number and order of arguments, `*` and `$`, and the types of the values. It reads no WHERE, UNIQUE, INVERSE,
 * SUPERTYPE OF or global rule. Test helper, not part of the product.
 */
internal class Part21SchemaChecker(
    schema: ExpressSchema,
) {
    private val entities: Map<String, ExpressEntity> = schema.entities.associateBy { it.name.lowercase() }
    private val types: Map<String, ExpressDefinedType> = schema.definedTypes.associateBy { it.name.lowercase() }
    private val closureCache = HashMap<String, List<String>>()

    fun check(
        instances: List<Part21EntityInstance>,
        only: (Int) -> Boolean = { true },
    ): SchemaCheckResult {
        val byId = instances.associateBy { it.id }
        val findings = mutableListOf<SchemaFinding>()
        val unchecked = sortedSetOf<String>()
        var checked = 0
        for (instance in instances) {
            if (!only(instance.id)) continue
            checked++
            Run(instance, byId, findings, unchecked).check()
        }
        return SchemaCheckResult(findings, checked, unchecked)
    }

    // The entity and all its supertypes in Part 21 order (supertypes first, left to right, each once).
    private fun closure(name: String): List<String> =
        closureCache.getOrPut(name) {
            val out = LinkedHashSet<String>()

            fun visit(
                n: String,
                path: Set<String>,
            ) {
                if (n in out || n in path) return
                entities[n]?.supertypes?.forEach { visit(it.lowercase(), path + n) }
                out += n
            }
            visit(name, emptySet())
            out.toList()
        }

    private class Slot(
        val entity: String,
        val name: String,
        val type: ExpressType,
        val optional: Boolean,
    )

    private fun ownSlots(entity: String): List<Slot> =
        entities
            .getValue(entity)
            .attributes
            .filterIsInstance<ExpressAttribute.Explicit>()
            .map { Slot(entity, it.name.lowercase(), it.declaredType, it.isOptional) }

    private inner class Run(
        private val instance: Part21EntityInstance,
        private val byId: Map<Int, Part21EntityInstance>,
        private val findings: MutableList<SchemaFinding>,
        private val unchecked: MutableSet<String>,
    ) {
        private val label =
            when (instance) {
                is Part21SimpleInstance -> instance.entityName
                is Part21ComplexInstance -> instance.parts.joinToString("+") { it.entityName }
            }

        fun report(message: String) {
            findings += SchemaFinding(instance.id, label, message)
        }

        fun check() {
            when (instance) {
                is Part21SimpleInstance -> simple(instance)
                is Part21ComplexInstance -> complex(instance)
            }
        }

        private fun simple(instance: Part21SimpleInstance) {
            val name = instance.entityName.lowercase()
            val entity = entities[name] ?: return report("unknown entity")
            if (entity.isAbstract) report("abstract entity instantiated")
            val all = closure(name)
            if (all.any { it !in entities }) return report("unknown supertype")
            arguments(all.flatMap { ownSlots(it) }, instance.args, all)
        }

        private fun complex(instance: Part21ComplexInstance) {
            val names = instance.parts.map { it.entityName.lowercase() }
            if (names.any { it !in entities }) return report("unknown entity")
            if (names != names.sorted()) report("parts are not in alphabetical order")
            if (names.toSet().size != names.size) report("a part is given twice")
            val all = names.flatMap { closure(it) }.distinct()
            all.filter { it !in names }.forEach { report("supertype '$it' is missing") }
            for (name in names) {
                if (entities.getValue(name).isAbstract && names.none { it != name && name in closure(it) }) {
                    report("abstract part '$name' without a subtype")
                }
            }
            for ((name, part) in names.zip(instance.parts)) arguments(ownSlots(name), part.args, all)
        }

        private fun arguments(
            slots: List<Slot>,
            args: List<Part21Value>,
            all: List<String>,
        ) {
            if (args.size != slots.size) return report("expected ${slots.size} arguments, found ${args.size}")
            for ((slot, value) in slots.zip(args)) argument(slot, value, all)
        }

        private fun argument(
            slot: Slot,
            value: Part21Value,
            all: List<String>,
        ) {
            val where = "${slot.entity}.${slot.name}"
            val derived = all.any { derives(it, slot) }
            if (derived) {
                if (value != Part21Value.Derived) report("$where is derived and must be '*'")
                return
            }
            if (value == Part21Value.Derived) return report("$where is not derived, '*' is not allowed")
            val redeclared = all.flatMap { redeclarations(it, slot) }
            val optional = slot.optional && redeclared.all { it.isOptional }
            if (value == Part21Value.Unset) {
                if (!optional) report("$where is not optional")
                return
            }
            // every redeclaration narrows the type further, all of them must hold
            for (type in listOf(slot.type) + redeclared.mapNotNull { it.declaredType }) {
                problem(value, type, 0)?.let { return report("$where: $it") }
            }
        }

        // Does a DERIVE redeclaration in [entity] take over [slot]?
        private fun derives(
            entity: String,
            slot: Slot,
        ): Boolean =
            entities
                .getValue(entity)
                .derivedAttributes
                .filterIsInstance<ExpressDerivedAttribute.Redeclared>()
                .any {
                    it.attributeName.lowercase() == slot.name &&
                        slot.entity in closure(it.supertypeName.lowercase())
                }

        private fun redeclarations(
            entity: String,
            slot: Slot,
        ): List<ExpressAttribute.Redeclared> =
            entities
                .getValue(entity)
                .attributes
                .filterIsInstance<ExpressAttribute.Redeclared>()
                .filter {
                    val match = REDECLARED.find(it.rawText) ?: return@filter false
                    match.groupValues[2].lowercase() == slot.name &&
                        slot.entity in closure(match.groupValues[1].lowercase())
                }

        /** `null` when [value] fits [type] (or the type cannot be judged), else what is wrong. */
        private fun problem(
            value: Part21Value,
            type: ExpressType,
            depth: Int,
        ): String? {
            if (depth > MAX_DEPTH) return skip("nesting deeper than $MAX_DEPTH")
            return when (type) {
                is EntityTypeRef -> reference(value, type.entityName.lowercase())
                is DefinedTypeRef -> defined(value, type.typeName.lowercase(), depth)
                is AggregationType -> aggregate(value, type, depth)
                is RealType -> expect(value is Part21Value.Num && '.' in value.lexeme, "a REAL")
                IntegerType ->
                    expect(value is Part21Value.Num && value.lexeme.none { it == '.' || it == 'E' }, "an INTEGER")
                NumberType -> expect(value is Part21Value.Num, "a NUMBER")
                is StringType -> expect(value is Part21Value.Str, "a STRING")
                BooleanType -> expect(value is Part21Value.Enumeration && value.name in BOOLEANS, "a BOOLEAN")
                LogicalType -> expect(value is Part21Value.Enumeration && value.name in LOGICALS, "a LOGICAL")
                else -> skip(type.toString())
            }
        }

        private fun expect(
            ok: Boolean,
            what: String,
        ): String? = if (ok) null else "expected $what"

        private fun skip(what: String): String? {
            unchecked += what
            return null
        }

        private fun reference(
            value: Part21Value,
            entity: String,
        ): String? {
            if (value !is Part21Value.Ref) return "expected a reference to $entity"
            val target = byId[value.id] ?: return "reference #${value.id} has no instance"
            val names =
                when (target) {
                    is Part21SimpleInstance -> listOf(target.entityName.lowercase())
                    is Part21ComplexInstance -> target.parts.map { it.entityName.lowercase() }
                }
            return if (names.any { entity in closure(it) }) null else "#${value.id} is not a $entity"
        }

        private fun defined(
            value: Part21Value,
            name: String,
            depth: Int,
        ): String? {
            val type = types[name] ?: return skip(name)
            type.selectItems?.let { return select(value, name, depth) }
            type.enumerationItems?.let { items ->
                val ok = value is Part21Value.Enumeration && items.any { it.equals(value.name, ignoreCase = true) }
                return expect(ok, "an item of $name")
            }
            type.underlyingSimpleType?.let { return problem(value, it, depth + 1) }
            type.aliasedTypeName?.let { alias ->
                return if (alias.lowercase() in entities) {
                    reference(value, alias.lowercase())
                } else {
                    defined(value, alias.lowercase(), depth + 1)
                }
            }
            return skip(name)
        }

        // A select is met by a reference to one of its entities or by a typed value of one of its defined types.
        private fun select(
            value: Part21Value,
            name: String,
            depth: Int,
        ): String? {
            val entityMembers = mutableListOf<String>()
            val typeMembers = mutableListOf<String>()
            val open = mutableListOf<String>()
            val seen = HashSet<String>()
            val work = ArrayDeque(listOf(name))
            while (work.isNotEmpty()) {
                val current = work.removeFirst()
                if (!seen.add(current)) continue
                val items = types[current]?.selectItems
                if (items == null) {
                    if (types[current]?.unsupportedReason != null) open += current else typeMembers += current
                    continue
                }
                for (item in items) {
                    when (item) {
                        is ExpressSelectItem.Entity -> entityMembers += item.name.lowercase()
                        is ExpressSelectItem.DefinedType -> work.addLast(item.name.lowercase())
                    }
                }
            }
            val fits =
                when (value) {
                    is Part21Value.Ref -> entityMembers.any { reference(value, it) == null }
                    is Part21Value.Typed -> {
                        val keyword = value.keyword.lowercase()
                        keyword in typeMembers &&
                            value.args.size == 1 &&
                            defined(value.args.single(), keyword, depth + 1) == null
                    }
                    else -> false
                }
            return when {
                fits -> null
                open.isNotEmpty() -> skip(open.joinToString())
                else -> "not a member of the select $name"
            }
        }

        private fun aggregate(
            value: Part21Value,
            type: AggregationType,
            depth: Int,
        ): String? {
            if (value !is Part21Value.ListValue) return "expected a ${type.kind}"
            type.boundsRawText?.let { text ->
                val bounds = BOUNDS.matchEntire(text.trim())
                if (bounds == null || type.kind == AggregationKind.ARRAY) {
                    skip("aggregate bounds $text")
                } else {
                    val (low, high) = bounds.destructured
                    low.toIntOrNull()?.let { if (value.items.size < it) return "fewer than $it elements" }
                    high.toIntOrNull()?.let { if (value.items.size > it) return "more than $it elements" }
                }
            }
            if ((type.kind == AggregationKind.SET || type.unique) && value.items.toSet().size != value.items.size) {
                return "an element is repeated"
            }
            return value.items.firstNotNullOfOrNull { problem(it, type.elementType, depth + 1) }
        }
    }

    private companion object {
        const val MAX_DEPTH = 16
        val REDECLARED = Regex("SELF\\s*\\\\\\s*(\\w+)\\s*\\.\\s*(\\w+)", RegexOption.IGNORE_CASE)
        val BOUNDS = Regex("\\[\\s*(\\d+|\\?)\\s*:\\s*(\\d+|\\?)\\s*]")
        val BOOLEANS = setOf("T", "F")
        val LOGICALS = setOf("T", "F", "U")
    }
}
