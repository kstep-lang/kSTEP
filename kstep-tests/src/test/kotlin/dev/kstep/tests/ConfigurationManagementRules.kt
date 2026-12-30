package dev.kstep.tests

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.time.DateTimeException
import java.time.LocalDate

/**
 * Hand-written checks of the WHERE and UNIQUE rules that concern the instances of ADR-0232 and 0234-0239, which
 * [Part21SchemaChecker] does not read. No schema text is copied: entity names, rule labels and own wording only. Global
 * rules are not covered (ADR-0232). Test helper, not part of the product.
 */
internal object ConfigurationManagementRules {
    /** Entity name (lower case) -> labels of the WHERE and UNIQUE rules handled or argued away, supertypes included. */
    val KNOWN_RULES: Map<String, Set<String>> =
        mapOf(
            "approval_status" to emptySet(),
            "approval" to emptySet(),
            // at most one ROLE_ASSOCIATION each: kSTEP writes none
            "applied_approval_assignment" to setOf("approval_assignment.WR1"),
            "approval_date_time" to setOf("approval_date_time.WR1"),
            "person" to setOf("person.WR1"),
            "organization" to emptySet(),
            // at most one name and one description attribute each: kSTEP writes none
            "person_and_organization" to setOf("person_and_organization.WR1", "person_and_organization.WR2"),
            "approval_role" to setOf("approval_role.WR1"),
            "approval_person_organization" to emptySet(),
            "calendar_date" to setOf("calendar_date.WR1"),
            "product_definition_formation" to setOf("product_definition_formation.UR1"),
            "product_definition_formation_relationship" to emptySet(),
            "product_definition_effectivity" to
                setOf("effectivity.WR1", "effectivity.WR2", "product_definition_effectivity.WR1"),
            "dated_effectivity" to setOf("effectivity.WR1", "effectivity.WR2", "dated_effectivity.WR1"),
            "serial_numbered_effectivity" to setOf("effectivity.WR1", "effectivity.WR2"),
            "lot_effectivity" to setOf("effectivity.WR1", "effectivity.WR2"),
            // the unit check states no condition for a count; kSTEP writes only counts
            "measure_with_unit" to setOf("measure_with_unit.WR1"),
            "context_dependent_unit" to emptySet(),
            "dimensional_exponents" to emptySet(),
            "product_concept_context" to emptySet(),
            "product_concept" to setOf("product_concept.UR1"),
            "configuration_item" to emptySet(),
            "configuration_design" to
                setOf("configuration_design.UR1", "configuration_design.WR1", "configuration_design.WR2"),
            "versioned_action_request" to emptySet(),
            "action_directive" to emptySet(),
            // at most one ROLE_ASSOCIATION: kSTEP writes none
            "change_request" to setOf("action_request_assignment.WR1"),
            // at most one description attribute: kSTEP writes none
            "person_and_organization_role" to setOf("person_and_organization_role.WR1"),
            "cc_design_person_and_organization_assignment" to
                setOf("cc_design_person_and_organization_assignment.WR1"),
        )

    // entities whose presence alone would make one of the "at most one" rules depend on a count
    private val NEVER_WRITTEN = setOf("name_attribute", "description_attribute", "role_association")

