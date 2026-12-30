package dev.kstep.tests

import dev.kstep.express.semantic.ExpressEntity
import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun str(value: String) = Part21Value.Str(value)

private fun num(lexeme: String) = Part21Value.Num(lexeme)

private fun ref(id: Int) = Part21Value.Ref(id)

private val unset = Part21Value.Unset

private fun simple(
    id: Int,
    entity: String,
    vararg args: Part21Value,
): Part21EntityInstance = Part21SimpleInstance(id, entity, args.toList())

private fun dated(
    id: Int,
    end: Part21Value,
    start: Part21Value,
): Part21EntityInstance =
    Part21ComplexInstance(
        id,
        listOf(
            Part21InstancePart("DATED_EFFECTIVITY", listOf(end, start)),
            Part21InstancePart("EFFECTIVITY", listOf(str("e"))),
            Part21InstancePart("PRODUCT_DEFINITION_EFFECTIVITY", listOf(ref(99))),
        ),
    )

private fun lot(id: Int) =
    Part21ComplexInstance(
        id,
        listOf(
            Part21InstancePart("EFFECTIVITY", listOf(str("e"))),
            Part21InstancePart("LOT_EFFECTIVITY", listOf(str("L"), ref(2))),
            Part21InstancePart("PRODUCT_DEFINITION_EFFECTIVITY", listOf(ref(99))),
        ),
    )

private fun measure(keyword: String) =
    simple(2, "MEASURE_WITH_UNIT", Part21Value.Typed(keyword, listOf(num("5."))), ref(3))

/** The hand-written rules, without a schema and without OCCT, so that they run everywhere. */
class ConfigurationManagementRulesTest :
    StringSpec({
        "each rule is met by a good case and broken by a bad one".config(timeout = limit) {
            val person = { last: Part21Value, first: Part21Value -> simple(1, "PERSON", str("i"), last, first) }
            val day = { y: String, d: String, m: String -> simple(1, "CALENDAR_DATE", num(y), num(d), num(m)) }
            val formation = {
                id: Int,
                rev: String,
                ->
                simple(id, "PRODUCT_DEFINITION_FORMATION", str(rev), unset, ref(9))
            }
            val concept = { id: Int, key: String -> simple(id, "PRODUCT_CONCEPT", str(key), str("n"), unset, ref(9)) }
            val design = { id: Int, of: Int -> simple(id, "CONFIGURATION_DESIGN", ref(5), ref(of)) }
            val assigned = { to: Int ->
                simple(7, "APPLIED_EFFECTIVITY_ASSIGNMENT", ref(to), Part21Value.ListValue(emptyList()))
            }
            val role = simple(3, "PERSON_AND_ORGANIZATION_ROLE", str("initiator"))
            val initiator = { to: Int ->
                simple(
                    7,
                    "CC_DESIGN_PERSON_AND_ORGANIZATION_ASSIGNMENT",
                    ref(2),
                    ref(3),
                    Part21Value.ListValue(listOf(ref(to))),
                )
            }
            val change = simple(4, "CHANGE_REQUEST", ref(5), Part21Value.ListValue(emptyList()))
            val request = simple(5, "VERSIONED_ACTION_REQUEST", str("r"), str(""), str("p"), unset)
            val cases: Map<String, Pair<List<Part21EntityInstance>, List<Part21EntityInstance>>> =
                mapOf(
                    "person.WR1" to (listOf(person(unset, str("f"))) to listOf(person(unset, unset))),
                    "calendar_date.WR1" to (listOf(day("2024", "29", "2")) to listOf(day("2025", "29", "2"))),
                    "year_number.WR1" to (listOf(day("1582", "1", "1")) to listOf(day("1581", "31", "12"))),
                    "dated_effectivity.WR1" to
                        (listOf(dated(1, unset, ref(2))) to listOf(dated(1, unset, unset))),
                    "product_definition_effectivity.WR1" to
                        (
                            listOf(dated(1, ref(2), unset), assigned(2)) to
                                listOf(dated(1, ref(2), unset), assigned(1))
                        ),
                    "measure_with_unit.WR1" to
                        (listOf(lot(1), measure("COUNT_MEASURE")) to listOf(lot(1), measure("LENGTH_MEASURE"))),
                    "product_definition_formation.UR1" to
                        (listOf(formation(1, "A"), formation(2, "B")) to listOf(formation(1, "A"), formation(2, "A"))),
                    "product_concept.UR1" to
                        (listOf(concept(1, "A"), concept(2, "B")) to listOf(concept(1, "A"), concept(2, "A"))),
                    "configuration_design.UR1" to
                        (listOf(design(1, 6), design(2, 8)) to listOf(design(1, 6), design(2, 6))),
                    "cc_design_person_and_organization_assignment.WR1" to
                        (
                            listOf(role, change, request, initiator(4)) to
                                listOf(role, change, request, initiator(5))
                        ),
                    "USEDIN" to (listOf(concept(1, "A")) to listOf(simple(1, "ROLE_ASSOCIATION", ref(2), ref(3)))),
                )
            for ((rule, case) in cases) {
                val (good, bad) = case
                withClue("$rule good") { ConfigurationManagementRules.violations(good).shouldBeEmpty() }
                withClue("$rule bad") {
                    ConfigurationManagementRules.violations(bad).map { it.substringAfterLast(' ') } shouldBe
                        listOf(rule)
                }
            }
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        if (schemaPath.isNotEmpty()) {
            "the known rules are the rules of the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val entities: Map<String, ExpressEntity> = schema.entities.associateBy { it.name.lowercase() }

                fun labels(name: String): Set<String> {
                    val entity = entities.getValue(name)
                    val own =
                        entity.whereRules.map { "$name.${it.label}" } + entity.uniqueRules.map { "$name.${it.label}" }
                    return (own + entity.supertypes.flatMap { labels(it.lowercase()) }).toSet()
                }
                for ((name, known) in ConfigurationManagementRules.KNOWN_RULES) {
                    withClue(name) { labels(name) shouldBe known }
                }
            }

            // the schema checker does not read SUPERTYPE OF, so the combination of parts is pinned here
            "effectivity allows one kind, and the usage subtype goes beside it".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val constraint =
                    schema.entities
                        .single { it.name.equals("effectivity", ignoreCase = true) }
                        .supertypeConstraintRawText
                        .orEmpty()
                        .lowercase()
                for (kind in listOf("dated_effectivity", "serial_numbered_effectivity", "lot_effectivity")) {
                    withClue(kind) { constraint.contains(kind) shouldBe true }
                }
                constraint.contains("product_definition_effectivity") shouldBe false
            }
        }
    })
