package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.PartException
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun resource(name: String): String =
    requireNotNull(PartDslScriptTest::class.java.getResourceAsStream("/$name")) { "fixture $name not found" }
        .bufferedReader()
        .use { it.readText() }

private fun rawDefinition(id: String): ProductDefinition {
    val application = applicationContext { application = "configuration control" }.getOrThrow()
    val productCtx =
        productContext {
            name = "engineering"
            frameOfReference = application
            disciplineType = "mechanical"
        }.getOrThrow()
    val definitionCtx =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = application
            lifeCycleStage = "design"
        }.getOrThrow()
    val made =
        product(id) {
            name = id
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation("$id-F") { ofProduct = made }.getOrThrow()
    return productDefinition("$id-D") {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private fun code(block: () -> Unit): String = shouldThrow<PartException> { block() }.code

private fun inPart(block: PartScope.() -> Unit) {
    stepFile(fileName = "x.step") { part("A", "a", block) }
}

private fun runtimeError(script: String): KStepScriptOutcome.RuntimeError =
    KStepScriptHost.eval(script, "part.kstep.kts").shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

private fun inScriptPart(body: String): String =
    """
    stepFile(fileName = "x.step") {
        part("A", "a") {
            $body
        }
    }
    """

/** The script-level behaviour of `part { }` (ADR-0191) that needs no native geometry. */
class PartDslScriptTest :
    StringSpec({
        "a script function part(id, name) keeps working inside stepFile".config(timeout = limit) {
            val outcome = KStepScriptHost.eval(resource("part-collision.kstep.kts"), "part-collision.kstep.kts")
            val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            val root = model.roots.single().shouldBeInstanceOf<ProductDefinition>()
            root.formation.ofProduct.name shouldBe "script function: Collision"
            model.shapes.shouldBeEmpty()
        }

        "a script function part(id) with one argument keeps working inside stepFile".config(timeout = limit) {
            val script =
                resource("part-collision.kstep.kts")
                    .replace("    id: String,\n    name: String,\n", "    id: String,\n")
                    .replace("\$name", "\$id")
                    .replace("part(\"C-1\", \"Collision\")", "part(\"C-1\")")
            val outcome = KStepScriptHost.eval(script, "one.kstep.kts")
            val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            val root = model.roots.single().shouldBeInstanceOf<ProductDefinition>()
            root.formation.ofProduct.name shouldBe "script function: C-1"
        }

        "a top level function with the signature of the member is hidden by the member".config(timeout = limit) {
            val error =
                runtimeError(
                    """
                    fun part(id: String, name: String, block: () -> Unit): Unit = error("script function ran")
                    stepFile(fileName = "x.step") { part("A", "a") { } }
                    """,
                )
            error.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a local function inside stepFile wins over the member".config(timeout = limit) {
            val error =
                runtimeError(
                    """
                    stepFile(fileName = "x.step") {
                        fun part(id: String, name: String, block: () -> Unit): Unit = error("local function ran")
                        part("A", "a") { }
                    }
                    """,
                )
            error.message shouldContain "local function ran"
        }

        "invalid texts are refused with KSTEP-P-010".config(timeout = limit) {
            for ((id, name) in listOf("" to "a", " " to "a", "A\u0007" to "a", "x".repeat(201) to "a")) {
                code { stepFile("x.step") { part(id, name) { } } } shouldBe KStepPartCodes.INVALID_TEXT
            }
            for (name in listOf("", "a\nb", "n".repeat(257))) {
                code { stepFile("x.step") { part("A", name) { } } } shouldBe KStepPartCodes.INVALID_TEXT
            }
            for (feature in listOf("", "a\tb", "f".repeat(129))) {
                code { inPart { feature(feature) { } } } shouldBe KStepPartCodes.INVALID_TEXT
            }
        }

        "the limits themselves are accepted and echoed values are shortened to printable ASCII".config(
            timeout = limit,
        ) {
            code {
                stepFile(
                    "x.step",
                ) { part("x".repeat(200), "n".repeat(256)) { feature("f".repeat(128)) { } } }
            } shouldBe
                KStepPartCodes.MISSING_RESULT
            val error = shouldThrow<PartException> { stepFile("x.step") { part("ä".repeat(300), "a") { } } }
            error.message shouldBe "invalid part id '${"?".repeat(64)}': must be at most 200 characters"
        }

        "a part inside a part is refused with KSTEP-P-012".config(timeout = limit) {
            code { stepFile("x.step") { part("A", "a") { part("B", "b") { } } } } shouldBe KStepPartCodes.NESTED_PART
        }

        "a block without result is refused with KSTEP-P-013".config(timeout = limit) {
            code { inPart { } } shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a scope used after its block is refused with KSTEP-P-016".config(timeout = limit) {
            var leaked: PartScope? = null
            stepFile("x.step") {
                runCatching { part("A", "a") { leaked = this } }
            }
            code { leaked!!.feature { } } shouldBe KStepPartCodes.SCOPE_CLOSED
        }

        "a feature name used twice is refused with KSTEP-P-017".config(timeout = limit) {
            code {
                inPart {
                    feature("hole") { }
                    feature("hole") { }
                }
            } shouldBe KStepPartCodes.DUPLICATE_FEATURE
            code {
                inPart {
                    feature("feature-2") { }
                    feature { }
                }
            } shouldBe KStepPartCodes.DUPLICATE_FEATURE
        }

        "the 257th feature is refused with KSTEP-P-018".config(timeout = limit) {
            var ran = 0
            code { inPart { repeat(257) { feature { ran++ } } } } shouldBe KStepPartCodes.TOO_MANY_FEATURES
            ran shouldBe 256
        }

        "a part number of a raw definition is refused with KSTEP-P-011".config(timeout = limit) {
            val raw = rawDefinition("A")
            var ran = false
            code {
                stepFile("x.step") {
                    root(raw)
                    part("A", "a") { ran = true }
                }
            } shouldBe KStepPartCodes.DUPLICATE_PART
            ran shouldBe false
        }

        "a failing feature keeps the exception class and names the feature".config(timeout = limit) {
            val error = runtimeError(inScriptPart("""feature("drill") { error("boom") }"""))
            error.message shouldBe "feature 'drill' failed: boom"
            error.exceptionClass shouldBe "java.lang.IllegalStateException"
            error.code shouldBe KStepScriptOutcomeCodes.RUNTIME_ERROR
        }

        "an unnamed feature is called by its number and the innermost feature wins".config(timeout = limit) {
            runtimeError(inScriptPart("""feature { error("boom") }""")).message shouldBe
                "feature 'feature-1' failed: boom"
            runtimeError(inScriptPart("""feature("outer") { feature("inner") { error("boom") } }""")).message shouldBe
                "feature 'inner' failed: boom"
        }

        "a getOrThrow failure inside a feature stays ValidationErrors".config(timeout = limit) {
            val script = inScriptPart("""feature("check") { productDefinitionFormation("F-1").getOrThrow() }""")
            val outcome = KStepScriptHost.eval(script, "part.kstep.kts")
            val errors = outcome.shouldBeInstanceOf<KStepScriptOutcome.ValidationErrors>()
            errors.violations.single().message shouldStartWith "feature 'check' failed: "
        }

        "a structured exception inside a feature keeps its code".config(timeout = limit) {
            val dir = Files.createTempDirectory("kstep-part").toFile()
            try {
                val script = inScriptPart("""feature("read") { inputFile("../secret.txt") }""")
                val error =
                    KStepScriptHost
                        .evalRecording(script, "part.kstep.kts", dir)
                        .outcome
                        .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.code shouldBe "KSTEP-S-016"
                error.message shouldStartWith "[KSTEP-S-016] feature 'read' failed: "
                error.exceptionClass shouldBe "dev.kstep.script.ScriptInputException"
            } finally {
                dir.deleteRecursively()
            }
        }

        "a part error reaches the outcome with its code".config(timeout = limit) {
            val error = runtimeError(inScriptPart(""))
            error.code shouldBe KStepPartCodes.MISSING_RESULT
            error.message shouldStartWith "[KSTEP-P-013] "
            error.exceptionClass shouldBe "dev.kstep.script.PartException"
        }

        "a failed part leaves no root, no shape and no reserved part number".config(timeout = limit) {
            val model =
                stepFile("x.step") {
                    runCatching { part("A", "a") { } }
                }
            model.roots.shouldBeEmpty()
            model.shapes.shouldBeEmpty()
            val again =
                stepFile("x.step") {
                    runCatching { part("A", "a") { error("boom") } }
                    root(rawDefinition("A"))
                }
            again.roots shouldHaveSize 1
        }

        "a script without parts may repeat a part number as before".config(timeout = limit) {
            val model =
                stepFile("x.step") {
                    root(rawDefinition("A"))
                    root(rawDefinition("A"))
                }
            model.roots shouldHaveSize 2
        }

        "a script without parts may register one root twice as before".config(timeout = limit) {
            val raw = rawDefinition("A")
            val model =
                stepFile("x.step") {
                    root(raw)
                    root(raw)
                    roots(raw)
                }
            model.roots shouldBe listOf(raw, raw, raw)
        }
    })
