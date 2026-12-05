package dev.kstep.desktop.pick

import dev.kstep.desktop.run.PartListParser
import dev.kstep.desktop.run.PartListResult
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** ADR-0106: the optional `alpha` of the part list is hostile input, fail closed. */
class PartListAlphaTest :
    StringSpec({
        val mesh = TestScenes.mesh(TestScenes.triangle(0.0, 0.0, 0.0))

        fun parse(alphaField: String): PartListResult {
            val text =
                """{"parts":[{"name":"A","firstTriangle":0,"triangleCount":1,""" +
                    """"placement":[1,0,0,0,0,1,0,0,0,0,1,0],"color":"#0A0000"$alphaField}]}"""
            return PartListParser.parse(Json.parseToJsonElement(text).jsonObject, mesh)
        }

        fun alphaOf(r: PartListResult) =
            r
                .shouldBeInstanceOf<PartListResult.Valid>()
                .table.parts[0]
                .alpha

        "a missing field is opaque, values in [0, 1) are taken" {
            alphaOf(parse("")) shouldBe 1.0
            alphaOf(parse(""","alpha":0.0""")) shouldBe 0.0
            alphaOf(parse(""","alpha":0.25""")) shouldBe 0.25
            alphaOf(parse(""","alpha":0.9999""")) shouldBe 0.9999
        }

        "everything else makes the list invalid without an exception" {
            val bad =
                listOf("-0.01", "1.0", "1.5", "\"0.5\"", "null", "[]", "{}", "true", "1e309", "NaN", "Infinity")
            for (value in bad) {
                val result =
                    try {
                        parse(""","alpha":$value""")
                    } catch (_: kotlinx.serialization.SerializationException) {
                        continue // not even JSON
                    }
                result shouldBe PartListResult.Invalid("part 1: invalid alpha")
            }
        }
    })
