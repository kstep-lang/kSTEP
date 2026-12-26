package dev.kstep.rules.report

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

class ModuleBoundaryTest :
    FunSpec({
        val sources =
            File(checkNotNull(System.getProperty("kstep.rules.sources")))
                .walkTopDown()
                .filter { it.extension == "kt" }
                .toList()

        test("no source reads the system clock: asOf is always given") {
            sources.shouldNotBeEmpty()
            val clock = Regex("\\.now\\(|\\bClock\\b|\\bInstant\\b|currentTimeMillis|nanoTime|java\\.util\\.Date")
            sources.filter { clock.containsMatchIn(it.readText()) }.map { it.name }.shouldBeEmpty()
        }

        test("the rule package reader runs no code, opens no connection and does not search folders") {
            val restricted =
                sources.filter { it.parentFile.name == "pack" || it.parentFile.name == "json" }
            restricted.map { it.parentFile.name }.toSet() shouldBe setOf("pack", "json")
            val forbidden =
                Regex(
                    "ProcessBuilder|Class\\.forName|ServiceLoader|ClassLoader|ScriptEngine|java\\.net|" +
                        "Files\\.(walk|list|newDirectoryStream)|System\\.(getenv|getProperty)",
                )
            restricted.filter { forbidden.containsMatchIn(it.readText()) }.map { it.name }.shouldBeEmpty()
        }

        test("the readers write no log and no file, and the models of ADR-0204 are no data classes") {
            val readers = sources.filter { it.parentFile.name == "pack" || it.parentFile.name == "json" }
            val output = Regex("println|KotlinLogging|Files\\.(write|newOutputStream|newBufferedWriter)")
            readers.filter { output.containsMatchIn(it.readText()) }.map { it.name }.shouldBeEmpty()
            val names =
                setOf(
                    "RuleValues.kt",
                    "RuleSkeleton.kt",
                    "FilledSkeleton.kt",
                    "EmptyValues.kt",
                    "RuleValuesCsv.kt",
                    "ValuesImport.kt",
                    "SecondEntry.kt",
                    "WithheldValue.kt",
                )
            val models = readers.filter { it.name in names }
            models.size shouldBe names.size
            val dataClass = Regex("(?m)^\\s*(\\w+\\s+)*data\\s+class\\b")
            models.filter { dataClass.containsMatchIn(it.readText()) }.map { it.name }.shouldBeEmpty()
        }

        test("the module depends on no other kSTEP module") {
            val build = File(checkNotNull(System.getProperty("kstep.rules.build"))).readText()
            Regex("project\\(")
                .findAll(build)
                .map { it.value }
                .toList()
                .shouldBeEmpty()
            val foreign = Regex("\\bdev\\.kstep\\.(?!rules)[a-z]+")
            sources.filter { foreign.containsMatchIn(it.readText()) }.map { it.name }.shouldBeEmpty()
        }
    })
