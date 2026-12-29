package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nameAttribute
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartException
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.declaredRevisionOf
import dev.kstep.script.stepFile
import dev.kstep.shape.RevisionStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private val application = applicationContext { application = "configuration control" }.getOrThrow()
private val productCtx =
    productContext {
        name = "engineering"
        frameOfReference = application
        disciplineType = "mechanical"
    }.getOrThrow()
private val definitionCtx =
    productDefinitionContext {
        name = "engineering"
        frameOfReference = application
        lifeCycleStage = "design"
    }.getOrThrow()

private fun formation(
    number: String,
    revision: String,
    text: String? = null,
): ProductDefinitionFormation {
    val part =
        product(number) {
            name = number
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    return productDefinitionFormation(revision) {
        ofProduct = part
        description = text
    }.getOrThrow()
}

private fun definition(
    formation: ProductDefinitionFormation,
    id: String = "D",
): ProductDefinition =
    productDefinition(id) {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()

private fun raw(
    revision: String = "B",
    text: String? = null,
    number: String = "A",
) = definition(formation(number, revision, text))

private fun codeOf(of: ProductDefinition): PartException =
    shouldThrow<PartException> {
        stepFile(fileName = "x.step") {
            root(of)
            revision(of)
        }
    }

/** Revisions of assemblies and raw product definitions (ADR-0234) without native geometry. */
class RawRevisionTest :
    StringSpec({
        "a raw definition gets the id and description of its formation, with and without status"
            .config(timeout = limit) {
                val a = raw("B", "new")
                val b = raw("C", number = "B")
                val model =
                    stepFile(fileName = "x.step") {
                        root(a)
                        root(b)
                        revision(a, RevisionStatus.APPROVED)
                        revision(of = b)
                    }
                model.revisions.map { it.info.id to it.fromPart } shouldBe listOf("B" to false, "C" to false)
                model.revisions
                    .first()
                    .info.description shouldBe "new"
                model.revisions
                    .first()
                    .info.status shouldBe RevisionStatus.APPROVED
                model.declaredRevisionOf(a)!!.info.id shouldBe "B"
                model.declaredRevisionOf(raw("B")) shouldBe null
                model.revisionStatuses.single().productDefinition shouldBe a
            }

        "only a usage, only a name attribute and a root after revision(...) are accepted".config(timeout = limit) {
            val parent = raw("B", number = "P")
            val child = raw("C", number = "Q")
            val usage =
                nextAssemblyUsageOccurrence("U") {
                    name = "U"
                    relatingProductDefinition = parent
                    relatedProductDefinition = child
                }.getOrThrow()
            stepFile(fileName = "x.step") {
                root(usage)
                revision(parent)
                revision(child)
            }.revisions.size shouldBe 2

            val named = raw("B")
            val attribute =
                nameAttribute {
                    attributeValue = "n"
                    namedItem = named
                }.getOrThrow()
            stepFile(fileName = "x.step") {
                root(attribute)
                revision(named)
            }.revisions.size shouldBe 1

            val late = raw("B")
            stepFile(fileName = "x.step") {
                revision(late)
                root(late)
            }.revisions.size shouldBe 1
        }

        "a definition outside the registered structure is KSTEP-P-025".config(timeout = limit) {
            val other = raw("B")
            shouldThrow<PartException> {
                stepFile(fileName = "x.step") { revision(other) }
            }.code shouldBe KStepPartCodes.REVISION_TARGET
            shouldThrow<PartException> {
                stepFile(fileName = "x.step") {
                    root(raw("C", number = "B"))
                    revision(other)
                }
            }.code shouldBe KStepPartCodes.REVISION_TARGET
        }

        "a formation shared by two definitions is KSTEP-P-025, without a revision it is not".config(timeout = limit) {
            val shared = formation("A", "B")
            val first = definition(shared, "D1")
            val second = definition(shared, "D2")
            stepFile(fileName = "x.step") {
                root(first)
                root(second)
            }.revisions.shouldBeEmpty()
            shouldThrow<PartException> {
                stepFile(fileName = "x.step") {
                    root(first)
                    root(second)
                    revision(first)
                }
            }.code shouldBe KStepPartCodes.REVISION_TARGET
        }

        "a second declaration of one formation is KSTEP-P-024".config(timeout = limit) {
            val shared = formation("A", "B")
            shouldThrow<PartException> {
                stepFile(fileName = "x.step") {
                    revision(definition(shared, "D1"))
                    revision(definition(shared, "D2"))
                }
            }.code shouldBe KStepPartCodes.SECOND_REVISION
        }

        "bad ids and descriptions are KSTEP-P-023 and echoed only as printable ASCII".config(timeout = limit) {
            val bad = listOf("", "   ", "a\nb", "a\u0000b", "a\u202eb", "a\u2028b", "a\ud800b", "A-F")
            for (value in bad) {
                withClue(value.map { it.code }) {
                    val failure = codeOf(raw(value))
                    failure.code shouldBe KStepPartCodes.INVALID_REVISION
                    failure.message!!.all { it in ' '..'~' } shouldBe true
                }
            }
            for (value in bad.dropLast(1)) {
                withClue(value.map { it.code }) {
                    codeOf(raw("B", value)).code shouldBe KStepPartCodes.INVALID_REVISION
                }
            }
            codeOf(raw("n".repeat(65))).code shouldBe KStepPartCodes.INVALID_REVISION
            codeOf(raw("B", "n".repeat(257))).code shouldBe KStepPartCodes.INVALID_REVISION
            stepFile(fileName = "x.step") {
                val of = raw("n".repeat(64), "n".repeat(256))
                root(of)
                revision(of)
            }.revisions.size shouldBe 1
            // the placeholder of another product is a normal id
            stepFile(fileName = "x.step") {
                val of = raw("B-F")
                root(of)
                revision(of)
            }.revisions.size shouldBe 1
        }

        "inside a part block revision(of = ...) reaches the builder".config(timeout = limit) {
            val other = raw("B", number = "Z")
            var seen = 0
            shouldThrow<PartException> {
                stepFile(fileName = "x.step") {
                    root(other)
                    part("A", "a") {
                        revision(of = other)
                        seen++
                        revision(of = other)
                    }
                }
            }.code shouldBe KStepPartCodes.SECOND_REVISION
            seen shouldBe 1
        }

        "a long chain of usages is walked flat and accepted".config(timeout = limit) {
            val definitions = (0..80).map { raw("B", number = "N$it") }
            val usages =
                definitions.zipWithNext().mapIndexed { i, (parent, child) ->
                    nextAssemblyUsageOccurrence("U$i") {
                        name = "U$i"
                        relatingProductDefinition = parent
                        relatedProductDefinition = child
                    }.getOrThrow()
                }
            // usages do not nest, so the walk stays flat: this is accepted
            stepFile(fileName = "x.step") {
                usages.forEach { root(it) }
                revision(definitions.first())
            }.revisions.size shouldBe 1
        }

        "a withheld value is withheld in the declared revision of an assembly".config(timeout = limit) {
            val workDir = Files.createTempDirectory("kstep-raw-revision").toFile().canonicalFile
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val values = tempValuesFile()
            try {
                val script =
                    """
                    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
                    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "m" }
                        .getOrThrow()
                    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "d" }
                        .getOrThrow()
                    stepFile(fileName = "v.step") {
                    """.trimIndent() + "\n" + standards(SKELETON_USE) + "\n" +
                        "val d = ${skeletonCall()}.value\n" +
                        "val p = product(\"A\") { name = \"a\"; frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
                        "val f = productDefinitionFormation(\"R \$d\") { ofProduct = p; description = \"hole \$d\" }" +
                        ".getOrThrow()\n" +
                        "val a = productDefinition(\"A-D\") { formation = f; frameOfReference = defCtx }\n" +
                        ".getOrThrow()\n" +
                        "root(a)\nrevision(a)\n}\n"
                val outcome =
                    KStepScriptHost.eval(
                        File(workDir, "withheld.kstep.kts").apply { writeText(script) },
                        standardValues = StandardValueFiles.load(listOf(values.toPath())),
                    )
                val info =
                    outcome
                        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                        .model.revisions
                        .single()
                        .info
                info.id shouldBe "R (withheld)"
                info.description shouldBe "hole (withheld)"
            } finally {
                values.parentFile.deleteRecursively()
                workDir.deleteRecursively()
            }
        }
    })
