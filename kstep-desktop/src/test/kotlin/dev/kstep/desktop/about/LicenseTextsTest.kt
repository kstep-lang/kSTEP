package dev.kstep.desktop.about

import dev.kstep.desktop.TestPlatform
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path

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

        fun bundle(vararg files: Pair<String, String>): Path {
            val contents = Files.createTempDirectory("licenses").resolve("Contents")
            val dir = Files.createDirectories(contents.resolve("Resources/licenses"))
            Files.createDirectories(contents.resolve("app"))
            for ((name, text) in files) Files.writeString(dir.resolve(name), text)
            // as the launcher passes it
            return contents.resolve("app/../Frameworks")
        }

        val tsv = "# c\nliba.dylib\tAlpha\tMIT\ta.txt\nlibb.dylib\tAlpha\tMIT\ta.txt\n"
        val good =
            arrayOf(
                "native-licenses.tsv" to tsv,
                "a.txt" to "text of a",
                "THIRD-PARTY-NOTICES.txt" to "notices",
                "SOURCE-OFFER.txt" to "offer",
            )

        "third-party licences: one entry per component plus notices and offer" {
            val list = loadThirdPartyLicenses(bundle(*good))
            list.map { it.component } shouldBe listOf("Alpha", "Notices and source offer")
            list[0].spdx shouldBe "MIT"
            list[0].text shouldBe "text of a"
            list[1].text shouldBe "notices\n\noffer"
        }

        "third-party licences: none without bundle directory or manifest" {
            loadThirdPartyLicenses(null) shouldBe emptyList()
            loadThirdPartyLicenses(bundle()) shouldBe emptyList()
        }

        "third-party licences: too large, odd name and too many rows give an empty list" {
            loadThirdPartyLicenses(bundle(*good), maxBytes = 4) shouldBe emptyList()
            loadThirdPartyLicenses(
                bundle(*good, "native-licenses.tsv" to "liba.dylib\tAlpha\tMIT\t../a.txt\n"),
            ) shouldBe emptyList()
            val many = (1..65).joinToString("\n") { "lib$it.dylib\tC$it\tMIT\ta.txt" }
            loadThirdPartyLicenses(bundle(*good, "native-licenses.tsv" to many)) shouldBe emptyList()
        }

        "third-party licences: a linked licence text gives an empty list".config(
            enabled = TestPlatform.symlinksSupported,
        ) {
            val dir = bundle(*good)
            val licences = dir.resolve("../Resources/licenses").normalize()
            Files.delete(licences.resolve("a.txt"))
            Files.createSymbolicLink(licences.resolve("a.txt"), licences.resolve("SOURCE-OFFER.txt"))
            loadThirdPartyLicenses(dir) shouldBe emptyList()
        }
    })
