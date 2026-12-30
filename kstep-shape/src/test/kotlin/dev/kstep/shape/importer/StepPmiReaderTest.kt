package dev.kstep.shape.importer

import dev.kstep.geometry.StepContainer
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PROBE_CYL
import dev.kstep.shape.pmi.PROBE_Z0
import dev.kstep.shape.pmi.PROBE_Z10
import dev.kstep.shape.pmi.PlaneProbe
import dev.kstep.shape.pmi.PmiContext
import dev.kstep.shape.pmi.PmiDatum
import dev.kstep.shape.pmi.PmiDatumTolerance
import dev.kstep.shape.pmi.PmiDatumToleranceKind
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiFormTolerance
import dev.kstep.shape.pmi.PmiLinearDistance
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.PmiSize
import dev.kstep.shape.pmi.PmiSizeKind
import dev.kstep.shape.pmi.cylindricalFace
import dev.kstep.shape.pmi.millimetreContext
import dev.kstep.shape.pmi.planarFace
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

private fun str(text: String) = Part21Value.Str(text)

private fun simple(
    id: Int,
    name: String,
    vararg args: Part21Value,
) = Part21SimpleInstance(id, name, args.toList())

private fun stepText(instances: List<Part21EntityInstance>): ByteArray =
    Part21Document(
        Part21Header("t.step", "2026-01-01T00:00:00", listOf("AP242_MANAGED_MODEL_BASED_3D_ENGINEERING_MIM_LF")),
        instances,
    ).render().toByteArray(StandardCharsets.ISO_8859_1)

private fun StepPmiReadResult.pmi(): ImportedPmi = (this as StepPmiReadResult.Success).pmi

