package dev.kstep.tests

import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

/** The public factories of ARRAY and BINARY values (ADR-0147). */
class WhereRuleArrayValueTest :
    StringSpec({
        "of keeps the lower index and derives the upper index" {
            val one = WhereRuleValue.ArrayValue.of(1, listOf(intValue(1)))
            (one.lowerIndex to one.upperIndex) shouldBe (1L to 1L)
            val negative = WhereRuleValue.ArrayValue.of(-2, List(5) { intValue(it.toLong()) })
            (negative.lowerIndex to negative.upperIndex) shouldBe (-2L to 2L)
            negative.size shouldBe 5
        }

        "an empty array is refused" {
            shouldThrow<IllegalArgumentException> { WhereRuleValue.ArrayValue.of(1, emptyList()) }
        }

        "an upper index that overflows Long is refused" {
            shouldThrow<IllegalArgumentException> {
                WhereRuleValue.ArrayValue.of(Long.MAX_VALUE, listOf(intValue(1), intValue(2)))
            }
            WhereRuleValue.ArrayValue.of(Long.MAX_VALUE, listOf(intValue(1))).upperIndex shouldBe Long.MAX_VALUE
        }

        "a nested aggregate is not an element" {
            shouldThrow<IllegalArgumentException> {
                WhereRuleValue.ArrayValue.of(1, listOf(intList(1, 2, kind = AggregateKind.LIST)))
            }
        }

        "the element list is copied" {
            val source = mutableListOf<WhereRuleValue>(intValue(1))
            val array = WhereRuleValue.ArrayValue.of(1, source)
            source += intValue(2)
            array.size shouldBe 1
        }

        "a BINARY value keeps leading zeros and compares by its bits" {
            val a = WhereRuleValue.BinaryValue.of("0001")
            a.bitLength shouldBe 4
            (a == WhereRuleValue.BinaryValue.of("0001")) shouldBe true
            (a == WhereRuleValue.BinaryValue.of("1")) shouldBe false
        }

        "a BINARY value accepts only the bits 0 and 1" {
            shouldThrow<IllegalArgumentException> { WhereRuleValue.BinaryValue.of("012") }
            shouldThrow<IllegalArgumentException> { WhereRuleValue.BinaryValue.of("") }
        }

        "the string form of a long BINARY value is short".config(timeout = 30.seconds) {
            (
                WhereRuleValue.BinaryValue
                    .of("1".repeat(1_000_000))
                    .toString()
                    .length < 100
            ) shouldBe true
        }
    })
