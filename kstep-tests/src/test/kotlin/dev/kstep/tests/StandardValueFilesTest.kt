package dev.kstep.tests

import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.StandardsException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** ADR-0205: the values files of one run. */
class StandardValueFilesTest :
    StringSpec({
        val limit = 30.seconds
        val root = Files.createTempDirectory("kstep-value-files").toFile()

        afterSpec { root.deleteRecursively() }

        fun file(
            path: String,
            content: String = valuesJson(),
        ) = File(root, path).apply {
            parentFile.mkdirs()
            writeText(content)
        }

        fun refused(
            code: String,
            vararg files: File,
        ): StandardsException {
            val error = shouldThrow<StandardsException> { StandardValueFiles.load(files.map { it.toPath() }) }
            error.code shouldBe code
            error.cause.shouldBeNull()
            for (shown in listOf(error.message!!, error.toString())) {
                shown shouldNotContain root.name
                shown shouldNotContain ".json"
                requireNoValueLeak(shown)
            }
            return error
        }

        "files are loaded; nothing of them is printed".config(timeout = limit) {
            val values = StandardValueFiles.load(listOf(file("a/secret-values.json").toPath()))
            values.size shouldBe 1
            requireNoValueLeak(values.toString())
            StandardValueFiles.NONE.size shouldBe 0
        }

        "the same skeleton and edition twice is refused".config(timeout = limit) {
            val error = refused(KStepStandardsCodes.VALUE_FILES, file("b/one.json"), file("b/two.json"))
            error.message!! shouldContain "values file 2"
        }

        "16 files are accepted, 17 are refused".config(timeout = limit) {
            val files = (1..17).map { file("c/v$it.json", valuesJson("2026-$it")) }
            StandardValueFiles.load(files.take(16).map { it.toPath() }).size shouldBe 16
            refused(KStepStandardsCodes.VALUE_FILES, *files.toTypedArray())
        }

        "missing files, folders, links and broken files are refused".config(timeout = limit) {
            refused("KSTEP-N-002", File(root, "d/missing.json"))
            refused("KSTEP-N-002", File(root, "d/folder.json").apply { mkdirs() })
            refused("KSTEP-N-004", file("d/broken.json", "{"))
            val broken =
                refused("KSTEP-N-006", file("d/ok.json"), file("d/bad.json", valuesJson().replace("draft", "nope")))
            broken.message!! shouldContain "values file 2: KSTEP-N-006 rule values"
            // Without the right to create links (Windows) there is nothing to test.
            val link = File(root, "d/link.json").toPath()
            if (runCatching { Files.createSymbolicLink(link, File(root, "d/ok.json").toPath()) }.isSuccess) {
                refused("KSTEP-N-001", link.toFile())
            }
        }

        "files below the script folder or its Git work tree are numbered".config(timeout = limit) {
            val project = File(root, "e/proj").apply { mkdirs() }
            val scripts = File(project, "scripts").apply { mkdirs() }
            val below = file("e/proj/scripts/below.json", valuesJson("1"))
            val beside = file("e/proj/other/beside.json", valuesJson("2"))
            val prefix = file("e/proj2/prefix.json", valuesJson("3"))
            val outside = file("e/outside.json", valuesJson("4"))
            val values = StandardValueFiles.load(listOf(below, beside, prefix, outside).map { it.toPath() })

            values.numbersInProject(scripts.toPath()) shouldBe listOf(1)
            values.numbersInProject(project.toPath()) shouldBe listOf(1, 2)

            val gitFolder = File(project, ".git").apply { mkdirs() }
            values.numbersInProject(scripts.toPath()) shouldBe listOf(1, 2)
            gitFolder.deleteRecursively()
            // A worktree has a file named .git.
            File(project, ".git").writeText("gitdir: elsewhere\n")
            values.numbersInProject(scripts.toPath()) shouldBe listOf(1, 2)
            values.numbersInProject(File(root, "e/no-such-folder").toPath()).shouldBeEmpty()
            withClue("contains") {
                values.contains(below.toPath()) shouldBe true
                values.contains(file("e/copy.json", valuesJson("1")).toPath()) shouldBe false
            }
        }
    })
