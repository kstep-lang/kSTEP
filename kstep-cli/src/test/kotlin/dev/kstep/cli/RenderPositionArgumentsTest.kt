package dev.kstep.cli

import dev.kstep.shape.kinematics.JointPosition
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** `kstep render --at <joint>=<value>` (ADR-0218). */
class RenderPositionArgumentsTest :
    StringSpec({
        fun render(vararg args: String) = resolveCommand(arrayOf("render", "a.kstep.kts", *args))

        fun usage(vararg args: String): String = render(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        "a joint and a number" {
            render("--at", "slide=250").shouldBeInstanceOf<CliCommand.Render>().at shouldBe
                JointPosition("slide", 250.0)
            render("--at", "a_b-2=-1.5e2").shouldBeInstanceOf<CliCommand.Render>().at shouldBe
                JointPosition("a_b-2", -150.0)
            render().shouldBeInstanceOf<CliCommand.Render>().at shouldBe null
        }

        "malformed values are usage errors" {
            val values = listOf("x", "=1", "x=", "x=NaN", "x=1e999", "x=0x10", "x= 1", "1x=1", "x=y=1", "ä=1")
            for (value in values) usage("--at", value) shouldContain "--at"
            usage("--at", "x=" + "1".repeat(40)) shouldContain "--at"
            usage("--at") shouldContain "--at"
        }

        "twice, with --with-step and with -f text" {
            usage("--at", "x=1", "--at", "x=2") shouldContain "given twice"
            usage("--at", "x=1", "--with-step") shouldContain "--with-step"
            usage("-f", "text", "--at", "x=1") shouldContain "-f text"
        }
    })
