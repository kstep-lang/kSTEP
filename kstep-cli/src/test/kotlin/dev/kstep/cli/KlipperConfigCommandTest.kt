package dev.kstep.cli

import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.StandardValueFiles
import dev.kstep.shape.kinematics.KStepMachineCodes
import dev.kstep.shape.kinematics.ScrewDriveException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val SKELETON =
    """{"schema":"rule-skeleton/0","id":"demo-klipper","edition":"2026-03","title":"invented","coverage":""" +
        """"invented","validFrom":"2026-03-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-screws","keys":["size"],"columns":[{"id":"p","unit":"mm"}],"rows":[["a"]]}]}"""

private const val VALUES =
    """{"schema":"rule-values/0","skeleton":{"id":"demo-klipper","edition":"2026-03"},""" +
        """"source":{"document":"invented","licensee":"invented"},"tables":[{"id":"demo-screws",""" +
        """"keys":["size"],"columns":[{"id":"p","unit":"mm"}],"cells":[{"row":["a"],"column":"p",""" +
        """"status":"verified","value":4.375,"origin":{"place":"x","by":"one","on":"2026-03-02",""" +
        """"method":"typed"},"verification":{"by":"two","on":"2026-03-03","method":"double-entry"}}]}]}"""

/** The command line of `kstep klipper-config` and its refusal of withheld values (ADR-0220). */
class KlipperConfigCommandTest :
    StringSpec({
        fun resolve(vararg args: String): CliCommand = resolveCommand(arrayOf("klipper-config", *args))

        fun usage(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        val dir = Files.createTempDirectory("kstep-klipper-cli").toRealPath()

        afterSpec { dir.toFile().deleteRecursively() }

        "a script and --out is a klipper-config command" {
            resolve("s", "--out", "a.cfg") shouldBe CliCommand.KlipperConfig("s", "a.cfg")
            resolve("--out", "a.CFG", "s") shouldBe CliCommand.KlipperConfig("s", "a.CFG")
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("klipper-config")
        }

        "malformed command lines are usage errors" {
            usage() shouldBe "missing <script.kstep.kts>"
            usage("--out", "a.cfg") shouldBe "missing <script.kstep.kts>"
            usage("s") shouldBe "missing --out <file.cfg>"
            usage("a", "b", "--out", "a.cfg") shouldBe "unexpected argument 'b'"
            usage("s", "--out") shouldBe "--out needs a value"
            usage("s", "--out", "a.cfg", "--out", "b.cfg") shouldBe "--out given twice"
            usage("s", "--out", "a.txt") shouldBe "invalid value 'a.txt' for --out"
            usage("s", "--force") shouldBe "unknown option '--force'"
            usage("s", "--joint", "x") shouldBe "unknown option '--joint'"
            usage("s", "--at", "x=1") shouldBe "unknown option '--at'"
            usage("s", "--standard-values=/geheim") shouldNotContain "geheim"
        }

        // The command loads no values file, so this guard cannot be reached from outside: it is tested on the model.
        "a run with withheld values gives no axes".config(timeout = 180.seconds) {
            Files.writeString(dir.resolve("demo.kstep-skeleton.json"), SKELETON)
            val values = Files.writeString(dir.resolve("demo.values.json"), VALUES)
            val source =
                "stepFile(fileName = \"v.step\", timestamp = \"2026-01-01T00:00:00\") {\n" +
                    "standards(\"DE\", \"machinery\") {\n" +
                    "use(\"demo-klipper\", \"2026-03\", \"demo.kstep-skeleton.json\")\n}\n" +
                    "val p = standard(\"demo-klipper\", \"demo-screws\", \"size\" to \"a\", " +
                    "column = \"p\", unit = \"mm\").value\n" +
                    "check(p > 4.0)\n}\n"
            val outcome =
                KStepScriptHost
                    .evalRecording(
                        source,
                        "v.kstep.kts",
                        dir.toFile(),
                        standardValues = StandardValueFiles.load(listOf(values)),
                    ).outcome
            val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            shouldThrow<ScrewDriveException> { klipperAxes(model) }.code shouldBe KStepMachineCodes.WITHHELD
        }
    })