    /** "#id entity RULE" per violation; empty when the instances keep the rules. */
    fun violations(instances: List<Part21EntityInstance>): List<String> {
        val out = ArrayList<String>()
        val byId = instances.associateBy { it.id }
        val effectivities = HashSet<Int>()
        for (instance in instances) {
            if (parts(instance).any { it.entityName.lowercase() == "product_definition_effectivity" }) {
                effectivities += instance.id
            }
        }
        val formations = HashSet<Pair<Part21Value?, Part21Value?>>()
        val concepts = HashSet<Part21Value?>()
        val designs = HashSet<Pair<Part21Value?, Part21Value?>>()
        for (instance in instances) {
            for (part in parts(instance)) {
                val name = part.entityName.lowercase()
                val args = part.args

                fun report(rule: String) {
                    out += "#${instance.id} $name $rule"
                }
                if (name in NEVER_WRITTEN) report("USEDIN")
                if (name.endsWith("effectivity_assignment") && args.any { refersTo(it, effectivities) }) {
                    report("product_definition_effectivity.WR1")
                }
                when (name) {
                    "person" -> if (unset(args, 1) && unset(args, 2)) report("person.WR1")
                    "calendar_date" -> date(args, ::report)
                    "dated_effectivity" -> if (unset(args, 0) && unset(args, 1)) report("dated_effectivity.WR1")
                    "lot_effectivity" -> lotSize(args, byId, ::report)
                    "product_definition_formation", "product_definition_formation_with_specified_source" ->
                        if (!formations.add(args.getOrNull(0) to args.getOrNull(2))) {
                            report("product_definition_formation.UR1")
                        }
                    "product_concept" -> if (!concepts.add(args.getOrNull(0))) report("product_concept.UR1")
                    // the role "initiator" allows only a change request, a start request, start work or a change
                    "cc_design_person_and_organization_assignment" ->
                        if (!initiatorFits(args, byId)) report("cc_design_person_and_organization_assignment.WR1")
                    "configuration_design" ->
                        if (!designs.add(args.getOrNull(0) to args.getOrNull(1))) report("configuration_design.UR1")
                }
            }
        }
        return out
    }

    private fun initiatorFits(
        args: List<Part21Value>,
        byId: Map<Int, Part21EntityInstance>,
    ): Boolean {
        val role = (args.getOrNull(1) as? Part21Value.Ref)?.let { byId[it.id] } as? Part21SimpleInstance
        if ((role?.args?.singleOrNull() as? Part21Value.Str)?.text != "initiator") return true
        val allowed = setOf("CHANGE_REQUEST", "START_REQUEST", "START_WORK", "CHANGE")
        return (args.getOrNull(2) as? Part21Value.ListValue)?.items.orEmpty().all { item ->
            val target = (item as? Part21Value.Ref)?.let { byId[it.id] }
            target != null && parts(target).any { it.entityName.uppercase() in allowed }
        }
    }

    private fun parts(instance: Part21EntityInstance): List<Part21InstancePart> =
        when (instance) {
            is Part21SimpleInstance -> listOf(Part21InstancePart(instance.entityName, instance.args))
            is Part21ComplexInstance -> instance.parts
        }

    private fun unset(
        args: List<Part21Value>,
        index: Int,
    ): Boolean = (args.getOrNull(index) ?: Part21Value.Unset) == Part21Value.Unset

    private fun refersTo(
        value: Part21Value,
        ids: Set<Int>,
    ): Boolean =
        when (value) {
            is Part21Value.Ref -> value.id in ids
            is Part21Value.ListValue -> value.items.any { refersTo(it, ids) }
            else -> false
        }

    // year, day, month; the year must be above 1581
    private fun date(
        args: List<Part21Value>,
        report: (String) -> Unit,
    ) {
        val numbers = args.map { (it as? Part21Value.Num)?.lexeme?.toIntOrNull() }
        val year = numbers.getOrNull(0)
        val day = numbers.getOrNull(1)
        val month = numbers.getOrNull(2)
        if (year == null || day == null || month == null) return report("calendar_date.WR1")
        if (year <= 1581) report("year_number.WR1")
        try {
            LocalDate.of(year, month, day)
        } catch (e: DateTimeException) {
            report("calendar_date.WR1")
        }
    }

    // only a count is argued to need no unit check
    private fun lotSize(
        args: List<Part21Value>,
        byId: Map<Int, Part21EntityInstance>,
        report: (String) -> Unit,
    ) {
        val id = (args.getOrNull(1) as? Part21Value.Ref)?.id
        val measure = byId[id] as? Part21SimpleInstance
        val value = measure?.args?.getOrNull(0) as? Part21Value.Typed
        if (measure?.entityName?.uppercase() != "MEASURE_WITH_UNIT" || value?.keyword?.uppercase() != "COUNT_MEASURE") {
            report("measure_with_unit.WR1")
        }
    }
}
