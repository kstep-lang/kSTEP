package dev.kstep.rules.report

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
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
