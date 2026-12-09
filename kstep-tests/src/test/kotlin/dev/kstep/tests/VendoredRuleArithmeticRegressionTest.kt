package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.semantic.ExpressDerivedAttribute
import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.express.semantic.InheritanceResolver
import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.SchemaFunctionLibrary
import dev.kstep.express.validation.SchemaRulePreparer
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

private sealed interface Outcome {
    data class Built(
        val expression: WhereRuleExpression,
    ) : Outcome

    data class Rejected(
        val message: String,
    ) : Outcome
}

private fun outcome(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions,
): Outcome =
    try {
        Outcome.Built(WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options))
    } catch (e: UnsupportedWhereExpressionException) {
        Outcome.Rejected(e.message.orEmpty())
    }

private fun resource(path: String): String =
    requireNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(path)) { "missing $path" }
        .bufferedReader()
        .use { it.readText() }

/**
 * ADR-0131: switching the allowArithmetic opt-in on must change nothing for the vendored schemas -- no
 * vendored WHERE rule or DERIVE initializer uses arithmetic or indexing, so every verdict stays the same.
 */
class VendoredRuleArithmeticRegressionTest :
    StringSpec({
        val schemas =
            mapOf(
                "ap242-v1-entities.exp" to resource("dev/kstep/express/codegen/ap242-v1-entities.exp"),
                "ap242-subset.exp" to resource("ap242-subset.exp"),
                "derive-codegen-fixture.exp" to File("src/test/express/derive-codegen-fixture.exp").readText(),
            )

        for ((name, source) in schemas) {
            "WHERE rules of $name build identically with and without allowArithmetic" {
                val schema = ExpressSemanticModelBuilder.build(source).schemas.single()
                val library = SchemaFunctionLibrary.fromSchema(schema)
                var checked = 0
                for (entity in schema.entities) {
                    for (rule in entity.whereRules) {
                        for (graph in listOf(false, true)) {
                            val intrinsics =
                                if (graph) SchemaFunctionIntrinsicSet.AP242 else SchemaFunctionIntrinsicSet.NONE
                            val base =
                                WhereRuleExpressionBuilder.BuildOptions(
                                    allowInstanceGraphFunctions = graph,
                                    schemaFunctionIntrinsics = intrinsics,
                                    allowQuery = true,
                                    functions = library,
                                )
                            outcome(rule.expressionText, base.copy(allowArithmetic = true)) shouldBe
                                outcome(rule.expressionText, base)
                        }
                        checked++
                    }
                }
                if (checked == 0) println("note: $name has no WHERE rules")
            }

            "DERIVE initializers of $name build identically with and without allowArithmetic" {
                val schema = ExpressSemanticModelBuilder.build(source).schemas.single()
                for (entity in schema.entities) {
                    for (derived in entity.derivedAttributes) {
                        val text =
                            when (derived) {
                                is ExpressDerivedAttribute.Explicit -> derived.expressionText
                                is ExpressDerivedAttribute.Redeclared -> derived.expressionText
                            }
                        val base = WhereRuleExpressionBuilder.BuildOptions(allowGroupQualifiedSelf = true)
                        outcome(text, base.copy(allowArithmetic = true)) shouldBe outcome(text, base)
                    }
                }
            }
        }

        "AP242 V1 prepares the same number of rules as before the change" {
            val schema = ExpressSemanticModelBuilder.build(schemas.getValue("ap242-v1-entities.exp")).schemas.single()
            val resolved = InheritanceResolver.resolve(schema)
            val prepared = SchemaRulePreparer.prepareAll(resolved.values, SchemaFunctionIntrinsicSet.AP242, "ap242")
            prepared.keys.shouldNotBeEmpty()
            prepared.size shouldBe EXPECTED_AP242_PREPARED_RULES
        }
    })

private const val EXPECTED_AP242_PREPARED_RULES = 8
