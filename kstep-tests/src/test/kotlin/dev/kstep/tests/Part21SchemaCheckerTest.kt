package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

// An invented schema about a toy shed. Nothing here is taken from a standard.
private val MINI =
    """
    SCHEMA mini_shed;
    TYPE weight = REAL;
    END_TYPE;
    TYPE colour = ENUMERATION OF (red, green);
    END_TYPE;
    TYPE count_or_thing = SELECT (weight, thing);
    END_TYPE;
    TYPE open_bag = LIST [1:?] OF thing;
    END_TYPE;
    ENTITY thing ABSTRACT SUPERTYPE;
      label : STRING;
    END_ENTITY;
    ENTITY tool SUBTYPE OF (thing);
      size : INTEGER;
    END_ENTITY;
    ENTITY sharp SUBTYPE OF (thing);
      edge : OPTIONAL weight;
    END_ENTITY;
    ENTITY axe SUBTYPE OF (tool, sharp);
    DERIVE
      SELF\tool.size : INTEGER := 1;
    END_ENTITY;
    ENTITY shelf;
      items : SET [1:2] OF thing;
      main : thing;
      paint : colour;
      load : count_or_thing;
      tidy : BOOLEAN;
      extra : open_bag;
    END_ENTITY;
    ENTITY tool_shelf SUBTYPE OF (shelf);
      SELF\shelf.main : tool;
    END_ENTITY;
    END_SCHEMA;
    """.trimIndent()

private val checker = Part21SchemaChecker(ExpressSemanticModelBuilder.build(MINI).schemas.single())

private fun str(s: String) = Part21Value.Str(s)

private fun num(s: String) = Part21Value.Num(s)

private fun ref(i: Int) = Part21Value.Ref(i)

private fun refs(vararg i: Int) = Part21Value.ListValue(i.map { ref(it) })

private fun enumeration(s: String) = Part21Value.Enumeration(s)

private fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

private val tool = simple(1, "TOOL", str("saw"), num("3"))
private val sharp = simple(2, "SHARP", str("knife"), Part21Value.Unset)
private val axe = simple(3, "AXE", str("axe"), Part21Value.Derived, num("1.5"))

private fun shelf(
    name: String = "SHELF",
    items: Part21Value = refs(1, 2),
    main: Part21Value = ref(2),
    paint: Part21Value = enumeration("RED"),
    load: Part21Value = Part21Value.Typed("WEIGHT", listOf(num("2."))),
    tidy: Part21Value = enumeration("T"),
    extra: Part21Value = refs(1),
) = simple(10, name, items, main, paint, load, tidy, extra)

private fun findings(vararg instances: Part21EntityInstance): List<String> =
    checker.check(listOf<Part21EntityInstance>(tool, sharp, axe) + instances).findings.map { it.message }

class Part21SchemaCheckerTest :
    StringSpec({
        "good instances have no finding, and an unjudged type is reported as unchecked" {
            val result = checker.check(listOf(tool, sharp, axe, shelf()))
            result.findings.shouldBeEmpty()
            result.checked shouldBe 4
            result.uncheckedTypes shouldContain "open_bag"
        }

        "the filter limits what is checked" {
            checker.check(listOf(tool, simple(9, "NOPE")), only = { it == 1 }).checked shouldBe 1
        }

        "unknown, abstract and argument count" {
            findings(simple(9, "NOPE")).single() shouldContain "unknown entity"
            findings(simple(9, "THING", str("x"))).single() shouldContain "abstract"
            findings(simple(9, "TOOL", str("x"))).single() shouldContain "expected 2 arguments"
        }

        "the diamond lists the shared supertype once and a derived attribute must be a star" {
            findings().shouldBeEmpty()
            findings(simple(9, "AXE", str("a"), num("2"), num("1."))).single() shouldContain "must be '*'"
            findings(simple(9, "TOOL", str("a"), Part21Value.Derived)).single() shouldContain "not derived"
        }

        "dollar only for optional" {
            findings(simple(9, "SHARP", Part21Value.Unset, Part21Value.Unset)).single() shouldContain "not optional"
        }

        "simple types" {
            findings(simple(9, "TOOL", str("a"), num("2."))).single() shouldContain "INTEGER"
            findings(simple(9, "SHARP", str("a"), num("2"))).single() shouldContain "REAL"
            findings(simple(9, "SHARP", num("1"), num("2."))).single() shouldContain "STRING"
            findings(shelf(tidy = enumeration("U"))).single() shouldContain "BOOLEAN"
            findings(shelf(paint = enumeration("BLUE"))).single() shouldContain "item of colour"
        }

        "references, subtypes and a redeclared narrower type" {
            findings(shelf(main = ref(99))).single() shouldContain "no instance"
            findings(shelf(main = ref(3))).shouldBeEmpty()
            findings(shelf(name = "TOOL_SHELF", main = ref(1))).shouldBeEmpty()
            findings(shelf(name = "TOOL_SHELF", main = ref(2))).single() shouldContain "is not a tool"
        }

        "select: an entity or a typed value of a member type" {
            findings(shelf(load = ref(1))).shouldBeEmpty()
            findings(shelf(load = num("2."))).single() shouldContain "select"
            findings(shelf(load = Part21Value.Typed("COLOUR", listOf(num("2."))))).single() shouldContain "select"
            findings(shelf(load = Part21Value.Typed("WEIGHT", listOf(str("x"))))).single() shouldContain "select"
        }

        "sets have bounds and no repeated element" {
            findings(shelf(items = refs())).single() shouldContain "fewer"
            findings(shelf(items = refs(1, 2, 3))).single() shouldContain "more than"
            findings(shelf(items = refs(1, 1))).single() shouldContain "repeated"
        }

        "complex instances need every supertype, alphabetical parts and own attributes only" {
            fun part(
                name: String,
                vararg args: Part21Value,
            ) = Part21InstancePart(name, args.toList())

            fun complex(vararg parts: Part21InstancePart) = Part21ComplexInstance(9, parts.toList())

            val thing = part("THING", str("x"))
            findings(complex(part("SHARP", Part21Value.Unset), thing, part("TOOL", num("1")))).shouldBeEmpty()
            findings(complex(thing, part("SHARP", Part21Value.Unset))).single() shouldContain "alphabetical"
            findings(complex(part("TOOL", num("1")))).single() shouldContain "'thing' is missing"
            findings(complex(thing)).single() shouldContain "without a subtype"
            findings(complex(thing, part("TOOL", str("x"), num("1")))).single() shouldContain "expected 1 arguments"
        }
    })
