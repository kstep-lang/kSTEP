package dev.kstep.cli

import dev.kstep.script.BillOfMaterials
import dev.kstep.script.BomAssembly
import dev.kstep.script.BomKind
import dev.kstep.script.BomLine
import dev.kstep.script.BomMass
import dev.kstep.script.BomPartRef
import dev.kstep.script.BomTotal
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private fun line(
    position: String,
    kind: BomKind,
    number: String?,
    name: String?,
    quantity: Long,
    mass: BomMass,
    material: String? = null,
) = BomLine(position, position.count { it == '.' }, kind, number, name, quantity, quantity, material, mass, false)

private val sample =
    BillOfMaterials(
        listOf(
            BomAssembly(
                root = line("0", BomKind.ASSEMBLY, "A", "top", 1, BomMass.Incomplete(0.5)),
                items =
                    listOf(
                        line("1", BomKind.PART, "S", "screw", 4, BomMass.Known(1e-7, 4e-7), "Steel"),
                        line("2", BomKind.PART, "N", null, 2, BomMass.Missing("no_material")),
                    ),
                totals =
                    listOf(
                        BomTotal("S", "screw", 4, "Steel", BomMass.Known(1e-7, 4e-7)),
                        BomTotal("N", null, 2, null, BomMass.Withheld),
                    ),
                partsWithoutMass = 1,
            ),
        ),
        listOf(BomPartRef("L", "loose")),
    )

/** The CSV and JSON forms of the bill of materials (ADR-0212). */
class BomReportTest :
    StringSpec({
        "the structure CSV is exact, with CRLF and no exponent" {
            bomCsv(sample, totals = false) shouldBe
                "assembly,position,level,kind,part_number,name,quantity,quantity_total,material,mass_each_kg," +
                "mass_total_kg,mass_status,mass_reason,mass_known_total_kg\r\n" +
                "\"A\",\"0\",0,\"assembly\",\"A\",\"top\",1,1,,,,\"incomplete\",,0.5\r\n" +
                "\"A\",\"1\",0,\"part\",\"S\",\"screw\",4,4,\"Steel\",0.0000001,0.0000004,\"complete\",,\r\n" +
                "\"A\",\"2\",0,\"part\",\"N\",,2,2,,,,\"missing\",\"no_material\",\r\n"
        }

        "the totals CSV is exact" {
            bomCsv(sample, totals = true) shouldBe
                "assembly,part_number,name,quantity_total,material,mass_each_kg,mass_total_kg,mass_status," +
                "mass_reason\r\n" +
                "\"A\",\"S\",\"screw\",4,\"Steel\",0.0000001,0.0000004,\"complete\",\r\n" +
                "\"A\",\"N\",,2,,,,\"withheld\",\r\n"
        }

        "large and whole numbers have no exponent either" {
            val mass = BomMass.Known(100.0, 1.0E22)
            val bom =
                BillOfMaterials(
                    listOf(BomAssembly(line("0", BomKind.ASSEMBLY, "A", "a", 1, mass), emptyList(), emptyList(), 0)),
                    emptyList(),
                )
            bomCsv(bom, false) shouldContain ",100,10000000000000000000000,"
        }

        "the JSON is exact" {
            val text = bomJson(sample).toString()
            text shouldContain
                "{\"schema\":\"bill-of-materials/0\",\"assemblies\":[{\"root\":{\"position\":\"0\",\"level\":0," +
                "\"kind\":\"assembly\",\"partNumber\":\"A\",\"name\":\"top\",\"quantity\":1,\"totalQuantity\":1," +
                "\"material\":null,\"massEachKg\":null,\"massTotalKg\":null,\"massStatus\":\"incomplete\"," +
                "\"massReason\":null,\"knownMassTotalKg\":0.5,\"includesOwnBody\":false,\"missing\":[\"mass\"]}," +
                "\"massComplete\":false,\"partsWithoutMass\":1,"
            text shouldContain
                "{\"position\":\"2\",\"level\":0,\"kind\":\"part\",\"partNumber\":\"N\",\"name\":null," +
                "\"quantity\":2,\"totalQuantity\":2,\"material\":null,\"massEachKg\":null,\"massTotalKg\":null," +
                "\"massStatus\":\"missing\",\"massReason\":\"no_material\",\"knownMassTotalKg\":null," +
                "\"includesOwnBody\":false,\"missing\":[\"name\",\"material\",\"mass\"]}"
            text shouldContain "\"unusedParts\":[{\"partNumber\":\"L\",\"name\":\"loose\"}]}"
            text shouldNotContain "NaN"
        }

        "formulas are neutralised, also behind another separator" {
            val cases =
                mapOf(
                    "=1+1" to "\"'=1+1\"",
                    " =1" to "\"' =1\"",
                    "\u00a0=1" to "\"'\u00a0=1\"",
                    "+1" to "\"'+1\"",
                    "-1" to "\"'-1\"",
                    "@x" to "\"'@x\"",
                    "\uFF1D1" to "\"'\uFF1D1\"",
                    "'x" to "\"''x\"",
                    "\t=1" to "\"\uFFFD=1\"",
                    "x;=cmd" to "\"x;'=cmd\"",
                    "x\",=cmd" to "\"x\"\",'=cmd\"",
                    "a; \"=b" to "\"a; \"\"'=b\"",
                    "M-6" to "\"M-6\"",
                    "a \"b\"" to "\"a \"\"b\"\"\"",
                    "a\r\nb" to "\"a\uFFFD\uFFFDb\"",
                    "a\u202eb\u2028c" to "\"a\uFFFDb\uFFFDc\"",
                    "x\uD800y" to "\"x\uFFFDy\"",
                    "\uD83D\uDE00" to "\"\uD83D\uDE00\"",
                    "" to "\"\"",
                )
            for ((input, expected) in cases) {
                withClue(input) { csvText(input) shouldBe expected }
            }
            csvText(null) shouldBe ""
        }

        "a long run of quotes is handled in one pass" {
            csvText(";" + "\"".repeat(200_000)).length shouldBe 400_003
        }
    })
