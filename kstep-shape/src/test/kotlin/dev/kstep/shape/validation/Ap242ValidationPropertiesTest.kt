package dev.kstep.shape.validation

import dev.kstep.shape.importer.Stated
import dev.kstep.shape.importer.ValidationPropertyReader
import dev.kstep.shape.pmi.millimetreContext
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class Ap242ValidationPropertiesTest :
    StringSpec({
        val file = baseFile() + product(10, "A") + product(20, "B")
        val byId = file.associateBy { it.id }
        val other = PartProperties(0.1 + 0.2, 1e-7, dev.kstep.shape.Vec3(-4.440892098501E-16, 0.0, 1e21))
        val targets =
            listOf(
                ValidationPropertyTarget(13, 3, PROPERTIES),
                ValidationPropertyTarget(23, 3, other),
            )

        "four unit instances per file and twelve per part, deterministic" {
            val built = Ap242ValidationProperties.build(targets, 100, byId)
            built shouldHaveSize 4 + 2 * 12
            built.map { it.id } shouldBe (100 until 128).toList()
            built shouldBe Ap242ValidationProperties.build(targets, 100, byId)
            val names = built.map { (it as Part21SimpleInstance).entityName }
            names.count { it == "DERIVED_UNIT" } shouldBe 2
            names.count { it == "DERIVED_UNIT_ELEMENT" } shouldBe 2
            names.count { it == "PROPERTY_DEFINITION_REPRESENTATION" } shouldBe 6
        }

        "a written block reads back bit for bit, also after a text round trip" {
            val all = file + Ap242ValidationProperties.build(targets, 100, byId)
            val header = Part21Header("t.step", "2026-01-01T00:00:00", listOf("AP242"))
            val parsed =
                Part21Reader
                    .readRawDocument(Part21Document(header, all).render(), Part21ReadMode.TOLERANT)
                    .instances
            val read = ValidationPropertyReader.read(parsed)
            read.unrecognised shouldBe 0
            read.notEvaluated shouldBe 0
            read.productNameOf shouldBe mapOf(12 to "A", 22 to "B")
            for ((id, expected) in listOf(12 to PROPERTIES, 22 to other)) {
                val stated = read.byProductDefinition.getValue(id)
                stated.volume.shouldBeInstanceOf<Stated.Value<Double>>().value shouldBe expected.volume
                stated.area.shouldBeInstanceOf<Stated.Value<Double>>().value shouldBe expected.area
                (stated.centroid as Stated.Value).value shouldBe expected.centroid
            }
        }

        "a context that is not millimetres is refused" {
            val metres =
                millimetreContext(1, 2, "CENTI") + simple(3, "SHAPE_REPRESENTATION", str(""), listOfRefs(), ref(1))
            shouldThrow<ValidationPropertyException> {
                Ap242ValidationProperties.build(targets, 100, (metres + product(10, "A")).associateBy { it.id })
            }.code shouldBe KStepExchangeCodes.NOT_EXPORTABLE
        }
    })
