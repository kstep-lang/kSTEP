package dev.kstep.preview

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.script.DeclaredRevision
import dev.kstep.script.KStepModel
import dev.kstep.script.RevisionInfo
import dev.kstep.shape.ChangeOrder
import dev.kstep.shape.ChangeRequest
import dev.kstep.shape.ChangeRequester
import dev.kstep.shape.ConfigurationItem
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.ProductConcept
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionSequence
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.RevisionStatusAssignment
import dev.kstep.shape.UsageEffectivity
import dev.kstep.step21.Part21Header
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.LocalDate

private val appCtx = applicationContext { application = "config control" }.getOrThrow()
private val prodCtx =
    productContext {
        name = "e"
        frameOfReference = appCtx
        disciplineType = "m"
    }.getOrThrow()
private val defCtx =
    productDefinitionContext {
        name = "e"
        frameOfReference = appCtx
        lifeCycleStage = "d"
    }.getOrThrow()

private fun formationOf(
    productId: String,
    productName: String = productId,
    formationId: String = "$productId-F",
): ProductDefinitionFormation {
    val owner =
        product(productId) {
            name = productName
            frameOfReference = setOf(prodCtx)
        }.getOrThrow()
    return productDefinitionFormation(formationId) { ofProduct = owner }.getOrThrow()
}

private fun definitionOf(
    formation: ProductDefinitionFormation,
    id: String = "D",
): ProductDefinition =
    productDefinition(id) {
        this.formation = formation
        frameOfReference = defCtx
    }.getOrThrow()

private fun pd(
    productId: String,
    productName: String = productId,
): ProductDefinition = definitionOf(formationOf(productId, productName), "$productId-D")

private fun usage(
    id: String,
    parent: ProductDefinition,
    child: ProductDefinition,
) = nextAssemblyUsageOccurrence(id) {
    name = id
    relatingProductDefinition = parent
    relatedProductDefinition = child
}.getOrThrow()

private fun model(
    roots: List<Any> = emptyList(),
    revisions: List<DeclaredRevision> = emptyList(),
    statuses: List<RevisionStatusAssignment> = emptyList(),
    sequences: List<RevisionSequence> = emptyList(),
    effectivities: List<UsageEffectivity> = emptyList(),
    configurations: List<ConfigurationItem> = emptyList(),
    requests: List<ChangeRequest> = emptyList(),
    orders: List<ChangeOrder> = emptyList(),
) = KStepModel(
    header = Part21Header("c.step", "2026-01-01T00:00:00", listOf("AUTOMOTIVE_DESIGN")),
    roots = roots,
    violations = emptyList(),
    revisions = revisions,
    revisionStatuses = statuses,
    revisionSequences = sequences,
    usageEffectivities = effectivities,
    configurations = configurations,
    changeRequests = requests,
    changeOrders = orders,
)

private fun revisionOf(
    definition: ProductDefinition,
    id: String,
    description: String? = null,
) = DeclaredRevision(definition, RevisionInfo(id, description), fromPart = true)

