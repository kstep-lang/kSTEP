package dev.kstep.shape.importer

import dev.kstep.shape.Vec3
import dev.kstep.shape.validation.baseFile
import dev.kstep.shape.validation.listOfRefs
import dev.kstep.shape.validation.num
import dev.kstep.shape.validation.product
import dev.kstep.shape.validation.ref
import dev.kstep.shape.validation.simple
import dev.kstep.shape.validation.str
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21Value
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private const val PROPERTY = "geometric validation property"

// metre unit 4; cubic unit 6 and square unit 8 on the unit [length]
private fun units(
    length: Int = 2,
    cubic: String = "3.",
    square: String = "2.",
): List<Part21EntityInstance> =
    listOf(
        simple(5, "DERIVED_UNIT_ELEMENT", ref(length), num(cubic)),
        simple(6, "DERIVED_UNIT", listOfRefs(5)),
        simple(7, "DERIVED_UNIT_ELEMENT", ref(length), num(square)),
        simple(8, "DERIVED_UNIT", listOfRefs(7)),
    )

private val METRE =
    Part21ComplexInstance(
        4,
        listOf(
            Part21InstancePart("LENGTH_UNIT", emptyList()),
            Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Derived)),
            Part21InstancePart("SI_UNIT", listOf(Part21Value.Unset, Part21Value.Enumeration("METRE"))),
        ),
    )

private fun volumeItem(
    id: Int,
    value: String = "1000.",
    name: String = "volume measure",
    type: String = "VOLUME_MEASURE",
    unit: Int = 6,
) = simple(
    id,
    "MEASURE_REPRESENTATION_ITEM",
    str(name),
    Part21Value.Typed(type, listOf(num(value))),
    ref(unit),
)

private fun point(
    id: Int,
    name: String = "centre point",
    vararg c: String = arrayOf("1.", "2.", "3."),
) = simple(id, "CARTESIAN_POINT", str(name), Part21Value.ListValue(c.map { num(it) }))

/** A property on [target]: ids base = representation, base+1 = definition, base+2 = link. */
private fun property(
    base: Int,
    target: Int,
    representation: String,
    vararg items: Int,
    name: String = PROPERTY,
): List<Part21EntityInstance> =
    listOf(
        simple(base, "REPRESENTATION", str(representation), listOfRefs(*items), ref(1)),
        simple(base + 1, "PROPERTY_DEFINITION", str(name), str(""), ref(target)),
        simple(base + 2, "PROPERTY_DEFINITION_REPRESENTATION", ref(base + 1), ref(base)),
    )

private fun read(vararg more: List<Part21EntityInstance>) =
    ValidationPropertyReader.read(baseFile() + product(10, "A") + units() + METRE + more.toList().flatten())

private fun Stated<Double>?.value(): Double = shouldBeInstanceOf<Stated.Value<Double>>().value

private fun Stated<*>?.reason(): String = shouldBeInstanceOf<Stated.Unusable>().reason

