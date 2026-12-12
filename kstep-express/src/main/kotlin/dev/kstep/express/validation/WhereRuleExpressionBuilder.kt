package dev.kstep.express.validation

import dev.kstep.express.grammar.ExpressParser

/**
 * Walks the ANTLR `expression` parse tree (as produced by
 * `dev.kstep.express.ExpressParserFactory.parseExpression`, re-parsing the verbatim WHERE-rule
 * text `dev.kstep.express.semantic.ExpressSemanticModelBuilder` already extracted once) into a
 * [WhereRuleExpression] — the AST of the small, supported subset. Throws
 * [UnsupportedWhereExpressionException] for anything outside that subset instead of silently
 * mis-modeling it.
 *
 * The full EXPRESS `expression` grammar is far richer than what real WHERE rules need
 * (arithmetic, aggregates, function calls, entity construction, `QUERY`...); this builder
 * recognizes exactly the supported subset and rejects everything else by construction —
 * every branch not explicitly handled falls through to a named [UnsupportedWhereExpressionException].
 *
 * Recursion here is *indirect*: `buildExpression` -> `buildSimpleExpression` -> `buildTerm`
 * -> `buildFactor` -> `buildSimpleFactor` -> `buildSimpleFactorExpression` -> back to
 * `buildExpression` (via a parenthesized sub-expression), six non-recursive-looking hops
 * before the cycle closes. `depth` is threaded explicitly through every one of those hops
 * (not a self-resetting default parameter, which would only work if every hop remembered to
 * forward it) so a pathologically deep, but syntactically valid, WHERE-rule expression (e.g.
 * many nested parens) cannot exhaust the JVM stack walking the tree — mirroring the
 * `MAX_TYPE_NESTING_DEPTH` guard in `ExpressSemanticModelBuilder`.
 */
object WhereRuleExpressionBuilder {
    private const val MAX_EXPRESSION_NESTING_DEPTH = 128
    private const val MAX_CHAIN_QUALIFIERS = 16

    /**
     * Opt-in extensions of the supported subset. The default keeps the WHERE-rule behaviour
     * unchanged; DERIVE initializers (evaluator and codegen, ADR-0021) enable
     * [allowGroupQualifiedSelf] so `SELF\entity.attr` becomes a
     * [WhereRuleExpression.QualifiedSelfAttribute]. WHERE rules over a whole population
     * enable [allowInstanceGraphFunctions] (ADR-0022) so `SIZEOF(USEDIN(SELF, '<role>'))`
     * becomes a [WhereRuleExpression.SizeOf] of a [WhereRuleExpression.UsedIn]; without it
     * both functions stay unsupported, exactly as before. [allowQuery] (ADR-0126) enables
     * `QUERY(v <* source | condition)` and `SIZEOF(QUERY(...))`; only [WhereRuleValidator] sets it,
     * DERIVE initializers (evaluator and codegen) never do.
     */
    data class BuildOptions(
        val allowGroupQualifiedSelf: Boolean = false,
        val allowInstanceGraphFunctions: Boolean = false,
        /**
         * Recognise the fixed AP242 schema functions (ADR-0023): `get_name_value(SELF)` and siblings
         * and the exact `acyclic_product_definition_relationship(SELF, [...], '...')` form.
         */
        val schemaFunctionIntrinsics: SchemaFunctionIntrinsicSet = SchemaFunctionIntrinsicSet.NONE,
        /** Recognise `QUERY(variable <* source | condition)` over `SELF.attr`, an outer QUERY variable or `USEDIN` (ADR-0126). */
        val allowQuery: Boolean = false,
        /**
         * Recognise calls of the user-declared `FUNCTION`s of this library, and `TRUE`/`FALSE` (ADR-0127).
         * Only [WhereRuleValidator] and [SchemaRulePreparer] pass one; DERIVE initializers never do.
         */
        val functions: SchemaFunctionLibrary? = null,
        /**
         * `+ - * / DIV MOD **`, unary `+`/`-` on any operand, single-index `a[i]` and `SIZEOF` over an
         * aggregate value (ADR-0131). Set by [WhereRuleValidator] (both paths) and [SchemaFunctionLibrary];
         * DERIVE initializers and the code generator never set it.
         */
        val allowArithmetic: Boolean = false,
    )

    fun build(
        tree: ExpressParser.ExpressionContext,
        options: BuildOptions = BuildOptions(),
    ): WhereRuleExpression {
        val calls = LinkedHashSet<UserFunction>()
        val result = Walker(options, emptyList(), null, calls).buildExpression(tree, 0)
        // Fail while preparing, never half-way through an evaluation: every function the expression can
        // reach, directly or transitively, must be inside the supported FUNCTION subset.
        if (calls.isNotEmpty()) options.functions?.requireCompiled(calls)
        return result
    }

    /** Builds one expression of a function body in lexical [scope]; the callees are collected into [calls]. */
    internal fun buildFunctionExpression(
        tree: ExpressParser.ExpressionContext,
        options: BuildOptions,
        scope: FunctionScope,
        calls: MutableSet<UserFunction>,
    ): WhereRuleExpression = Walker(options, emptyList(), scope, calls).buildExpression(tree, 0)

    /** Builds a `numericExpression`/`simpleExpression` (REPEAT bounds, ADR-0128) in lexical [scope]. */
    internal fun buildFunctionSimpleExpression(
        tree: ExpressParser.SimpleExpressionContext,
        options: BuildOptions,
        scope: FunctionScope,
        calls: MutableSet<UserFunction>,
    ): WhereRuleExpression = Walker(options, emptyList(), scope, calls).buildSimpleExpressionPublic(tree)

    private fun checkDepth(depth: Int) {
        if (depth > MAX_EXPRESSION_NESTING_DEPTH) {
            throw UnsupportedWhereExpressionException(
                "expression nesting exceeds $MAX_EXPRESSION_NESTING_DEPTH levels",
            )
        }
    }

    private const val MAX_LISTED_FUNCTIONS = 10
    private const val MAX_LITERAL_ELEMENTS = 1_000
    private val AGGREGATE_ARITHMETIC =
        setOf(ArithmeticOperator.ADD, ArithmeticOperator.SUBTRACT, ArithmeticOperator.MULTIPLY)

