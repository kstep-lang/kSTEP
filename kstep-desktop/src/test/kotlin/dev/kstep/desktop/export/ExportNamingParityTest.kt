package dev.kstep.desktop.export

import dev.kstep.script.ScriptExportFormat
import dev.kstep.script.ScriptExportNames
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * `kstep-script` must not depend on this module, so the rules for a declared export name exist twice
 * (`ScriptExportNames.validate`, `ExportNaming.isValidDeclaredName`). The same table runs through both (ADR-0063).
 */
class ExportNamingParityTest :
    StringSpec({
        val cases =
            listOf(
                "a.step",
                "A.STEP",
                "part.stp",
                "a.glb",
                "a.stl",
                "a.3mf",
                "a b.step",
                "\u00E4.step",
                "x.v2.step",
                "",
                ".step",
                "a.step.",
                "a.step ",
                " a.step",
                ".hidden.step",
                "..",
                ".",
                "../a.step",
                "a/b.step",
                "a\\b.step",
                "a:b.step",
                "a*.step",
                "a?.step",
                "a\".step",
                "a<b>.step",
                "a|b.step",
                "a\u0000b.step",
                "a\u0007b.step",
                "a\u202Eb.step",
                "a\u200Fb.step",
                "a\u2028b.step",
                "CON.step",
                "con.step",
                "NUL.glb",
                "COM1.stl",
                "LPT9.3mf",
                "AUX",
                "PRN.step",
                "a\u0308.step",
                "a".repeat(115) + ".step",
                "a".repeat(116) + ".step",
                "a".repeat(120) + ".step",
                "\u00E4".repeat(112) + ".step",
                "\uD83D\uDE00".repeat(60) + ".step",
            )
        // dxf/svg are CLI-only until a desktop wave (ADR-0136): the desktop knows a subset of the script formats.
        // Pair by id, never by position: zip would silently truncate to the shorter list.
        val scriptById = ScriptExportFormat.entries.associateBy { it.id }
        val pairs =
            ExportFormat.ALL.map { desktop ->
                (scriptById[desktop.workerId] ?: error("no script format for ${desktop.workerId}")) to desktop
            }
        "every desktop format has a script format of the same id, the rest is CLI-only" {
            val desktopIds = ExportFormat.ALL.map { it.workerId }.toSet()
            (desktopIds - scriptById.keys) shouldBe emptySet()
            (scriptById.keys - desktopIds) shouldBe setOf("dxf", "svg")
        }
        "the rules of the CLI-only formats reject what the shared rules reject" {
            for (format in listOf(ScriptExportFormat.DXF, ScriptExportFormat.SVG)) {
                val ext = format.extensions.first()
                ScriptExportNames.validate(format, "a$ext") shouldBe "a$ext"
                for (bad in listOf("../a$ext", "a/b$ext", "CON$ext", ".hidden$ext", "a$ext ", "a.step")) {
                    try {
                        ScriptExportNames.validate(format, bad)
                        error("accepted $bad")
                    } catch (_: IllegalArgumentException) {
                        // expected
                    }
                }
            }
        }
        for ((scriptFormat, desktopFormat) in pairs) {
            "both rule sets agree for ${scriptFormat.id}" {
                val extra = scriptFormat.extensions.flatMap { listOf("n$it", "N${it.uppercase()}", it) }
                for (name in cases + extra) {
                    val script =
                        try {
                            ScriptExportNames.validate(scriptFormat, name)
                            true
                        } catch (_: IllegalArgumentException) {
                            false
                        }
                    val desktop = ExportNaming.isValidDeclaredName(name, desktopFormat)
                    if (script !=
                        desktop
                    ) {
                        error(
                            "rules differ for '${name.take(
                                20,
                            )}' (${scriptFormat.id}): script=$script desktop=$desktop",
                        )
                    }
                }
            }
        }
    })
