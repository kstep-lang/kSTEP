package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** `resolveCommand` for `kstep export --target/--all-targets` (ADR-0065): pure, no process. */
class ExportTargetsResolveTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("export", *args))

        "--set is repeatable and splits at the last equals sign" {
            resolve("a.kstep.kts", "--set", "PLT-001.width=120", "--set", "A=B.w=-.5e+1") shouldBe
                CliCommand.Export(
                    scriptPath = "a.kstep.kts",
                    outPath = null,
                    jsonOutput = false,
                    parameters = mapOf("PLT-001.width" to 120.0, "A=B.w" to -5.0),
                )
        }

        "--kinematics is read with and without a target choice" {
            resolve("a.kstep.kts", "--kinematics") shouldBe
                CliCommand.Export(scriptPath = "a.kstep.kts", outPath = null, jsonOutput = false, kinematics = true)
            resolve("a.kstep.kts", "--kinematics", "--all-targets") shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.All,
                    outDir = null,
                    force = false,
                    jsonOutput = false,
                    kinematics = true,
                )
        }

        "--validation-properties is read with and without a target choice" {
            resolve("a.kstep.kts", "--validation-properties") shouldBe
                CliCommand.Export(
                    scriptPath = "a.kstep.kts",
                    outPath = null,
                    jsonOutput = false,
                    validationProperties = true,
                )
            resolve("a.kstep.kts", "--validation-properties", "--all-targets") shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.All,
                    outDir = null,
                    force = false,
                    jsonOutput = false,
                    validationProperties = true,
                )
        }

        "--set also applies to declared targets" {
            resolve("a.kstep.kts", "--set", "A.w=2.", "--target", "step") shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.Named(listOf("step")),
                    outDir = null,
                    force = false,
                    jsonOutput = false,
                    parameters = mapOf("A.w" to 2.0),
                )
        }

        "a malformed --set is a usage error" {
            val bad =
                listOf("A.w", "=1", "A.w=", "A.w=NaN", "A.w=Infinity", "A.w=8d", "A.w=0x1p3", "A.w= 1", "A.w=1e999") +
                    "A.w=1e1000" + "A.w=${"1".repeat(33)}" + "A.w=1,5"
            for (text in bad) {
                resolve("a.kstep.kts", "--set", text).shouldBeInstanceOf<CliCommand.UsageError>()
            }
            resolve("a.kstep.kts", "--set") shouldBe CliCommand.UsageError("export", "--set needs a value")
            resolve("a.kstep.kts", "--set", "A.w=1", "--set", "A.w=2") shouldBe
                CliCommand.UsageError("export", "--set A.w given twice")
        }

        "--target step parses to a named selection" {
            resolve("a.kstep.kts", "--target", "step") shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.Named(listOf("step")),
                    outDir = null,
                    force = false,
                    jsonOutput = false,
                )
        }

        "--target is repeatable, keeps its order and takes names verbatim, also with a leading --" {
            resolve("a.kstep.kts", "--target", "stl", "--target", "--odd.stl", "--target", "b.step") shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.Named(listOf("stl", "--odd.stl", "b.step")),
                    outDir = null,
                    force = false,
                    jsonOutput = false,
                )
        }

        "--all-targets with every option parses, in any order" {
            resolve(
                "--output",
                "json",
                "--force",
                "--tolerance",
                "0.25",
                "a.kstep.kts",
                "--all-targets",
                "--out-dir",
                "dir",
                "--validate",
                "--require-geometry",
            ) shouldBe
                CliCommand.ExportTargets(
                    scriptPath = "a.kstep.kts",
                    selection = ExportTargetSelection.All,
                    outDir = "dir",
                    force = true,
                    jsonOutput = true,
                    validate = true,
                    requireGeometry = true,
                    toleranceMm = 0.25,
                )
        }

        "six targets are accepted, seven are not" {
            val six =
                arrayOf(
                    "--target",
                    "step",
                    "--target",
                    "glb",
                    "--target",
                    "stl",
                    "--target",
                    "3mf",
                    "--target",
                    "dxf",
                    "--target",
                    "svg",
                )
            (resolve("a.kstep.kts", *six) is CliCommand.ExportTargets) shouldBe true
            resolve("a.kstep.kts", *six, "--target", "x.step").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "forbidden combinations resolve to UsageError (exit 2)" {
            resolve("a.kstep.kts", "--out", "x.step", "--target", "step").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--out", "x.step", "--all-targets").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--target", "step", "--all-targets").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve(
                "a.kstep.kts",
                "--all-targets",
                "--out-dir",
                "a",
                "--out-dir",
                "b",
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--target", "step", "--target", "step").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--all-targets", "--tolerance", "abc").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--target").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--all-targets", "--out-dir").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--all-targets", "--tolerance").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("--all-targets").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "b.kstep.kts", "--all-targets").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "--out-dir, --force and --tolerance without a target choice stay unknown flags" {
            resolve("a.kstep.kts", "--out-dir", "d").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--force").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("a.kstep.kts", "--tolerance", "0.1").shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "every old form resolves to the very same Export as before" {
            val old =
                mapOf(
                    listOf("a.kstep.kts") to CliCommand.Export("a.kstep.kts", null, false),
                    listOf("a.kstep.kts", "--out", "b.step") to CliCommand.Export("a.kstep.kts", "b.step", false),
                    listOf("a.kstep.kts", "--output", "json") to CliCommand.Export("a.kstep.kts", null, true),
                    listOf("a.kstep.kts", "--validate") to
                        CliCommand.Export("a.kstep.kts", null, false, validate = true),
                    listOf("a.kstep.kts", "--require-geometry") to
                        CliCommand.Export("a.kstep.kts", null, false, requireGeometry = true),
                    listOf("--output", "json", "--out", "b.step", "a.kstep.kts", "--validate", "--require-geometry") to
                        CliCommand.Export("a.kstep.kts", "b.step", true, validate = true, requireGeometry = true),
                )
            for ((args, expected) in old) resolve(*args.toTypedArray()) shouldBe expected
        }

        "the usage text documents the new flags" {
            for (flag in listOf("--target", "--all-targets", "--out-dir", "--force")) {
                (USAGE_TEXT.contains(flag)) shouldBe true
            }
        }
    })
