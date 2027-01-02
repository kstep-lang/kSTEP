package dev.kstep.desktop.packaging

import dev.kstep.constraints.DistanceConstraint
import dev.kstep.constraints.HorizontalConstraint
import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.constraints.SketchPoint
import dev.kstep.desktop.about.DEB_PACKAGE_KIND
import dev.kstep.desktop.about.PACKAGE_KIND_PROPERTY
import dev.kstep.desktop.run.RunResult
import dev.kstep.desktop.run.WorkerLocation
import dev.kstep.desktop.run.WorkerLocationResult
import dev.kstep.desktop.run.WorkerLocator
import dev.kstep.desktop.run.WorkerRunner
import dev.kstep.desktop.run.WorkerSandbox
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.XcafNodeKind
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.system.exitProcess

private const val BOX_VOLUME = 6000.0
private const val RADIUS = 3.0
private const val HEIGHT = 30.0
private const val DISTANCE = 25.0
private const val TEXT_WIDTH = 64
private const val TEXT_HEIGHT = 24
private const val TEXT_SIZE = 16
private const val REQUIRE_SANDBOX_OPTION = "--require-sandbox"
private const val AWT_FONTS_FIRST_OPTION = "--awt-fonts-first"

/** The install directory of the Debian package (ADR-0243). */
internal const val DEB_LIB_ROOT: String = "/usr/lib/kstep-desktop/"

/** The command line of [NativeSmoke]: `<dir> [<script>] [--require-sandbox] [--awt-fonts-first]`. */
internal data class SmokeOptions(
    val dir: Path,
    val script: Path?,
    val requireSandbox: Boolean,
    val awtFontsFirst: Boolean = false,
)

/** Throws [IllegalArgumentException] for anything but the documented command line. */
internal fun parseSmokeArgs(args: Array<String>): SmokeOptions {
    val (options, positional) = args.partition { it.startsWith("--") }
    val unknown = options.filter { it != REQUIRE_SANDBOX_OPTION && it != AWT_FONTS_FIRST_OPTION }
    require(unknown.isEmpty()) { "unknown option $unknown" }
    require(positional.size in 1..2) {
        "usage: <dir> [<script>] [$REQUIRE_SANDBOX_OPTION] [$AWT_FONTS_FIRST_OPTION]"
    }
    val script = positional.getOrNull(1)?.let(Path::of)
    val requireSandbox = REQUIRE_SANDBOX_OPTION in options
    // Without a script there is no worker run, so the option would pass without checking anything.
    require(!requireSandbox || script != null) { "$REQUIRE_SANDBOX_OPTION needs a <script>" }
    return SmokeOptions(Path.of(positional[0]), script, requireSandbox, AWT_FONTS_FIRST_OPTION in options)
}

/**
 * Whether a bridge was loaded from the place the package provides it: the Debian package points the override properties
 * at its own directory, every other package has the libraries in the app bundle.
 */
internal fun sourceAccepted(
    librarySource: String,
    packageKind: String?,
): Boolean =
    if (packageKind == DEB_PACKAGE_KIND) {
        librarySource.startsWith("override property") && librarySource.contains("=$DEB_LIB_ROOT")
    } else {
        librarySource.startsWith("app bundle")
    }

/** What to do with the detected worker sandbox. */
internal sealed interface SandboxDecision {
    data class Use(
        val sandbox: WorkerSandbox,
    ) : SandboxDecision

    data class Without(
        val reason: String,
    ) : SandboxDecision

    data class Fail(
        val reason: String,
    ) : SandboxDecision
}

internal fun decideSandbox(
    detected: WorkerSandbox,
    required: Boolean,
): SandboxDecision =
    when {
        detected !is WorkerSandbox.Unavailable -> SandboxDecision.Use(detected)
        required -> SandboxDecision.Fail(detected.reason)
        else -> SandboxDecision.Without(detected.reason)
    }

/**
 * Headless check of the geometry of a packaged desktop, started with the jars of the package and no window: by
 * `smoke-desktop-natives.sh` for kSTEP.app (ADR-0154), by `verify-desktop-deb.sh` for the Debian package (ADR-0243)
 * and by `smoke-windows-natives.py` for the Windows native folder (ADR-0245).
 * Skiko is loaded only for the Debian package. With a `<script>` one render run goes through the packaged worker.
 * Prints one line per check, then `READY <pid>` and waits until stdin is closed, so that the caller can inspect the
 * mapped libraries. Exit 0 ok, 1 a check failed, 2 wrong command line.
 */
object NativeSmoke {
    @JvmStatic
    fun main(args: Array<String>) {
        val options =
            try {
                parseSmokeArgs(args)
            } catch (e: IllegalArgumentException) {
                println("FAIL arguments: ${e.message}")
                exitProcess(2)
            }
        val failures =
            try {
                run(options)
            } catch (e: Throwable) {
                println("FAIL unexpected ${e::class.qualifiedName}: ${e.message}")
                1
            }
        println("READY ${ProcessHandle.current().pid()}")
        System.out.flush()
        while (System.`in`.read() >= 0) Unit
        exitProcess(if (failures == 0) 0 else 1)
    }

