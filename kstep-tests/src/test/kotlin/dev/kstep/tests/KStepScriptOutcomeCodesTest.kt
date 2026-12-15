package dev.kstep.tests

import dev.kstep.script.KStepScriptOutcomeCodes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class KStepScriptOutcomeCodesTest :
    StringSpec({
        "every KSTEP-S code in the registry is unique" {
            val codes =
                KStepScriptOutcomeCodes::class.java.declaredFields
                    .filter {
                        java.lang.reflect.Modifier
                            .isStatic(it.modifiers) &&
                            it.type == String::class.java
                    }.map { it.also { f -> f.isAccessible = true }.get(null) as String }
                    .filter { it.startsWith("KSTEP-S-") }
            (codes.size > 1) shouldBe true
            codes.toSet().size shouldBe codes.size
        }
    })
