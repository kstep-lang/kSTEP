package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.SchemaFunctionLibrary
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleSpec
import dev.kstep.express.validation.WhereRuleValidator
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow

/** A schema text with the given `FUNCTION ... END_FUNCTION;` declarations (ADR-0127 tests). */
internal fun functionLibrary(
    vararg functions: String,
    limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
): SchemaFunctionLibrary {
    val source = "SCHEMA fn_test;\n" + functions.joinToString("\n") + "\nEND_SCHEMA;\n"
    return SchemaFunctionLibrary.fromSchema(ExpressSemanticModelBuilder.build(source).schemas.single(), limits)
}

internal fun fnExpr(
    text: String,
    library: SchemaFunctionLibrary?,
    intrinsics: SchemaFunctionIntrinsicSet = SchemaFunctionIntrinsicSet.NONE,
): WhereRuleExpression =
    WhereRuleExpressionBuilder.build(
        ExpressParserFactory.parseExpression(text),
        WhereRuleExpressionBuilder.BuildOptions(
            allowQuery = true,
            schemaFunctionIntrinsics = intrinsics,
            functions = library,
        ),
    )

internal fun fnUnsupported(
    text: String,
    library: SchemaFunctionLibrary?,
): String = shouldThrow<UnsupportedWhereExpressionException> { fnExpr(text, library) }.message.orEmpty()

/** `true` iff the single rule [text] holds for [attributes] (no violation). */
internal fun ruleHolds(
    text: String,
    attributes: Map<String, WhereRuleValue>,
    library: SchemaFunctionLibrary,
): Boolean =
    WhereRuleValidator
        .validate("e", listOf(WhereRuleSpec("WR1", text)), attributes, library)
        .isEmpty()

internal fun intValue(value: Long) = WhereRuleValue.IntegerValue(value)

internal fun intList(
    vararg values: Long,
    kind: AggregateKind = AggregateKind.LIST,
) = WhereRuleValue.ValueAggregate.of(kind, values.map { WhereRuleValue.IntegerValue(it) })
