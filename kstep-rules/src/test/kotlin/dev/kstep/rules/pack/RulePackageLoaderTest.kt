package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.FILE_NOT_USABLE
import dev.kstep.rules.pack.RulePackageErrorKind.PATH_REFUSED
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_LARGE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

private class Attributes(
    private val regular: Boolean = false,
    private val directory: Boolean = false,
    private val link: Boolean = false,
    private val other: Boolean = false,
) : BasicFileAttributes {
    private val time = FileTime.fromMillis(0)

    override fun lastModifiedTime() = time

    override fun lastAccessTime() = time

    override fun creationTime() = time

    override fun isRegularFile() = regular

    override fun isDirectory() = directory

    override fun isSymbolicLink() = link

    override fun isOther() = other

    override fun size() = 0L

    override fun fileKey(): Any? = null
}

class RulePackageLoaderTest :
    FunSpec({
        val root: Path = Files.createTempDirectory("kstep-rule-package")
        val folder = Files.createDirectory(root.resolve("packages"))
        Files.writeString(folder.resolve("demo.kstep-rules.json"), document())
        Files.createDirectory(folder.resolve("sub"))
        Files.writeString(folder.resolve("sub/demo.json"), document())
        Files.writeString(root.resolve("outside.json"), document())

        afterSpec {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }

        fun refused(
            kind: RulePackageErrorKind,
            path: String,
            base: Path = folder,
        ) {
            withClue(path) {
                val error = shouldThrow<RulePackageException> { RulePackageLoader.load(base, path) }
                checkRejection(error, kind)
                error.message!! shouldNotContain "kstep-rule-package"
                error.message!! shouldNotContain "demo"
                error.message!! shouldNotContain "outside"
            }
        }

        test("a file directly and in a sub folder") {
            RulePackageLoader.load(folder, "demo.kstep-rules.json").id shouldBe "demo-works"
            RulePackageLoader.load(folder, "sub/demo.json").id shouldBe "demo-works"
        }

        test("loadHashed hashes exactly the bytes of the file, and ref() carries the hash") {
            fun sha256(bytes: ByteArray) =
                java.util.HexFormat
                    .of()
                    .formatHex(
                        java.security.MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes),
                    )
            val lf = document().replace(",", ",\n")
            Files.writeString(folder.resolve("lf.json"), lf)
            Files.writeString(folder.resolve("crlf.json"), lf.replace("\n", "\r\n"))

            val first = RulePackageLoader.loadHashed(folder, "lf.json")
            val second = RulePackageLoader.loadHashed(folder, "crlf.json")

            first.sha256 shouldBe sha256(Files.readAllBytes(folder.resolve("lf.json")))
            second.sha256 shouldBe sha256(Files.readAllBytes(folder.resolve("crlf.json")))
            first.sha256 shouldNotBe second.sha256
            first.ref().id shouldBe "demo-works"
            first.ref().edition shouldBe "2026-03"
            first.ref().sha256 shouldBe first.sha256
            first.ref().coverage shouldBe first.rulePackage.coverage
        }

        test("names that leave the folder or name a device are refused on every system") {
            val bad =
                listOf(
                    "../outside.json",
                    "sub/../../outside.json",
                    "/x",
                    "C:/x",
                    "C:x",
                    "\\\\srv\\x",
                    "sub\\demo.json",
                    "x:stream",
                    "sub//demo.json",
                    "./demo.json",
                    "",
                    " ",
                    "a\u0000b",
                    "NUL.json",
                    "con",
                    "sub/Aux.txt",
                    "COM1",
                    "lpt9.json",
                    "COM\u00b9",
                    "lpt\u00b3.x",
                    "NUL .json",
                    "conin$",
                    "x.",
                    "x ",
                    "sub./demo.json",
                )
            for (path in bad) refused(PATH_REFUSED, path)
        }

        test("folders, missing files and too large files") {
            refused(FILE_NOT_USABLE, "sub")
            refused(FILE_NOT_USABLE, "missing.json")
            refused(FILE_NOT_USABLE, "demo.kstep-rules.json/demo.json")
            refused(FILE_NOT_USABLE, "demo.json", base = root.resolve("no-such-folder"))
            refused(FILE_NOT_USABLE, "demo.json", base = folder.resolve("demo.kstep-rules.json"))
            Files.write(folder.resolve("big.json"), ByteArray(RulePackageLimits.MAX_DOCUMENT_BYTES + 1) { 32 })
            refused(TOO_LARGE, "big.json")
        }

        test("skeletons and values are loaded with the same path rules") {
            Files.writeString(folder.resolve("demo.kstep-skeleton.json"), skeletonDocument())
            Files.writeString(folder.resolve("sub/demo.kstep-values.json"), valuesDocument())
            Files.writeString(root.resolve("outside-values.json"), valuesDocument())

            RulePackageLoader.loadSkeleton(folder, "demo.kstep-skeleton.json").id shouldBe "demo-works"
            RulePackageLoader.loadValues(folder, "sub/demo.kstep-values.json").skeletonId shouldBe "demo-works"

            val loads =
                listOf<Pair<String, (String) -> Any>>(
                    "rule skeleton" to { path -> RulePackageLoader.loadSkeleton(folder, path) },
                    "rule values" to { path -> RulePackageLoader.loadValues(folder, path) },
                )
            Files.write(folder.resolve("huge.json"), ByteArray(RulePackageLimits.MAX_DOCUMENT_BYTES + 1) { 32 })
            for ((document, load) in loads) {
                for ((kind, path) in listOf(
                    PATH_REFUSED to "../outside-values.json",
                    PATH_REFUSED to "NUL.json",
                    FILE_NOT_USABLE to "missing-$SECRET.json",
                    FILE_NOT_USABLE to "sub",
                    TOO_LARGE to "huge.json",
                )) {
                    withClue("$document $path") {
                        val error = shouldThrow<RulePackageException> { load(path) }
                        checkRejection(error, kind, document)
                        error.message!! shouldNotContain "kstep-rule-package"
                        error.message!! shouldNotContain "outside"
                        error.message!! shouldNotContain "huge"
                    }
                }
            }
            // Creating links needs a right that not every Windows account has: then nothing is checked here.
            val link = folder.resolve("values-link.json")
            if (runCatching { Files.createSymbolicLink(link, root.resolve("outside-values.json")) }.isSuccess) {
                for ((document, load) in loads) {
                    val error = shouldThrow<RulePackageException> { load("values-link.json") }
                    checkRejection(error, PATH_REFUSED, document)
                }
            }
        }

        test("links, junctions and devices are told apart by their attributes") {
            refusalOf(Attributes(regular = true), last = true).shouldBeNull()
            refusalOf(Attributes(directory = true), last = false).shouldBeNull()
            for (last in listOf(true, false)) {
                refusalOf(Attributes(link = true), last) shouldBe PATH_REFUSED
                // A Windows junction reports a folder and "other".
                refusalOf(Attributes(directory = true, other = true), last) shouldBe PATH_REFUSED
                refusalOf(Attributes(other = true), last) shouldBe PATH_REFUSED
            }
            refusalOf(Attributes(directory = true), last = true) shouldBe FILE_NOT_USABLE
            refusalOf(Attributes(regular = true), last = false) shouldBe FILE_NOT_USABLE
        }

        test("real symbolic links are refused below the folder and accepted as the folder") {
            // Creating links needs a right that not every Windows account has: then nothing is checked here.
            fun link(
                name: Path,
                target: Path,
            ): Boolean = runCatching { Files.createSymbolicLink(name, target) }.isSuccess

            if (link(folder.resolve("file-link.json"), folder.resolve("demo.kstep-rules.json"))) {
                refused(PATH_REFUSED, "file-link.json")
            }
            if (link(folder.resolve("folder-link"), folder.resolve("sub"))) {
                refused(PATH_REFUSED, "folder-link/demo.json")
            }
            if (link(folder.resolve("escape.json"), root.resolve("outside.json"))) {
                refused(PATH_REFUSED, "escape.json")
            }
            if (link(root.resolve("base-link"), folder)) {
                RulePackageLoader.load(root.resolve("base-link"), "sub/demo.json").id shouldBe "demo-works"
            }
        }

        // ADR-0205.
        test("loadForScript takes a package or a skeleton and hashes the raw bytes") {
            fun sha256(file: Path) =
                java.util.HexFormat
                    .of()
                    .formatHex(
                        java.security.MessageDigest
                            .getInstance("SHA-256")
                            .digest(Files.readAllBytes(file)),
                    )
            Files.writeString(folder.resolve("script-package.json"), document())
            Files.writeString(folder.resolve("script-skeleton.json"), skeletonDocument())
            val pack = RulePackageLoader.loadForScript(folder, "script-package.json")
            val skeleton = RulePackageLoader.loadForScript(folder, "script-skeleton.json")
            (pack is LoadedRulePackage) shouldBe true
            (skeleton is LoadedRuleSkeleton) shouldBe true
            pack.sha256 shouldBe sha256(folder.resolve("script-package.json"))
            skeleton.sha256 shouldBe sha256(folder.resolve("script-skeleton.json"))
            skeleton.ref().sha256 shouldBe skeleton.sha256
        }

        test("loadForScript refuses a values file and unknown schemas without quoting them") {
            Files.writeString(folder.resolve("script-values.json"), valuesDocument())
            Files.writeString(folder.resolve("unknown.json"), document("schema" to "\"rule-SECRETCELL/9\""))
            Files.writeString(folder.resolve("broken-skeleton.json"), skeletonDocument().dropLast(3))
            for (name in listOf("script-values.json", "unknown.json", "broken-skeleton.json")) {
                withClue(name) {
                    val error = shouldThrow<RulePackageException> { RulePackageLoader.loadForScript(folder, name) }
                    error.message!! shouldNotContain SECRET
                    error.message!! shouldNotContain "73125"
                }
            }
            val values =
                shouldThrow<RulePackageException> { RulePackageLoader.loadForScript(folder, "script-values.json") }
            values.message!! shouldContain "a values file cannot be named in a script"
        }

        test("isValuesDocument recognizes values files only") {
            Files.writeString(folder.resolve("is-values.json"), valuesDocument())
            val escaped = valuesDocument().replace("rule-values/0", "rule-values\\/0")
            Files.writeString(folder.resolve("is-escaped.json"), escaped)
            Files.writeString(folder.resolve("is-package.json"), document())
            RulePackageLoader.isValuesDocument(folder.resolve("is-values.json")) shouldBe true
            RulePackageLoader.isValuesDocument(folder.resolve("is-escaped.json")) shouldBe true
            RulePackageLoader.isValuesDocument(folder.resolve("is-package.json")) shouldBe false
            RulePackageLoader.isValuesDocument(folder.resolve("is-missing.json")) shouldBe false
            RulePackageLoader.isValuesDocument(folder) shouldBe false
        }
    })
