package dev.kstep.shape.importer

import dev.kstep.geometry.BoundingBox
import dev.kstep.shape.Vec3
import dev.kstep.shape.validation.MeasuredProperties
import dev.kstep.shape.validation.PartProperties
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.math.sqrt

private fun part(
    index: Int,
    name: String,
) = ImportedPart(index, name, null, null, null, null, null)

private fun cube(diagonal: Double): BoundingBox {
    val edge = diagonal / sqrt(3.0)
    return BoundingBox(0.0, 0.0, 0.0, edge, edge, edge)
}

private fun known(diagonal: Double = 100.0) =
    MeasuredProperties.Known(PartProperties(1000.0, 600.0, Vec3(0.0, 0.0, 0.0)), cube(diagonal))

private fun stated(
    volume: Double? = 1000.0,
    area: Double? = 600.0,
    centroid: Vec3? = Vec3.ZERO,
) = StatedProperties(
    volume?.let { Stated.Value(it) },
    area?.let { Stated.Value(it) },
    centroid?.let { Stated.Value(it) },
)

private fun readOf(
    values: Map<Int, StatedProperties>,
    names: Map<Int, String?> = values.keys.associateWith { "P$it" },
    definitions: Int = values.size,
    notEvaluated: Int = 0,
    unrecognised: Int = 0,
    truncated: Boolean = false,
) = ValidationPropertyRead(
    values,
    names,
    emptySet(),
    definitions,
    notEvaluated,
    unrecognised,
    truncated,
    present = true,
)

private fun check(
    read: ValidationPropertyRead,
    parts: List<ImportedPart> = listOf(part(0, "P1")),
    assemblies: Set<String> = emptySet(),
    measured: MeasuredProperties = known(),
) = ValidationPropertyCheck.check(read, parts, assemblies, null) { measured }

private fun one(values: StatedProperties) = check(readOf(mapOf(1 to values)))

class ValidationPropertyCheckTest :
    StringSpec({
        "half a percent is the limit for volume and area" {
            one(stated(volume = 1004.99, area = 597.01)).status shouldBe ValidationStatus.PASSED
            one(stated(volume = 1005.01)).status shouldBe ValidationStatus.DEVIATION
            one(stated(area = 596.9)).status shouldBe ValidationStatus.DEVIATION
        }

        "the centroid limit is 0.02 mm up to a diagonal of 20 mm, then 0.1 percent of it" {
            for ((diagonal, limit) in listOf(19.0 to 0.02, 20.0 to 0.02, 21.0 to 0.021)) {
                val inside =
                    check(
                        readOf(mapOf(1 to stated(centroid = Vec3(limit - 1e-6, 0.0, 0.0)))),
                        measured = known(diagonal),
                    )
                inside.status shouldBe ValidationStatus.PASSED
                val outside =
                    check(
                        readOf(mapOf(1 to stated(centroid = Vec3(limit + 1e-6, 0.0, 0.0)))),
                        measured = known(diagonal),
                    )
                outside.status shouldBe ValidationStatus.DEVIATION
            }
        }

        "a missing value is never passed" {
            one(stated(area = null)).status shouldBe ValidationStatus.PARTIAL
            one(stated(volume = null, area = null, centroid = null)).status shouldBe ValidationStatus.UNCHECKED
            val twoParts = check(readOf(mapOf(1 to stated())), listOf(part(0, "P1"), part(1, "P2")))
            twoParts.status shouldBe ValidationStatus.PARTIAL
            twoParts.parts.map { it.status } shouldBe listOf(ValidationStatus.PASSED, ValidationStatus.UNCHECKED)
        }

        "anything left out prevents passed, deviation beats everything" {
            val values = mapOf(1 to stated())
            check(readOf(values, notEvaluated = 1)).status shouldBe ValidationStatus.PARTIAL
            check(readOf(values, unrecognised = 1)).status shouldBe ValidationStatus.PARTIAL
            check(readOf(values, truncated = true)).status shouldBe ValidationStatus.PARTIAL
            val extra = mapOf(1 to stated(), 2 to stated())
            val unassigned = check(readOf(extra, names = mapOf(1 to "P1", 2 to "elsewhere")))
            unassigned.unassigned shouldBe 1
            unassigned.status shouldBe ValidationStatus.PARTIAL
            check(readOf(mapOf(1 to stated(volume = 1.0)), unrecognised = 3)).status shouldBe ValidationStatus.DEVIATION
        }

        "assignment never guesses" {
            // two parts of one name
            val twice = check(readOf(mapOf(1 to stated())), listOf(part(0, "P1"), part(1, "P1")))
            twice.unassigned shouldBe 1
            twice.status shouldBe ValidationStatus.UNCHECKED
            // two product definitions for one part
            val both = check(readOf(mapOf(1 to stated(), 2 to stated()), names = mapOf(1 to "P1", 2 to "P1")))
            both.unassigned shouldBe 2
            both.status shouldBe ValidationStatus.UNCHECKED
            // an assembly of the same name
            check(readOf(mapOf(1 to stated()), definitions = 2), assemblies = setOf("P1")).unassigned shouldBe 1
            // one part and one definition need no name, two definitions do
            val unnamed = mapOf<Int, String?>(1 to null)
            check(readOf(mapOf(1 to stated()), names = unnamed)).status shouldBe ValidationStatus.PASSED
            check(readOf(mapOf(1 to stated()), names = unnamed, definitions = 2)).unassigned shouldBe 1
        }

        "an unusable shape or a failing measurement leaves unchecked" {
            val unusable = check(readOf(mapOf(1 to stated())), measured = MeasuredProperties.Unusable("no solid"))
            unusable.status shouldBe ValidationStatus.UNCHECKED
            unusable.parts
                .single()
                .volume.reason shouldBe "no solid"
            val failing =
                ValidationPropertyCheck.check(readOf(mapOf(1 to stated())), listOf(part(0, "P1")), emptySet(), null) {
                    error("boom")
                }
            failing.parts
                .single()
                .area.reason shouldBe "measurement failed"
        }

        "only a part with a usable statement is measured" {
            var measured = 0
            val unusable = StatedProperties(Stated.Unusable("unit not usable"), null, null)
            ValidationPropertyCheck.check(
                readOf(mapOf(1 to unusable)),
                listOf(part(0, "P1"), part(1, "P2")),
                emptySet(),
                null,
            ) {
                measured++
                known()
            }
            measured shouldBe 0
        }
    })