    private fun unsupported2(message: String): Nothing = throw UnsupportedWhereExpressionException(message)

    private fun unsupported(construct: String): Nothing =
        throw UnsupportedWhereExpressionException(
            "expression uses '$construct', which is outside the supported subset " +
                "(comparisons, SELF.attribute references, AND/OR/NOT, string/integer/real literals, " +
                "EXISTS(<attribute>), and behind opt-ins SIZEOF(USEDIN(...)), QUERY, arithmetic and LIST indexing)",
        )

    private class Walker(
        private val options: BuildOptions,
        // Lower-case names of the enclosing QUERY variables, outermost first; the innermost binding wins.
        private val scope: List<String> = emptyList(),
        // Non-null while building a FUNCTION body (ADR-0127): lexical scoping, no SELF, no attributes.
        private val function: FunctionScope? = null,
        // The user functions called by the expression being built (shared by all walkers of one build).
        private val calls: MutableSet<UserFunction> = LinkedHashSet(),
    ) {
        // expression : simpleExpression (relOpExtended simpleExpression)? — the grammar permits
        // at most one comparison per `expression`; `a > 0 AND b < 1` is not legal EXPRESS without
        // parenthesizing each comparison (`(a > 0) AND (b < 1)`), so AND/OR/NOT combinators are
        // only ever reached here through buildSimpleExpression/buildTerm/buildUnary on
        // parenthesized sub-expressions, never by looping at this level.
        fun buildSimpleExpressionPublic(ctx: ExpressParser.SimpleExpressionContext): WhereRuleExpression =
            buildSimpleExpression(ctx, 0)

        fun buildExpression(
            ctx: ExpressParser.ExpressionContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val simpleExpressions = ctx.simpleExpression()
            val relOpExtended = ctx.relOpExtended()
            if (relOpExtended == null) {
                return buildSimpleExpression(simpleExpressions[0], depth + 1)
            }
            if (relOpExtended.IN() != null) {
                if (!options.allowArithmetic) unsupported("IN")
                val element = buildSimpleExpression(simpleExpressions[0], depth + 1)
                val aggregate = buildSimpleExpression(simpleExpressions[1], depth + 1)
                return WhereRuleExpression.Membership(element, aggregate, evaluationLimits())
            }
            if (relOpExtended.LIKE() != null) unsupported("LIKE")
            val relOp = relOpExtended.relOp() ?: unsupported(relOpExtended.text)
            val operator = mapRelOp(relOp)
            val left = buildSimpleExpression(simpleExpressions[0], depth + 1)
            val right = buildSimpleExpression(simpleExpressions[1], depth + 1)
            val comparison = WhereRuleExpression.Comparison(operator, left, right)
            // ADR-0146/0151: `<=`/`>=`/`=`/`<>` on aggregates only where arithmetic is allowed; equality of the node is unchanged.
            return if (options.allowArithmetic) comparison.withAggregateOperators(evaluationLimits()) else comparison
        }

        private fun evaluationLimits(): FunctionEvaluationLimits =
            options.functions?.limits ?: FunctionEvaluationLimits()

        // relOp's eight alternatives are all distinct anonymous-token spellings on a single-token
        // rule (never shared with another operator category the way AND/OR/XOR are), so matching
        // on `.text` here — unlike addLikeOp/multiplicationLikeOp/unaryOp below — carries none of
        // the arithmetic-operator ambiguity risk.
        private fun mapRelOp(ctx: ExpressParser.RelOpContext): ComparisonOperator =
            when (ctx.text) {
                "<" -> ComparisonOperator.LESS_THAN
                "<=" -> ComparisonOperator.LESS_THAN_OR_EQUAL
                ">" -> ComparisonOperator.GREATER_THAN
                ">=" -> ComparisonOperator.GREATER_THAN_OR_EQUAL
                "=" -> ComparisonOperator.EQUAL
                "<>" -> ComparisonOperator.NOT_EQUAL
                else -> unsupported("instance-equality operator '${ctx.text}'")
            }

        // simpleExpression : term (addLikeOp term)* — addLikeOp shares its grammar slot with
        // arithmetic '+'/'-', so OR/XOR are disambiguated via the typed OR()/XOR() accessors,
        // never via `.text` (which '+'/'-' have no named accessor to compare against anyway).
        private fun buildSimpleExpression(
            ctx: ExpressParser.SimpleExpressionContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val terms = ctx.term()
            val addLikeOps = ctx.addLikeOp()
            var result = buildTerm(terms[0], depth + 1)
            for (i in addLikeOps.indices) {
                val opCtx = addLikeOps[i]
                val rhs = buildTerm(terms[i + 1], depth + 1)
                result =
                    when {
                        opCtx.OR() != null -> WhereRuleExpression.Or(result, rhs)
                        opCtx.XOR() != null -> unsupported("XOR")
                        // OR and XOR were handled via their typed accessors above, so the text here is '+' or '-'.
                        options.allowArithmetic -> {
                            checkDepth(depth + i + 1)
                            val operator =
                                if (opCtx.text == "+") ArithmeticOperator.ADD else ArithmeticOperator.SUBTRACT
                            WhereRuleExpression.Arithmetic(
                                operator,
                                result,
                                rhs,
                                options.functions?.limits ?: FunctionEvaluationLimits(),
                            )
                        }
                        else -> unsupported("arithmetic operator '${opCtx.text}'")
                    }
            }
            return result
        }

        // term : factor (multiplicationLikeOp factor)* — multiplicationLikeOp shares its slot
        // with arithmetic '*'/'/'/'||', so AND is disambiguated via the typed AND() accessor.
        private fun buildTerm(
            ctx: ExpressParser.TermContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val factors = ctx.factor()
            val mulLikeOps = ctx.multiplicationLikeOp()
            var result = buildFactor(factors[0], depth + 1)
            for (i in mulLikeOps.indices) {
                val opCtx = mulLikeOps[i]
                val rhs = buildFactor(factors[i + 1], depth + 1)
                result =
                    when {
                        opCtx.AND() != null -> WhereRuleExpression.And(result, rhs)
                        opCtx.DIV() != null ->
                            arithmetic(
                                ArithmeticOperator.INTEGER_DIVIDE,
                                "DIV",
                                result,
                                rhs,
                                depth + i,
                            )
                        opCtx.MOD() != null -> arithmetic(ArithmeticOperator.MODULO, "MOD", result, rhs, depth + i)
                        // AND/DIV/MOD were handled via their typed accessors above: '*', '/' or '||' remain.
                        opCtx.text == "*" -> arithmetic(ArithmeticOperator.MULTIPLY, "*", result, rhs, depth + i)
                        opCtx.text == "/" -> arithmetic(ArithmeticOperator.REAL_DIVIDE, "/", result, rhs, depth + i)
                        opCtx.text == "||" -> unsupported("complex entity instance construction '||'")
                        else -> unsupported("operator '${opCtx.text}'")
                    }
            }
            return result
        }

        // Opt-in binary arithmetic; without allowArithmetic the operator stays unsupported, as before.
        private fun arithmetic(
            operator: ArithmeticOperator,
            symbol: String,
            left: WhereRuleExpression,
            right: WhereRuleExpression,
            depth: Int,
        ): WhereRuleExpression {
            if (!options.allowArithmetic) {
                unsupported(
                    if (symbol == "DIV" ||
                        symbol == "MOD"
                    ) {
                        symbol
                    } else {
                        "operator '$symbol'"
                    },
                )
            }
            checkDepth(depth + 1)
            return WhereRuleExpression.Arithmetic(
                operator,
                left,
                right,
                options.functions?.limits ?: FunctionEvaluationLimits(),
            )
        }

        // factor : simpleFactor ('**' simpleFactor)? — exponentiation is evaluable only with allowArithmetic
        // (ADR-0131). The grammar binds a unary minus to the simpleFactor, so `-2 ** 2` is `(-2) ** 2` = 4.
        private fun buildFactor(
            ctx: ExpressParser.FactorContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val simpleFactors = ctx.simpleFactor()
            val base = buildSimpleFactor(simpleFactors[0], depth + 1)
            if (simpleFactors.size > 1) {
                if (!options.allowArithmetic) unsupported("exponentiation operator '**'")
                val exponent = buildSimpleFactor(simpleFactors[1], depth + 1)
                return WhereRuleExpression.Arithmetic(ArithmeticOperator.POWER, base, exponent)
            }
            return base
        }

        private fun buildSimpleFactor(
            ctx: ExpressParser.SimpleFactorContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            ctx.enumerationReference()?.let { return buildEnumerationReference(it) }
            ctx.simpleFactorExpression()?.let { return buildSimpleFactorExpression(it, depth + 1) }
            ctx.simpleFactorUnaryExpression()?.let { return buildUnary(it, depth + 1) }
            ctx.aggregateInitializer()?.let {
                if (!options.allowArithmetic) unsupported("aggregate initializer '[...]'")
                return buildAggregateLiteral(it, depth + 1)
            }
            ctx.entityConstructor()?.let { constructor -> return buildConstructorOrCall(constructor, depth + 1) }
            if (ctx.interval() != null) unsupported("interval expression '{...}'")
            ctx.queryExpression()?.let {
                if (options.allowQuery) return buildQuery(it, depth + 1)
                unsupported("QUERY expression")
            }
            error("simpleFactor matched none of its seven alternatives — grammar/generated-code mismatch")
        }

        // `[e1, e2 : n, ...]` (ADR-0141). Hostile source: bounded element count, nested expressions depth-checked.
        private fun buildAggregateLiteral(
            ctx: ExpressParser.AggregateInitializerContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val entries = ctx.element()
            if (entries.size > MAX_LITERAL_ELEMENTS) {
                unsupported2("aggregate literal with more than $MAX_LITERAL_ELEMENTS elements")
            }
            val elements =
                entries.map { element ->
                    val value = buildExpression(element.expression(), depth + 1)
                    val repetition =
                        element.repetition()?.let {
                            buildSimpleExpression(it.numericExpression().simpleExpression(), depth + 1)
                        }
                    WhereRuleExpression.LiteralElement(value, repetition)
                }
            return WhereRuleExpression.AggregateLiteral(
                elements,
                options.functions?.limits ?: FunctionEvaluationLimits(),
            )
        }

        // `name(args)` parses as entityConstructor. Precedence (ADR-0127): a fixed AP242 intrinsic always wins
        // (a schema declaration of the same name is never executed in its place), then a user function of the
        // library, then the unchanged messages.
        private fun buildConstructorOrCall(
            constructor: ExpressParser.EntityConstructorContext,
            depth: Int,
        ): WhereRuleExpression {
            val intrinsics = options.schemaFunctionIntrinsics == SchemaFunctionIntrinsicSet.AP242
            val name = constructor.entityRef().text
            if (intrinsics && name.lowercase() in SchemaFunctionIntrinsics.ALL_NAMES) {
                return buildSchemaFunction(constructor)
            }
            val library = options.functions
            if (library != null) {
                library
                    .signature(
                        name,
                    )?.let { return buildUserCall(it, name, constructor.expression(), constructor.text, depth) }
                unsupported(
                    "call of undeclared function '${clipForMessage(constructor.text)}' (declared functions: " +
                        declaredFunctions(
                            library,
                        ) + (if (intrinsics) "; schema functions: ${intrinsicNames()}" else "") +
                        ")",
                )
            }
            if (intrinsics) return buildSchemaFunction(constructor)
            unsupported("function call or entity constructor '${constructor.text}'")
        }

        private fun intrinsicNames(): String = SchemaFunctionIntrinsics.ALL_NAMES.sorted().joinToString()

        private fun declaredFunctions(library: SchemaFunctionLibrary): String {
            val names = library.functionNames.sorted()
            val shown = names.take(MAX_LISTED_FUNCTIONS).joinToString { clipForMessage(it, 60) }
            return when {
                names.isEmpty() -> "none"
                names.size > MAX_LISTED_FUNCTIONS -> "$shown, ... (${names.size} in total)"
                else -> shown
            }
        }

        // A call of a user FUNCTION: arity is checked statically, the arguments are built in the *current*
        // scope (a QUERY variable bound to a primitive may be passed), the callee is only recorded here —
        // its body is compiled afterwards by requireCompiled (no recursion over the call graph).
        private fun buildUserCall(
            callee: UserFunction,
            name: String,
            arguments: List<ExpressParser.ExpressionContext>,
            text: String,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            if (callee.kind == RoutineKind.PROCEDURE) {
                unsupported2(
                    "PROCEDURE '${clipForMessage(callee.name)}' (line ${callee.sourceLine}) cannot be used in an " +
                        "expression; a procedure is only callable as a statement (ADR-0128)",
                )
            }
            callee.failure?.let {
                unsupported2(
                    "function '${clipForMessage(callee.name)}' (line ${callee.sourceLine}) is outside the " +
                        "supported FUNCTION subset: ${clipForMessage(it, 400)}",
                )
            }
            if (arguments.size != callee.parameters.size) {
                unsupported2(
                    "function '${clipForMessage(callee.name)}' expects ${callee.parameters.size} arguments " +
                        "but got ${arguments.size} ('${clipForMessage(text)}')",
                )
            }
            val built = arguments.map { buildExpression(it, depth + 1) }
            calls += callee
            return WhereRuleExpression.FunctionCall(callee, name.lowercase(), built)
        }

        // enumerationReference : (typeRef '.')? enumerationRef — empirically verified (see
        // kSTEP-Welle-3 report) to be where a *bare* attribute reference actually resolves, not
        // qualifiableFactor.attributeRef() below `primary`: simpleFactor lists
        // `enumerationReference` before `simpleFactorExpression` in its alternatives, and for a
        // standalone SimpleId (or a `name.name` chain) both alternatives can match, so ANTLR's
        // ambiguity resolution always prefers the lower-numbered `enumerationReference` — the
        // `simpleFactorExpression -> primary -> qualifiableFactor -> attributeRef` path is never
        // actually reached for that shape. A bare, unqualified enumerationRef (no leading
        // `typeRef.`) is therefore treated as a bare `SELF.attr`-equivalent attribute reference;
        // a qualified `typeRef.enumerationRef` form is a real enumeration-value/type reference,
        // outside the supported subset.
        private fun buildEnumerationReference(ctx: ExpressParser.EnumerationReferenceContext): WhereRuleExpression {
            if (ctx.typeRef() == null) {
                return attributeOrVariable(ctx.enumerationRef().enumerationId().text)
            }
            rejectVariableNavigation(ctx.typeRef().text, ctx.text)
            unsupported("qualified enumeration or type reference '${ctx.text}'")
        }

        // A bare identifier is the innermost enclosing QUERY variable of that name if one is bound
        // (case-insensitively, shadowing a same-named attribute), else a SELF attribute (ADR-0126).
        private fun attributeOrVariable(name: String): WhereRuleExpression {
            val key = name.lowercase()
            if (key in scope) return WhereRuleExpression.VariableRef(key)
            if (function != null) {
                if (key in function.names) return WhereRuleExpression.LocalRef(key)
                unsupported2(
                    "unknown identifier '${clipForMessage(
                        name,
                    )}' in ${function.keyword} ${clipForMessage(function.owner)} " +
                        "(a body sees only its parameters, LOCALs and QUERY variables; no SELF attributes, " +
                        "no caller scope) (outside the supported FUNCTION subset, ADR-0127)",
                )
            }
            return WhereRuleExpression.SelfAttribute(name)
        }

        private fun rejectVariableNavigation(
            head: String,
            text: String,
        ) {
            if (head.lowercase() in scope) {
                unsupported(
                    "navigation on QUERY variable '${head.lowercase()}' ('$text'): reading attributes of or " +
                        "indexing into query elements",
                )
            }
        }

        // QUERY(v <* source | condition): the source is built in the *outer* scope, the condition in the
        // scope extended by v. depth keeps counting through the inner walker (never restarts at 0).
        private fun buildQuery(
            ctx: ExpressParser.QueryExpressionContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val variable = ctx.variableId().text.lowercase()
            val source = buildSimpleExpression(ctx.aggregateSource().simpleExpression(), depth + 1)
            val sourceAllowed =
                source is WhereRuleExpression.SelfAttribute ||
                    source is WhereRuleExpression.VariableRef ||
                    source is WhereRuleExpression.LocalRef ||
                    source is WhereRuleExpression.UsedIn ||
                    (source is WhereRuleExpression.AggregateLiteral && options.allowArithmetic)
            if (!sourceAllowed) {
                unsupported(
                    "QUERY source '${ctx.aggregateSource().text}' (only SELF.attribute, a bare attribute, an " +
                        "enclosing QUERY variable or USEDIN(SELF, '<role>') are supported sources)",
                )
            }
            val condition =
                Walker(options, scope + variable, function, calls)
                    .buildExpression(ctx.logicalExpression().expression(), depth + 1)
            return WhereRuleExpression.Query(variable, source, condition)
        }

        // simpleFactorExpression : '(' expression ')' | primary — the one point where recursion
        // back into buildExpression happens, for a parenthesized sub-expression.
        private fun buildSimpleFactorExpression(
            ctx: ExpressParser.SimpleFactorExpressionContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            ctx.expression()?.let { return buildExpression(it, depth + 1) }
            val primary =
                ctx.primary() ?: error("simpleFactorExpression matched neither '(' expression ')' nor primary")
            return buildPrimary(primary, depth + 1)
        }

        // simpleFactorUnaryExpression : unaryOp simpleFactorExpression — unaryOp is '+' | '-' |
        // NOT. NOT wraps a boolean sub-expression. '+'/'-' are constant-folded only when the
        // operand reduces *directly* to an integer/real literal (no deeper nesting) — this is
        // literal constant-folding, not general arithmetic negation; any other '+'/'-' operand
        // (e.g. `-SELF.level`, `-(a + b)`) is unsupported.
        private fun buildUnary(
            ctx: ExpressParser.SimpleFactorUnaryExpressionContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            val unaryOp = ctx.unaryOp()
            val operand = ctx.simpleFactorExpression()
            if (unaryOp.NOT() != null) {
                return WhereRuleExpression.Not(buildSimpleFactorExpression(operand, depth + 1))
            }

            val isNegative = unaryOp.text == "-"
            val literal = operand.primary()?.literal()
            literal?.IntegerLiteral()?.let { token ->
                return WhereRuleExpression.IntegerLiteral(parseInteger(token.text, isNegative))
            }
            literal?.RealLiteral()?.let { token ->
                val value = parseReal(token.text)
                return WhereRuleExpression.RealLiteral(if (isNegative) -value else value)
            }
            if (options.allowArithmetic) {
                return WhereRuleExpression.UnaryArithmetic(isNegative, buildSimpleFactorExpression(operand, depth + 1))
            }
            unsupported(
                "unary '${unaryOp.text}' operator on anything other than a directly-nested integer/real literal",
            )
        }

        // A literal that does not fit is unsupported (never a NumberFormatException, never Infinity).
        private fun parseInteger(
            text: String,
            negative: Boolean,
        ): Long =
            (if (negative) "-$text" else text).toLongOrNull()
                ?: unsupported("integer literal out of range")

        private fun parseReal(text: String): Double {
            val value = text.toDoubleOrNull()
            if (value == null || !value.isFinite()) unsupported("real literal out of range")
            return value
        }

        // Splits `[i]` off the end of a qualifier list (ADR-0131). Only one trailing, single index is supported.
        private fun splitTrailingIndex(
            qualifiers: List<ExpressParser.QualifierContext>,
        ): Pair<List<ExpressParser.QualifierContext>, ExpressParser.IndexQualifierContext?> {
            val indexed = qualifiers.count { it.indexQualifier() != null }
            if (indexed == 0) return qualifiers to null
            val last = qualifiers.last().indexQualifier()
            if (indexed > 1 || last == null) {
                unsupported("nested or chained index '${clipForMessage(qualifiers.joinToString("") { it.text })}'")
            }
            return qualifiers.dropLast(1) to last
        }

        private fun indexExpression(
            index: ExpressParser.IndexQualifierContext,
            depth: Int,
        ): WhereRuleExpression =
            buildSimpleExpression(
                index
                    .index1()
                    .index()
                    .numericExpression()
                    .simpleExpression(),
                depth + 1,
            )

        private fun index2Expression(
            index: ExpressParser.IndexQualifierContext,
            depth: Int,
        ): WhereRuleExpression =
            buildSimpleExpression(
                index
                    .index2()
                    .index()
                    .numericExpression()
                    .simpleExpression(),
                depth + 1,
            )

        // `[i]` is an Index, `[a:b]` a Substring (ADR-0145).
        private fun indexOrSubstring(
            base: WhereRuleExpression,
            index: ExpressParser.IndexQualifierContext,
            depth: Int,
        ): WhereRuleExpression {
            val limits = options.functions?.limits ?: FunctionEvaluationLimits()
            val from = indexExpression(index, depth)
            return if (index.index2() == null) {
                WhereRuleExpression.Index(base, from, limits)
            } else {
                WhereRuleExpression.Substring(base, from, index2Expression(index, depth), limits)
            }
        }

        // primary : literal | qualifiableFactor qualifier*
        private fun buildPrimary(
            ctx: ExpressParser.PrimaryContext,
            depth: Int,
        ): WhereRuleExpression {
            checkDepth(depth)
            ctx.literal()?.let { return buildLiteral(it) }
            val qualifiableFactor =
                ctx.qualifiableFactor() ?: error("primary matched neither literal nor qualifiableFactor")
            val qualifiers = ctx.qualifier()

            // qualifiableFactor.attributeRef() (a bare, unqualified SimpleId reached through
            // `primary`) is unreachable in practice: `buildEnumerationReference` above always
            // wins that exact ambiguity one level up, at `simpleFactor`. Kept here anyway,
            // mirroring ExpressSemanticModelBuilder's own precedent of never hard-asserting which
            // ANTLR alternative "loses" a token-level ambiguity — a future grammar edit that
            // reorders simpleFactor's alternatives should not silently regress this case.
            if (qualifiableFactor.attributeRef() != null && qualifiers.isEmpty()) {
                return attributeOrVariable(qualifiableFactor.attributeRef()!!.attributeId().text)
            }
            if (qualifiers.isNotEmpty()) {
                rejectVariableNavigation(
                    qualifiableFactor.text,
                    qualifiableFactor.text + qualifiers.joinToString("") { it.text },
                )
            }

            val constantFactor = qualifiableFactor.constantFactor()
            if (constantFactor != null) {
                return buildConstantFactor(constantFactor, qualifiers, depth)
            }

            // `name[i]` over a SELF attribute, parameter or LOCAL (ADR-0131). Which of attributeRef/generalRef
            // the parser picks for a bare identifier is a grammar ambiguity, so both are handled.
            if (options.allowArithmetic && qualifiers.isNotEmpty()) {
                val name = qualifiableFactor.attributeRef()?.attributeId()?.text ?: qualifiableFactor.generalRef()?.text
                if (name != null) {
                    val (head, index) = splitTrailingIndex(qualifiers)
                    if (index != null && head.isEmpty()) {
                        return indexOrSubstring(attributeOrVariable(name), index, depth + 1)
                    }
                }
            }

            if (qualifiableFactor.functionCall() != null) {
                if (qualifiers.isNotEmpty()) {
                    unsupported(
                        "function call qualified with '${qualifiers.joinToString("") { it.text }}' " +
                            "(e.g. EXISTS(SELF.a).b or EXISTS(SELF.a)[1] — only a bare, unqualified " +
                            "function call is supported)",
                    )
                }
                return buildFunctionCall(qualifiableFactor.functionCall()!!, depth)
            }
            if (qualifiableFactor.generalRef() != null) unsupported("reference '${qualifiableFactor.text}'")
            if (qualifiableFactor.population() !=
                null
            ) {
                unsupported("entity population reference '${qualifiableFactor.text}'")
            }
            unsupported(
                "attribute chain or indexed reference '${qualifiableFactor.text}${qualifiers.joinToString(
                    "",
                ) { it.text }}'",
            )
        }

        // functionCall : (builtInFunction | functionRef) actualParameterList? — recognized shapes:
        // EXISTS(<single attribute reference>) and, only with allowInstanceGraphFunctions,
        // SIZEOF(USEDIN(SELF, '<role literal>')). SIZEOF/USEDIN are lexer keywords of
        // builtInFunction (not entityConstructor). Every other built-in, every user-defined
        // functionRef, and any call with the wrong argument shape stays unsupported.
        private fun buildFunctionCall(
            ctx: ExpressParser.FunctionCallContext,
            depth: Int,
        ): WhereRuleExpression {
            val builtIn = ctx.builtInFunction()
            val params = ctx.actualParameterList()?.parameter() ?: emptyList()
            if (function != null && builtIn != null && (builtIn.EXISTS() != null || builtIn.USEDIN() != null)) {
                unsupported2(
                    "'${clipForMessage(ctx.text)}' in a FUNCTION body (EXISTS and USEDIN need entity attributes " +
                        "or an instance graph) (outside the supported FUNCTION subset, ADR-0127)",
                )
            }
            if (builtIn != null && builtIn.EXISTS() != null && params.size == 1) {
                val argument = buildExpression(params[0].expression(), depth + 1)
                if (argument is WhereRuleExpression.VariableRef) {
                    unsupported("EXISTS() on QUERY variable '${argument.name}' ('${ctx.text}')")
                }
                val attributeName =
                    (argument as? WhereRuleExpression.SelfAttribute)?.name
                        ?: unsupported(
                            "EXISTS() argument other than a bare attribute or SELF.attribute reference " +
                                "('${ctx.text}')",
                        )
                return WhereRuleExpression.Exists(attributeName)
            }
            if ((options.allowInstanceGraphFunctions || options.allowQuery || options.allowArithmetic) &&
                builtIn != null &&
                builtIn.SIZEOF() != null &&
                params.size == 1
            ) {
                val operand = buildExpression(params[0].expression(), depth + 1)
                val allowed =
                    (operand is WhereRuleExpression.Query && options.allowQuery) ||
                        (operand is WhereRuleExpression.UsedIn && options.allowInstanceGraphFunctions) ||
                        (
                            options.allowArithmetic &&
                                (
                                    operand is WhereRuleExpression.SelfAttribute ||
                                        operand is WhereRuleExpression.QualifiedSelfAttribute ||
                                        operand is WhereRuleExpression.LocalRef ||
                                        operand is WhereRuleExpression.AggregateLiteral ||
                                        (
                                            operand is WhereRuleExpression.Arithmetic &&
                                                operand.operator in AGGREGATE_ARITHMETIC
                                        )
                                )
                        )
                if (!allowed) {
                    unsupported(
                        "SIZEOF() argument other than " +
                            listOfNotNull(
                                "USEDIN(SELF, '<role>')".takeIf { options.allowInstanceGraphFunctions },
                                "QUERY(...)".takeIf { options.allowQuery },
                                "an aggregate attribute, LOCAL or `+`/`-`/`*` expression".takeIf {
                                    options.allowArithmetic
                                },
                            ).joinToString(" or ") +
                            " ('${ctx.text}')",
                    )
                }
                return WhereRuleExpression.SizeOf(operand)
            }
            if (options.allowArithmetic && builtIn != null && params.size == 1) {
                val bound =
                    when {
                        builtIn.HIINDEX() != null -> IndexBoundFunction.HIINDEX
                        builtIn.LOINDEX() != null -> IndexBoundFunction.LOINDEX
                        builtIn.HIBOUND() != null -> IndexBoundFunction.HIBOUND
                        builtIn.LOBOUND() != null -> IndexBoundFunction.LOBOUND
                        else -> null
                    }
                if (bound != null) {
                    return WhereRuleExpression.AggregateIndexBound(
                        bound,
                        buildExpression(
                            params[0].expression(),
                            depth + 1,
                        ),
                    )
                }
                if (builtIn.BLENGTH() != null) {
                    return WhereRuleExpression.BinaryLength(buildExpression(params[0].expression(), depth + 1))
                }
            }
            if (options.allowArithmetic &&
                builtIn != null &&
                (builtIn.HIBOUND() != null || builtIn.LOBOUND() != null)
            ) {
                unsupported2(
                    "HIBOUND/LOBOUND take exactly one aggregate argument ('${clipForMessage(ctx.text)}') (ADR-0147)",
                )
            }
            if (options.allowArithmetic && builtIn != null && builtIn.LENGTH() != null && params.size == 1) {
                return WhereRuleExpression.StringLength(
                    buildExpression(params[0].expression(), depth + 1),
                    options.functions?.limits ?: FunctionEvaluationLimits(),
                )
            }
            if (options.allowInstanceGraphFunctions && builtIn != null) {
                if (builtIn.USEDIN() != null && params.size == 2) {
                    requireBareSelf(params[0].expression(), ctx.text)
                    val role =
                        asSimpleStringLiteral(params[1].expression())
                            ?: unsupported("USEDIN() role argument that is not a plain string literal ('${ctx.text}')")
                    return WhereRuleExpression.UsedIn(WhereRuleExpression.SelfInstance, role)
                }
            }
            val functionRef = ctx.functionRef()
            val callee = if (functionRef != null) options.functions?.signature(functionRef.text) else null
            if (functionRef != null && callee != null) {
                return buildUserCall(callee, functionRef.text, params.map { it.expression() }, ctx.text, depth + 1)
            }
            unsupported(
                "function call '${ctx.text}' (only EXISTS(<attribute>)" +
                    (if (options.allowInstanceGraphFunctions) " and SIZEOF(USEDIN(SELF, '<role>'))" else "") +
                    (if (options.allowQuery) " and SIZEOF(QUERY(...))" else "") +
                    " is supported)",
            )
        }

        // `name(args)` parses as entityConstructor (it precedes functionCall in simpleFactor), so a
        // user-defined schema function call arrives here. Only the fixed AP242 intrinsics are
        // recognised (ADR-0023); every other name, and every deviating argument shape, stays
        // unsupported and names what was expected.
        private fun buildSchemaFunction(ctx: ExpressParser.EntityConstructorContext): WhereRuleExpression {
            val name = ctx.entityRef().text.lowercase()
            val args = ctx.expression()
            SchemaFunctionIntrinsics.ATTRIBUTE_VALUE_FUNCTIONS[name]?.let {
                if (args.size != 1) unsupported("$name() with ${args.size} arguments (expected exactly SELF)")
                requireBareSelf(args[0], ctx.text)
                return WhereRuleExpression.GetAttributeValue(name)
            }
            if (name == SchemaFunctionIntrinsics.ACYCLIC_FUNCTION) return buildAcyclicCall(ctx, args)
            unsupported(
                "function call '${ctx.text}' (recognised schema functions: " +
                    "${SchemaFunctionIntrinsics.ALL_NAMES.sorted().joinToString()})",
            )
        }

        private fun buildAcyclicCall(
            ctx: ExpressParser.EntityConstructorContext,
            args: List<ExpressParser.ExpressionContext>,
        ): WhereRuleExpression {
            val form =
                "${SchemaFunctionIntrinsics.ACYCLIC_FUNCTION}(SELF, " +
                    "[SELF\\product_definition_relationship.related_product_definition], '<SCHEMA.ENTITY>')"
            if (args.size != 3) unsupported("'${ctx.text}': only the exact form $form is supported")
            requireBareSelf(args[0], ctx.text)
            val elements =
                singleSimpleFactor(args[1])?.aggregateInitializer()?.element()
                    ?: unsupported("'${ctx.text}': second argument is not an aggregate initializer; expected $form")
            val relatives =
                elements.singleOrNull()?.takeIf { it.repetition() == null }?.expression()?.let {
                    Walker(
                        options.copy(allowGroupQualifiedSelf = true),
                        emptyList(),
                        null,
                        calls,
                    ).buildExpression(it, 0)
                }
            val expected =
                relatives as? WhereRuleExpression.QualifiedSelfAttribute
                    ?: unsupported("'${ctx.text}': relatives argument must be $form")
            if (!expected.entity.equals("product_definition_relationship", ignoreCase = true) ||
                !expected.name.equals("related_product_definition", ignoreCase = true)
            ) {
                unsupported("'${ctx.text}': relatives argument must be exactly the related end; expected $form")
            }
            val specific =
                asSimpleStringLiteral(args[2])
                    ?: unsupported("'${ctx.text}': third argument is not a plain string literal; expected $form")
            return WhereRuleExpression.AcyclicCall(specific)
        }

        // Descends expression -> ... -> simpleFactor while every level is a single, operator-free element.
        private fun singleSimpleFactor(
            expression: ExpressParser.ExpressionContext,
        ): ExpressParser.SimpleFactorContext? {
            if (expression.relOpExtended() != null) return null
            val simple = expression.simpleExpression().singleOrNull() ?: return null
            if (simple.addLikeOp().isNotEmpty()) return null
            val term = simple.term().singleOrNull() ?: return null
            if (term.multiplicationLikeOp().isNotEmpty()) return null
            val factor = term.factor().singleOrNull() ?: return null
            return factor.simpleFactor().singleOrNull()
        }

        // The first USEDIN argument must be exactly the unqualified, whole-instance SELF — checked
        // structurally (no operators, no qualifiers) so a bare SELF is never accepted anywhere else.
        private fun requireBareSelf(
            expression: ExpressParser.ExpressionContext,
            callText: String,
        ) {
            val primary = singlePrimary(expression)
            val isBareSelf =
                primary != null &&
                    primary.qualifier().isEmpty() &&
                    primary
                        .qualifiableFactor()
                        ?.constantFactor()
                        ?.builtInConstant()
                        ?.SELF() != null
            if (!isBareSelf) unsupported("USEDIN() first argument other than the bare SELF ('$callText')")
        }

        private fun asSimpleStringLiteral(expression: ExpressParser.ExpressionContext): String? {
            val literal = singlePrimary(expression)?.literal()?.stringLiteral()?.SimpleStringLiteral() ?: return null
            val raw = literal.text
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }

        // Descends expression -> ... -> primary while every level is a single, operator-free,
        // un-parenthesized element; null when the expression is anything more complex.
        private fun singlePrimary(expression: ExpressParser.ExpressionContext): ExpressParser.PrimaryContext? {
            if (expression.relOpExtended() != null) return null
            val simple = expression.simpleExpression().singleOrNull() ?: return null
            if (simple.addLikeOp().isNotEmpty()) return null
            val term = simple.term().singleOrNull() ?: return null
            if (term.multiplicationLikeOp().isNotEmpty()) return null
            val factor = term.factor().singleOrNull() ?: return null
            val simpleFactor = factor.simpleFactor().singleOrNull() ?: return null
            return simpleFactor.simpleFactorExpression()?.primary()
        }

        // SELF-rooted references. Supported shapes: `SELF.attr` and (only with
        // BuildOptions.allowGroupQualifiedSelf) `SELF\entity.attr`. Anything longer or different
        // is rejected naming the first link that cannot be followed and what was still fine
        // before it, e.g. for a two-hop chain `SELF\a.b\c.id`: "unsupported link '\c' after
        // 'SELF\a.b'".
        private fun buildConstantFactor(
            ctx: ExpressParser.ConstantFactorContext,
            allQualifiers: List<ExpressParser.QualifierContext>,
            depth: Int,
        ): WhereRuleExpression {
            // A trailing `[i]` indexes the value of the SELF reference built from the remaining qualifiers.
            val (qualifiers, trailingIndex) =
                if (options.allowArithmetic) splitTrailingIndex(allQualifiers) else allQualifiers to null
            if (trailingIndex != null) {
                val base = buildConstantFactor(ctx, qualifiers, depth)
                return indexOrSubstring(base, trailingIndex, depth)
            }
            val builtIn = ctx.builtInConstant()
            if (builtIn != null && builtIn.SELF() != null) {
                if (function != null) {
                    unsupported2(
                        "SELF inside FUNCTION ${clipForMessage(function.owner)} (a body has no entity instance) " +
                            "(outside the supported FUNCTION subset, ADR-0127)",
                    )
                }
                buildChainOrNull(qualifiers)?.let { return it }
                val first = qualifiers.getOrNull(0)
                val second = qualifiers.getOrNull(1)
                val supportedLinks: Int
                var result: WhereRuleExpression? = null
                if (first?.attributeQualifier() != null) {
                    supportedLinks = 1
                    result =
                        WhereRuleExpression.SelfAttribute(
                            first
                                .attributeQualifier()!!
                                .attributeRef()
                                .attributeId()
                                .text,
                        )
                } else if (options.allowGroupQualifiedSelf &&
                    first?.groupQualifier() != null &&
                    second?.attributeQualifier() != null
                ) {
                    supportedLinks = 2
                    result =
                        WhereRuleExpression.QualifiedSelfAttribute(
                            entity = first.groupQualifier()!!.entityRef().text,
                            name =
                                second
                                    .attributeQualifier()!!
                                    .attributeRef()
                                    .attributeId()
                                    .text,
                        )
                } else {
                    supportedLinks = 0
                }
                if (result != null && qualifiers.size == supportedLinks) return result
                if (qualifiers.isEmpty()) {
                    unsupported(
                        "SELF reference without exactly one attribute qualifier (whole-instance reference, " +
                            "group qualifier, index qualifier, or multi-level attribute chain)",
                    )
                }
                val consumed = "SELF" + qualifiers.take(supportedLinks).joinToString("") { it.text }
                throw UnsupportedWhereExpressionException(
                    "unsupported link '${qualifiers[supportedLinks].text}' after '$consumed': " +
                        "SELF reference without exactly one attribute qualifier; navigating through an " +
                        "entity-typed attribute (multi-hop chain), a group qualifier or an index qualifier " +
                        "is outside the supported subset",
                )
            }
            if (builtIn != null) unsupported("built-in constant '${builtIn.text}'")
            unsupported("named CONSTANT reference '${ctx.text}'")
        }

        // SELF\a.x\b.y... : strict (group, attribute) pairs, two or more of them (ADR-0023). A single
        // pair stays the QualifiedSelfAttribute produced by the code above.
        private fun buildChainOrNull(qualifiers: List<ExpressParser.QualifierContext>): WhereRuleExpression? {
            if (!options.allowGroupQualifiedSelf) return null
            if (qualifiers.size < 4 || qualifiers.size % 2 != 0) return null
            if (qualifiers.size > MAX_CHAIN_QUALIFIERS) {
                unsupported("SELF chain with more than ${MAX_CHAIN_QUALIFIERS / 2} links")
            }
            val links = mutableListOf<WhereRuleExpression.ChainLink>()
            for (i in qualifiers.indices step 2) {
                val group = qualifiers[i].groupQualifier()
                val attribute = qualifiers[i + 1].attributeQualifier()
                if (group == null || attribute == null) return null
                links +=
                    WhereRuleExpression.ChainLink(
                        group = group.entityRef().text,
                        attribute = attribute.attributeRef().attributeId().text,
                    )
            }
            return WhereRuleExpression.QualifiedChain(links)
        }

        private fun buildLiteral(ctx: ExpressParser.LiteralContext): WhereRuleExpression {
            ctx.IntegerLiteral()?.let { return WhereRuleExpression.IntegerLiteral(parseInteger(it.text, false)) }
            ctx.RealLiteral()?.let { return WhereRuleExpression.RealLiteral(parseReal(it.text)) }
            ctx.stringLiteral()?.let { return buildStringLiteral(it) }
            ctx.logicalLiteral()?.let {
                if (options.functions != null && it.UNKNOWN() == null) {
                    return WhereRuleExpression.BooleanLiteral(it.TRUE() != null)
                }
                if (options.functions !=
                    null
                ) {
                    unsupported("logical literal 'UNKNOWN' (three-valued logic is not modelled)")
                }
                unsupported("logical literal '${it.text}' (TRUE/FALSE/UNKNOWN)")
            }
            ctx.BinaryLiteral()?.let {
                if (options.allowArithmetic) {
                    val bits = it.text.substring(1)
                    val max = evaluationLimits().maxBinaryLength
                    if (bits.length > max) {
                        unsupported2("binary literal of ${bits.length} bits exceeds maxBinaryLength $max (ADR-0147)")
                    }
                    return WhereRuleExpression.BinaryLiteral(WhereRuleValue.BinaryValue.of(bits))
                }
                unsupported("binary literal '${clipForMessage(it.text)}'")
            }
            error("literal matched none of its five alternatives — grammar/generated-code mismatch")
        }

        // stringLiteral : SimpleStringLiteral | EncodedStringLiteral. Only the plain
        // single-quoted form is supported; EXPRESS's doubled-single-quote escape convention
        // ('O''Brien' meaning O'Brien) is, per empirical verification, NOT correctly tokenized
        // by the vendored grammar's non-greedy `SimpleStringLiteral: '\'' .*? '\'' ` lexer rule —
        // it lexes 'O''Brien' as two adjacent SimpleStringLiteral tokens ('O' then 'Brien'), which
        // fails to parse as a single expression, so this replace() is defensive/spec-faithful
        // but in practice never sees an unescaped input from a successfully re-parsed rule.
        private fun buildStringLiteral(ctx: ExpressParser.StringLiteralContext): WhereRuleExpression {
            val simple = ctx.SimpleStringLiteral() ?: unsupported("encoded string literal '${ctx.text}'")
            val raw = simple.text
            val inner = raw.substring(1, raw.length - 1)
            return WhereRuleExpression.StringLiteral(inner.replace("''", "'"))
        }
    }
}
