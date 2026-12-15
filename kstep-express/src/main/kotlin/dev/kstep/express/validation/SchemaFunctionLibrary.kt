package dev.kstep.express.validation

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.ExpressSyntaxException
import dev.kstep.express.grammar.ExpressParser
import dev.kstep.express.semantic.ExpressFunction
import dev.kstep.express.semantic.ExpressProcedure
import dev.kstep.express.semantic.ExpressSchema

/**
 * The user-declared `FUNCTION`s of a loaded schema, ready to be called from WHERE rules (ADR-0127).
 *
 * A library is the explicit opt-in: only a [WhereRuleExpressionBuilder.BuildOptions] carrying one
 * ([WhereRuleExpressionBuilder.BuildOptions.functions]) turns a call `f(x)` into a
 * [WhereRuleExpression.FunctionCall]; without it such a call stays unsupported. Only the small, pure
 * FUNCTION subset documented in the ADR is interpreted (parameters, `LOCAL`s, `IF`/`ELSE`, assignment,
 * `RETURN`, `BEGIN`/`END`, calls, `QUERY`; from wave K2 also `REPEAT`/`ESCAPE`/`SKIP`, `CASE` and calls of
 * user `PROCEDURE`s with `VAR` parameters, ADR-0128). A function outside that subset is *registered but unusable*:
 * loading a schema full of complex functions works, and only a rule that actually calls one fails, naming
 * the construct. The fixed AP242 intrinsics (ADR-0023) are never executed from schema text.
 *
 * Thread-safe: compilation is synchronized and a compiled body is published once; evaluation never mutates
 * the library.
 */
