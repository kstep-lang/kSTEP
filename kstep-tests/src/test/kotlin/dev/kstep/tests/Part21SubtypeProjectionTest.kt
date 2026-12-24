package dev.kstep.tests

import dev.kstep.core.ap242.Ap242V1SubtypeViews
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SyntaxException
import dev.kstep.step21.Part21Writer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

private const val PDFWSS = "PRODUCT_DEFINITION_FORMATION_WITH_SPECIFIED_SOURCE"

private fun doc(data: String): String =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
        "FILE_NAME('n','t',('a'),('o'),'','','');\n" +
        "FILE_SCHEMA(('AP242_MANAGED_MODEL_BASED_3D_ENGINEERING_MIM_LF'));\n" +
        "ENDSEC;\nDATA;\n$data" + "ENDSEC;\nEND-ISO-10303-21;\n"

private fun graph(formation: String): String =
    "#1=APPLICATION_CONTEXT('x');\n#2=PRODUCT_CONTEXT('eng',#1,'mech');\n#3=PRODUCT('P','Bracket',\$,(#2));\n" +
        "$formation\n#5=PRODUCT_DEFINITION_CONTEXT('part definition',#1,'design');\n" +
        "#6=PRODUCT_DEFINITION('design','',#4,#5);\n#7=APPROVAL_STATUS('ok');\n"

