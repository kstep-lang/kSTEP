package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

class SkeletonAndValuesExamplesTest :
    FunSpec({
        val folders =
            mapOf<String, (ByteArray) -> String>(
                "rule-skeleton" to { RuleSkeletonFormat.decode(it).id },
                "rule-values" to { RuleValuesFormat.decode(it).skeletonId },
            )

        for ((folder, read) in folders) {
            test("$folder: valid examples are read") {
                packageExamples("valid", folder).size shouldBe if (folder == "rule-skeleton") 3 else 2
                for (entry in packageExamples("valid", folder)) {
                    withClue(entry.name()) { read(entry.file(folder)) shouldBe "demo-works" }
                }
            }

            test("$folder: invalid examples are refused with the stated kind") {
                for (entry in packageExamples("invalid", folder)) {
                    withClue(entry.name()) {
                        val error = shouldThrow<RulePackageException> { read(entry.file(folder)) }
                        error.kind.name shouldBe entry.getValue("error").jsonPrimitive.content
                    }
                }
            }

            test("$folder: the index lists exactly the files in the folder") {
                val url = checkNotNull(javaClass.getResource("/$folder/examples.json"))
                val root = Path.of(url.toURI()).parent
                val onDisk =
                    Files.walk(root).use { paths ->
                        paths
                            .filter { Files.isRegularFile(it) && it.fileName.toString() != "examples.json" }
                            .map { root.relativize(it).joinToString("/") }
                            .toList()
                            .toSet()
                    }
                val listed = (packageExamples("valid", folder) + packageExamples("invalid", folder)).map { it.name() }
                listed.size shouldBe listed.toSet().size
                onDisk shouldBe listed.toSet()
            }
        }

        test("the valid values examples belong to the skeleton examples") {
            fun skeleton(name: String) = RuleSkeletonFormat.decode(resourceBytes("/rule-skeleton/valid/$name.json"))

            fun values(name: String) = RuleValuesFormat.decode(resourceBytes("/rule-values/valid/$name.json"))

            skeleton("minimal").fill(values("minimal")).count(CellStatus.EMPTY) shouldBe 0L
            val full = skeleton("full").fill(values("full"))
            for (status in CellStatus.entries) withClue(status) { (full.count(status) > 0L) shouldBe true }
        }
    })
