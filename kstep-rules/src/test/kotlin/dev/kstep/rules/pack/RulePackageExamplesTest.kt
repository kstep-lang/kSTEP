package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

internal fun packageExamples(
    group: String,
    folder: String = "rule-package",
): List<JsonObject> =
    Json
        .parseToJsonElement(String(resourceBytes("/$folder/examples.json"), Charsets.UTF_8))
        .jsonObject
        .getValue(group)
        .jsonArray
        .map { it.jsonObject }

internal fun JsonObject.file(folder: String = "rule-package"): ByteArray = resourceBytes("/$folder/" + name())

internal fun JsonObject.name(): String = getValue("file").jsonPrimitive.content

class RulePackageExamplesTest :
    FunSpec({
        test("valid examples are read") {
            for (entry in packageExamples("valid")) {
                withClue(entry.name()) { RulePackageFormat.decode(entry.file()).id shouldBe "demo-works" }
            }
        }

        test("invalid examples are refused with the stated kind") {
            for (entry in packageExamples("invalid")) {
                withClue(entry.name()) {
                    val error = shouldThrow<RulePackageException> { RulePackageFormat.decode(entry.file()) }
                    error.kind.name shouldBe entry.getValue("error").jsonPrimitive.content
                }
            }
        }

        test("the index lists exactly the files in the folder") {
            val url = checkNotNull(javaClass.getResource("/rule-package/examples.json"))
            val root = Path.of(url.toURI()).parent
            val onDisk =
                Files.walk(root).use { paths ->
                    paths
                        .filter { Files.isRegularFile(it) && it.fileName.toString() != "examples.json" }
                        .map { root.relativize(it).joinToString("/") }
                        .toList()
                        .toSet()
                }
            val listed = (packageExamples("valid") + packageExamples("invalid")).map { it.name() }
            listed.size shouldBe listed.toSet().size
            onDisk shouldBe listed.toSet()
        }
    })
