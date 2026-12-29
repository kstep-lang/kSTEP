package dev.kstep.tests

import dev.kstep.script.BomAssembly
import dev.kstep.script.BomMass
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartMass
import dev.kstep.script.PartSummary
import dev.kstep.script.PurchaseInfo
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.billOfMaterials
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

// top: 5 x a, 1 x b, 1 x sub (1 x c). The names of top and a hold a number of the values file.
private fun bomScript() =
    "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" +
        "val d = ${skeletonCall()}.value\n" +
        "val appCtx = applicationContext { application = \"config control\" }.getOrThrow()\n" +
        "val prodCtx = productContext { name = \"e\"; frameOfReference = appCtx; " +
        "disciplineType = \"mechanical\" }.getOrThrow()\n" +
        "val defCtx = productDefinitionContext { name = \"e\"; frameOfReference = appCtx; " +
        "lifeCycleStage = \"design\" }.getOrThrow()\n" +
        "fun pd(number: String, title: String) = productDefinition(number + \"-D\") {\n" +
        "  formation = productDefinitionFormation(number + \"-F\") {\n" +
        "    ofProduct = product(number) { name = title; frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
        "  }.getOrThrow()\n" +
        "  frameOfReference = defCtx\n" +
        "}.getOrThrow()\n" +
        "val top = pd(\"T\", \"top \$d\")\n" +
        "val a = pd(\"A\", \"plate \$d\")\n" +
        "val b = pd(\"B\", \"b\")\n" +
        "val sub = pd(\"S\", \"sub\")\n" +
        "val c = pd(\"C\", \"c\")\n" +
        "var n = 0\n" +
        "fun use(parent: dev.kstep.generated.ap242v1.ProductDefinition, " +
        "child: dev.kstep.generated.ap242v1.ProductDefinition) {\n" +
        "  root(nextAssemblyUsageOccurrence(\"u\" + (++n)) { name = \"u\"; " +
        "relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow())\n" +
        "}\n" +
        "repeat(5) { use(top, a) }\nuse(top, b)\nuse(top, sub)\nuse(sub, c)\n}\n"

private fun summary(
    number: String,
    kg: Double,
) = PartSummary(number, number, emptyList(), null, PartMass.Computed(kg, 1.0))

/** ADR-0212 with ADR-0205: no mass or name that shows a number of a values file. No OCCT. */
class BomWithheldValuesTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-bom-values").toFile().canonicalFile
        File(folder, SKELETON_FILE).writeText(skeletonJson())
        val script = File(folder, "v.kstep.kts").apply { writeText(bomScript()) }
        val values = tempValuesFile()
        val loaded: KStepModel by lazy {
            KStepScriptHost
                .eval(script, standardValues = StandardValueFiles.load(listOf(values.toPath())))
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model
        }

        afterSpec {
            folder.deleteRecursively()
            values.parentFile.deleteRecursively()
        }

        fun bom(vararg parts: PartSummary): BomAssembly =
            billOfMaterials(loaded.copy(parts = parts.toList())).assemblies.single()

        fun BomAssembly.mass(number: String): BomMass = items.first { it.partNumber == number }.mass

        "the name of a raw product with a value is withheld".config(timeout = limit) {
            val result = bom()
            result.root.name shouldBe "top (withheld)"
            result.items.first().name shouldBe "plate (withheld)"
            requireNoValueLeak(result.toString())
        }

        "a mass that equals a value is withheld and enters no sum".config(timeout = limit) {
            val result = bom(summary("A", 73.125), summary("B", 2.0), summary("C", 3.0))
            result.mass("A") shouldBe BomMass.Withheld
            result.mass("B") shouldBe BomMass.Known(2.0, 2.0)
            result.root.mass shouldBe BomMass.Incomplete(5.0)
            result.totals.first { it.partNumber == "A" }.mass shouldBe BomMass.Withheld
            result.partsWithoutMass shouldBe 1
            requireNoValueLeak(result.toString())
        }

        "a total that equals a value withholds the part everywhere".config(timeout = limit) {
            val result = bom(summary("A", 14.625), summary("B", 2.0), summary("C", 3.0))
            result.mass("A") shouldBe BomMass.Withheld
            result.root.mass shouldBe BomMass.Incomplete(5.0)
            requireNoValueLeak(result.toString())
        }

        "a rounded mass that equals a value is withheld".config(timeout = limit) {
            val result = bom(summary("A", 1.0), summary("B", 73.12500001), summary("C", 3.0))
            result.mass("B") shouldBe BomMass.Withheld
            result.root.mass shouldBe BomMass.Incomplete(8.0)
        }

        "a sum that equals a value is withheld and does not reach the parent".config(timeout = limit) {
            val result = bom(summary("A", 1.0), summary("B", 2.0), summary("S", 70.0), summary("C", 3.125))
            result.mass("S") shouldBe BomMass.Withheld
            result.root.mass shouldBe BomMass.Incomplete(7.0)
            requireNoValueLeak(result.toString())
        }

        "an own body that equals a value is withheld".config(timeout = limit) {
            val result = bom(summary("A", 1.0), summary("B", 2.0), summary("S", 73.125), summary("C", 3.0))
            result.mass("S") shouldBe BomMass.Withheld
            result.root.mass shouldBe BomMass.Incomplete(7.0)
            requireNoValueLeak(result.toString())
        }

        "a value in the purchase data is withheld in every field, line and total".config(timeout = limit) {
            val bought = PurchaseInfo("Demo screw 73.125", "Demo Supplier 73.125", "DEMO 73.125")
            val result = bom(summary("A", 1.0).copy(purchased = bought))
            val cleaned =
                PurchaseInfo("Demo screw (withheld)", "Demo Supplier (withheld)", "DEMO (withheld)")
            result.items.first { it.partNumber == "A" }.purchased shouldBe cleaned
            result.totals.first { it.partNumber == "A" }.purchased shouldBe cleaned
            requireNoValueLeak(result.toString())
        }

        "the sum of an incomplete assembly is checked too".config(timeout = limit) {
            val result = bom(summary("A", 1.0), summary("C", 68.125))
            result.root.mass shouldBe BomMass.Withheld
            requireNoValueLeak(result.toString())
        }

        "a declared revision with a value is withheld in the parts list".config(timeout = limit) {
            val revised =
                bomScript()
                    .replace("number + \"-F\"", "if (number == \"A\") \"R \$d\" else number + \"-F\"")
                    .replace("repeat(5) { use(top, a) }", "repeat(5) { use(top, a) }\nrevision(a)")
            val model =
                KStepScriptHost
                    .eval(
                        File(folder, "rev.kstep.kts").apply { writeText(revised) },
                        standardValues = StandardValueFiles.load(listOf(values.toPath())),
                    ).shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
            val assembly = billOfMaterials(model).assemblies.single()
            assembly.items
                .filter { it.partNumber == "A" }
                .map { it.revision }
                .toSet() shouldBe setOf("R (withheld)")
            assembly.totals.single { it.partNumber == "A" }.revision shouldBe "R (withheld)"
        }
    })
