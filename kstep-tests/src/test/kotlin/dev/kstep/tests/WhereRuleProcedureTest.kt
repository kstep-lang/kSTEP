package dev.kstep.tests

import dev.kstep.express.semantic.ExpressFunction
import dev.kstep.express.semantic.ExpressProcedure
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.SchemaFunctionIntrinsics
import dev.kstep.express.validation.SchemaFunctionLibrary
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun callerWith(
    call: String,
    result: String,
    local: String = "r : INTEGER;",
): String = fnDecl("f", "$call RETURN ($result);", locals = local)

/** User PROCEDUREs in WHERE-rule FUNCTIONs: VAR copy-in/copy-out, call rules, errors (ADR-0128). */
class WhereRuleProcedureTest :
    StringSpec({
        val setSeven = procDecl("set_seven", "r := 7;", params = "VAR r : INTEGER")

        "a VAR out-parameter writes the caller's unset LOCAL" {
            val lib = functionLibrary(setSeven, callerWith("set_seven(r);", "r = 7"))
            ruleHolds("f(SELF.n)", nAttr(1), lib) shouldBe true
        }

        "a VAR in/out-parameter sees the caller's value and writes the result back" {
            val bump =
                procDecl("bump", "IF r > 5 THEN r := 100; ELSE r := 1; END_IF;", params = "VAR r : INTEGER")
            val caller = fnDecl("f", "bump(r); RETURN (r = 100);", locals = "r : INTEGER := x;")
            val lib = functionLibrary(bump, caller)
            ruleHolds("f(SELF.n)", nAttr(10), lib) shouldBe true
            ruleHolds("f(SELF.n)", nAttr(2), lib) shouldBe false
        }

        "a VAR can be passed through a chain of procedures" {
            val lib =
                functionLibrary(
                    procDecl("inner", "a := 9;", params = "VAR a : INTEGER"),
                    procDecl("outer_p", "inner(b);", params = "VAR b : INTEGER"),
                    callerWith("outer_p(r);", "r = 9"),
                )
            ruleHolds("f(SELF.n)", nAttr(1), lib) shouldBe true
        }

        "an early RETURN; still copies the VAR values out, later statements do not run" {
            val lib =
                functionLibrary(
                    procDecl("early", "r := 1; RETURN; r := 2;", params = "VAR r : INTEGER"),
                    callerWith("early(r);", "r = 1"),
                )
            ruleHolds("f(SELF.n)", nAttr(1), lib) shouldBe true
        }

        "a procedure without parameters can be called as a bare statement" {
            val lib = functionLibrary(procDecl("noop", ";"), callerWith("noop;", "TRUE", local = ""))
            ruleHolds("f(SELF.n)", nAttr(1), lib) shouldBe true
        }

        "a procedure may call a function in an expression" {
            val lib =
                functionLibrary(
                    fnDecl("is_pos", "RETURN (x > 0);"),
                    procDecl("check", "r := is_pos(v);", params = "v : INTEGER; VAR r : BOOLEAN"),
                    callerWith("check(x, b);", "b", local = "b : BOOLEAN;"),
                )
            ruleHolds("f(SELF.n)", nAttr(3), lib) shouldBe true
            ruleHolds("f(SELF.n)", nAttr(-3), lib) shouldBe false
        }

        "a non-VAR argument is an ordinary expression" {
            val lib =
                functionLibrary(
                    procDecl("copy_in", "r := v;", params = "v : INTEGER; VAR r : INTEGER"),
                    callerWith("copy_in((x), r);", "r = x"),
                )
            ruleHolds("f(SELF.n)", nAttr(5), lib) shouldBe true
        }

        "the semantic model captures procedures with name, line and text" {
            val schema =
                dev.kstep.express.semantic.ExpressSemanticModelBuilder
                    .build("SCHEMA s;\n${setSeven}\nEND_SCHEMA;\n")
                    .schemas
                    .single()
            schema.procedures.map { it.name } shouldContainExactly listOf("set_seven")
            schema.procedures.single().sourceLine shouldBe 2
            schema.procedures.single().rawText shouldContain "END_PROCEDURE"
            schema.functions shouldBe emptyList()
        }

        "parseProcedureDecl rejects trailing input and a schema without procedures has none" {
            shouldThrow<dev.kstep.express.ExpressSyntaxException> {
                dev.kstep.express.ExpressParserFactory
                    .parseProcedureDecl("$setSeven\nFOO")
            }
            dev.kstep.express.ExpressParserFactory
                .parseProcedureDecl(
                    setSeven,
                ).procedureHead()
                .procedureId()
                .text shouldBe
                "set_seven"
            dev.kstep.express.semantic.ExpressSemanticModelBuilder
                .build("SCHEMA s;\nEND_SCHEMA;\n")
                .schemas
                .single()
                .procedures shouldBe emptyList()
        }

        "a procedure is refused in an expression" {
            val lib = functionLibrary(setSeven, callerWith("set_seven(r);", "r = 7"))
            fnUnsupported("set_seven(SELF.n)", lib) shouldContain "cannot be used in an expression"
            lib.procedureNames shouldBe setOf("set_seven")
            lib.functionNames shouldBe setOf("f")
        }

        "a function cannot be called as a statement" {
            val lib = functionLibrary(fnDecl("g", "RETURN (TRUE);"), fnDecl("f", "g(x); RETURN (TRUE);"))
            fnUnsupported("f(SELF.n)", lib) shouldContain "cannot be called as a statement"
        }

        "REMOVE on a non-VAR parameter is a build error that names REMOVE" {
            val lib = functionLibrary(fnDecl("f", "REMOVE(x, 1); RETURN (TRUE);"))
            fnUnsupported("f(SELF.n)", lib) shouldContain "REMOVE"
        }

        "an undeclared procedure and an arity mismatch are build errors" {
            fnUnsupported("f(SELF.n)", functionLibrary(callerWith("nope(r);", "TRUE"))) shouldContain
                "undeclared PROCEDURE"
            fnUnsupported("f(SELF.n)", functionLibrary(setSeven, callerWith("set_seven(r, r);", "TRUE"))) shouldContain
                "expects 1 arguments but got 2"
            fnUnsupported("f(SELF.n)", functionLibrary(setSeven, callerWith("set_seven;", "TRUE"))) shouldContain
                "expects 1 arguments but got 0"
        }

        "a VAR argument must be a plain assignable variable of the caller" {
            val cases =
                mapOf(
                    "a literal" to callerWith("set_seven(3);", "TRUE"),
                    "an expression" to callerWith("set_seven((r));", "TRUE"),
                    "a function parameter" to callerWith("set_seven(x);", "TRUE"),
                    "a loop variable" to callerWith("REPEAT i := 1 TO 2; set_seven(i); END_REPEAT;", "TRUE"),
                )
            for ((label, caller) in cases) {
                val message = fnUnsupported("f(SELF.n)", functionLibrary(setSeven, caller))
                check("VAR" in message) { "$label: $message" }
            }
        }

        "the same variable at two VAR positions is refused as aliasing" {
            val two = procDecl("two", "a := 1; b := 2;", params = "VAR a : INTEGER; VAR b : INTEGER")
            val message = fnUnsupported("f(SELF.n)", functionLibrary(two, callerWith("two(r, r);", "TRUE")))
            message shouldContain "aliasing"
        }

        "a non-VAR parameter is not assignable, RETURN(x) is refused in a procedure" {
            val assign = procDecl("p1", "v := 1;", params = "v : INTEGER")
            fnUnsupported("f(SELF.n)", functionLibrary(assign, callerWith("p1(x);", "TRUE"))) shouldContain
                "not a declared LOCAL"
            val ret = procDecl("p2", "RETURN (1);")
            fnUnsupported("f(SELF.n)", functionLibrary(ret, callerWith("p2;", "TRUE"))) shouldContain
                "RETURN with a value in a PROCEDURE"
        }

        "a procedure does not see the caller's scope, including its loop variable" {
            val peek = procDecl("peek", "r := i;", params = "VAR r : INTEGER")
            val caller = callerWith("REPEAT i := 1 TO 2; peek(r); END_REPEAT;", "TRUE")
            fnUnsupported("f(SELF.n)", functionLibrary(peek, caller)) shouldContain "unknown identifier 'i'"
        }

        "an unsupported procedure behind a function is reported with the call chain" {
            val bad = procDecl("bad_p", "ALIAS a FOR r; ; END_ALIAS;", params = "VAR r : INTEGER")
            val message = fnUnsupported("f(SELF.n)", functionLibrary(bad, callerWith("bad_p(r);", "TRUE")))
            message shouldContain "f -> bad_p"
            message shouldContain "ALIAS"
        }

        "an unused, unsupported procedure does not break the library" {
            val lib =
                functionLibrary(
                    procDecl("bad_p", "ALIAS a FOR r; ; END_ALIAS;", params = "VAR r : INTEGER"),
                    fnDecl("is_pos", "RETURN (x > 0);"),
                )
            ruleHolds("is_pos(SELF.n)", nAttr(1), lib) shouldBe true
        }

        "a FUNCTION and a PROCEDURE with the same name are refused" {
            val e =
                shouldThrow<IllegalArgumentException> {
                    SchemaFunctionLibrary.fromDeclarations(
                        listOf(ExpressFunction("Dup", "FUNCTION Dup : BOOLEAN; RETURN (TRUE); END_FUNCTION;", 1)),
                        listOf(ExpressProcedure("dup", "PROCEDURE dup; END_PROCEDURE;", 5)),
                    )
                }
            e.message.orEmpty() shouldContain "declared twice"
        }

        "a procedure named like an AP242 intrinsic is unusable" {
            val name = SchemaFunctionIntrinsics.ALL_NAMES.first()
            val lib = functionLibrary(procDecl(name, ";"), callerWith("$name;", "TRUE", local = ""))
            fnUnsupported("f(SELF.n)", lib) shouldContain "intrinsic"
        }

        "reading an unset VAR parameter is an evaluation error" {
            val lib =
                functionLibrary(
                    procDecl("readit", "s := r;", params = "VAR r : INTEGER; VAR s : INTEGER"),
                    callerWith("readit(r, q);", "TRUE", local = "r : INTEGER; q : INTEGER;"),
                )
            fnEvalError("f(SELF.n)", nAttr(1), lib) shouldContain "never assigned"
        }

        "argument and copy-out type errors are evaluation errors" {
            val typed = procDecl("typed", ";", params = "v : INTEGER")
            fnEvalError(
                "f(SELF.n)",
                nAttr(1),
                functionLibrary(typed, callerWith("typed('a');", "TRUE", local = "")),
            ) shouldContain
                "has incompatible value"
            val widen = procDecl("widen", "n := 1.5;", params = "VAR n : NUMBER")
            fnEvalError("f(SELF.n)", nAttr(1), functionLibrary(widen, callerWith("widen(r);", "TRUE"))) shouldContain
                "does not fit"
        }

        "recursion through procedures and mixed recursion hit the call-depth budget" {
            val self = functionLibrary(procDecl("again", "again;"), callerWith("again;", "TRUE", local = ""))
            fnEvalError("f(SELF.n)", nAttr(1), self) shouldContain "call depth exceeds"
            val mixed =
                functionLibrary(
                    procDecl("pp", "r := ff(1);", params = "VAR r : BOOLEAN"),
                    fnDecl("ff", "pp(b); RETURN (b);", locals = "b : BOOLEAN;"),
                )
            fnEvalError("ff(SELF.n)", nAttr(1), mixed) shouldContain "call depth exceeds"
        }

        "the call-depth limit applies exactly across functions and procedures" {
            val limits = FunctionEvaluationLimits(maxCallDepth = 3)
            val p2 = procDecl("p2", "r := 1;", params = "VAR r : INTEGER")
            val p1 = procDecl("p1", "p2(r);", params = "VAR r : INTEGER")
            val p3 = procDecl("p3", "p2(r);", params = "VAR r : INTEGER")
            val p1deep = procDecl("p1d", "p3(r);", params = "VAR r : INTEGER")
            val ok = functionLibrary(p2, p1, callerWith("p1(r);", "r = 1"), limits = limits)
            ruleHolds("f(SELF.n)", nAttr(1), ok) shouldBe true
            val tooDeep = functionLibrary(p2, p3, p1deep, callerWith("p1d(r);", "r = 1"), limits = limits)
            fnEvalError("f(SELF.n)", nAttr(1), tooDeep) shouldContain "call depth exceeds 3"
        }
    })
