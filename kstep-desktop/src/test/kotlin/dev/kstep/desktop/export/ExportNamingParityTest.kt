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
                "part.stpz",
                "part.stpZ",
                ".stpz",
                "a.stpz.step",
                "a.glb",
                "a.stl",
                "a.3mf",
                "a.dxf",
                "A.DXF",
                "a.svg",
                "a b.svg",
                "../a.dxf",
                "a/b.svg",
                "CON.dxf",
                ".hidden.svg",
                "a.dxf ",
                "a.step.svg",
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
        // Pair by id, never by position: zip would silently truncate to the shorter list.
        val scriptById = ScriptExportFormat.entries.associateBy { it.id }
        // The drawing (ADR-0168) is no script export target: a script cannot declare it in `export { }`.
        val scriptFormats = ExportFormat.ALL.filter { it.kind != FormatKind.DRAWING }
        "the drawing has no script format id" {
            scriptById.containsKey(ExportFormat.DRAWING_SVG.workerId) shouldBe false
            scriptById.containsKey(ExportFormat.DRAWING_PDF.workerId) shouldBe false
            scriptById.containsKey(ExportFormat.DRAWING_DXF.workerId) shouldBe false
        }
        val pairs =
            scriptFormats.map { desktop ->
                (scriptById[desktop.workerId] ?: error("no script format for ${desktop.workerId}")) to desktop
            }
        "every script format has a desktop format of the same id and the other way round" {
            val desktopIds = scriptFormats.map { it.workerId }.toSet()
            scriptById.keys shouldBe desktopIds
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
