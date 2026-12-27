package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** Text-level checks of the linear axis example; needs no OCCT (building it is `OcctLinearAxisExampleTest`). */
class LinearAxisExampleFileTest :
    StringSpec({
        val script =
            requireNotNull(
                LinearAxisExampleFileTest::class.java.getResourceAsStream("/examples/linear-axis-assembly.kstep.kts"),
            ) { "missing linear-axis-assembly.kstep.kts" }
                .use { String(it.readBytes(), Charsets.UTF_8).replace("\r\n", "\n") }

        "the travel is set in exactly one line" {
            Regex("val travelMm = 200\\.0").findAll(script).count() shouldBe 1
        }

        "every bought part is named a placeholder" {
            val designations =
                Regex("""purchased\(designation = "([^"]*)"\)""").findAll(script).map { it.groupValues[1] }.toList()
            designations.size shouldBe Regex("""purchased\(""").findAll(script).count()
            designations.size shouldBe 5
            for (designation in designations) designation shouldContain "placeholder"
        }

        "the script reads no system properties and holds no absolute paths" {
            for (forbidden in listOf("System.getProperty", "System.getenv", "/Users/", "/home/", "C:\\")) {
                script shouldNotContain forbidden
            }
        }
    })
