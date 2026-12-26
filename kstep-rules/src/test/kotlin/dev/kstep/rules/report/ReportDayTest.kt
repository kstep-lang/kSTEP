package dev.kstep.rules.report

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

class ReportDayTest :
    FunSpec({
        test("a day of the years 1 to 9999 is read") {
            parseReportDay("2026-01-31") shouldBe LocalDate.of(2026, 1, 31)
            parseReportDay("0001-01-01") shouldBe LocalDate.of(1, 1, 1)
            parseReportDay("9999-12-31") shouldBe LocalDate.of(9999, 12, 31)
        }

        test("everything else is null") {
            val bad =
                listOf("2026-02-30", "26-1-1", "0000-01-01", "+12026-01-01", "today", "", " 2026-01-01", "2026-01-01\n")
            bad.map { parseReportDay(it) } shouldBe List(bad.size) { null }
        }
    })
