package dev.kstep.express.validation

/**
 * Thrown when a WHERE-rule `domainRule` expression uses a construct outside the supported
 * subset (comparisons, `SELF.attribute`, `AND`/`OR`/`NOT`, string/integer/real literals,
 * `EXISTS(<attribute>)`, and — behind opt-ins — `SIZEOF(USEDIN(SELF, '<role>'))` and
 * `SIZEOF(QUERY(...))`, and calls of user-declared `FUNCTION`s with a [SchemaFunctionLibrary], ADR-0127) — e.g. other function calls, `SIZEOF` of anything but `USEDIN`/`QUERY`, aggregate/set
 * operations, `QUERY` without its opt-in (and with it: navigation `v.attr` on the query variable, sources other
 * than `SELF.attr`, an enclosing variable or `USEDIN`; ADR-0126), arithmetic operators, or the tri-state
 * `LOGICAL` type. Mirrors
 * `dev.kstep.express.codegen.CodeGenException`'s "throw instead of silently doing the wrong
 * thing" philosophy: this evaluator is a small interpreter for the actually-occurring
 * subset, not a general EXPRESS expression evaluator.
 */
class UnsupportedWhereExpressionException(
    message: String,
) : RuntimeException(message)
