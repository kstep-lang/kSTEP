package dev.kstep.express.validation

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.ExpressSyntaxException
import dev.kstep.express.grammar.ExpressParser
import dev.kstep.express.semantic.ExpressFunction
import dev.kstep.express.semantic.ExpressSchema

/**
 * The user-declared `FUNCTION`s of a loaded schema, ready to be called from WHERE rules (ADR-0127).
 *
 * A library is the explicit opt-in: only a [WhereRuleExpressionBuilder.BuildOptions] carrying one
 * ([WhereRuleExpressionBuilder.BuildOptions.functions]) turns a call `f(x)` into a
 * [WhereRuleExpression.FunctionCall]; without it such a call stays unsupported. Only the small, pure
 * FUNCTION subset documented in the ADR is interpreted (parameters, `LOCAL`s, `IF`/`ELSE`, assignment,
 * `RETURN`, `BEGIN`/`END`, calls, `QUERY`). A function outside that subset is *registered but unusable*:
 * loading a schema full of complex functions works, and only a rule that actually calls one fails, naming
 * the construct. The fixed AP242 intrinsics (ADR-0023) are never executed from schema text.
 *
 * Thread-safe: compilation is synchronized and a compiled body is published once; evaluation never mutates
 * the library.
 */
class SchemaFunctionLibrary private constructor(
    private val declarations: Map<String, ExpressFunction>,
    val limits: FunctionEvaluationLimits,
) {
    private val resolved = HashMap<String, UserFunction>()

    /** The lower-case names of all declared functions. */
    val functionNames: Set<String> get() = declarations.keys

    /** The parsed signature of [name] (case-insensitive), or `null` when no such function is declared. */
    internal fun signature(name: String): UserFunction? =
        synchronized(this) {
            val key = name.lowercase()
            val declaration = declarations[key] ?: return null
            resolved.getOrPut(key) { resolve(declaration, key) }
        }

    private fun resolve(
        declaration: ExpressFunction,
        key: String,
    ): UserFunction {
        if (key in SchemaFunctionIntrinsics.ALL_NAMES) {
            return UserFunction.failed(
                declaration,
                limits,
                "implemented by kSTEP as a fixed intrinsic (ADR-0023); a schema declaration is never executed",
            )
        }
        return try {
            val tree = ExpressParserFactory.parseFunctionDecl(declaration.rawText)
            val head = tree.functionHead()
            val parameters = FunctionBodyCompiler.parameters(head)
            val returnType = FunctionBodyCompiler.mapType(head.parameterType(), 0)
            UserFunction(declaration.name, declaration.sourceLine, parameters, returnType, limits).also {
                it.tree = tree
            }
        } catch (e: UnsupportedWhereExpressionException) {
            UserFunction.failed(declaration, limits, e.message ?: "outside the supported FUNCTION subset")
        } catch (e: ExpressSyntaxException) {
            UserFunction.failed(declaration, limits, "syntax error: ${clipForMessage(e.message ?: "", 300)}")
        }
    }

    /**
     * Compiles the bodies of [roots] and everything they call, transitively (explicit worklist: a call
     * cycle such as `f -> f` cannot loop). Throws [UnsupportedWhereExpressionException] when any function
     * in that closure is outside the supported subset, so a rule is refused when it is prepared and never
     * half-way through an evaluation.
     */
    internal fun requireCompiled(roots: Collection<UserFunction>) {
        synchronized(this) {
            val pending = ArrayDeque(roots)
            val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<UserFunction, Boolean>())
            while (pending.isNotEmpty()) {
                val function = pending.removeLast()
                if (!seen.add(function)) continue
                if (function.failure == null && function.body == null) compile(function)
                if (function.failure == null) pending.addAll(function.callees)
            }
            for (root in roots) failIfBroken(root)
        }
    }

    private fun compile(function: UserFunction) {
        val tree = function.tree ?: return
        try {
            FunctionBodyCompiler(this, function).compile(tree)
        } catch (e: UnsupportedWhereExpressionException) {
            function.failure = clipForMessage(e.message ?: "outside the supported FUNCTION subset", 600)
        } catch (e: ExpressSyntaxException) {
            function.failure = "syntax error: ${clipForMessage(e.message ?: "", 300)}"
        } catch (e: RuntimeException) {
            // E.g. NumberFormatException on an oversized literal: the function must end up broken, never
            // half-compiled (body == null with no failure), or later builds would accept rules calling it.
            function.failure =
                "cannot be compiled (${e.javaClass.simpleName}: ${clipForMessage(e.message ?: "", 300)})"
        } finally {
            function.tree = null
        }
    }

    // Breadth-first over the (already compiled) call graph from [root]; names the first broken function
    // together with the call chain that reaches it.
    private fun failIfBroken(root: UserFunction) {
        val parent = java.util.IdentityHashMap<UserFunction, UserFunction?>()
        parent[root] = null
        val queue = ArrayDeque<UserFunction>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val function = queue.removeFirst()
            val reason = function.failure
            if (reason != null) {
                val chain = generateSequence(function) { parent[it] }.toList().reversed()
                val via = if (chain.size > 1) " via ${chain.joinToString(" -> ") { it.name }}" else ""
                val prefix =
                    if (function === root) {
                        "function '${root.name}' (line ${root.sourceLine})"
                    } else {
                        "function '${root.name}' (line ${root.sourceLine}) calls '${function.name}' " +
                            "(line ${function.sourceLine})$via, which"
                    }
                throw UnsupportedWhereExpressionException(
                    "$prefix is outside the supported FUNCTION subset: ${clipForMessage(reason, 600)}",
                )
            }
            for (callee in function.callees) {
                if (!parent.containsKey(callee)) {
                    parent[callee] = function
                    queue.add(callee)
                }
            }
        }
    }

    companion object {
        /** The maximum number of function declarations one library accepts. */
        const val MAX_FUNCTIONS = 10_000

        /** A library without functions: every call stays unsupported. */
        val EMPTY: SchemaFunctionLibrary = SchemaFunctionLibrary(emptyMap(), FunctionEvaluationLimits())

        fun fromSchema(
            schema: ExpressSchema,
            limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
        ): SchemaFunctionLibrary = fromFunctions(schema.functions, limits)

        /**
         * @throws IllegalArgumentException on a duplicate (case-insensitive) function name, or more than
         *   [MAX_FUNCTIONS] declarations.
         */
        fun fromFunctions(
            functions: List<ExpressFunction>,
            limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
        ): SchemaFunctionLibrary {
            require(functions.size <= MAX_FUNCTIONS) {
                "a schema may declare at most $MAX_FUNCTIONS functions but declares ${functions.size}"
            }
            val byName = LinkedHashMap<String, ExpressFunction>()
            for (function in functions) {
                val key = function.name.lowercase()
                val previous = byName.put(key, function)
                require(previous == null) {
                    "FUNCTION '${clipForMessage(function.name)}' is declared twice (lines " +
                        "${previous?.sourceLine} and ${function.sourceLine})"
                }
            }
            return SchemaFunctionLibrary(byName, limits)
        }
    }
}

