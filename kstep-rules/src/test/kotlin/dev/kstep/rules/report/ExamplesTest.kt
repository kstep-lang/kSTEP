package dev.kstep.rules.report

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

internal fun exampleEntries(group: String): List<JsonObject> =
    Json
        .parseToJsonElement(resourceText("/verify-report/examples.json"))
        .jsonObject
        .getValue(group)
        .jsonArray
        .map { it.jsonObject }

internal fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

class ExamplesTest :
    FunSpec({
        test("valid examples give the stated verdict") {
            for (entry in exampleEntries("valid")) {
                withClue(entry.text("file")) {
                    val report = VerifyReportFormat.decode(resourceText("/verify-report/" + entry.text("file")))
                    report.verdict.id shouldBe entry.text("verdict")
                }
            }
        }

        test("invalid examples are refused with the stated kind") {
            for (entry in exampleEntries("invalid")) {
                withClue(entry.text("file")) {
                    val error =
                        shouldThrow<VerifyReportFormatException> {
                            VerifyReportFormat.decode(resourceText("/verify-report/" + entry.text("file")))
                        }
                    error.kind.name shouldBe entry.text("error")
                }
            }
        }

        test("the index lists exactly the files in the folder") {
            val url = checkNotNull(javaClass.getResource("/verify-report/examples.json"))
            val root = Path.of(url.toURI()).parent
            val onDisk =
                Files.walk(root).use { paths ->
                    paths
                        .filter { Files.isRegularFile(it) && it.fileName.toString() != "examples.json" }
                        .map { root.relativize(it).joinToString("/") }
                        .toList()
                        .toSet()
                }
            val listed = (exampleEntries("valid") + exampleEntries("invalid")).map { it.text("file") }
            listed.size shouldBe listed.toSet().size
            onDisk shouldBe listed.toSet()
        }
    })