/** OCCT-free: hand-written Part 21 text through [StepPmiReader] (ADR-0164 wave 6h). */
class StepPmiReaderTest :
    StringSpec({
        val geometry = millimetreContext(1, 2) + planarFace(10, 0.0) + planarFace(20, 10.0) + cylindricalFace(30, 5.0)
        val ctx = PmiContext(50, 51, 1, 2, mapOf(0 to 15, 1 to 25, 2 to 35))
        val parallel = PlaneProbe(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))

        fun all(): List<Part21EntityInstance> =
            Ap242Pmi.build(
                listOf(PmiDatum("A", 0, PROBE_Z0)),
                listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                listOf(PmiSize(PmiSizeKind.DIAMETER, listOf(2), 10.0, 0.05, 0.0, listOf(PROBE_CYL))),
                listOf(PmiFormTolerance(PmiFormKind.FLATNESS, 1, 0.05, PROBE_Z10)),
                listOf(PmiDatumTolerance(PmiDatumToleranceKind.PARALLELISM, 1, 0.05, listOf("A"), parallel)),
                ctx,
                100,
            )

        "all five kinds are read, with the STEP face numbers and no part index" {
            val pmi = StepPmiReader.read(stepText(geometry + all())).pmi()
            pmi.status shouldBe ImportedPmiStatus.READ
            pmi.items shouldHaveSize 5
            pmi.unrecognised shouldBe 0
            pmi.truncated shouldBe false
            pmi.items.map { it.partIndex }.toSet() shouldBe setOf<Int?>(null)
            val kinds = pmi.items.map { it.item }
            kinds.filterIsInstance<PmiRead.Datum>().single().let {
                it.label shouldBe "A"
                it.faceId shouldBe 15
            }
            val distance = kinds.filterIsInstance<PmiRead.LinearDistance>().single()
            distance.fromFaceId shouldBe 15
            distance.toFaceId shouldBe 25
            distance.nominal shouldBe 10.0
            kinds.filterIsInstance<PmiRead.Size>().single().faceIds shouldBe listOf(35)
            kinds.filterIsInstance<PmiRead.FormTolerance>().single().zone shouldBe 0.05
            kinds.filterIsInstance<PmiRead.DatumTolerance>().single().datums shouldBe listOf("A")
        }

        "the result equals what the reader gives for the same instances" {
            val instances = geometry + all()
            val direct = Ap242Pmi.readDetailed(instances, requireMillimetre = true)
            StepPmiReader
                .read(stepText(instances))
                .pmi()
                .items
                .map { it.item } shouldBe direct.items
        }

        "a .stpz file gives the same PMI as the .step file (ADR-0241)" {
            val bytes = stepText(geometry + all())
            val folder = Files.createTempDirectory("kstep-pmi-stpz")
            try {
                val plain = Files.write(folder.resolve("a.step"), bytes)
                val packed = Files.write(folder.resolve("a.stpz"), StepContainer.compress(bytes, "a.stpz"))
                val expected = StepPmiReader.read(plain.toString()).pmi()
                expected.items shouldHaveSize 5
                StepPmiReader
                    .read(packed.toString())
                    .pmi()
                    .items
                    .map { it.item } shouldBe
                    expected.items.map { it.item }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }

        "a file without PMI is read with an empty list" {
            val pmi = StepPmiReader.read(stepText(geometry)).pmi()
            pmi.status shouldBe ImportedPmiStatus.READ
            pmi.items shouldHaveSize 0
            pmi.unrecognised shouldBe 0
        }

        "foreign PMI is counted as unrecognised" {
            val foreign =
                simple(
                    900,
                    "DIMENSIONAL_LOCATION",
                    str("curve length"),
                    str(""),
                    Part21Value.Ref(1),
                    Part21Value.Ref(1),
                )
            val pmi = StepPmiReader.read(stepText(geometry + all() + foreign)).pmi()
            pmi.items shouldHaveSize 5
            pmi.unrecognised shouldBe 1
        }

        "values in another unit are counted as unrecognised, not read" {
            val centi = millimetreContext(1, 2, prefix = "CENTI") + planarFace(10, 0.0) + planarFace(20, 10.0)
            val built =
                Ap242Pmi.build(
                    listOf(PmiDatum("A", 0, PROBE_Z0)),
                    listOf(PmiLinearDistance(0, 1, 10.0, 0.1, 0.05, PROBE_Z0, PROBE_Z10)),
                    ctx,
                    100,
                )
            val pmi = StepPmiReader.read(stepText(centi + built)).pmi()
            pmi.items shouldHaveSize 1
            pmi.unrecognised shouldBe 1
        }

        "maxItems is exact and marks the result as truncated" {
            val bytes = stepText(geometry + all())
            val capped = StepPmiReader.read(bytes, StepImportOptions.DEFAULT, 3).pmi()
            capped.items shouldHaveSize 3
            capped.truncated shouldBe true
            val exact = StepPmiReader.read(bytes, StepImportOptions.DEFAULT, 5).pmi()
            exact.items shouldHaveSize 5
            exact.truncated shouldBe false
        }

        "maxItems outside the allowed range is a programming error" {
            val bytes = stepText(geometry)
            runCatching { StepPmiReader.read(bytes, StepImportOptions.DEFAULT, 0) }.isFailure shouldBe true
            runCatching {
                StepPmiReader.read(bytes, StepImportOptions.DEFAULT, ImportedPmiReader.MAX_IMPORT_PMI_ITEMS + 1)
            }.isFailure shouldBe true
        }

        "text that is not STEP fails with NOT_STEP" {
            val failure = StepPmiReader.read("hello".toByteArray()) as StepPmiReadResult.Failure
            failure.kind shouldBe StepImportErrorKind.NOT_STEP
        }

        "an external reference is rejected before anything is parsed" {
            val text =
                "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
                    "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
                    "#1=DOCUMENT_FILE('x','y',$,$);\nENDSEC;\nEND-ISO-10303-21;\n"
            val failure = StepPmiReader.read(text.toByteArray()) as StepPmiReadResult.Failure
            failure.kind shouldBe StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED
        }

        "more entities than maxEntities fails with LIMIT_EXCEEDED" {
            val failure =
                StepPmiReader.read(stepText(geometry + all()), StepImportOptions(maxEntities = 3))
                    as StepPmiReadResult.Failure
            failure.kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
        }

        "more bytes than maxBytes fails with FILE_TOO_LARGE" {
            val bytes = stepText(geometry + all())
            val failure = StepPmiReader.read(bytes, StepImportOptions(maxBytes = 100)) as StepPmiReadResult.Failure
            failure.kind shouldBe StepImportErrorKind.FILE_TOO_LARGE
        }

        "a file above the Part 21 reader size limit is not read, with a fixed reason" {
            val pad = "/* " + "x".repeat(Part21ReadLimits.DEFAULT.maxSourceLength) + " */\n"
            val head = String(stepText(geometry), StandardCharsets.ISO_8859_1)
            val big = head.replace("DATA;\n", "DATA;\n$pad").toByteArray(StandardCharsets.ISO_8859_1)
            val pmi = StepPmiReader.read(big).pmi()
            pmi.status shouldBe ImportedPmiStatus.NOT_READ
            pmi.items shouldHaveSize 0
            pmi.reason shouldBe "file exceeds the Part 21 reader size limit"
            // the full importer says that it is unknown whether such a file holds a mechanism (needs OCCT)
            (StepImporter.read(big) as? StepImportResult.Success)?.model?.use {
                it.kinematics!!.status shouldBe KinematicsReadStatus.NOT_READ
                it.warnings.filter { w -> w.startsWith("kinematics not read") }.size shouldBe 1
            }
        }

        "text that passes the prescan but cannot be parsed is not read, without echoing the file" {
            val text =
                "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
                    "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
                    "#1=SECRET_TOKEN_IN_FILE(((((;\nENDSEC;\nEND-ISO-10303-21;\n"
            val pmi = StepPmiReader.read(text.toByteArray()).pmi()
            pmi.status shouldBe ImportedPmiStatus.NOT_READ
            pmi.reason shouldBe "the file could not be parsed for PMI"
            pmi.reason!! shouldNotContain "SECRET"
        }

        "an expired deadline fails with LIMIT_EXCEEDED" {
            var calls = 0
            val clock = { if (calls++ == 0) 0L else Duration.ofSeconds(60).toNanos() }
            val failure =
                StepPmiReader.read(
                    stepText(geometry + all()),
                    StepImportOptions(timeout = Duration.ofMillis(1)),
                    ImportedPmiReader.MAX_IMPORT_PMI_ITEMS,
                    clock,
                ) as StepPmiReadResult.Failure
            failure.kind shouldBe StepImportErrorKind.LIMIT_EXCEEDED
        }

        "a path is validated like kstep import" {
            val missing = StepPmiReader.read("/definitely/not/here.step") as StepPmiReadResult.Failure
            missing.kind shouldBe StepImportErrorKind.FILE_NOT_FOUND
            val dir = Files.createTempDirectory("kstep-pmi-reader")
            try {
                val file = dir.resolve("a.step")
                Files.write(file, stepText(geometry + all()))
                StepPmiReader.read(file.toString()).pmi().items shouldHaveSize 5
                val link = dir.resolve("l.step")
                runCatching { Files.createSymbolicLink(link, file) }.onSuccess {
                    (StepPmiReader.read(link.toString()) as StepPmiReadResult.Failure).kind shouldBe
                        StepImportErrorKind.SYMLINK_REJECTED
                }
                (StepPmiReader.read(dir.toString()) as StepPmiReadResult.Failure).kind shouldBe
                    StepImportErrorKind.NOT_A_REGULAR_FILE
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        fun withDatumLabel(
            raw: String,
            replacement: Pair<String, String>? = null,
        ): StepPmiReadResult {
            val tampered =
                (geometry + all()).map {
                    if (it is Part21SimpleInstance && it.entityName == "DATUM") {
                        it.copy(args = it.args.dropLast(1) + str(raw))
                    } else {
                        it
                    }
                }
            // the Part 21 writer refuses control characters, so they are put into the text afterwards
            var text = String(stepText(tampered), StandardCharsets.ISO_8859_1)
            if (replacement != null) text = text.replace(replacement.first, replacement.second)
            return StepPmiReader.read(text.toByteArray(StandardCharsets.ISO_8859_1))
        }

        "a long datum label is cut to 256 characters" {
            val datum =
                withDatumLabel("A" + "x".repeat(1000))
                    .pmi()
                    .items
                    .map { it.item }
                    .filterIsInstance<PmiRead.Datum>()
                    .single()
            datum.label.length shouldBe 256
        }

        "control characters in a label never reach the result" {
            val pmi = withDatumLabel("A@@CTRL@@x", "@@CTRL@@" to "\u0007\u001b").pmi()
            if (pmi.status == ImportedPmiStatus.READ) {
                pmi.items
                    .map { it.item }
                    .filterIsInstance<PmiRead.Datum>()
                    .forEach { d -> d.label.any { it.isISOControl() } shouldBe false }
            } else {
                pmi.reason shouldBe "the file could not be parsed for PMI"
            }
        }

        // many dimensions that lead nowhere: a quadratic lookup made this take minutes
        fun hostile(count: Int): List<Part21EntityInstance> {
            val base = 1_000
            val out = ArrayList<Part21EntityInstance>(count * 2 + 2)
            out += simple(base, "SHAPE_ASPECT", str(""), str(""), Part21Value.Ref(50), Part21Value.Enumeration("T"))
            out +=
                simple(
                    base + 1,
                    "GEOMETRIC_ITEM_SPECIFIC_USAGE",
                    str(""),
                    str(""),
                    Part21Value.Ref(base),
                    Part21Value.Ref(51),
                    Part21Value.ListValue(listOf(Part21Value.Ref(15))),
                )
            for (i in 0 until count) {
                val id = base + 2 + i * 2
                out += simple(id, "DIMENSIONAL_SIZE", Part21Value.Ref(base), str("diameter"))
                out +=
                    simple(id + 1, "DIMENSIONAL_CHARACTERISTIC_REPRESENTATION", Part21Value.Ref(id), Part21Value.Ref(7))
            }
            return out
        }

        "tens of thousands of unresolvable dimensions are read in bounded time".config(timeout = 60.seconds) {
            val count = 45_000
            val result = StepPmiReader.read(stepText(geometry + hostile(count)))
            result.shouldBeInstanceOf<StepPmiReadResult.Success>()
            val pmi = result.pmi
            pmi.items shouldHaveSize 0
            pmi.unrecognised shouldNotBe 0
        }
    })