/** The value types a user FUNCTION parameter, `LOCAL` or result may have (ADR-0127). */
internal sealed interface FunctionValueType {
    data object Integer : FunctionValueType

    data object Real : FunctionValueType

    data object Number : FunctionValueType

    data object Str : FunctionValueType

    data object Bool : FunctionValueType

    /** `LIST/SET/BAG OF [element]`; [kind] is `null` for `AGGREGATE OF`. */
    data class Aggregate(
        val kind: AggregateKind?,
        val element: FunctionValueType,
    ) : FunctionValueType
}

internal class FunctionParameter(
    val name: String,
    val type: FunctionValueType,
)

internal class LocalVariable(
    val name: String,
    val type: FunctionValueType,
    val initializer: WhereRuleExpression?,
)

internal sealed interface FunctionStatement {
    class Assign(
        val local: String,
        val value: WhereRuleExpression,
    ) : FunctionStatement

    class If(
        val condition: WhereRuleExpression,
        val then: List<FunctionStatement>,
        val otherwise: List<FunctionStatement>,
    ) : FunctionStatement

    class Return(
        val value: WhereRuleExpression,
    ) : FunctionStatement

    class Block(
        val statements: List<FunctionStatement>,
    ) : FunctionStatement

    data object Null : FunctionStatement
}

/** Lexical scope of a function body: its parameters and `LOCAL`s (lower-case). */
internal class FunctionScope(
    val names: Set<String>,
    val owner: String,
)

/**
 * A declared function: identity semantics (never a data class — recursive functions make the structure
 * cyclic, and a derived `toString`/`equals` would not terminate).
 */