class SchemaFunctionLibrary private constructor(
    private val declarations: Map<String, Declaration>,
    val limits: FunctionEvaluationLimits,
) {
    // A FUNCTION or PROCEDURE declaration by verbatim text; both share one schema namespace (ADR-0128).
    internal class Declaration(
        val name: String,
        val rawText: String,
        val sourceLine: Int,
        val kind: RoutineKind,
    )

    private val resolved = HashMap<String, UserFunction>()

    /** The lower-case names of all declared functions (procedures are listed in [procedureNames]). */
    val functionNames: Set<String> get() =
        declarations.filterValues { it.kind == RoutineKind.FUNCTION }.keys

    /** The lower-case names of all declared procedures (ADR-0128). */
    val procedureNames: Set<String> get() =
        declarations.filterValues { it.kind == RoutineKind.PROCEDURE }.keys

    /** The parsed signature of [name] (case-insensitive), or `null` when no such function is declared. */
    internal fun signature(name: String): UserFunction? =
        synchronized(this) {
            val key = name.lowercase()
            val declaration = declarations[key] ?: return null
            resolved.getOrPut(key) { resolve(declaration, key) }
        }

    private fun resolve(
        declaration: Declaration,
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
            if (declaration.kind == RoutineKind.PROCEDURE) {
                val tree = ExpressParserFactory.parseProcedureDecl(declaration.rawText)
                val parameters = FunctionBodyCompiler.procedureParameters(tree.procedureHead())
                UserFunction(declaration.name, declaration.sourceLine, parameters, null, limits, RoutineKind.PROCEDURE)
                    .also { it.procedureTree = tree }
            } else {
                val tree = ExpressParserFactory.parseFunctionDecl(declaration.rawText)
                val head = tree.functionHead()
                val parameters = FunctionBodyCompiler.parameters(head)
                val returnType = FunctionBodyCompiler.mapType(head.parameterType(), 0)
                UserFunction(declaration.name, declaration.sourceLine, parameters, returnType, limits).also {
                    it.tree = tree
                }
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
        val functionTree = function.tree
        val procedureTree = function.procedureTree
        if (functionTree == null && procedureTree == null) return
        try {
            if (procedureTree != null) {
                FunctionBodyCompiler(this, function).compile(procedureTree.algorithmHead(), procedureTree.stmt())
            } else if (functionTree != null) {
                FunctionBodyCompiler(this, function).compile(functionTree.algorithmHead(), functionTree.stmt())
            }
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
            function.procedureTree = null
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
                        "${root.kind.lower} '${root.name}' (line ${root.sourceLine})"
                    } else {
                        "${root.kind.lower} '${root.name}' (line ${root.sourceLine}) calls '${function.name}' " +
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
        ): SchemaFunctionLibrary = fromDeclarations(schema.functions, schema.procedures, limits)

        /**
         * @throws IllegalArgumentException on a duplicate (case-insensitive) function name, or more than
         *   [MAX_FUNCTIONS] declarations.
         */
        fun fromFunctions(
            functions: List<ExpressFunction>,
            limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
        ): SchemaFunctionLibrary = fromDeclarations(functions, emptyList(), limits)

        /**
         * A library of [functions] and [procedures] (ADR-0128); both kinds share one namespace.
         *
         * @throws IllegalArgumentException on a name declared twice (case-insensitive, across both kinds), or
         *   more than [MAX_FUNCTIONS] declarations in total.
         */
        fun fromDeclarations(
            functions: List<ExpressFunction>,
            procedures: List<ExpressProcedure>,
            limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
        ): SchemaFunctionLibrary {
            val total = functions.size.toLong() + procedures.size
            require(total <= MAX_FUNCTIONS) {
                "a schema may declare at most $MAX_FUNCTIONS functions and procedures but declares $total"
            }
            val byName = LinkedHashMap<String, Declaration>()

            fun add(declaration: Declaration) {
                val previous = byName.put(declaration.name.lowercase(), declaration)
                require(previous == null) {
                    "FUNCTION/PROCEDURE '${clipForMessage(declaration.name)}' is declared twice (lines " +
                        "${previous?.sourceLine} and ${declaration.sourceLine})"
                }
            }
            functions.forEach { add(Declaration(it.name, it.rawText, it.sourceLine, RoutineKind.FUNCTION)) }
            procedures.forEach { add(Declaration(it.name, it.rawText, it.sourceLine, RoutineKind.PROCEDURE)) }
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

    /**
     * `LIST/SET/BAG [l:u] OF [element]`; [kind] is `null` for `AGGREGATE OF`. [bounds] are only allowed with a
     * non-null [kind] (`AGGREGATE OF` has none) and are `null` when the type declares none (ADR-0163).
     */
    data class Aggregate(
        val kind: AggregateKind?,
        val element: FunctionValueType,
        val bounds: AggregateBounds? = null,
    ) : FunctionValueType

    /** Integer-literal bounds of a LIST/SET/BAG type; [upper] `null` means `?` (unbounded). */
    data class AggregateBounds(
        val lower: Long,
        val upper: Long?,
    )

    /**
     * `ARRAY [lower:upper] OF [OPTIONAL] element` (ADR-0147). The bounds are integer literals; both are `null` for
     * a generic `ARRAY OF T` parameter, which accepts an ARRAY value of any bounds but no aggregate literal.
     */
    data class ArrayOf(
        val lower: Long?,
        val upper: Long?,
        val optional: Boolean,
        val element: FunctionValueType,
    ) : FunctionValueType

    /** `BINARY` without a width specification (ADR-0147). */
    data object Binary : FunctionValueType
}

internal enum class MutationKind { INSERT, REMOVE }

/** Whether a [UserFunction] is a `FUNCTION` or (ADR-0128) a `PROCEDURE`; both share one namespace. */
internal enum class RoutineKind(
    val keyword: String,
    val lower: String,
) {
    FUNCTION("FUNCTION", "function"),
    PROCEDURE("PROCEDURE", "procedure"),
}

internal class FunctionParameter(
    val name: String,
    val type: FunctionValueType,
    /** `true` for a `VAR` parameter of a PROCEDURE (copy-in/copy-out, ADR-0128). */
    val isVar: Boolean = false,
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
        // `a[i] := v` on an ARRAY variable (ADR-0162): the index expression, null for a plain assignment.
        val index: WhereRuleExpression? = null,
    ) : FunctionStatement

    class If(
        val condition: WhereRuleExpression,
        val then: List<FunctionStatement>,
        val otherwise: List<FunctionStatement>,
    ) : FunctionStatement

    /** `RETURN(value)` of a FUNCTION; [value] is `null` for the plain `RETURN;` of a PROCEDURE. */
    class Return(
        val value: WhereRuleExpression?,
    ) : FunctionStatement

    class Block(
        val statements: List<FunctionStatement>,
    ) : FunctionStatement

    data object Null : FunctionStatement

    /** The built-in `INSERT(v, e, p)` / `REMOVE(v, p)` on a LIST variable (ADR-0141); [element] is null for REMOVE. */
    class AggregateMutation(
        val kind: MutationKind,
        val variable: String,
        val element: WhereRuleExpression?,
        val position: WhereRuleExpression,
    ) : FunctionStatement

    /** A call of a user PROCEDURE as a statement (ADR-0128). */
    class ProcedureCall(
        val procedure: UserFunction,
        val arguments: List<ProcedureArgument>,
    ) : FunctionStatement

    class Repeat(
        val increment: IncrementControl?,
        val whileCondition: WhereRuleExpression?,
        val untilCondition: WhereRuleExpression?,
        val body: List<FunctionStatement>,
    ) : FunctionStatement

    class Case(
        val selector: WhereRuleExpression,
        val actions: List<CaseAction>,
        val otherwise: FunctionStatement?,
    ) : FunctionStatement

    data object Escape : FunctionStatement

    data object Skip : FunctionStatement
}

/** An actual parameter of a procedure call: an evaluated value or, for a `VAR` formal, the caller's variable. */
internal sealed interface ProcedureArgument {
    class Value(
        val expression: WhereRuleExpression,
    ) : ProcedureArgument

    class Variable(
        val name: String,
    ) : ProcedureArgument
}

internal class IncrementControl(
    val variable: String,
    val from: WhereRuleExpression,
    val to: WhereRuleExpression,
    val by: WhereRuleExpression?,
)

internal class CaseAction(
    val labels: List<WhereRuleExpression>,
    val statement: FunctionStatement,
)

/** Lexical scope of a routine body: its parameters, `LOCAL`s and loop variables (lower-case). */
internal class FunctionScope(
    val names: Set<String>,
    val owner: String,
    val keyword: String = "FUNCTION",
)

/**
 * A declared function or procedure: identity semantics (never a data class — recursive routines make the
 * structure cyclic, and a derived `toString`/`equals` would not terminate).
 */
internal class UserFunction(
    val name: String,
    val sourceLine: Int,
    val parameters: List<FunctionParameter>,
    /** The result type; `null` exactly for a PROCEDURE. */
    val returnType: FunctionValueType?,
    val limits: FunctionEvaluationLimits,
    val kind: RoutineKind = RoutineKind.FUNCTION,
) {
    /** Why the routine is unusable (`null` while usable). */
    @Volatile var failure: String? = null

    /** The compiled body; set once, last (a non-null body is the publication signal). */
    @Volatile var body: List<FunctionStatement>? = null

    @Volatile var locals: List<LocalVariable> = emptyList()

    /** The variables a statement may assign: LOCALs and, in a PROCEDURE, its `VAR` parameters. */
    @Volatile var assignable: Map<String, FunctionValueType> = emptyMap()

    @Volatile var callees: Set<UserFunction> = emptySet()

    /** The parse tree between signature resolution and compilation. */
    var tree: ExpressParser.FunctionDeclContext? = null

    var procedureTree: ExpressParser.ProcedureDeclContext? = null

    override fun toString(): String = "UserFunction($name)"

    companion object {
        internal fun failed(
            declaration: SchemaFunctionLibrary.Declaration,
            limits: FunctionEvaluationLimits,
            reason: String,
        ): UserFunction =
            UserFunction(
                declaration.name,
                declaration.sourceLine,
                emptyList(),
                if (declaration.kind == RoutineKind.FUNCTION) FunctionValueType.Bool else null,
                limits,
                declaration.kind,
            ).also { it.failure = clipForMessage(reason, 600) }
    }
}

/** Translates a `functionDecl`/`procedureDecl` parse tree into the restricted [FunctionStatement] model. */
internal class FunctionBodyCompiler(
    private val library: SchemaFunctionLibrary,
    private val function: UserFunction,
) {
    private val calls = LinkedHashSet<UserFunction>()
    private var statementCount = 0
    private val options =
        WhereRuleExpressionBuilder.BuildOptions(
            allowQuery = true,
            allowArithmetic = true,
            functions = library,
        )
    private val isProcedure = function.kind == RoutineKind.PROCEDURE
    private val keyword = function.kind.keyword

    private class StatementContext(
        val scope: FunctionScope,
        val assignable: Set<String>,
        // Static types of the assignable names (parameters declared VAR, LOCALs); used by INSERT/REMOVE.
        val types: Map<String, FunctionValueType>,
        // Loop variables: readable, never assignable (ISO 10303-11 section 13.9).
        val readOnly: Set<String>,
        val loopDepth: Int,
    )

    fun compile(
        head: ExpressParser.AlgorithmHeadContext,
        statements: List<ExpressParser.StmtContext>,
    ) {
        if (head.declaration().isNotEmpty() || head.constantDecl() != null) {
            fail("nested declarations or CONSTANT in a $keyword head")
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
                        FunctionScope(names.toSet(), function.name, keyword),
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
        val assignableTypes = LinkedHashMap<String, FunctionValueType>()
        function.parameters.filter { it.isVar }.forEach { assignableTypes[it.name] = it.type }
        locals.forEach { assignableTypes[it.name] = it.type }
        val context =
            StatementContext(
                FunctionScope(names.toSet(), function.name, keyword),
                assignableTypes.keys,
                assignableTypes,
                emptySet(),
                0,
            )
        val body = statements.map { compileStatement(it, context, 0) }
        function.locals = locals
        function.assignable = assignableTypes
        function.callees = calls.toSet()
        function.body = body
    }

    private fun compileStatement(
        ctx: ExpressParser.StmtContext,
        sc: StatementContext,
        depth: Int,
    ): FunctionStatement {
        if (depth > MAX_STATEMENT_NESTING) fail("statement nesting exceeds $MAX_STATEMENT_NESTING levels")
        if (++statementCount > MAX_STATEMENTS) fail("more than $MAX_STATEMENTS statements")
        val scope = sc.scope
        ctx.returnStmt()?.let {
            val expression = it.expression()
            if (isProcedure) {
                if (expression != null) fail("RETURN with a value in a PROCEDURE")
                return FunctionStatement.Return(null)
            }
            return FunctionStatement.Return(expr(expression ?: fail("RETURN without a value"), scope))
        }
        ctx.assignmentStmt()?.let {
            val target = it.generalRef().text.lowercase()
            val qualifiers = it.qualifier()
            val elementIndex = qualifiers.singleOrNull()?.indexQualifier()?.takeIf { q -> q.index2() == null }
            if (qualifiers.size > 1 && qualifiers.any { q -> q.indexQualifier() != null }) {
                fail("assignment to a nested or chained index '${clipForMessage(it.text)}'")
            }
            if (qualifiers.isNotEmpty() && elementIndex == null) {
                fail("assignment to a qualified target '${clipForMessage(it.text)}'")
            }
            if (target in sc.readOnly) fail("assignment to the REPEAT variable '${clipForMessage(target)}' (read-only)")
            if (target !in sc.assignable) {
                fail(
                    "assignment target '${clipForMessage(target)}' is not a declared LOCAL variable" +
                        if (isProcedure) " or VAR parameter" else "",
                )
            }
            if (elementIndex != null) {
                if (sc.types[target] !is FunctionValueType.ArrayOf) {
                    fail("indexed assignment target '${clipForMessage(target)}' is not an ARRAY (ADR-0162)")
                }
                val indexExpression =
                    simple(
                        elementIndex
                            .index1()
                            .index()
                            .numericExpression()
                            .simpleExpression(),
                        scope,
                    )
                return FunctionStatement.Assign(target, expr(it.expression(), scope), indexExpression)
            }
            return FunctionStatement.Assign(target, expr(it.expression(), scope))
        }
        ctx.ifStmt()?.let {
            val condition = expr(it.logicalExpression().expression(), scope)
            val then = it.ifStmtStatements().stmt().map { s -> compileStatement(s, sc, depth + 1) }
            val otherwise = it.ifStmtElseStatements()?.stmt()?.map { s -> compileStatement(s, sc, depth + 1) }
            return FunctionStatement.If(condition, then, otherwise.orEmpty())
        }
        ctx.compoundStmt()?.let {
            return FunctionStatement.Block(it.stmt().map { s -> compileStatement(s, sc, depth + 1) })
        }
        if (ctx.nullStmt() != null) return FunctionStatement.Null
        ctx.repeatStmt()?.let { return compileRepeat(it, sc, depth) }
        ctx.caseStmt()?.let { return compileCase(it, sc, depth) }
        if (ctx.escapeStmt() != null) {
            if (sc.loopDepth == 0) fail("ESCAPE outside a REPEAT statement")
            return FunctionStatement.Escape
        }
        if (ctx.skipStmt() != null) {
            if (sc.loopDepth == 0) fail("SKIP outside a REPEAT statement")
            return FunctionStatement.Skip
        }
        ctx.procedureCallStmt()?.let { return compileProcedureCall(it, sc) }
        val kind =
            when {
                ctx.aliasStmt() != null -> "ALIAS"
                else -> "statement"
            }
        fail("$kind statements are not supported")
    }

    private fun compileRepeat(
        ctx: ExpressParser.RepeatStmtContext,
        sc: StatementContext,
        depth: Int,
    ): FunctionStatement {
        val control = ctx.repeatControl()
        var bodyScope = sc.scope
        var readOnly = sc.readOnly
        var increment: IncrementControl? = null
        control.incrementControl()?.let { ic ->
            val variable = ic.variableId().text.lowercase()
            if (variable in sc.scope.names || variable in sc.readOnly) {
                fail(
                    "REPEAT variable '${clipForMessage(variable)}' collides with a parameter, LOCAL or enclosing " +
                        "REPEAT variable",
                )
            }
            // The bounds and the increment are evaluated in the enclosing scope, before the variable exists.
            val from = simple(ic.bound1().numericExpression().simpleExpression(), sc.scope)
            val to = simple(ic.bound2().numericExpression().simpleExpression(), sc.scope)
            val by = ic.increment()?.let { simple(it.numericExpression().simpleExpression(), sc.scope) }
            increment = IncrementControl(variable, from, to, by)
            bodyScope = FunctionScope(sc.scope.names + variable, sc.scope.owner, sc.scope.keyword)
            readOnly = sc.readOnly + variable
        }
        val whileCondition = control.whileControl()?.let { expr(it.logicalExpression().expression(), bodyScope) }
        val untilCondition = control.untilControl()?.let { expr(it.logicalExpression().expression(), bodyScope) }
        val inner = StatementContext(bodyScope, sc.assignable, sc.types, readOnly, sc.loopDepth + 1)
        val body = ctx.stmt().map { compileStatement(it, inner, depth + 1) }
        return FunctionStatement.Repeat(increment, whileCondition, untilCondition, body)
    }

    private fun compileCase(
        ctx: ExpressParser.CaseStmtContext,
        sc: StatementContext,
        depth: Int,
    ): FunctionStatement {
        val selector = expr(ctx.selector().expression(), sc.scope)
        val actions =
            ctx.caseAction().map { action ->
                val labels =
                    action.caseLabel().map { label ->
                        if (++statementCount > MAX_STATEMENTS) fail("more than $MAX_STATEMENTS statements")
                        expr(label.expression(), sc.scope)
                    }
                CaseAction(labels, compileStatement(action.stmt(), sc, depth + 1))
            }
        val otherwise = ctx.stmt()?.let { compileStatement(it, sc, depth + 1) }
        return FunctionStatement.Case(selector, actions, otherwise)
    }

    private fun compileProcedureCall(
        ctx: ExpressParser.ProcedureCallStmtContext,
        sc: StatementContext,
    ): FunctionStatement {
        ctx.builtInProcedure()?.let { return compileMutation(ctx, it.text.uppercase(), sc) }
        val name = ctx.procedureRef().text
        val callee =
            library.signature(name)
                ?: fail("procedure call to undeclared PROCEDURE '${clipForMessage(name)}'")
        if (callee.kind != RoutineKind.PROCEDURE) {
            fail("FUNCTION '${clipForMessage(callee.name)}' cannot be called as a statement (procedure call)")
        }
        callee.failure?.let {
            fail(
                "PROCEDURE '${clipForMessage(
                    callee.name,
                )}' (line ${callee.sourceLine}) is unusable: ${clipForMessage(it, 300)}",
            )
        }
        val actuals = ctx.actualParameterList()?.parameter().orEmpty()
        if (actuals.size != callee.parameters.size) {
            fail(
                "PROCEDURE '${clipForMessage(callee.name)}' expects ${callee.parameters.size} arguments " +
                    "but got ${actuals.size}",
            )
        }
        val varTargets = HashSet<String>()
        val arguments =
            actuals.mapIndexed { index, actual ->
                val formal = callee.parameters[index]
                if (!formal.isVar) return@mapIndexed ProcedureArgument.Value(expr(actual.expression(), sc.scope))
                val variable =
                    bareIdentifier(actual.expression())
                        ?: fail(
                            "argument ${index + 1} of '${clipForMessage(callee.name)}' is a VAR parameter and " +
                                "must be a plain variable, not '${clipForMessage(actual.text)}'",
                        )
                if (variable in sc.readOnly) {
                    fail("VAR argument '${clipForMessage(variable)}' is a REPEAT variable (read-only)")
                }
                if (variable !in sc.assignable) {
                    fail(
                        "VAR argument '${clipForMessage(variable)}' of '${clipForMessage(callee.name)}' must be a " +
                            "LOCAL" + (if (isProcedure) " or VAR parameter" else "") + " of the caller",
                    )
                }
                if (!varTargets.add(variable)) {
                    fail("variable '${clipForMessage(variable)}' is passed twice as a VAR argument (aliasing)")
                }
                ProcedureArgument.Variable(variable)
            }
        calls += callee
        return FunctionStatement.ProcedureCall(callee, arguments)
    }

    // INSERT(v, e, p) / REMOVE(v, p) (ADR-0141): v must be an assignable LIST variable (LOCAL or VAR parameter).
    private fun compileMutation(
        ctx: ExpressParser.ProcedureCallStmtContext,
        name: String,
        sc: StatementContext,
    ): FunctionStatement {
        val kind = MutationKind.valueOf(name)
        val actuals = ctx.actualParameterList()?.parameter().orEmpty()
        val expected = if (kind == MutationKind.INSERT) 3 else 2
        if (actuals.size != expected) fail("$name expects $expected arguments but got ${actuals.size}")
        val variable =
            bareIdentifier(actuals[0].expression())
                ?: fail("first argument of $name must be a plain variable, not '${clipForMessage(actuals[0].text)}'")
        if (variable in sc.readOnly) {
            fail("$name target '${clipForMessage(variable)}' is a REPEAT variable (read-only)")
        }
        if (variable !in sc.assignable) {
            fail(
                "$name target '${clipForMessage(variable)}' must be a LOCAL" +
                    (if (isProcedure) " or VAR parameter" else "") + " of the $keyword",
            )
        }
        val type = sc.types[variable]
        if (type !is FunctionValueType.Aggregate || (type.kind != null && type.kind != AggregateKind.LIST)) {
            fail("$name operates on a LIST variable but '${clipForMessage(variable)}' is not a LIST")
        }
        val element = if (kind == MutationKind.INSERT) expr(actuals[1].expression(), sc.scope) else null
        val position = expr(actuals[expected - 1].expression(), sc.scope)
        return FunctionStatement.AggregateMutation(kind, variable, element, position)
    }

    // A bare identifier parses as simpleFactor -> enumerationReference without a typeRef (see the builder's
    // note); `(x)`, `-x`, `x[1]` and `x + 0` take other paths and are not plain variables.
    private fun bareIdentifier(ctx: ExpressParser.ExpressionContext): String? {
        if (ctx.relOpExtended() != null) return null
        val simple = ctx.simpleExpression(0)
        if (simple.term().size != 1) return null
        val term = simple.term(0)
        if (term.factor().size != 1) return null
        val factor = term.factor(0)
        if (factor.simpleFactor().size != 1) return null
        val reference = factor.simpleFactor(0).enumerationReference() ?: return null
        if (reference.typeRef() != null) return null
        return reference
            .enumerationRef()
            .enumerationId()
            .text
            .lowercase()
    }

    private fun simple(
        ctx: ExpressParser.SimpleExpressionContext,
        scope: FunctionScope,
    ): WhereRuleExpression = WhereRuleExpressionBuilder.buildFunctionSimpleExpression(ctx, options, scope, calls)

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
                val type = mapType(formal.parameterType(), 0, allowGenericArray = true)
                for (id in formal.parameterId()) {
                    val name = id.text.lowercase()
                    if (!seen.add(name)) fail("duplicate parameter name '${clipForMessage(name)}'")
                    result += FunctionParameter(name, type)
                }
            }
            if (result.size > MAX_PARAMETERS) fail("more than $MAX_PARAMETERS parameters")
            return result
        }

        fun procedureParameters(head: ExpressParser.ProcedureHeadContext): List<FunctionParameter> {
            val result = mutableListOf<FunctionParameter>()
            val seen = HashSet<String>()
            for (parameter in head.procedureHeadParameter()) {
                val formal = parameter.formalParameter()
                val type = mapType(formal.parameterType(), 0, allowGenericArray = true)
                for (id in formal.parameterId()) {
                    val name = id.text.lowercase()
                    if (!seen.add(name)) fail("duplicate parameter name '${clipForMessage(name)}'")
                    result += FunctionParameter(name, type, parameter.VAR() != null)
                }
            }
            if (result.size > MAX_PARAMETERS) fail("more than $MAX_PARAMETERS parameters")
            return result
        }

        fun mapType(
            ctx: ExpressParser.ParameterTypeContext,
            depth: Int,
            allowGenericArray: Boolean = false,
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
                if (it.UNIQUE() != null) fail("LIST with UNIQUE")
                return aggregate(AggregateKind.LIST, it.parameterType(), depth, aggregateBounds(it.boundSpec(), "LIST"))
            }
            general.generalSetType()?.let {
                return aggregate(AggregateKind.SET, it.parameterType(), depth, aggregateBounds(it.boundSpec(), "SET"))
            }
            general.generalBagType()?.let {
                return aggregate(AggregateKind.BAG, it.parameterType(), depth, aggregateBounds(it.boundSpec(), "BAG"))
            }
            general.generalArrayType()?.let {
                if (it.UNIQUE() != null) fail("ARRAY with UNIQUE")
                val spec = it.boundSpec()
                if (spec == null && !allowGenericArray) fail("ARRAY without bounds outside a parameter")
                val mapped = mapType(it.parameterType(), depth + 1)
                if (mapped is FunctionValueType.Aggregate || mapped is FunctionValueType.ArrayOf) {
                    fail("nested aggregate types")
                }
                if (mapped is FunctionValueType.Binary) fail("ARRAY OF BINARY (aggregates of BINARY are not modelled)")
                if (spec == null) return FunctionValueType.ArrayOf(null, null, it.OPTIONAL() != null, mapped)
                val lower = arrayBound(spec.bound1().text)
                val upper = arrayBound(spec.bound2().text)
                if (lower > upper) fail("ARRAY bounds [$lower:$upper] are empty")
                try {
                    Math.addExact(Math.subtractExact(upper, lower), 1L)
                } catch (_: ArithmeticException) {
                    fail("ARRAY bounds [$lower:$upper] are too large")
                }
                return FunctionValueType.ArrayOf(lower, upper, it.OPTIONAL() != null, mapped)
            }
            fail("generic type '${clipForMessage(ctx.text)}'")
        }

        // An ARRAY bound is an integer literal with an optional sign; expressions, parameters and `?` are refused.
        private fun arrayBound(text: String): Long {
            if (!ARRAY_BOUND.matches(text)) fail("ARRAY bound '${clipForMessage(text)}' must be an integer literal")
            return text.toLongOrNull() ?: fail("ARRAY bound '${clipForMessage(text)}' is too large")
        }

        private val ARRAY_BOUND = Regex("[+-]?[0-9]{1,30}")

        // LIST/SET/BAG bounds (ADR-0163): non-negative integer literals; the upper bound may be `?`.
        private fun aggregateBounds(
            spec: ExpressParser.BoundSpecContext?,
            label: String,
        ): FunctionValueType.AggregateBounds? {
            if (spec == null) return null
            val lowerText = spec.bound1().text
            val upperText = spec.bound2().text
            val lower = aggregateBound(lowerText, label)
            val upper = if (upperText == "?") null else aggregateBound(upperText, label)
            if (upper != null && lower > upper) fail("$label bounds [$lower:$upper] are empty")
            return FunctionValueType.AggregateBounds(lower, upper)
        }

        private fun aggregateBound(
            text: String,
            label: String,
        ): Long {
            if (!AGGREGATE_BOUND.matches(text)) {
                fail("$label bound '${clipForMessage(text)}' must be a non-negative integer literal or ?")
            }
            return text.toLongOrNull() ?: fail("$label bound '${clipForMessage(text)}' is too large")
        }

        private val AGGREGATE_BOUND = Regex("[0-9]{1,30}")

        private fun aggregate(
            kind: AggregateKind?,
            element: ExpressParser.ParameterTypeContext,
            depth: Int,
            bounds: FunctionValueType.AggregateBounds? = null,
        ): FunctionValueType {
            val mapped = mapType(element, depth + 1)
            if (mapped is FunctionValueType.Aggregate || mapped is FunctionValueType.ArrayOf) {
                fail("nested aggregate types")
            }
            if (mapped is FunctionValueType.Binary) fail("aggregate OF BINARY (aggregates of BINARY are not modelled)")
            return FunctionValueType.Aggregate(kind, mapped, bounds)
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
                ctx.binaryType() != null -> {
                    if (ctx.binaryType().widthSpec() != null) fail("BINARY with a width specification")
                    FunctionValueType.Binary
                }
                else -> fail("type '${clipForMessage(ctx.text)}'")
            }
    }
}
