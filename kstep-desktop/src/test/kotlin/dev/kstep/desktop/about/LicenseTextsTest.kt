package dev.kstep.desktop.about

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayInputStream

class LicenseTextsTest :
    StringSpec({
        "LICENSE and NOTICE are on the class path" {
            val text = checkNotNull(loadLicenseTexts())
            text shouldContain "Apache License"
            text shouldContain "BSD 2-Clause"
            text shouldContain "Irakli Betchvaia"
        }

        "a resource over the limit gives null, one at the limit does not" {
            val limit = 256 * 1024
            loadLicenseTexts { ByteArrayInputStream(ByteArray(limit + 1)) } shouldBe null
            checkNotNull(loadLicenseTexts { ByteArrayInputStream(ByteArray(limit)) })
            loadLicenseTexts { name ->
                ByteArrayInputStream(ByteArray(if (name.endsWith("NOTICE")) limit + 1 else 1))
            } shouldBe null
        }

        "a missing resource gives null" {
            loadLicenseTexts { null } shouldBe null
            loadLicenseTexts { name ->
                if (name.endsWith("LICENSE")) ByteArrayInputStream(ByteArray(1)) else null
            } shouldBe null
        }
    })
