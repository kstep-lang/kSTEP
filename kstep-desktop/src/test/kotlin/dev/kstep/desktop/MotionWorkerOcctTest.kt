package dev.kstep.desktop

import dev.kstep.desktop.run.RunResult
import dev.kstep.desktop.run.WorkerRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/**
 * The contract of the `motion` block (ADR-0225): what the real render worker writes, the desktop reads. Named after
 * OCCT on purpose, see [DesktopLiveRunOcctTest].
 */
class MotionWorkerOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "the motion of the worker's output reaches the model".config(enabled = available, timeout = 300.seconds) {
            val dir = TestSupport.newDir()
            val session = Files.createDirectory(dir.resolve("session"))
            try {
                val script = TestSupport.copyFixture(dir, "linear-axis.kstep.kts")
                val result = WorkerRunner(session).run(script, 1) {}
                val motion =
                    result
                        .shouldBeInstanceOf<RunResult.Success>()
                        .model.motion
                        .shouldNotBeNull()
                val freedom = motion.freedoms.single()
                freedom.joint shouldBe "slide"
                freedom.stops.last().v shouldBe 250.0
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
