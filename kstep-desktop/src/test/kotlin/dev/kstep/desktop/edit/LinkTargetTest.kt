package dev.kstep.desktop.edit

import dev.kstep.cli.okf.DisplayName
import dev.kstep.desktop.TestPlatform
import dev.kstep.desktop.TestSupport
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** The target of a link before it is overwritten, and the question that names it (ADR-0153). */
class LinkTargetTest :
    StringSpec({
        // Windows without the symlink right: the link cases are skipped, visibly.
        val canLink =
            TestSupport.newDir().let { dir ->
                try {
                    runCatching { Files.createSymbolicLink(dir.resolve("l"), dir.resolve("t")) }.isSuccess
                } finally {
                    dir.toFile().deleteRecursively()
                }
            }

        fun inDir(block: (Path) -> Unit) {
            val dir = TestSupport.newDir()
            try {
                block(dir)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "a regular file and a missing file are not links" {
            inDir { dir ->
                linkTargetOf(Files.writeString(dir.resolve("a"), "x")) shouldBe LinkTarget.NotALink
                linkTargetOf(dir.resolve("none")) shouldBe LinkTarget.NotALink
            }
        }

        "a live link names the real file".config(enabled = canLink) {
            inDir { dir ->
                val target = Files.writeString(dir.resolve("real"), "x")
                val link = Files.createSymbolicLink(dir.resolve("l"), target)
                linkTargetOf(link) shouldBe LinkTarget.Resolved(target.toRealPath())
            }
        }

        "a dangling link is Missing, and saving replaces it with a regular file".config(enabled = canLink) {
            inDir { dir ->
                val link = Files.createSymbolicLink(dir.resolve("l"), dir.resolve("gone"))
                linkTargetOf(link) shouldBe LinkTarget.Missing
                AtomicSaver().save(link, "y".toByteArray(), null, true)
                Files.isRegularFile(link, LinkOption.NOFOLLOW_LINKS) shouldBe true
                Files.exists(dir.resolve("gone")) shouldBe false
            }
        }

        "a loop is Unresolvable".config(enabled = canLink) {
            inDir { dir ->
                val a = Files.createSymbolicLink(dir.resolve("a"), dir.resolve("b"))
                Files.createSymbolicLink(dir.resolve("b"), a)
                linkTargetOf(a) shouldBe LinkTarget.Unresolvable
            }
        }

        "the four questions" {
            val real = Path.of("/data/real.kstep.kts")
            overwriteMessage("s.kstep.kts", LinkTarget.NotALink) shouldBe
                "\"s.kstep.kts\" already exists. Replace it?"
            overwriteMessage("s.kstep.kts", LinkTarget.Resolved(real)) shouldBe
                "\"s.kstep.kts\" is a link to:\n$real\n\nThe linked file will be replaced. Replace it?"
            overwriteMessage("s.kstep.kts", LinkTarget.Missing) shouldBe
                "\"s.kstep.kts\" is a link to a file that does not exist. " +
                "The link will be replaced by a regular file. Replace it?"
            overwriteMessage("s.kstep.kts", LinkTarget.Unresolvable) shouldBe
                "\"s.kstep.kts\" is a link whose target cannot be determined. Replace it?"
        }

        "control and bidi characters are escaped, long names and paths are shortened" {
            val name = "a\u202Eb\nc" + "n".repeat(300)
            // Windows allows no line break in a file name
            val lineBreak = if (TestPlatform.isWindows) "" else "\n"
            val real = Path.of("/data/x\u202Ey" + lineBreak + "z" + "p".repeat(400))
            val message = overwriteMessage(name, LinkTarget.Resolved(real))
            message shouldContain DisplayName.escaped(name, 120)
            message shouldContain DisplayName.escaped(real.toString(), 240)
            message shouldContain "‹U+202E›"
            message shouldNotContain "\u202E"
            message shouldNotContain "n".repeat(130)
            message shouldNotContain "p".repeat(250)
            // only the three line breaks of the question itself
            message.count { it == '\n' } shouldBe 3
        }
    })
