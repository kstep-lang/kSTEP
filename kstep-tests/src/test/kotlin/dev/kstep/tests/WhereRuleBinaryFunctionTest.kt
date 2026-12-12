package dev.kstep.tests

import dev.kstep.express.validation.UnsupportedWhereExpressionException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** BINARY values in FUNCTIONs (ADR-0147). */
class WhereRuleBinaryFunctionTest :
    StringSpec({
        "BINARY works as parameter, LOCAL and result" {
            val id = fnDecl("id", "RETURN (b);", params = "b : BINARY", result = "BINARY")
            val use = fnDecl("f", "RETURN ((c = %0010) AND (BLENGTH(c) = 4));", locals = "c : BINARY := id(%0010);")
            ruleHolds("f(SELF.n)", nAttr(1), functionLibrary(id, use)) shouldBe true
        }

        "CASE selects on BINARY labels" {
            val decl =
                fnDecl(
                    "f",
                    "CASE b OF %01 : RETURN (1); %10 : RETURN (2); OTHERWISE : RETURN (3); END_CASE; RETURN (0);",
                    params = "b : BINARY",
                    result = "INTEGER",
                )
            val lib = functionLibrary(decl)
            ruleHolds("(f(%01) = 1) AND (f(%10) = 2) AND (f(%1) = 3)", nAttr(1), lib) shouldBe true
        }

        "a BINARY argument for an INTEGER parameter is a type error" {
            val decl = fnDecl("f", "RETURN (TRUE);", params = "x : INTEGER")
            fnEvalError("f(%01)", nAttr(1), functionLibrary(decl)) shouldContain "incompatible value"
        }

        "BINARY with a width is refused when the function is prepared" {
            for (type in listOf("BINARY(8)", "BINARY(8) FIXED")) {
                val library = functionLibrary(fnDecl("f", "RETURN (TRUE);", params = "x : $type"))
                val message =
                    shouldThrow<UnsupportedWhereExpressionException> { ruleHolds("f(%01)", nAttr(1), library) }
                        .message
                        .orEmpty()
                message shouldContain "width specification"
            }
        }

        "aggregates of BINARY are refused when the function is prepared" {
            for (type in listOf("ARRAY [1:2] OF BINARY", "LIST OF BINARY", "SET OF BINARY", "BAG OF BINARY")) {
                val library = functionLibrary(fnDecl("f", "RETURN (TRUE);", params = "x : $type"))
                val message =
                    shouldThrow<UnsupportedWhereExpressionException> { ruleHolds("f(%01)", nAttr(1), library) }
                        .message
                        .orEmpty()
                message shouldContain "OF BINARY"
            }
        }
    })
