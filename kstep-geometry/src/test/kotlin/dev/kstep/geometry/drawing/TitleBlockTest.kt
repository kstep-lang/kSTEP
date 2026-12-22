package dev.kstep.geometry.drawing

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class TitleBlockTest :
    FunSpec({
        test("empty block is valid and has no fields set") {
            TitleBlock().fields().all { it.second == null } shouldBe true
        }
        test("limit of 120 code points holds, 121 fails") {
            TitleBlock(title = "a".repeat(120)).title!!.length shouldBe 120
            shouldThrow<IllegalArgumentException> { TitleBlock(title = "a".repeat(121)) }
            // 120 emoji are 240 chars but 120 code points
            TitleBlock(owner = "\uD83D\uDE00".repeat(120))
            shouldThrow<IllegalArgumentException> { TitleBlock(owner = "\uD83D\uDE00".repeat(121)) }
        }
        test("empty and control values are rejected without echoing the value") {
            shouldThrow<IllegalArgumentException> { TitleBlock(title = "") }
            val e = shouldThrow<IllegalArgumentException> { TitleBlock(creator = "secret\u0000text") }
            e.message!! shouldNotContain "secret"
            e.message!! shouldNotContain "\u0000"
            shouldThrow<IllegalArgumentException> { TitleBlock(date = "a\nb") }
            shouldThrow<IllegalArgumentException> { TitleBlock(date = "a\u2028b") }
            shouldThrow<IllegalArgumentException> { TitleBlock(date = "a\u2029b") }
            shouldThrow<IllegalArgumentException> { TitleBlock(date = "a\uD800b") }
        }
        test("fromMap builds a block and FIELD_IDS match fields order") {
            TitleBlock.fromMap(mapOf("title" to "T", "revision" to "B")) shouldBe
                TitleBlock(title = "T", revision = "B")
            TitleBlock().fields().map { it.first } shouldBe TitleBlock.FIELD_IDS
        }
        test("non-ASCII text is accepted") {
            TitleBlock(title = "Bauteil \u00E4\u00F6\u00FC \u4E2D\u6587").title!!.isNotEmpty() shouldBe true
        }
    })
