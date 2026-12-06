package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import dev.kstep.step21.Part21Header

// Shared fixtures for the sketch export tests: pure kstep-core entities and hand-made curves, no native code.
internal object SketchFixtures {
    fun header(): Part21Header =
        Part21Header(
            fileName = "sketch.step",
            timestamp = "2026-12-06T00:00:00",
            schemaIdentifiers = listOf("placeholder"),
            description = listOf("sketch export test"),
            author = listOf("Author"),
            organization = listOf("kSTEP"),
        )

    fun pd(): ProductDefinition = PlacementFixtures.pd("SKT")

    fun p(
        x: Double,
        y: Double,
    ) = ProfilePoint(x, y)

    fun line(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
    ) = SketchCurve.Line(p(x1, y1), p(x2, y2))

    fun rectangle(
        width: Double,
        height: Double,
    ): List<SketchCurve> =
        listOf(
            line(0.0, 0.0, width, 0.0),
            line(width, 0.0, width, height),
            line(width, height, 0.0, height),
            line(0.0, height, 0.0, 0.0),
        )
}
