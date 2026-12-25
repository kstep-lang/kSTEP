package dev.kstep.cli

import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.mcp.DrawingTitleBlock
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/** ADR-0171: the title block flags, the codec and the worker/MCP transport. */
class TitleBlockArgsTest :
    StringSpec({

        fun cli(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a))

        fun enc(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

        "no flag means no title block, the bare flag enables the automatic fields only" {
            cli().shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe null
            cli("--title-block").shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe TitleBlock()
        }

        "every field flag lands in the block and implies it" {
            val d =
                cli(
                    "--title",
                    "Bracket",
                    "--drawing-number",
                    "B-1",
                    "--owner",
                    "ACME",
                    "--creator",
                    "ib",
                    "--approver",
                    "mm",
                    "--date",
                    "2026-12-22",
                    "--revision",
                    "C",
                    "--document-type",
                    "Part",
                ).shouldBeInstanceOf<CliCommand.Drawing>()
            d.titleBlock shouldBe TitleBlock("Bracket", "B-1", "ACME", "ib", "mm", "2026-12-22", "C", "Part")
        }

        "duplicates, empty, missing, over-long and control values are usage errors" {
            cli("--title", "a", "--title", "b").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--title", "").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--title").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--title", "x".repeat(121)).shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--title", "a\u0000b").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--owner", "a\nb").shouldBeInstanceOf<CliCommand.UsageError>()
            cli("--title-block", "--title", "ok").shouldBeInstanceOf<CliCommand.Drawing>()
        }

        "the codec round-trips including non-ASCII text, and the encoding is ASCII" {
            val tb = TitleBlock(title = "Gr\u00F6\u00DFe \u4E2D\u6587 \uD83D\uDE00", revision = "A")
            val encoded = TitleBlockCodec.encode(tb)
            encoded.all { it.code in 33..126 } shouldBe true
            TitleBlockCodec.decode(encoded) shouldBe tb
            TitleBlockCodec.decode(TitleBlockCodec.encode(TitleBlock())) shouldBe TitleBlock()
        }

        "strict decode rejects every deviation" {
            TitleBlockCodec.decode("not base64!") shouldBe null
            TitleBlockCodec.decode("abc+/=") shouldBe null
            TitleBlockCodec.decode(enc("""{"bogus":"x"}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":5}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":null}""")) shouldBe null
            TitleBlockCodec.decode(enc("""["title"]""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":""}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":"${"x".repeat(121)}"}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":"a\u0000b"}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":"${"x".repeat(5000)}"}""")) shouldBe null
            TitleBlockCodec.decode(enc("not json")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":"ok"}""")) shouldBe TitleBlock(title = "ok")
        }

        "the worker parser takes the data flag once and the worker args round-trip" {
            val tb = TitleBlock(title = "\u00E4 T", drawingNumber = "1")
            val data = TitleBlockCodec.encode(tb)
            parseDrawingWorkerArgs(listOf("a.step", "--title-block-data", data))!!.titleBlock shouldBe tb
            parseDrawingWorkerArgs(listOf("a.step", "--title-block-data", data, "--title-block-data", data)) shouldBe
                null
            parseDrawingWorkerArgs(listOf("a.step", "--title-block-data")) shouldBe null
            parseDrawingWorkerArgs(listOf("a.step", "--title-block-data", "AAAA")) shouldBe null
            val cmd = cli("--title", "\u00E4 T", "--drawing-number", "1").shouldBeInstanceOf<CliCommand.Drawing>()
            val argv = drawingWorkerArgs(cmd.copy(inputPath = Path.of("/w/a.step").toString()))
            argv.all { a -> a.all { it.code in 32..126 } } shouldBe true
            parseDrawingWorkerArgs(argv)!!.titleBlock shouldBe tb
        }

        "the export worker accepts the data flag" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "/tmp/o.svg", "--output", "json")
            val data = TitleBlockCodec.encode(TitleBlock(owner = "O"))
            DesktopExportWorker
                .parse(listOf(*base, "--sheet", "A3", "--title-block-data", data))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .titleBlock shouldBe TitleBlock(owner = "O")
            DesktopExportWorker.parse(listOf(*base, "--title-block-data", "!!")) shouldBe null
        }

        "the MCP runner sends one ASCII data flag" {
            val r =
                DrawingRunRequest(
                    Path.of("/w/a.step"),
                    true,
                    null,
                    null,
                    false,
                    sheet = "A3",
                    titleBlock = DrawingTitleBlock(title = "T\u00E4", date = "2026"),
                )
            val args = mcpDrawingWorkerArgs(r)
            args.take(3) shouldBe listOf(Path.of("/w/a.step").toString(), "--sheet", "A3")
            args[args.size - 2] shouldBe "--title-block-data"
            TitleBlockCodec.decode(args.last()) shouldBe TitleBlock(title = "T\u00E4", date = "2026")
            args.last().all { it.code in 33..126 } shouldBe true
            mcpScriptDrawingArgs(r.copy(stepInput = false), Path.of("/t/o.svg")).takeLast(2).first() shouldBe
                "--title-block-data"
            mcpDrawingWorkerArgs(DrawingRunRequest(Path.of("/w/a.step"), true, null, null, false)) shouldBe
                listOf(Path.of("/w/a.step").toString())
        }

        "--date today is resolved in the parent before validation (ADR-0179)" {
            val clock = Clock.fixed(Instant.parse("2026-12-23T23:59:59Z"), ZoneOffset.UTC)

            fun dated(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", "--out", "o.svg", *a), clock)

            dated("--date", "today").shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe
                TitleBlock(date = "2026-12-23")
            dated("--date", "Today ").shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe
                TitleBlock(date = "Today ")
            dated("--date", "TODAY").shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe
                TitleBlock(date = "TODAY")
            dated("--date", "today", "--date", "x").shouldBeInstanceOf<CliCommand.UsageError>()
            dated("--date", "x", "--date", "today").shouldBeInstanceOf<CliCommand.UsageError>()
            dated("--title", "today").shouldBeInstanceOf<CliCommand.Drawing>().titleBlock shouldBe
                TitleBlock(title = "today")
            val cmd = dated("--date", "today").shouldBeInstanceOf<CliCommand.Drawing>()
            val argv = drawingWorkerArgs(cmd.copy(inputPath = Path.of("a.step").toString()))
            parseDrawingWorkerArgs(argv)!!.titleBlock shouldBe TitleBlock(date = "2026-12-23")
            TitleBlockCodec.decode(argv.last())!!.date shouldBe "2026-12-23"
            argv.any { it == "today" } shouldBe false
        }

        "the codec never lets the unresolved keyword cross the transport" {
            TitleBlockCodec.decode(enc("""{"date":"today"}""")) shouldBe null
            TitleBlockCodec.decode(enc("""{"title":"today"}""")) shouldBe TitleBlock(title = "today")
            TitleBlockCodec.decode(enc("""{"date":"Today"}""")) shouldBe TitleBlock(date = "Today")
            TitleBlockCodec.decode(TitleBlockCodec.encode(TitleBlock(date = "2026-12-23"))) shouldBe
                TitleBlock(date = "2026-12-23")
            parseDrawingWorkerArgs(listOf("a.step", "--title-block-data", enc("""{"date":"today"}"""))) shouldBe null
            val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "o.svg", "--output", "json")
            DesktopExportWorker.parse(
                listOf(*base, "--title-block-data", enc("""{"date":"today"}""")),
            ) shouldBe null
        }
    })
