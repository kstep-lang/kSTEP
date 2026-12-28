package dev.kstep.cli

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files

/** The checks and the report format of `kstep print-job` (ADR-0222). */
class PrintJobReportTest :
    StringSpec({
        val support = PrintJobTestSupport
        val dir = Files.createTempDirectory("kstep-report").toRealPath()
        var number = 0

        afterSpec { dir.toFile().deleteRecursively() }

        val stl = stlBounds(support.tetrahedron().bytes)

        fun facts(text: String): GcodeFacts =
            scanGcode(Files.writeString(dir.resolve("g${number++}"), text, Charsets.ISO_8859_1))

        fun checks(
            text: String = support.GCODE,
            limits: PrintLimits = support.LIMITS,
        ): Map<String, CheckStatus> = fileChecks(stl, facts(text), limits).associate { it.id to it.status }

        "the STL bounds are read from the file" {
            stl.x shouldBe AxisRange(0.0, 10.0)
            stl.z shouldBe AxisRange(0.0, 10.0)
            val bytes = support.tetrahedron().bytes
            for (broken in listOf(ByteArray(10), ByteArray(84), bytes.copyOf(bytes.size - 1), bytes + 0)) {
                shouldThrow<IllegalArgumentException> { stlBounds(broken) }
            }
            val nan = bytes.copyOf()
            for (i in 96 until 100) nan[i] = -1
            shouldThrow<IllegalArgumentException> { stlBounds(nan) }
        }

        "a complete job passes every check" {
            checks().values.toSet() shouldBe setOf(CheckStatus.PASSED)
            verdictOf(fileChecks(stl, facts(support.GCODE), support.LIMITS)) shouldBe PrintVerdict.PASSED
        }

        "a value exactly on the limit passes, one beyond fails" {
            val exact =
                PrintLimits(AxisRange(10.0, 30.0), AxisRange(10.0, 20.0), AxisRange(0.2, 10.2), 210.0, 60.0)
            checks(limits = exact).values.toSet() shouldBe setOf(CheckStatus.PASSED)
            checks(limits = exact.copy(x = AxisRange(10.0, 29.9)))["gcode-positions"] shouldBe CheckStatus.FAILED
            checks(limits = exact.copy(maxNozzle = 209.0))["gcode-nozzle-temperature"] shouldBe CheckStatus.FAILED
            checks(limits = exact.copy(maxBed = 59.0))["gcode-bed-temperature"] shouldBe CheckStatus.FAILED
            checks(limits = exact.copy(z = AxisRange(0.2, 9.0)))["model-fits-volume"] shouldBe CheckStatus.FAILED
        }

        "not found or not understood is not checked" {
            val none = checks("G90\n")
            none["gcode-positions"] shouldBe CheckStatus.NOT_CHECKED
            none["gcode-nozzle-temperature"] shouldBe CheckStatus.NOT_CHECKED
            none["gcode-bed-temperature"] shouldBe CheckStatus.NOT_CHECKED
            none["gcode-extrudes"] shouldBe CheckStatus.FAILED
            checks(support.GCODE + "FOO\n")["gcode-commands-known"] shouldBe CheckStatus.NOT_CHECKED
            checks(support.GCODE + "M104\n")["gcode-nozzle-temperature"] shouldBe CheckStatus.NOT_CHECKED
            checks(support.GCODE + "G2 X12 Y10 I1 J0\n")["gcode-positions"] shouldBe CheckStatus.NOT_CHECKED
            val binary = checks("GCDE\u0000")
            binary["gcode-readable"] shouldBe CheckStatus.NOT_CHECKED
            binary.filterKeys { it != "model-fits-volume" }.values.toSet() shouldBe setOf(CheckStatus.NOT_CHECKED)
        }

        "a value outside the limit fails also when other things are open" {
            val result = checks(support.GCODE + "G2 X900 Y10 I1 J0\nM104 S900\nM104\n")
            result["gcode-positions"] shouldBe CheckStatus.FAILED
            result["gcode-nozzle-temperature"] shouldBe CheckStatus.FAILED
        }

        "failed comes before incomplete before passed" {
            fun check(status: CheckStatus) = PrintCheck("x", status, "")
            verdictOf(listOf(check(CheckStatus.PASSED))) shouldBe PrintVerdict.PASSED
            verdictOf(listOf(check(CheckStatus.PASSED), check(CheckStatus.NOT_CHECKED))) shouldBe
                PrintVerdict.INCOMPLETE
            verdictOf(listOf(check(CheckStatus.NOT_CHECKED), check(CheckStatus.FAILED))) shouldBe PrintVerdict.FAILED
            meshCheck(false).status shouldBe CheckStatus.FAILED
        }

        val report =
            PrintJobReport(
                kstepVersion = "0.0.0",
                verdict = PrintVerdict.PASSED,
                limits = PrintLimits(AxisRange(0.0, 1.0), AxisRange(0.0, 2.0), AxisRange(0.0, 3.0), 250.0, 100.0),
                files = linkedMapOf("job.gcode" to "ab"),
                inputs = listOf("a.csv" to "cd"),
                slicer = SlicerInfo("prusa-slicer", "ef", listOf("--export-gcode"), 0),
                generator = null,
                checks = listOf(meshCheck(true)),
            )

        "the report has one canonical form with line feeds" {
            val expected =
                """
                {
                    "schema": "print-job-report/0",
                    "kstepVersion": "0.0.0",
                    "verdict": "passed",
                    "limits": {
                        "x": {
                            "min": 0.0,
                            "max": 1.0
                        },
                        "y": {
                            "min": 0.0,
                            "max": 2.0
                        },
                        "z": {
                            "min": 0.0,
                            "max": 3.0
                        },
                        "maxNozzle": 250.0,
                        "maxBed": 100.0
                    },
                    "files": {
                        "job.gcode": "ab"
                    },
                    "inputs": [
                        {
                            "path": "a.csv",
                            "sha256": "cd"
                        }
                    ],
                    "slicer": {
                        "name": "prusa-slicer",
                        "sha256": "ef",
                        "arguments": [
                            "--export-gcode"
                        ],
                        "exitCode": 0
                    },
                    "generator": null,
                    "checks": [
                        {
                            "id": "mesh-closed",
                            "status": "passed",
                            "detail": "the exported mesh is closed"
                        }
                    ],
                    "notCovered": [
                        "liability",
                        "overhangs and supports",
                        "collisions",
                        "the printer's own moves (G28, G29, macros)",
                        "suitability of material and profile",
                        "strength",
                        "firmware"
                    ],
                    "notice": "Only the listed checks were made. This does not say that the job is safe to print."
                }
                """.trimIndent() + "\n"
            val text = printJobReportJson(report)
            text shouldBe expected
            parsePrintJobReport(text.toByteArray()) shouldBe report
            text.replace(PRINT_JOB_NOTICE, "") shouldNotContain "is safe"
        }

        "only the canonical form is accepted" {
            val text = printJobReportJson(report)

            fun parse(t: String) = parsePrintJobReport(t.toByteArray())
            parse(text.replace("\"verdict\": \"passed\"", "\"verdict\": \"passed\", \"verdict\": \"passed\"")) shouldBe
                null
            parse(text.replaceFirst("{", "{\"extra\": 1,")) shouldBe null
            parse(text.trim()) shouldBe null
            parse(text.replace("liability", "nothing")) shouldBe null
            parse("[]") shouldBe null
            parse("{") shouldBe null
            parse("{\"a\":".repeat(50_000) + "1" + "}".repeat(50_000)) shouldBe null
        }

        "a check line shows no control characters" {
            checkLine(PrintCheck("id", CheckStatus.FAILED, "a\u001b[2J\nb")) shouldContain "a?[2J b"
        }
    })
