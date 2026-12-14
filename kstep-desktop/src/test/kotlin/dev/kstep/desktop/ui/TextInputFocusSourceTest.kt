package dev.kstep.desktop.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.asSequence

/** Every text field of the UI reports its focus, so single-key commands do not fire while the user types. */
class TextInputFocusSourceTest :
    StringSpec({
        val uiRoot =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui") }
                .first { Files.isDirectory(it) }

        "every text field adds reportsTextInputFocus" {
            val field = Regex("""\b(Outlined|Basic|Secure)?TextField\(""")
            val sources =
                Files.walk(uiRoot).use { paths ->
                    paths
                        .asSequence()
                        .filter { it.toString().endsWith(".kt") && it.fileName.toString() != "TextInputFocus.kt" }
                        .map { it.fileName.toString() to Files.readString(it) }
                        .toList()
                }
            var total = 0
            for ((name, text) in sources) {
                val fields = field.findAll(text).count()
                total += fields
                (name to text.split(".reportsTextInputFocus()").size - 1) shouldBe (name to fields)
            }
            total shouldBeGreaterThanOrEqual 7
        }

        "the window provides the tracker" {
            Files.readString(uiRoot.resolve("DesktopApp.kt")) shouldContain "LocalTextInputFocus provides"
        }
    })
