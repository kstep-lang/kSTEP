package dev.kstep.desktop.edit

import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** The text of File > New evaluates cleanly, without OCCT (ADR-0153). Test code only; the app never evaluates. */
class NewScriptTemplateTest :
    StringSpec({
        "the new script template evaluates without diagnostics".config(timeout = 120.seconds) {
            val file: File = Files.createTempFile("new-", ".kstep.kts").toFile()
            try {
                file.writeText(NewScriptTemplate.TEXT)
                val outcome = KStepScriptHost.eval(file)
                // Success means: compiled, ran and every root passed its own validation
                outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>()
            } finally {
                file.delete()
            }
        }
    })