internal class UserFunction(
    val name: String,
    val sourceLine: Int,
    val parameters: List<FunctionParameter>,
    val returnType: FunctionValueType,
    val limits: FunctionEvaluationLimits,
) {
    /** Why the function is unusable (`null` while usable). */
    @Volatile var failure: String? = null

    /** The compiled body; set once. */
    @Volatile var body: List<FunctionStatement>? = null

    @Volatile var locals: List<LocalVariable> = emptyList()

    @Volatile var callees: Set<UserFunction> = emptySet()

    /** The parse tree between signature resolution and compilation. */
    var tree: ExpressParser.FunctionDeclContext? = null

    override fun toString(): String = "UserFunction($name)"

    companion object {
        fun failed(
            declaration: ExpressFunction,
            limits: FunctionEvaluationLimits,
            reason: String,
        ): UserFunction =
            UserFunction(declaration.name, declaration.sourceLine, emptyList(), FunctionValueType.Bool, limits)
                .also { it.failure = clipForMessage(reason, 600) }
    }
}

/** Translates a `functionDecl` parse tree into the restricted [FunctionStatement] model. */
internal class FunctionBodyCompiler(
    private val library: SchemaFunctionLibrary,
    private val function: UserFunction,
) {
    private val calls = LinkedHashSet<UserFunction>()
    private var statementCount = 0
    private val options = WhereRuleExpressionBuilder.BuildOptions(allowQuery = true, functions = library)

    fun compile(tree: ExpressParser.FunctionDeclContext) {
        val head = tree.algorithmHead()
        if (head.declaration().isNotEmpty() || head.constantDecl() != null) {
            fail("nested declarations or CONSTANT in a FUNCTION head")
        }
        val names = LinkedHashSet<String>()
        function.parameters.forEach { names += it.name }
        val locals = mutableListOf<LocalVariable>()
        for (variable in head.localDecl()?.localVariable().orEmpty()) {
            val type = mapType(variable.parameterType(), 0)
            val initializer =
                variable.expression()?.let {
                    WhereRuleExpressionBuilder.buildFunctionExpression(
                        it,
                        options,
                        FunctionScope(names.toSet(), function.name),
                        calls,
                    )
                }
            val added = mutableListOf<String>()
            for (id in variable.variableId()) {
                val name = id.text.lowercase()
                if (!names.add(name)) fail("duplicate parameter or LOCAL name '${clipForMessage(name)}'")
                if (names.size > MAX_NAMES) fail("more than $MAX_NAMES parameters and LOCALs")
                added += name
            }
            added.forEach { locals += LocalVariable(it, type, initializer) }
        }
        val scope = FunctionScope(names.toSet(), function.name)
        val localNames = locals.map { it.name }.toSet()
        val body = tree.stmt().map { compileStatement(it, scope, localNames, 0) }
        function.locals = locals
        function.callees = calls.toSet()
        function.body = body
    }

    private fun compileStatement(
        ctx: ExpressParser.StmtContext,
        scope: FunctionScope,
        localNames: Set<String>,
        depth: Int,
    ): FunctionStatement {
        if (depth > MAX_STATEMENT_NESTING) fail("statement nesting exceeds $MAX_STATEMENT_NESTING levels")
        if (++statementCount > MAX_STATEMENTS) fail("more than $MAX_STATEMENTS statements")
        ctx.returnStmt()?.let {
            val expression = it.expression() ?: fail("RETURN without a value")
            return FunctionStatement.Return(expr(expression, scope))
        }
        ctx.assignmentStmt()?.let {
            val target = it.generalRef().text.lowercase()
            if (it.qualifier().isNotEmpty()) fail("assignment to a qualified target '${clipForMessage(it.text)}'")
            if (target !in localNames) {
                fail("assignment target '${clipForMessage(target)}' is not a declared LOCAL variable")
            }
            return FunctionStatement.Assign(target, expr(it.expression(), scope))
        }
        ctx.ifStmt()?.let {
            val condition = expr(it.logicalExpression().expression(), scope)
            val then = it.ifStmtStatements().stmt().map { s -> compileStatement(s, scope, localNames, depth + 1) }
            val otherwise =
                it.ifStmtElseStatements()?.stmt()?.map { s -> compileStatement(s, scope, localNames, depth + 1) }
            return FunctionStatement.If(condition, then, otherwise.orEmpty())
        }
        ctx.compoundStmt()?.let {
            return FunctionStatement.Block(it.stmt().map { s -> compileStatement(s, scope, localNames, depth + 1) })
        }
        if (ctx.nullStmt() != null) return FunctionStatement.Null
        val kind =
            when {
                ctx.aliasStmt() != null -> "ALIAS"
                ctx.caseStmt() != null -> "CASE"
                ctx.escapeStmt() != null -> "ESCAPE"
                ctx.procedureCallStmt() != null -> "procedure call"
                ctx.repeatStmt() != null -> "REPEAT"
                ctx.skipStmt() != null -> "SKIP"
                else -> "statement"
            }
        fail("$kind statements are not supported")
    }

    private fun expr(
        ctx: ExpressParser.ExpressionContext,
        scope: FunctionScope,
    ): WhereRuleExpression = WhereRuleExpressionBuilder.buildFunctionExpression(ctx, options, scope, calls)

    private fun fail(message: String): Nothing = Companion.fail(message)

    companion object {
        private const val MAX_STATEMENT_NESTING = 32
        private const val MAX_STATEMENTS = 1_000
        private const val MAX_PARAMETERS = 64
        private const val MAX_NAMES = 64 + 256
        private const val MAX_TYPE_NESTING = 16

        private fun fail(message: String): Nothing =
            throw UnsupportedWhereExpressionException("$message (outside the supported FUNCTION subset, ADR-0127)")

        fun parameters(head: ExpressParser.FunctionHeadContext): List<FunctionParameter> {
            val result = mutableListOf<FunctionParameter>()
            val seen = HashSet<String>()
            for (formal in head.formalParameter()) {
                val type = mapType(formal.parameterType(), 0)
                for (id in formal.parameterId()) {
                    val name = id.text.lowercase()
                    if (!seen.add(name)) fail("duplicate parameter name '${clipForMessage(name)}'")
                    result += FunctionParameter(name, type)
                }
            }
            if (result.size > MAX_PARAMETERS) fail("more than $MAX_PARAMETERS parameters")
            return result
        }

        fun mapType(
            ctx: ExpressParser.ParameterTypeContext,
            depth: Int,
        ): FunctionValueType {
            if (depth > MAX_TYPE_NESTING) fail("type nesting exceeds $MAX_TYPE_NESTING levels")
            ctx.simpleTypes()?.let { return mapSimple(it) }
            if (ctx.namedTypes() != null) {
                fail("named TYPE or entity parameter type '${clipForMessage(ctx.text)}' is not supported")
            }
            val generalized = ctx.generalizedTypes() ?: fail("parameter type '${clipForMessage(ctx.text)}'")
            generalized.aggregateType()?.let {
                if (it.typeLabel() != null) fail("AGGREGATE with a type label")
                return aggregate(null, it.parameterType(), depth)
            }
            val general = generalized.generalAggregationTypes() ?: fail("generic type '${clipForMessage(ctx.text)}'")
            general.generalListType()?.let {
                if (it.boundSpec() != null || it.UNIQUE() != null) fail("LIST with bounds or UNIQUE")
                return aggregate(AggregateKind.LIST, it.parameterType(), depth)
            }
            general.generalSetType()?.let {
                if (it.boundSpec() != null) fail("SET with bounds")
                return aggregate(AggregateKind.SET, it.parameterType(), depth)
            }
            general.generalBagType()?.let {
                if (it.boundSpec() != null) fail("BAG with bounds")
                return aggregate(AggregateKind.BAG, it.parameterType(), depth)
            }
            fail("ARRAY type '${clipForMessage(ctx.text)}'")
        }

        private fun aggregate(
            kind: AggregateKind?,
            element: ExpressParser.ParameterTypeContext,
            depth: Int,
        ): FunctionValueType {
            val mapped = mapType(element, depth + 1)
            if (mapped is FunctionValueType.Aggregate) fail("nested aggregate types")
            return FunctionValueType.Aggregate(kind, mapped)
        }

        private fun mapSimple(ctx: ExpressParser.SimpleTypesContext): FunctionValueType =
            when {
                ctx.integerType() != null -> FunctionValueType.Integer
                ctx.numberType() != null -> FunctionValueType.Number
                ctx.booleanType() != null -> FunctionValueType.Bool
                ctx.realType() != null -> {
                    if (ctx.realType().precisionSpec() != null) fail("REAL with a precision specification")
                    FunctionValueType.Real
                }
                ctx.stringType() != null -> {
                    if (ctx.stringType().widthSpec() != null) fail("STRING with a width specification")
                    FunctionValueType.Str
                }
                ctx.logicalType() != null -> fail("LOGICAL type (three-valued logic is not modelled)")
                else -> fail("BINARY type")
            }
    }
}
