package dev.kstep.geometry.drawing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** ADR-0179: the opt-in `today` keyword of the title block date. */
class TitleBlockTodayTest :
    FunSpec({
        val instant = Instant.parse("2026-12-23T23:59:59Z")
        val utc = Clock.fixed(instant, ZoneOffset.UTC)

        test("the keyword is exact and case-sensitive") {
            TitleBlockDate.isToday("today") shouldBe true
            for (other in listOf("Today", " today", "today ", "TODAY", "", "to day", "2026-12-23")) {
                TitleBlockDate.isToday(other) shouldBe false
            }
            TitleBlockDate.isToday(null) shouldBe false
            TitleBlockDate.TODAY_KEYWORD shouldBe "today"
        }

        test("the keyword resolves to the ISO date, everything else is untouched") {
            TitleBlockDate.resolveToday("today", utc) shouldBe "2026-12-23"
            TitleBlockDate.resolveToday("Today", utc) shouldBe "Today"
            TitleBlockDate.resolveToday("22.12.2026", utc) shouldBe "22.12.2026"
            TitleBlockDate.resolveToday(null, utc) shouldBe null
        }

        test("the date follows the zone of the clock") {
            val east = Clock.fixed(instant, ZoneOffset.ofHours(14))
            val west = Clock.fixed(instant, ZoneOffset.ofHours(-12))
            TitleBlockDate.resolveToday("today", east) shouldBe "2026-12-24"
            TitleBlockDate.resolveToday("today", west) shouldBe "2026-12-23"
        }

        test("the clock is not read unless the keyword is present") {
            val exploding =
                object : Clock() {
                    override fun getZone() = error("clock read")

                    override fun withZone(zone: java.time.ZoneId?) = this

                    override fun instant() = error("clock read")
                }
            TitleBlockDate.resolveToday("2026-01-01", exploding) shouldBe "2026-01-01"
            TitleBlockDate.resolveToday(null, exploding) shouldBe null
            TitleBlock(title = "t").withTodayResolved(exploding) shouldBe TitleBlock(title = "t")
        }

        test("withTodayResolved only changes the date") {
            val tb = TitleBlock("T", "N", "O", "C", "A", "today", "R", "D")
            tb.withTodayResolved(utc) shouldBe TitleBlock("T", "N", "O", "C", "A", "2026-12-23", "R", "D")
            TitleBlock(title = "today").withTodayResolved(utc) shouldBe TitleBlock(title = "today")
        }

        test("the model itself stays strict and plain: the keyword is valid free text there") {
            TitleBlock(date = "today").date shouldBe "today"
            TitleBlock.fromMap(mapOf("date" to "today")).date shouldBe "today"
        }
    })
