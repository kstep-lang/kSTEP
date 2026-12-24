package dev.kstep.desktop.ui

import dev.kstep.desktop.run.RunOrigin
import dev.kstep.desktop.run.WorkerSandbox.UnavailableKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

/** An agent edit between the run request (before the sandbox probe) and the click voids the grant (ADR-0186 D4). */
class ConsentRequestEpochTest :
    StringSpec({
        fun request(epoch: Long) =
            ConsentRequest(Path.of("a.kstep.kts"), UnavailableKind.CHECK_FAILED, RunOrigin.MANUAL, {}, epoch)

        "an unchanged epoch may grant" {
            val epoch = AtomicLong(3)
            request(epoch.get()).mayGrant(epoch.get()) shouldBe true
        }

        "an agent edit after the request, even during the probe before the dialog opens, voids the grant" {
            val epoch = AtomicLong(3)
            val req = request(epoch.get()) // taken when gated() is called
            epoch.incrementAndGet() // agent edit while the sandbox probe runs
            req.mayGrant(epoch.get()) shouldBe false
        }
    })
