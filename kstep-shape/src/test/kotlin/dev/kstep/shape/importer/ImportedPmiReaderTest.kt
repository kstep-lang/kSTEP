package dev.kstep.shape.importer

import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PROBE_Z0
import dev.kstep.shape.pmi.PROBE_Z10
import dev.kstep.shape.pmi.PmiContext
import dev.kstep.shape.pmi.PmiDatum
import dev.kstep.shape.pmi.PmiLinearDistance
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.cylindricalFace
import dev.kstep.shape.pmi.millimetreContext
import dev.kstep.shape.pmi.planarFace
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21SimpleInstance
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.time.Duration

class ImportedPmiReaderTest :
    StringSpec({
        val geometry = millimetreContext(1, 2) + planarFace(10, 0.0) + planarFace(20, 10.0) + cylindricalFace(30, 5.0)
        val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35))

        fun pmi(): List<Part21EntityInstance> =
            Ap242Pmi.build(
                listOf(PmiDatum("A", 0, PROBE_Z0)),
                listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                ctx,
                100,
            )

        "PMI the prescan counted but the reader neither read nor counted is flagged as silently dropped" {
            // DIMENSIONAL_SIZE_WITH_DATUM_FEATURE is counted by the prescan (DIMENSIONAL_*) but is not a PMI root
            val foreign =
                Part21SimpleInstance(
                    7,
                    "DIMENSIONAL_SIZE_WITH_DATUM_FEATURE",
                    listOf(
                        dev.kstep.step21.Part21Value
                            .Ref(1),
                        dev.kstep.step21.Part21Value
                            .Str("x"),
                    ),
                )
            val read = ImportedPmiReader.read(geometry + foreign, 1, null)
            read.status shouldBe ImportedPmiStatus.READ
            read.items shouldHaveSize 0
            read.unrecognised shouldBe 0
            read.droppedSilently(1) shouldBe true
            read.droppedSilently(0) shouldBe false
            ImportedPmiReader.read(geometry + pmi(), 1, null).droppedSilently(2) shouldBe false
            ImportedPmiReader.notRead("x").droppedSilently(3) shouldBe false
        }

        "a file with PMI is read, with the part index only for exactly one part" {
            val one = ImportedPmiReader.read(geometry + pmi(), 1, null)
            one.status shouldBe ImportedPmiStatus.READ
            one.items shouldHaveSize 2
            one.items.map { it.partIndex } shouldBe listOf(0, 0)
            one.unrecognised shouldBe 0
            ImportedPmiReader.read(geometry + pmi(), 2, null).items.map { it.partIndex } shouldBe listOf(null, null)
        }

        "labels are sanitised: no control characters and at most 256 characters" {
            val raw = "A" + "\u0007\u001b[31m" + "x".repeat(1000)
            val tampered =
                (geometry + pmi()).map {
                    if (it is Part21SimpleInstance && it.entityName == "DATUM") {
                        it.copy(
                            args =
                                it.args.dropLast(1) +
                                    dev.kstep.step21.Part21Value
                                        .Str(raw),
                        )
                    } else {
                        it
                    }
                }
            val datum =
                ImportedPmiReader
                    .read(
                        tampered,
                        1,
                        null,
                    ).items
                    .map { it.item }
                    .filterIsInstance<PmiRead.Datum>()
            datum shouldHaveSize 1
            datum[0].label.length shouldBe 256
            datum[0].label.any { it.isISOControl() } shouldBe false
        }

        "an expired deadline aborts with LimitExceeded" {
            var now = 0L
            val deadline = ImportDeadline.startOrNull(Duration.ofMillis(1)) { now }
            now = Duration.ofSeconds(10).toNanos()
            val many = (0 until 600).map { Part21SimpleInstance(2000 + it, "NOISE", emptyList()) }
            shouldThrow<StepImporter.LimitExceeded> { ImportedPmiReader.read(geometry + pmi() + many, 1, deadline) }
        }

        "an unexpected failure gives NOT_READ with a fixed reason and no foreign text" {
            val boom =
                object : AbstractList<Part21EntityInstance>() {
                    override val size = 1

                    override fun get(index: Int): Part21EntityInstance =
                        throw IllegalStateException("secret from the file")
                }
            val result = ImportedPmiReader.read(boom, 1, null)
            result.status shouldBe ImportedPmiStatus.NOT_READ
            result.reason shouldBe "the PMI could not be read"
            result.reason!! shouldNotContain "secret"
        }

        "the cap marks the result as truncated" {
            val result = ImportedPmiReader.read(geometry + pmi(), 1, null, maxItems = 1)
            result.items shouldHaveSize 1
            result.truncated shouldBe true
        }
    })