class Part21SubtypeProjectionTest :
    StringSpec({
        "STRICT and TOLERANT read a schema-known subtype through its supertype" {
            for (mode in Part21ReadMode.entries) {
                val result =
                    Part21Reader.read(
                        doc(graph("#4=$PDFWSS('1','',#3,.NOT_KNOWN.);")),
                        mode,
                        validateModel = true,
                    )
                result.isFullySuccessful shouldBe true
                result.opaque.isEmpty() shouldBe true
                result.instances.getValue(4).shouldBeInstanceOf<ProductDefinitionFormation>()
                result.projectedSubtypes shouldBe mapOf(4 to PDFWSS)
                result.isModelValid shouldBe true
            }
        }

        "a plain read reports no projections" {
            val result = Part21Reader.read(doc(graph("#4=PRODUCT_DEFINITION_FORMATION('1','',#3);")))
            result.projectedSubtypes shouldBe emptyMap()
        }

        "the subtype's extra argument is accepted as any parsed value" {
            Part21Reader.read(doc(graph("#4=$PDFWSS('1','',#3,.MADE.);"))).projectedSubtypes.size shouldBe 1
            Part21Reader.read(doc(graph("#4=$PDFWSS('1','',#3,\$);"))).projectedSubtypes.size shouldBe 1
        }

        "a wrong arity is a syntax error" {
            shouldThrow<Part21SyntaxException> { Part21Reader.read(doc(graph("#4=$PDFWSS('1','',#3);"))) }
            shouldThrow<Part21SyntaxException> { Part21Reader.read(doc(graph("#4=$PDFWSS('1','',#3,.MADE.,.MADE.);"))) }
        }

        "the supertype prefix is shape-checked and reference-checked" {
            shouldThrow<Part21SyntaxException> { Part21Reader.read(doc(graph("#4=$PDFWSS(#3,'',#3,.MADE.);"))) }
            val e =
                shouldThrow<Part21SyntaxException> { Part21Reader.read(doc(graph("#4=$PDFWSS('1','',#7,.MADE.);"))) }
            e.message!! shouldContain "must reference a PRODUCT"
        }

        "a name the schema does not know behaves as before" {
            val data = doc(graph("#4=PRODUCT_DEFINITION_FORMATION_FOO('1','',#3,.MADE.);"))
            shouldThrow<Part21SyntaxException> { Part21Reader.read(data) }.message!! shouldContain "unknown entity name"
            shouldThrow<Part21SyntaxException> { Part21Reader.read(data, Part21ReadMode.TOLERANT) }
                .message!! shouldContain "must reference a PRODUCT_DEFINITION_FORMATION"
        }

        "a complex instance holding the subtype stays a complex-instance error" {
            val data =
                doc(graph("#4=(PRODUCT_DEFINITION_FORMATION('1','',#3) $PDFWSS('1','',#3,.MADE.));"))
            shouldThrow<Part21SyntaxException> { Part21Reader.read(data, Part21ReadMode.TOLERANT) }
                .message!! shouldContain "complex instance"
        }

        "typed round trip is lossy, the raw path is lossless" {
            val source = doc(graph("#4=$PDFWSS('1','',#3,.NOT_KNOWN.);"))
            val result = Part21Reader.read(source)
            val typed = Part21Writer.write(result.header, result.instances.values.toList())
            typed shouldNotContain PDFWSS
            typed shouldContain "PRODUCT_DEFINITION_FORMATION('1','',"
            val raw = Part21Reader.readRawDocument(source)
            Part21Document(raw.header, raw.instances).render() shouldContain "$PDFWSS('1','',#3,.NOT_KNOWN.)"
        }

        "import validation reports the projection and still reaches a clean verdict" {
            val source = doc(graph("#4=$PDFWSS('1','',#3,.NOT_KNOWN.);"))
            val outcome = StepImportValidation.validate(source.toByteArray(Charsets.ISO_8859_1))
            val validated = outcome.shouldBeInstanceOf<ImportValidationOutcome.Validated>()
            validated.projectedSubtypes shouldBe 1
            validated.opaque shouldBe 0
        }

        "MECHANICAL_CONTEXT stays opaque (not part of this excerpt)" {
            val result =
                Part21Reader.read(
                    doc("#1=APPLICATION_CONTEXT('x');\n#2=MECHANICAL_CONTEXT('',#1,'mech');\n"),
                    Part21ReadMode.TOLERANT,
                )
            result.opaque.keys shouldBe setOf(2)
        }

        "Ap242V1SubtypeViews: projectable and non-projectable subtypes" {
            val view = Ap242V1SubtypeViews.view(PDFWSS, "PRODUCT_DEFINITION_FORMATION")!!
            view.subtypeAttributeCount shouldBe 4
            view.supertypeAttributeCount shouldBe 3
            Ap242V1SubtypeViews.view(PDFWSS.lowercase(), "product_definition_formation") shouldBe view
            Ap242V1SubtypeViews.ancestorsOf(PDFWSS) shouldBe listOf("PRODUCT_DEFINITION_FORMATION")
            // NAUO adds its own UNIQUE rules and a DERIVE, so projecting would drop them.
            Ap242V1SubtypeViews.view("NEXT_ASSEMBLY_USAGE_OCCURRENCE", "PRODUCT_DEFINITION_RELATIONSHIP") shouldBe null
            Ap242V1SubtypeViews.view("PRODUCT_DEFINITION_USAGE", "PRODUCT_DEFINITION_RELATIONSHIP") shouldBe null // WR1
            Ap242V1SubtypeViews.view(PDFWSS, "PRODUCT") shouldBe null
            Ap242V1SubtypeViews.view("NO_SUCH_ENTITY", "PRODUCT") shouldBe null
            Ap242V1SubtypeViews.ancestorsOf("NO_SUCH_ENTITY") shouldBe emptyList()
            Ap242V1SubtypeViews.ancestorsOf("NEXT_ASSEMBLY_USAGE_OCCURRENCE") shouldBe
                listOf("ASSEMBLY_COMPONENT_USAGE", "PRODUCT_DEFINITION_USAGE", "PRODUCT_DEFINITION_RELATIONSHIP")
        }

        "many distinct unknown entity names do not grow the schema caches" {
            Part21Reader.readRawDocument(doc("#1=APPLICATION_CONTEXT('x');\n"), Part21ReadMode.TOLERANT)
            val before = Ap242V1SubtypeViews.cachedEntryCount()
            val data = (1..5000).joinToString("") { "#$it=UNKNOWN_NAME_$it('a');\n" }
            Part21Reader.readRawDocument(doc(data), Part21ReadMode.TOLERANT)
            Part21Reader.read(doc(data), Part21ReadMode.TOLERANT)
            Ap242V1SubtypeViews.cachedEntryCount() shouldBe before
            Ap242V1SubtypeViews.view("X_1", "Y_1") shouldBe null
            Ap242V1SubtypeViews.ancestorsOf("X_1") shouldBe emptyList()
            Ap242V1SubtypeViews.cachedEntryCount() shouldBe before
        }
    })
