package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec

class ReportPathTest :
    FunSpec({
        val refused =
            listOf(
                "/etc/x",
                "C:\\x",
                "C:/x",
                "c:x",
                "\\\\srv\\s",
                "//srv/s",
                "a\\b",
                "../x",
                "a/../b",
                "a/..",
                "./a",
                "a/./b",
                "a//b",
                "a/",
                "",
                " ",
                "file:///x",
                "a\u0000b",
                "a\nb",
                "a".repeat(1025),
            )

        test("file paths must be relative, with '/' only") {
            for (path in refused) {
                shouldThrow<IllegalArgumentException> { ReportInput("script", path, HASH) }
                shouldThrow<IllegalArgumentException> { Evidence(path, HASH) }
                shouldThrow<IllegalArgumentException> { Subject("part", "a", file = path) }
            }
            for (path in listOf(
                "a/b.kts",
                "a..b",
                "..a",
                "a..",
                "my parts/a b.kts",
                "teile/w\u00fcrfel.kts",
                ".hidden",
            )) {
                ReportInput("script", path, HASH)
                Subject("part", "a", file = path)
            }
        }

        test("model paths and sources must not name a local place") {
            val local =
                listOf(
                    "/Users/x",
                    "\\x",
                    "C:\\x",
                    "c:/x",
                    "file:///x",
                    "FILE:x",
                    "  /Users/x",
                    "a/../b",
                    "..",
                    "a\\..",
                )
            for (path in local) {
                shouldThrow<IllegalArgumentException> { Subject("part", "a", path = path) }
                shouldThrow<IllegalArgumentException> { RequirementRef("r", HASH, source = path) }
            }
            for (path in listOf("A::B", "Vehicle::Engine", "https://example.org/a", "a/b", "a..b")) {
                Subject("part", "a", path = path)
                RequirementRef("r", HASH, source = path)
            }
        }
    })
