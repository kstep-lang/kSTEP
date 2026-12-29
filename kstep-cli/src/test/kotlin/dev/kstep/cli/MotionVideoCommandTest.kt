package dev.kstep.cli

import dev.kstep.preview.PictureAnimation
import dev.kstep.preview.SectionAxis
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** The arguments of `kstep motion-video` (ADR-0228, ADR-0229, ADR-0230). */
class MotionVideoCommandTest :
    StringSpec({
        fun resolve(vararg args: String) = resolveCommand(arrayOf("motion-video", *args))

        fun refused(vararg args: String): String = resolve(*args).shouldBeInstanceOf<CliCommand.UsageError>().message

        val base = arrayOf("s.kstep.kts", "--out", "frames")

        "the defaults" {
            resolve(*base) shouldBe
                CliCommand.MotionVideo("s.kstep.kts", "frames", null, 150, 1024, 768, null, 30)
        }

        "every option is read, in any order" {
            resolve(
                "--fps",
                "60",
                "--ffmpeg",
                "/usr/bin/ffmpeg",
                "s.kstep.kts",
                "--joint",
                "slide",
                "--frames",
                "2",
                "--width",
                "16",
                "--height",
                "18",
                "--out",
                "o",
            ) shouldBe CliCommand.MotionVideo("s.kstep.kts", "o", "slide", 2, 16, 18, "/usr/bin/ffmpeg", 60)
        }

        "missing, unknown, double and surplus arguments" {
            refused() shouldContain "missing <script.kstep.kts>"
            refused("s.kstep.kts") shouldContain "missing --out"
            refused(*base, "--bogus") shouldContain "unknown option '--bogus'"
            refused(*base, "other") shouldContain "unexpected argument 'other'"
            refused(*base, "--out", "b") shouldContain "--out"
            refused("s.kstep.kts", "--out") shouldContain "--out needs a value"
            for (option in listOf("--joint", "--frames", "--width", "--height", "--ffmpeg", "--fps")) {
                refused(*base, option) shouldContain "$option needs a value"
            }
        }

        "numbers are plain digits within their range" {
            for (bad in listOf("1", "601", "0", "1e3", "-5", "+5", "99999999999", "", " 5", "5.0", "\u0665")) {
                refused(*base, "--frames", bad) shouldContain "--frames"
            }
            refused(*base, "--width", "15") shouldContain "--width"
            refused(*base, "--height", "4097") shouldContain "--height"
            refused(*base, "--ffmpeg", "f", "--fps", "0") shouldContain "--fps"
            refused(*base, "--ffmpeg", "f", "--fps", "61") shouldContain "--fps"
            refused(*base, "--joint", "1x") shouldContain "--joint"
        }

        "--fps needs --ffmpeg" {
            refused(*base, "--fps", "30") shouldContain "--fps needs --ffmpeg"
        }

        "odd sizes are only refused for a video" {
            resolve(*base, "--width", "101", "--height", "77").shouldBeInstanceOf<CliCommand.MotionVideo>()
            refused(*base, "--width", "101", "--ffmpeg", "f") shouldContain "even"
            refused(*base, "--height", "77", "--ffmpeg", "f") shouldContain "even"
        }

        "the pixel product of one picture and of the sequence is bounded" {
            refused(*base, "--width", "4096", "--height", "4096") shouldContain "8000000"
            // 2000 x 2000 x 375 is exactly the limit, one picture more is over it.
            val big = arrayOf(*base, "--width", "2000", "--height", "2000", "--frames")
            resolve(*big, "375").shouldBeInstanceOf<CliCommand.MotionVideo>()
            refused(*big, "376") shouldContain "1500000000"
            refused(*base, "--width", "4096", "--height", "1900", "--frames", "600") shouldContain "1500000000"
        }

        "--animation takes exactly the four names, motion is the default" {
            fun animation(vararg args: String) =
                resolve(*base, *args).shouldBeInstanceOf<CliCommand.MotionVideo>().animation

            animation() shouldBe PictureAnimation.MOTION
            for (value in PictureAnimation.entries) animation("--animation", value.id) shouldBe value
            refused(*base, "--animation") shouldContain "--animation needs a value"
            refused(*base, "--animation", "motion", "--animation", "motion") shouldContain "--animation"
            for (bad in listOf("Explosion", "", "spin", "EXPLOSION", " turntable")) {
                refused(*base, "--animation", bad) shouldContain "for --animation"
            }
        }

        "--joint goes only with a motion" {
            resolve(*base, "--animation", "motion", "--joint", "slide").shouldBeInstanceOf<CliCommand.MotionVideo>()
            for (value in listOf("explosion", "turntable", "section")) {
                refused(*base, "--animation", value, "--joint", "slide") shouldContain
                    "--joint needs --animation motion"
                refused(*base, "--joint", "slide", "--animation", value) shouldContain
                    "--joint needs --animation motion"
            }
        }

        "the limits also hold for a turntable" {
            val turntable = arrayOf(*base, "--animation", "turntable")
            refused(*turntable, "--width", "101", "--ffmpeg", "f") shouldContain "even"
            refused(*turntable, "--width", "4096", "--height", "4096") shouldContain "8000000"
            refused(*turntable, "--width", "2000", "--height", "2000", "--frames", "376") shouldContain "1500000000"
        }

        "--axis takes exactly x, y and z, default z" {
            fun axis(vararg args: String) =
                resolve(*base, "--animation", "section", *args).shouldBeInstanceOf<CliCommand.MotionVideo>().sectionAxis

            axis() shouldBe SectionAxis.Z
            for (value in SectionAxis.entries) axis("--axis", value.id) shouldBe value
            for (bad in listOf("X", "", "xy", "-z", " z")) {
                refused(*base, "--animation", "section", "--axis", bad) shouldContain "for --axis"
            }
            refused(*base, "--animation", "section", "--axis") shouldContain "--axis needs a value"
            refused(*base, "--animation", "section", "--axis", "x", "--axis", "x") shouldContain "--axis"
        }

        "--axis goes only with a section" {
            refused(*base, "--axis", "x") shouldContain "--axis needs --animation section"
            for (value in listOf("motion", "explosion", "turntable")) {
                refused(*base, "--animation", value, "--axis", "x") shouldContain "--axis needs --animation section"
                refused(*base, "--axis", "x", "--animation", value) shouldContain "--axis needs --animation section"
            }
        }

        "the limits also hold for a section" {
            val section = arrayOf(*base, "--animation", "section")
            refused(*section, "--width", "101", "--ffmpeg", "f") shouldContain "even"
            refused(*section, "--width", "4096", "--height", "4096") shouldContain "8000000"
            refused(*section, "--width", "2000", "--height", "2000", "--frames", "376") shouldContain "1500000000"
            refused(*section, "--frames", "1") shouldContain "--frames"
        }

        "help wins and names the command" {
            resolve("--help") shouldBe CliCommand.ShowCommandHelp("motion-video")
        }
    })