class ValidationPropertyReaderTest :
    StringSpec({
        "separate and combined form, underscores and capitals" {
            val items = listOf(volumeItem(100), point(101))
            val separate =
                read(
                    items,
                    property(200, 13, "volume", 100),
                    property(210, 13, "centroid", 101, name = "Geometric_Validation_Property"),
                )
            val combined = read(items, property(200, 13, "", 100, 101))
            for (result in listOf(separate, combined)) {
                val stated = result.byProductDefinition.getValue(12)
                stated.volume.value() shouldBe 1000.0
                (stated.centroid as Stated.Value).value shouldBe Vec3(1.0, 2.0, 3.0)
                stated.area shouldBe null
                result.unrecognised shouldBe 0
                result.productDefinitionCount shouldBe 1
            }
        }

        "metres become a factor of 1e9 and 1e6" {
            val result =
                ValidationPropertyReader.read(
                    baseFile() + product(10, "A") + units(length = 4) + METRE +
                        volumeItem(100, "2.") +
                        volumeItem(101, "3.", "surface area measure", "AREA_MEASURE", 8) +
                        property(200, 13, "volume", 100) + property(210, 13, "surface area", 101),
                )
            val stated = result.byProductDefinition.getValue(12)
            stated.volume.value() shouldBe 2e9
            stated.area.value() shouldBe 3e6
        }

        "a wrong exponent or measure type is not usable, never read as millimetres" {
            val wrongExponent =
                ValidationPropertyReader.read(
                    baseFile() + product(10, "A") + units(cubic = "2.") + METRE + volumeItem(100) +
                        property(200, 13, "volume", 100),
                )
            wrongExponent.byProductDefinition
                .getValue(12)
                .volume
                .reason() shouldBe "unit not usable"
            val wrongType =
                read(
                    listOf(volumeItem(100, "1.", "surface area measure", "VOLUME_MEASURE", 8)),
                    property(200, 13, "surface area", 100),
                )
            wrongType.byProductDefinition
                .getValue(12)
                .area
                .reason() shouldBe "wrong measure type"
        }

        "bounding box corners, wetted area and a mismatched representation are not values" {
            val result =
                read(
                    listOf(
                        point(100, "bounding box lower corner"),
                        volumeItem(101, "1.", "wetted area measure", "AREA_MEASURE", 8),
                        volumeItem(102),
                    ),
                    property(200, 13, "bounding box", 100),
                    property(210, 13, "surface area", 101),
                    property(220, 13, "surface area", 102),
                )
            result.byProductDefinition shouldBe emptyMap()
            result.unrecognised shouldBe 3
        }

        "a value given twice is not usable" {
            val result =
                read(listOf(volumeItem(100)), property(200, 13, "volume", 100), property(210, 13, "volume", 100))
            result.byProductDefinition
                .getValue(12)
                .volume
                .reason() shouldBe "given more than once"
        }

        "shape aspects, usage occurrences and assemblies are not evaluated" {
            val extra =
                listOf(
                    simple(50, "SHAPE_ASPECT", str(""), str(""), ref(13), Part21Value.Enumeration("T")),
                    simple(51, "NEXT_ASSEMBLY_USAGE_OCCURRENCE", str("U"), str("U"), str(""), ref(12), ref(12)),
                    simple(52, "PRODUCT_DEFINITION_SHAPE", str(""), str(""), ref(51)),
                    volumeItem(100),
                )
            val result =
                read(
                    extra,
                    property(200, 50, "volume", 100),
                    property(210, 52, "volume", 100),
                    // 12 is now the relating definition of a usage: an assembly
                    property(220, 13, "volume", 100),
                )
            result.notEvaluated shouldBe 3
            result.byProductDefinition shouldBe emptyMap()
            result.assemblyDefinitions shouldBe setOf(12)
        }

        "missing and cyclic references, two coordinates and 1E999" {
            val result =
                read(
                    listOf(volumeItem(100, "1E999"), point(101, "centre point", "1.", "2.")),
                    property(200, 13, "volume", 100),
                    property(210, 13, "centroid", 101),
                    property(220, 4711, "volume", 100),
                    property(230, 231, "volume", 100),
                    listOf(simple(240, "PROPERTY_DEFINITION", str(PROPERTY), str(""), ref(13))),
                    listOf(simple(241, "PROPERTY_DEFINITION_REPRESENTATION", ref(240), ref(4711))),
                )
            val stated = result.byProductDefinition.getValue(12)
            stated.volume.reason() shouldBe "value not usable"
            stated.centroid.reason() shouldBe "value not usable"
            result.unrecognised shouldBe 3
        }

        "an overflow only after the conversion is not usable" {
            val result =
                ValidationPropertyReader.read(
                    baseFile() + product(10, "A") + units(length = 4) + METRE + volumeItem(100, "1E305") +
                        property(200, 13, "volume", 100),
                )
            result.byProductDefinition
                .getValue(12)
                .volume
                .reason() shouldBe "value not usable"
        }

        "a unit list that is not there leaves the centroid unusable" {
            val result =
                read(
                    listOf(point(100), simple(300, "REPRESENTATION", str("centroid"), listOfRefs(100), ref(4711))),
                    listOf(simple(301, "PROPERTY_DEFINITION", str(PROPERTY), str(""), ref(13))),
                    listOf(simple(302, "PROPERTY_DEFINITION_REPRESENTATION", ref(301), ref(300))),
                )
            result.byProductDefinition
                .getValue(12)
                .centroid
                .reason() shouldBe "unit not usable"
        }

        "a product name that is not unique is not used" {
            val result = read(product(20, "A"), listOf(volumeItem(100)), property(200, 13, "volume", 100))
            result.productNameOf.getValue(12) shouldBe null
        }

        "a file without the properties is left early" {
            val result = read()
            result.present shouldBe false
            result.byProductDefinition shouldBe emptyMap()
        }

        "many properties on one long representation are not walked".config(timeout = 60.seconds) {
            val long = IntArray(100_000) { 100 }
            val links =
                (0 until 20_000).map {
                    simple(2000 + it, "PROPERTY_DEFINITION_REPRESENTATION", ref(401), ref(400))
                }
            val result =
                read(
                    listOf(volumeItem(100)),
                    listOf(simple(400, "REPRESENTATION", str("volume"), listOfRefs(*long), ref(1))),
                    listOf(simple(401, "PROPERTY_DEFINITION", str(PROPERTY), str(""), ref(13))),
                    links,
                )
            result.unrecognised shouldBe 20_000
            result.truncated shouldBe false
        }

        "long shared names and number lexemes are not copied or parsed for every property".config(
            timeout = 60.seconds,
        ) {
            val longName = "volume measure" + "_".repeat(200_000)
            val longNumber = "1".repeat(200_000) + "."
            val links =
                (0 until 20_000).map {
                    simple(2000 + it, "PROPERTY_DEFINITION_REPRESENTATION", ref(401), ref(400))
                }
            val result =
                read(
                    listOf(volumeItem(100, name = longName), volumeItem(102, longNumber)),
                    listOf(point(103, "centre point", longNumber, "2.", "3.")),
                    listOf(
                        simple(
                            400,
                            "REPRESENTATION",
                            str(""),
                            listOfRefs(*IntArray(16) { intArrayOf(100, 102, 103)[it % 3] }),
                            ref(1),
                        ),
                    ),
                    listOf(simple(401, "PROPERTY_DEFINITION", str(PROPERTY), str(""), ref(13))),
                    links,
                )
            // item 100 takes 6 of the 16 places
            result.unrecognised shouldBe 6 * 20_000
            result.byProductDefinition
                .getValue(12)
                .volume
                .reason() shouldBe "given more than once"
        }

        "an overlong number lexeme and a long representation name are not used" {
            val result =
                read(
                    listOf(volumeItem(100, "1" + "0".repeat(64) + "."), volumeItem(101)),
                    property(200, 13, "volume", 100),
                    property(210, 13, "volume" + "_".repeat(100), 101),
                )
            result.byProductDefinition
                .getValue(12)
                .volume
                .reason() shouldBe "value not usable"
            result.unrecognised shouldBe 1
        }

        "the number of properties is capped" {
            val links =
                (0..ValidationPropertyReader.MAX_PROPERTIES).map {
                    simple(2000 + it, "PROPERTY_DEFINITION_REPRESENTATION", ref(401), ref(400))
                }
            val result =
                read(
                    listOf(volumeItem(100)),
                    listOf(simple(400, "REPRESENTATION", str("volume"), listOfRefs(100), ref(1))),
                    listOf(simple(401, "PROPERTY_DEFINITION", str(PROPERTY), str(""), ref(13))),
                    links,
                )
            result.truncated shouldBe true
        }

        "the checkpoint can stop the read" {
            shouldThrow<IllegalStateException> {
                ValidationPropertyReader.read(baseFile() + product(10, "A")) { error("stop") }
            }
        }
    })