    private fun run(options: SmokeOptions): Int {
        var failures = 0

        fun check(
            name: String,
            ok: Boolean,
            detail: String,
        ) {
            println("${if (ok) "OK" else "FAIL"} $name: $detail")
            if (!ok) failures++
        }

        // On Windows the JDK brings its own freetype.dll: this order checks that the bridges still load after it.
        if (options.awtFontsFirst) check("awt fonts", drawText(), "rasterised before the first bridge")

        val dir = options.dir
        val packageKind = System.getProperty(PACKAGE_KIND_PROPERTY)
        val occt = OcctKernel.availability()
        check(
            "occt bridge",
            occt is OcctAvailability.Available && sourceAccepted(occt.librarySource, packageKind),
            occt.toString(),
        )
        if (occt !is OcctAvailability.Available) return failures

        val expected = BOX_VOLUME - PI * RADIUS * RADIUS * HEIGHT
        val step = dir.resolve("smoke.step")
        OcctKernel.makeBox(10.0, 20.0, HEIGHT).use { box ->
            // a through hole in the middle of the box
            OcctKernel.makeCylinder(RADIUS, HEIGHT, x = 5.0, y = 10.0).use { hole ->
                OcctKernel.cut(box, hole).use { part ->
                    check("cut volume", close(part.volume, expected), "${part.volume} expected $expected")
                    part.writeStepFile(step)
                }
            }
        }
        OcctKernel.readStep(Files.readAllBytes(step)).use { document ->
            val volumes =
                document.nodes
                    .filter { it.kind == XcafNodeKind.PART && it.hasShape }
                    .map { node -> document.partShape(node.index).use { it.volume } }
            check("STEP round trip", volumes.size == 1 && close(volumes.single(), expected), "solids $volumes")
        }

        val gcs = PlaneGcsSolver.availability()
        check(
            "planegcs bridge",
            gcs is PlaneGcsAvailability.Available && sourceAccepted(gcs.librarySource, packageKind),
            gcs.toString(),
        )
        if (gcs !is PlaneGcsAvailability.Available) return failures
        val result =
            PlaneGcsSolver.solve(
                listOf(SketchPoint(0.0, 0.0, fixed = true), SketchPoint(10.0, 3.0)),
                listOf(HorizontalConstraint(0, 1), DistanceConstraint(0, 1, DISTANCE)),
            )
        val dx = result.points[1].x - result.points[0].x
        check("sketch solve", result.solved && abs(dx - DISTANCE) < 1e-9, "${result.status} dx=$dx")

        if (packageKind == DEB_PACKAGE_KIND) failures += skikoCheck()
        options.script?.let { failures += workerCheck(options, it) }
        return failures
    }

    /** Rasterises one word with AWT, which loads the font libraries of the JDK; true if a pixel was drawn. */
    private fun drawText(): Boolean {
        val image = BufferedImage(TEXT_WIDTH, TEXT_HEIGHT, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = Color.BLACK
            graphics.font = Font(Font.SANS_SERIF, Font.PLAIN, TEXT_SIZE)
            graphics.drawString("kSTEP", 0, TEXT_SIZE)
        } finally {
            graphics.dispose()
        }
        return (0 until TEXT_WIDTH).any { x -> (0 until TEXT_HEIGHT).any { y -> image.getRGB(x, y) != 0 } }
    }

    /** Loads libskiko by drawing nothing on a raster surface; an UnsatisfiedLinkError is a failure here. */
    private fun skikoCheck(): Int =
        try {
            org.jetbrains.skia.Surface
                .makeRasterN32Premul(1, 1)
                .close()
            println("OK skiko: raster surface")
            0
        } catch (e: Throwable) {
            println("FAIL skiko: ${e::class.qualifiedName}: ${e.message}")
            1
        }

    /** One render of [script] through the packaged worker, in a sandbox where this machine has one. */
    private fun workerCheck(
        options: SmokeOptions,
        script: Path,
    ): Int {
        val location = WorkerLocator.current
        if (location !is WorkerLocationResult.Found || location.location.source != WorkerLocation.Source.PACKAGED) {
            println("FAIL worker: the packaged worker was not found ($location)")
            return 1
        }
        val session = Files.createDirectory(options.dir.resolve("session"))
        // hideTmp = false as in the user flows: a script below /tmp has to stay visible inside the sandbox.
        val detected = WorkerSandbox.detect(session, session, hideTmp = false)
        val sandbox =
            when (val decision = decideSandbox(detected, options.requireSandbox)) {
                is SandboxDecision.Use -> {
                    println("OK sandbox")
                    decision.sandbox
                }
                is SandboxDecision.Without -> {
                    println("INFO sandbox unavailable: ${decision.reason}")
                    null
                }
                is SandboxDecision.Fail -> {
                    println("FAIL sandbox: ${decision.reason}")
                    return 1
                }
            }
        // No consent gate: this is a check of the package with its own script, not a user flow.
        val runner = WorkerRunner(session, sandbox = sandbox)
        return when (val run = runner.run(script.toAbsolutePath(), 1L) {}) {
            is RunResult.Success ->
                if (run.model.triangles > 0) {
                    println("OK worker: ${run.model.triangles} triangles")
                    0
                } else {
                    println("FAIL worker: the model has no triangles")
                    1
                }
            is RunResult.Failure -> {
                println("FAIL worker: ${run.errors.joinToString { "${it.code} ${it.message}" }}")
                1
            }
            is RunResult.NativeUnavailable -> {
                println("FAIL worker: native geometry unavailable: ${run.reason}")
                1
            }
            is RunResult.Skipped -> {
                println("FAIL worker: skipped: ${run.hint}")
                1
            }
        }
    }

    private fun close(
        actual: Double,
        expected: Double,
    ): Boolean = abs(actual - expected) <= abs(expected) * 1e-6
}