private const val PLAIN_SCRIPT =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "m" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "d" }.getOrThrow()
    fun pd(id: String) = productDefinition(id + "-D") {
        formation = productDefinitionFormation("B") {
            ofProduct = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        }.getOrThrow()
        frameOfReference = defCtx
    }.getOrThrow()
    stepFile(fileName = "x.step", timestamp = "2026-01-01T00:00:00Z") {
        val top = pd("TOP")
        root(nextAssemblyUsageOccurrence("U1") { name = "u"; relatingProductDefinition = top; relatedProductDefinition = pd("LEAF") }.getOrThrow())
        CALLS
    }
    """

private fun rendered(
    calls: String,
    include: Boolean = true,
): PreviewOutcome.Rendered =
    PreviewRenderer
        .render(
            PreviewRequest(
                PreviewSource.InlineScript(PLAIN_SCRIPT.replace("CALLS", calls), "c.kstep.kts"),
                includeConfiguration = include,
            ),
        ).shouldBeInstanceOf<PreviewOutcome.Rendered>()

private fun data(model: KStepModel): PreviewConfiguration.Data =
    projectConfiguration(model).shouldBeInstanceOf<PreviewConfiguration.Data>()

class ConfigurationProjectionTest :
    StringSpec({
        "nothing declared is None, also with a product structure" {
            projectConfiguration(model(roots = listOf(usage("U1", pd("A"), pd("B"))))) shouldBe
                PreviewConfiguration.None
        }

        "two formations of one product keep their own revisions, two definitions of one formation share it" {
            val a = formationOf("P1", formationId = "P1-A")
            val b = formationOf("P1", formationId = "P1-B")
            val first = definitionOf(a, "D1")
            val second = definitionOf(a, "D2")
            val other = definitionOf(b, "D3")
            val top = pd("TOP")
            val data =
                data(
                    model(
                        revisions = listOf(revisionOf(first, "A"), revisionOf(other, "B")),
                        effectivities =
                            listOf(
                                UsageEffectivity(usage("U1", top, second), "E1"),
                                UsageEffectivity(usage("U2", top, other), "E2"),
                            ),
                    ),
                )
            data.items.entries.map { it.target.revision } shouldBe listOf("A", "B")
            data.usages.entries.map { it.child.revision } shouldBe listOf("A", "B")
            data.usages.entries[0]
                .child.ref shouldBe
                data.items.entries[0]
                    .target.ref
            data.usages.entries[1]
                .child.ref shouldBe
                data.items.entries[1]
                    .target.ref
            data.usages.entries[0]
                .assembly.revision
                .shouldBeNull()
        }

        "status, approver, date and earlier revisions of one formation become one item" {
            val part = pd("P1", "bracket")
            val approver = RevisionApprover("al", "ACME", "quality", "Lovelace", "Ada")
            val data =
                data(
                    model(
                        revisions = listOf(revisionOf(part, "B", "wider")),
                        statuses =
                            listOf(
                                RevisionStatusAssignment(
                                    part,
                                    RevisionStatus.APPROVED,
                                    approver,
                                    LocalDate.of(2026, 3, 1),
                                ),
                            ),
                        sequences = listOf(RevisionSequence(part, listOf(EarlierRevision("A", "first")))),
                    ),
                )
            val item = data.items.entries.single()
            item.target.name shouldBe "bracket"
            item.target.productId shouldBe "P1"
            item.description shouldBe "wider"
            item.status shouldBe "approved"
            item.approver!!.lastName shouldBe "Lovelace"
            item.approver!!.role shouldBe "quality"
            item.approvalDate shouldBe "2026-03-01"
            item.earlier.entries.map { it.id to it.description } shouldBe listOf("A" to "first")
        }

        "an assembly with an effectivity only has a usage and no item" {
            val data =
                data(
                    model(
                        effectivities =
                            listOf(
                                UsageEffectivity(
                                    usage("U1", pd("A"), pd("B")),
                                    "E1",
                                    EffectivityRange.SerialNumbers("100", "200"),
                                ),
                            ),
                    ),
                )
            data.items.total shouldBe 0
            val entry = data.usages.entries.single()
            entry.usageId shouldBe "U1"
            entry.effectivityId shouldBe "E1"
            entry.range.shouldBeInstanceOf<ConfigurationRange.Serial>().to shouldBe "200"
            data.productIds.entries shouldBe listOf("A", "B")
        }

        // an empty product id is refused by the builder, so a missing id cannot be built here
        "duplicate product ids are listed once" {
            val data =
                data(
                    model(
                        revisions = listOf(revisionOf(pd("X"), "A"), revisionOf(pd("X"), "B")),
                        roots = listOf(pd("X")),
                    ),
                )
            data.items.total shouldBe 2
            data.productIds.entries shouldBe listOf("X")
        }

        "every list and sub list is cut with the full total, a reference to a cut item keeps its revision" {
            val parts = (0 until 250).map { pd("P$it") }
            val top = pd("TOP")
            val concept = ProductConcept("PC", "family", "industrial")
            val requests = (0 until 110).map { ChangeRequest("CR-$it", "d", parts.take(60)) }
            val data =
                data(
                    model(
                        revisions = parts.map { revisionOf(it, "R") },
                        sequences = listOf(RevisionSequence(parts[0], (0 until 60).map { EarlierRevision("e$it") })),
                        effectivities = parts.map { UsageEffectivity(usage("U-${it.id}", top, it), "E") },
                        configurations =
                            (0 until 110).map {
                                ConfigurationItem(
                                    concept,
                                    "CI-$it",
                                    "n",
                                    parts.takeLast(60),
                                )
                            },
                        requests = requests,
                        orders = (0 until 110).map { ChangeOrder("CO-$it", requests.take(60)) },
                    ),
                )
            data.items.entries.size to data.items.total shouldBe (200 to 250)
            data.usages.entries.size to data.usages.total shouldBe (200 to 250)
            data.configurations.entries.size to data.configurations.total shouldBe (100 to 110)
            data.requests.entries.size to data.requests.total shouldBe (100 to 110)
            data.orders.entries.size to data.orders.total shouldBe (100 to 110)
            data.productIds.entries.size to data.productIds.total shouldBe (200 to 251)
            data.items.entries[0]
                .earlier.entries.size shouldBe 50
            data.items.entries[0]
                .earlier.total shouldBe 60
            val designs = data.configurations.entries[0].designs
            designs.entries.size to designs.total shouldBe (50 to 60)
            // part 249 is beyond the cut of the items
            designs.entries.last().revision shouldBe "R"
            data.requests.entries[0]
                .revisions.total shouldBe 60
            data.orders.entries[0]
                .requests.entries.size shouldBe 50
        }

        "bidi, line breaks and lone surrogates are replaced, a cut never splits a pair" {
            val long = "x".repeat(255) + "\uD83D\uDE00"
            val data =
                data(
                    model(
                        revisions =
                            listOf(
                                revisionOf(pd("P1", "a\u202Eb\nc\uD800d\u2028e\uE000"), "A", long),
                            ),
                    ),
                )
            val item = data.items.entries.single()
            item.target.name shouldBe "a\uFFFDb\uFFFDc\uFFFDd\uFFFDe\uFFFD"
            item.description shouldBe "x".repeat(255)
        }

        "a script without geometry is projected only when asked for" {
            val summary = rendered("revision(top, status = RevisionStatus.APPROVED)")
            summary.contentKind shouldBe PreviewContentKind.SUMMARY
            val data = summary.configuration.shouldBeInstanceOf<PreviewConfiguration.Data>()
            data.items.entries
                .single()
                .status shouldBe "approved"
            data.items.entries
                .single()
                .target.revision shouldBe "B"
            data.productIds.entries shouldBe listOf("TOP", "LEAF")
            rendered("revision(top)", include = false).configuration.shouldBeNull()
            rendered("").configuration shouldBe PreviewConfiguration.None
        }

        "a failing projection is Failed and nothing else" {
            val broken =
                object : AbstractList<ConfigurationItem>() {
                    override val size: Int = 1

                    override fun get(index: Int): ConfigurationItem = error("boom")
                }
            projectConfiguration(model(configurations = broken)) shouldBe PreviewConfiguration.Failed
        }

        "no toString shows a value" {
            val part = pd("P-SECRET", "secretname")
            val configuration =
                data(
                    model(
                        revisions = listOf(revisionOf(part, "REV-SECRET")),
                        statuses =
                            listOf(
                                RevisionStatusAssignment(
                                    part,
                                    RevisionStatus.APPROVED,
                                    RevisionApprover("pid-secret", "org-secret", "role-secret", "Secretlast"),
                                ),
                            ),
                        requests =
                            listOf(
                                ChangeRequest("CR", "d", listOf(part), ChangeRequester("pid-secret", "org-secret")),
                            ),
                    ),
                )
            val item = configuration.items.entries[0]
            val request = configuration.requests.entries[0]
            val all =
                listOf(
                    configuration,
                    configuration.items,
                    item,
                    item.target,
                    item.approver,
                    request,
                    request.requester,
                    configuration.productIds,
                ).joinToString()
            all shouldNotContain "ecret"
        }
    })
