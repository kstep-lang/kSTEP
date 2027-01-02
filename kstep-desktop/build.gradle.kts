import org.gradle.process.CommandLineArgumentProvider
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.kotlin.jvm) // NOT multiplatform -- kSTEP is a plain-JVM project throughout.
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ktlint)
    application
}

kotlin {
    jvmToolchain(21) // JDK policy: kSTEP as a whole stays on 21 (see CONTRIBUTING.adoc, "Code").
}

application {
    mainClass.set("dev.kstep.desktop.MainKt")
}

dependencies {
    // PrivateFiles and OwnerOnlyAcl (ADR-0246).
    implementation(project(":kstep-core"))
    implementation(project(":kstep-viewer"))
    // ImportWorkerSupervisor/ImportWorkerLaunch/DesktopRenderWorker (ADR-0051). Not published, so public-for-desktop is
    // fine; it also puts the script compiler on the desktop's classpath, which no desktop source may use (see
    // DesktopArchitectureTest): scripts are only ever evaluated in the worker subprocess.
    implementation(project(":kstep-cli"))
    implementation(project(":kstep-desktop-ai"))
    implementation(project(":kstep-geometry"))
    // NativeSmoke and the "Native geometry" row of the About dialog (ADR-0154).
    implementation(project(":kstep-constraints"))
    implementation(project(":kstep-render"))
    implementation(libs.kotlin.logging.jvm)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    // Same logging backend as kstep-viewer and kstep-cli (slf4j-simple is the repo standard, no logback).
    runtimeOnly(libs.slf4j.simple)
    // ExportNamingParityTest compares the desktop's file-name rules with the script's (ADR-0063); test code only.
    testImplementation(project(":kstep-script"))
    testImplementation(project(":kstep-shape"))
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.androidx.navigationevent)
    testRuntimeOnly(libs.slf4j.simple)
}

// ADR-0187: resolved only to record checksums in gradle/verification-metadata.xml; never on a class path.
// `compose.desktop.currentOs` resolves the Skiko runtime of the machine that runs Gradle, so a metadata file written on
// one OS would miss the artifacts of the other CI platforms. This configuration pulls the Skiko runtime of every CI
// platform (linux-x64, windows-x64, macos-arm64) so that one `--write-verification-metadata` run records all of them.
val verificationPlatformVariants: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isVisible = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment.STANDARD_JVM),
        )
    }
}
dependencies {
    verificationPlatformVariants(compose.desktop.linux_x64)
    verificationPlatformVariants(compose.desktop.windows_x64)
    verificationPlatformVariants(compose.desktop.macos_arm64)
    verificationPlatformVariants(libs.compose.material3)
}
val verificationVariantFiles: FileCollection = files(verificationPlatformVariants)
tasks.register("resolveVerificationPlatformVariants") {
    description = "Resolves the Compose/Skiko runtime of every CI platform (ADR-0187)."
    inputs.files(verificationVariantFiles)
    // Anonymous Action: nothing captures the build script (configuration cache), as elsewhere in this repo.
    doLast(
        object : Action<Task> {
            override fun execute(t: Task) {
                t.logger.lifecycle("resolved " + verificationVariantFiles.files.size + " files")
            }
        },
    )
}

/**
 * Hands the runtime class path of :kstep-cli to the worker subprocess (system property
 * `kstep.desktop.workerClasspath`), so the script compiler does not see Compose/Skiko jars (`wholeClasspath = true`).
 * An argument provider instead of a lambda: nothing here captures the build script (configuration cache).
 */
abstract class WorkerClasspathArg : CommandLineArgumentProvider {
    @get:Classpath
    abstract val cp: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> = listOf("-Dkstep.desktop.workerClasspath=" + cp.asPath)
}

// A resolvable configuration of THIS project (resolving another project's runtimeClasspath is unsafe): the runtime
// variant of :kstep-cli, i.e. its jar plus everything it needs to run, without the desktop's Compose jars.
val workerRuntime: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}
dependencies { workerRuntime(project(":kstep-cli")) }

val workerClasspathArg =
    objects.newInstance<WorkerClasspathArg>().apply {
        cp.from(workerRuntime)
    }

// The native bridge overrides are plain strings read once at configuration time (no script references in lambdas).
val occtBridgeLibrary: String? = providers.gradleProperty("kstep.occt.bridge.library").orNull
val planeGcsBridgeLibrary: String? = providers.gradleProperty("kstep.planegcs.bridge.library").orNull
val sandboxRequire: String = providers.gradleProperty("kstep.sandbox.require").getOrElse("false")
val occtRequire: String = providers.gradleProperty("kstep.occt.require").getOrElse("false")
val fixturesDir: String = file("src/test/resources").absolutePath
val desktopBench: String = providers.gradleProperty("kstep.desktop.bench").getOrElse("false")
val warmWorkerMode: String? = providers.gradleProperty("kstep.desktop.warmWorker").orNull
val packagedApp: String? = providers.gradleProperty("kstep.desktop.packagedApp").orNull

// LICENSE and NOTICE travel in the jar for the licence view of the About dialog (ADR-0076).
tasks.processResources {
    from(rootProject.layout.projectDirectory.file("LICENSE")) { into("dev/kstep/desktop/about") }
    from(rootProject.layout.projectDirectory.file("NOTICE")) { into("dev/kstep/desktop/about") }
}

tasks.named<JavaExec>("run") {
    jvmArgumentProviders.add(workerClasspathArg)
    // The warm render worker's kill switch (ADR-0081): -Pkstep.desktop.warmWorker=off|spare|reuse.
    warmWorkerMode?.let { jvmArgs("-Dkstep.desktop.warmWorker=$it") }
    occtBridgeLibrary?.let { jvmArgs("-Dkstep.occt.bridge.library=$it") }
    planeGcsBridgeLibrary?.let { jvmArgs("-Dkstep.planegcs.bridge.library=$it") }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgumentProviders.add(workerClasspathArg)
    systemProperty("java.awt.headless", "true")
    // The MCP server logs method, status and tool names at DEBUG, never tokens or script text (ADR-0095): the tests
    // turn that level on to check it.
    systemProperty("org.slf4j.simpleLogger.log.dev.kstep.desktop.mcp", "debug")
    systemProperty("kstep.occt.require", occtRequire)
    systemProperty("kstep.sandbox.require", sandboxRequire)
    systemProperty("kstep.desktop.fixtures", fixturesDir)
    systemProperty("kstep.desktop.bench", desktopBench)
    // The packaged-app tests (ADR-0082) only run when a built kSTEP.app is handed over; they skip themselves otherwise.
    packagedApp?.let { systemProperty("kstep.desktop.packagedApp", it) }
    // Only with an explicit -P: the bridge case of the packaged-app tests (and the forwarded worker property).
    occtBridgeLibrary?.let { systemProperty("kstep.occt.bridge.library", it) }
    dependsOn(":kstep-cli:jar")
}

// ---------------------------------------------------------------------------------------------------------------------
// Packaging the desktop as a macOS app (ADR-0082): plain jlink + jpackage, NOT Compose's nativeDistributions (its jlink
// strips bin/java, which the worker needs; it also adds its own `run` task and renames jars by content hash). Not
// attached to check/assemble/build: only `packageDmg` / `createDistributable` run it. macOS-only, JVM-only (no native
// bridge in the jars: -Pkstep.native.exclude=true is mandatory), unsigned here (ad hoc); the signed, notarised release dmg
// is produced by scripts/desktop/* in release.yml (ADR-0142), deliberately not in Gradle (testable in shell, no secrets in Gradle).
// ---------------------------------------------------------------------------------------------------------------------

/** Writes the jar file names of the worker class path, one per line, in resolution order (the manifest of the worker lib). */
abstract class WorkerManifestTask : DefaultTask() {
    @get:Classpath
    abstract val cp: ConfigurableFileCollection

    @get:OutputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun write() {
        val names = cp.files.map { it.name }
        val bad = names.filter { !it.endsWith(".jar") }
        if (bad.isNotEmpty()) throw GradleException("the worker class path has non-jar entries: $bad")
        val dupes = names.groupBy { it }.filterValues { it.size > 1 }.keys
        if (dupes.isNotEmpty()) throw GradleException("duplicate worker jar file names: $dupes")
        manifest.get().asFile.writeText(names.joinToString("\n", postfix = "\n"))
    }
}

/** Common inputs of the packaging tasks. */
abstract class PackagingTask : DefaultTask() {
    @get:Input
    abstract val macos: Property<Boolean>

    @get:Input
    abstract val jdkHome: Property<String>

    @get:Inject
    abstract val execOps: ExecOperations

    @get:Inject
    abstract val fs: FileSystemOperations

    protected fun requireMacos() {
        if (!macos.get()) throw GradleException("desktop packaging is macOS-only in this wave (ADR-0082)")
    }

    protected fun tool(name: String): String = File(jdkHome.get(), "bin/$name").absolutePath

    protected fun runTool(vararg command: String): String {
        val out = ByteArrayOutputStream()
        val result =
            execOps.exec {
                commandLine(*command)
                standardOutput = out
                errorOutput = out
                isIgnoreExitValue = true
            }
        if (result.exitValue != 0) {
            throw GradleException("${File(command.first()).name} failed (exit ${result.exitValue}):\n$out")
        }
        return out.toString()
    }
}

/** jlink the runtime of the app. Never `--strip-native-commands`: the worker needs bin/java (ADR-0082, S1). */
abstract class JlinkRuntimeTask : PackagingTask() {
    @get:Input
    abstract val baseModules: ListProperty<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun link() {
        requireMacos()
        val modules = baseModules.get().sorted()
        logger.lifecycle("jlink modules (${modules.size}): ${modules.joinToString(",")}")
        val out = output.get().asFile
        fs.delete { delete(out) }
        runTool(
            tool("jlink"),
            "--add-modules",
            modules.joinToString(","),
            "--strip-debug",
            "--no-header-files",
            "--no-man-pages",
            "--output",
            out.absolutePath,
        )
    }
}

/** jpackage: `app-image` of the desktop with the bundled runtime and the worker folder as app content. */
abstract class AppImageTask : PackagingTask() {
    @get:Input
    abstract val nativeExclude: Property<String>

    @get:Input
    abstract val bundleNatives: Property<Boolean>

    @get:Input
    abstract val embedInJar: Property<String>

    @get:Input
    abstract val appVersion: Property<String>

    @get:Input
    abstract val mainJar: Property<String>

    @get:InputDirectory
    abstract val inputDir: DirectoryProperty

    @get:InputDirectory
    abstract val runtimeDir: DirectoryProperty

    @get:InputDirectory
    abstract val workerDir: DirectoryProperty

    @get:InputFile
    abstract val iconFile: RegularFileProperty

    @get:OutputDirectory
    abstract val destDir: DirectoryProperty

    @TaskAction
    fun create() {
        requireMacos()
        val bundle = bundleNatives.get()
        if (nativeExclude.get() != "true" && !(bundle && embedInJar.get() == "false")) {
            throw GradleException(
                "desktop packaging never puts a native library into a jar: run with -Pkstep.native.exclude=true " +
                    "(JVM-only, ADR-0082) or with -Pkstep.desktop.bundleNatives=true -Pkstep.native.embedInJar=false " +
                    "(bundled geometry, ADR-0154)",
            )
        }
        // $APPDIR is expanded by the launcher, not by a shell: it must arrive as a literal.
        val nativeOptions =
            if (bundle) {
                listOf("--java-options", "-Dkstep.native.bundle.dir=\$APPDIR/../Frameworks")
            } else {
                emptyList()
            }
        val dest = destDir.get().asFile
        fs.delete { delete(dest) }
        dest.parentFile.mkdirs()
        runTool(
            tool("jpackage"),
            "--type",
            "app-image",
            "--name",
            "kSTEP",
            "--dest",
            dest.absolutePath,
            "--input",
            inputDir.get().asFile.absolutePath,
            "--main-jar",
            mainJar.get(),
            "--main-class",
            "dev.kstep.desktop.MainKt",
            "--runtime-image",
            runtimeDir.get().asFile.absolutePath,
            "--app-content",
            workerDir.get().asFile.absolutePath,
            // $APPDIR is expanded by the launcher, not by a shell: it must arrive as a literal.
            "--java-options",
            "-Dkstep.desktop.workerLibDir=\$APPDIR/../kstep-worker",
            // Skiko loads libskiko from here instead of its ~/.skiko cache (ADR-0142): the cache may hold a copy with
            // another signature, which Library Validation rejects in the signed app.
            "--java-options",
            "-Dskiko.library.path=\$APPDIR",
            "--app-version",
            appVersion.get(),
            "--mac-package-identifier",
            "dev.kstep.desktop",
            "--mac-package-name",
            "kSTEP",
            // App icon (kSTEP logo); regenerate with scripts/desktop/make-app-icon.sh. Without it jpackage uses the Java cup.
            "--icon",
            iconFile.get().asFile.absolutePath,
            "--vendor",
            "kSTEP",
            *nativeOptions.toTypedArray(),
        )
    }
}

/**
 * Copies the native bridges and their dependencies into the built app and checks the result (ADR-0154). Changes the app
 * image in place, so it is never up to date; createDistributable rebuilds the image because its output changed.
 */
abstract class BundleNativesTask : PackagingTask() {
    @get:Internal
    abstract val appDir: DirectoryProperty

    @get:InputFile
    abstract val occtBridge: RegularFileProperty

    @get:InputFile
    abstract val planeGcsBridge: RegularFileProperty

    @get:InputFile
    abstract val bundleScript: RegularFileProperty

    @get:InputFile
    abstract val linkageScript: RegularFileProperty

    @get:InputFile
    abstract val licenseManifest: RegularFileProperty

    @get:InputDirectory
    abstract val licenseDir: DirectoryProperty

    @get:InputFile
    abstract val sourceOfferTemplate: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val brewPrefix: Property<String>

    @TaskAction
    fun bundle() {
        requireMacos()
        val app = File(appDir.get().asFile, "kSTEP.app").absolutePath
        script(
            bundleScript.get().asFile,
            app,
            occtBridge.get().asFile.absolutePath,
            planeGcsBridge.get().asFile.absolutePath,
            licenseManifest.get().asFile.absolutePath,
            licenseDir.get().asFile.absolutePath,
            sourceOfferTemplate.get().asFile.absolutePath,
            version.get(),
        )
        script(linkageScript.get().asFile, app)
    }

    private fun script(
        file: File,
        vararg args: String,
    ) {
        val out = ByteArrayOutputStream()
        val result =
            execOps.exec {
                environment("KSTEP_BREW_PREFIX", brewPrefix.get())
                commandLine("bash", file.absolutePath, *args)
                standardOutput = out
                errorOutput = out
                isIgnoreExitValue = true
            }
        logger.lifecycle(out.toString())
        if (result.exitValue != 0) throw GradleException("${file.name} failed (exit ${result.exitValue})")
    }
}

/** jpackage: the dmg around the verified app image. */
abstract class DmgTask : PackagingTask() {
    @get:Input
    abstract val appVersion: Property<String>

    @get:InputDirectory
    abstract val appDir: DirectoryProperty

    @get:OutputDirectory
    abstract val destDir: DirectoryProperty

    @TaskAction
    fun dmg() {
        requireMacos()
        val dest = destDir.get().asFile
        fs.delete { delete(dest) }
        dest.mkdirs()
        runTool(
            tool("jpackage"),
            "--type",
            "dmg",
            "--app-image",
            File(appDir.get().asFile, "kSTEP.app").absolutePath,
            "--name",
            "kSTEP",
            "--app-version",
            appVersion.get(),
            "--dest",
            dest.absolutePath,
        )
    }
}

/** Runs scripts/desktop/verify-desktop-app.sh on the app image. */
abstract class VerifyAppTask : PackagingTask() {
    @get:InputDirectory
    abstract val appDir: DirectoryProperty

    @get:InputFile
    abstract val script: RegularFileProperty

    @get:Input
    abstract val natives: Property<Boolean>

    @TaskAction
    fun verify() {
        requireMacos()
        val app = File(appDir.get().asFile, "kSTEP.app")
        val out = ByteArrayOutputStream()
        val result =
            execOps.exec {
                environment("JAVA_HOME", jdkHome.get())
                val mode = if (natives.get()) listOf("--natives") else emptyList()
                commandLine(listOf("bash", script.get().asFile.absolutePath) + mode + app.absolutePath)
                standardOutput = out
                errorOutput = out
                isIgnoreExitValue = true
            }
        logger.lifecycle(out.toString())
        if (result.exitValue != 0) throw GradleException("verify-desktop-app.sh failed (exit ${result.exitValue})")
    }
}

/** jpackage on macOS rejects a leading 0: 0.MINOR.PATCH becomes MINOR.PATCH.0 (0.5.0 -> 5.0.0), see ADR-0082. */
fun macAppVersion(version: String): String {
    val parts = version.split('.').map { it.toIntOrNull() ?: 0 }
    val (major, minor, patch) = Triple(parts.getOrElse(0) { 0 }, parts.getOrElse(1) { 0 }, parts.getOrElse(2) { 0 })
    return if (major == 0) "${maxOf(minor, 1)}.$patch.0" else "$major.$minor.$patch"
}

val packagingIsMacos: Boolean =
    System
        .getProperty("os.name")
        .orEmpty()
        .lowercase()
        .startsWith("mac")
val packagingNativeExclude: String = providers.gradleProperty("kstep.native.exclude").getOrElse("false")
// Bundled geometry (ADR-0154): -Pkstep.desktop.bundleNatives=true with -Pkstep.native.embedInJar=false.
val packagingBundleNatives: Boolean = providers.gradleProperty("kstep.desktop.bundleNatives").orNull == "true"
val packagingEmbedInJar: String = providers.gradleProperty("kstep.native.embedInJar").getOrElse("true")
val packagingBrewPrefix: String =
    providers
        .gradleProperty("kstep.brew.prefix")
        .orElse(providers.environmentVariable("HOMEBREW_PREFIX"))
        .getOrElse("/opt/homebrew")
val packagingArchIsArm64: Boolean = System.getProperty("os.arch") in setOf("aarch64", "arm64")
val packagingIsLinuxX64: Boolean =
    System.getProperty("os.name").orEmpty().startsWith("Linux") &&
        System.getProperty("os.arch") in setOf("amd64", "x86_64")
val packagingVersion: String = macAppVersion(project.version.toString())
val packagingDir = layout.buildDirectory.dir("packaging")
val packagingJdk: Provider<String> =
    javaToolchains
        .launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
        .map { it.metadata.installationPath.asFile.absolutePath }

// The JDK modules the app and the worker get (a fixed list, not derived: `jdeps --print-module-deps` aborted on an
// earlier class path with a modular jar whose optional module was absent, and was not retried since). The list
// covers the Kotlin script compiler, AWT/Skiko, the AI client's TLS (jdk.crypto.ec), zip file systems and charsets.
// A script sees only these modules; a missing one surfaces as a script error, not as a crash (ADR-0082).
val packagingBaseModules =
    listOf(
        "java.base",
        "java.compiler",
        "java.datatransfer",
        "java.desktop",
        "java.instrument",
        "java.logging",
        "java.management",
        "java.naming",
        "java.net.http",
        "java.prefs",
        "java.scripting",
        "java.sql",
        "java.xml",
        "jdk.accessibility",
        "jdk.charsets",
        "jdk.crypto.ec",
        "jdk.httpserver",
        "jdk.management",
        "jdk.unsupported",
        "jdk.zipfs",
    )

val workerManifest =
    tasks.register<WorkerManifestTask>("desktopWorkerManifest") {
        group = "packaging"
        cp.from(workerRuntime)
        manifest.set(packagingDir.map { it.file("manifest/worker-classpath.txt") })
    }

val desktopWorkerLib =
    tasks.register<Sync>("desktopWorkerLib") {
        group = "packaging"
        duplicatesStrategy = DuplicatesStrategy.FAIL
        from(workerRuntime)
        from(workerManifest.flatMap { it.manifest })
        into(packagingDir.map { it.dir("kstep-worker") })
    }

// The Skiko runtime jar of the resolved class path (version from the resolution, nothing hard-wired). Packaging runs on
// macOS arm64 (ADR-0142) and on Linux x86-64 (ADR-0243); every other host has no library name and fails.
val packagingSkikoJarPrefix: String? =
    when {
        packagingIsMacos && packagingArchIsArm64 -> "skiko-awt-runtime-macos-arm64-"
        packagingIsLinuxX64 -> "skiko-awt-runtime-linux-x64-"
        else -> null
    }
val packagingSkikoLibrary: String =
    if (packagingIsLinuxX64) "libskiko-linux-x64.so" else "libskiko-macos-arm64.dylib"

val skikoNativeJar: Provider<File> =
    run {
        val prefix = packagingSkikoJarPrefix
        configurations.named("runtimeClasspath").map { cfg ->
            if (prefix == null) {
                throw GradleException("desktop packaging supports macOS arm64 and Linux x86-64 only")
            }
            cfg.files.firstOrNull { it.name.startsWith(prefix) }
                ?: throw GradleException("no $prefix* jar on the runtime class path (desktop packaging)")
        }
    }

// Flat, and without the worker jars: jpackage puts every jar below --input on the launcher class path.
val desktopAppInput =
    tasks.register<Sync>("desktopAppInput") {
        group = "packaging"
        duplicatesStrategy = DuplicatesStrategy.FAIL
        from(tasks.named("jar"))
        from(configurations.named("runtimeClasspath"))
        // The Skiko library next to the jars (ADR-0142, ADR-0243): on macOS it ends up in Contents/app, where the signing
        // script signs it as a loose Mach-O; -Dskiko.library.path points at it. Only *.jar go on the class path, the
        // library is inert there.
        from(skikoNativeJar.map { zipTree(it) }) {
            include(packagingSkikoLibrary)
        }
        into(packagingDir.map { it.dir("input") })
    }

// The class path of the desktop as flat jars, for `scripts/ci/smoke-windows-natives.py` (ADR-0245). Unlike
// desktopAppInput it needs no Skiko library and therefore works on every operating system.
val desktopSmokeLib =
    tasks.register<Sync>("desktopSmokeLib") {
        group = "packaging"
        duplicatesStrategy = DuplicatesStrategy.FAIL
        from(tasks.named("jar"))
        from(configurations.named("runtimeClasspath"))
        into(packagingDir.map { it.dir("smoke-lib") })
    }

val desktopRuntimeImage =
    tasks.register<JlinkRuntimeTask>("desktopRuntimeImage") {
        group = "packaging"
        macos.set(packagingIsMacos)
        jdkHome.set(packagingJdk)
        dependsOn(desktopAppInput, desktopWorkerLib)
        baseModules.set(packagingBaseModules)
        output.set(packagingDir.map { it.dir("runtime") })
    }

val createDistributable =
    tasks.register<AppImageTask>("createDistributable") {
        group = "packaging"
        description =
            "Builds build/packaging/app/kSTEP.app (macOS; JVM-only with -Pkstep.native.exclude=true, " +
            "or with bundled geometry, see createNativeDistributable)."
        macos.set(packagingIsMacos)
        jdkHome.set(packagingJdk)
        nativeExclude.set(packagingNativeExclude)
        bundleNatives.set(packagingBundleNatives)
        embedInJar.set(packagingEmbedInJar)
        appVersion.set(packagingVersion)
        mainJar.set(tasks.named<Jar>("jar").flatMap { it.archiveFileName })
        inputDir.set(packagingDir.map { it.dir("input") })
        runtimeDir.set(packagingDir.map { it.dir("runtime") })
        workerDir.set(packagingDir.map { it.dir("kstep-worker") })
        iconFile.set(layout.projectDirectory.file("packaging/kSTEP.icns"))
        destDir.set(packagingDir.map { it.dir("app") })
        dependsOn(desktopAppInput, desktopWorkerLib, desktopRuntimeImage)
        // bundleDesktopNatives changes the image in place: a second run must start from a fresh image (ADR-0154).
        if (packagingBundleNatives) outputs.upToDateWhen { false }
    }

val verifyDesktopApp =
    tasks.register<VerifyAppTask>("verifyDesktopApp") {
        group = "packaging"
        macos.set(packagingIsMacos)
        jdkHome.set(packagingJdk)
        appDir.set(createDistributable.flatMap { it.destDir })
        script.set(rootProject.layout.projectDirectory.file("scripts/desktop/verify-desktop-app.sh"))
        natives.set(packagingBundleNatives)
    }

if (packagingBundleNatives) {
    val bundleDesktopNatives =
        tasks.register<BundleNativesTask>("bundleDesktopNatives") {
            group = "packaging"
            description = "Copies the native bridges and their libraries into kSTEP.app (ADR-0154)."
            macos.set(packagingIsMacos && packagingArchIsArm64)
            jdkHome.set(packagingJdk)
            appDir.set(createDistributable.flatMap { it.destDir })
            occtBridge.set(
                project(
                    ":kstep-geometry",
                ).layout.buildDirectory.file("native/macos-aarch64/libkstep_occt_bridge.dylib"),
            )
            planeGcsBridge.set(
                project(":kstep-constraints")
                    .layout.buildDirectory
                    .file("native/macos-aarch64/libkstep_planegcs_bridge.dylib"),
            )
            bundleScript.set(rootProject.layout.projectDirectory.file("scripts/release/bundle-desktop-natives.sh"))
            linkageScript.set(rootProject.layout.projectDirectory.file("scripts/release/check-app-linkage.sh"))
            licenseManifest.set(layout.projectDirectory.file("packaging/macos/native-licenses.tsv"))
            licenseDir.set(layout.projectDirectory.dir("packaging/macos/licenses"))
            sourceOfferTemplate.set(
                rootProject.layout.projectDirectory.file("scripts/release/desktop-source-offer.txt"),
            )
            version.set(project.version.toString())
            brewPrefix.set(packagingBrewPrefix)
            outputs.upToDateWhen { false }
            dependsOn(
                createDistributable,
                ":kstep-geometry:compileOcctBridge",
                ":kstep-constraints:compilePlaneGcsBridge",
            )
        }
    verifyDesktopApp.configure { dependsOn(bundleDesktopNatives) }
}

/** The one task for the macOS app with bundled geometry: fails with instructions instead of building something else. */
abstract class NativeDistributableTask : DefaultTask() {
    @get:Input
    abstract val bundleNatives: Property<Boolean>

    @get:Input
    abstract val supportedHost: Property<Boolean>

    @TaskAction
    fun check() {
        if (!bundleNatives.get() || !supportedHost.get()) {
            throw GradleException(
                "createNativeDistributable needs macOS on Apple Silicon and " +
                    "-Pkstep.desktop.bundleNatives=true -Pkstep.native.embedInJar=false -Pkstep.occt.require=true " +
                    "-Pkstep.planegcs.require=true (see docs/building.adoc)",
            )
        }
    }
}

tasks.register<NativeDistributableTask>("createNativeDistributable") {
    group = "packaging"
    description = "Builds and verifies kSTEP.app with bundled OCCT and PlaneGCS (macOS arm64, ADR-0154)."
    bundleNatives.set(packagingBundleNatives)
    supportedHost.set(packagingIsMacos && packagingArchIsArm64)
    // Without the flags the task must reach its own message, not run (and fail in) the image build.
    if (packagingBundleNatives && packagingIsMacos && packagingArchIsArm64) dependsOn(verifyDesktopApp)
}

tasks.register<DmgTask>("packageDmg") {
    group = "packaging"
    description =
        "Builds a LOCAL, UNSIGNED build/packaging/dmg/kSTEP-<mac-version>.dmg (macOS, JVM-only). " +
        "The signed release dmg is built by scripts/desktop/* in release.yml (ADR-0142)."
    macos.set(packagingIsMacos)
    jdkHome.set(packagingJdk)
    appVersion.set(packagingVersion)
    appDir.set(createDistributable.flatMap { it.destDir })
    destDir.set(packagingDir.map { it.dir("dmg") })
    dependsOn(verifyDesktopApp)
}

// ---------------------------------------------------------------------------------------------------------------------
// Input of the Debian package (ADR-0243): one zip with everything scripts/release/build-desktop-deb.sh needs. Linux
// x86-64 only; not attached to check/assemble/build. Build with:
//   ./gradlew :kstep-desktop:desktopDebInput -Pkstep.native.embedInJar=false \
//       -Pkstep.occt.require=true -Pkstep.planegcs.require=true --no-build-cache
// ---------------------------------------------------------------------------------------------------------------------

/** Fails with instructions on a host or with flags that cannot produce the package input. */
abstract class DesktopDebHostCheck : DefaultTask() {
    @get:Input
    abstract val supportedHost: Property<Boolean>

    @get:Input
    abstract val embedInJar: Property<String>

    @TaskAction
    fun check() {
        if (!supportedHost.get() || embedInJar.get() != "false") {
            throw GradleException(
                "desktopDebInput needs Linux x86-64 and -Pkstep.native.embedInJar=false " +
                    "-Pkstep.occt.require=true -Pkstep.planegcs.require=true (see docs/building.adoc)",
            )
        }
    }
}

val checkDesktopDebHost =
    tasks.register<DesktopDebHostCheck>("checkDesktopDebHost") {
        supportedHost.set(packagingIsLinuxX64)
        embedInJar.set(packagingEmbedInJar)
    }

val debRootName = "kstep-desktop-${project.version}-linux-x86-64"
val debEmbedOff = packagingEmbedInJar == "false"

tasks.register<Zip>("desktopDebInput") {
    group = "packaging"
    description = "Builds the input archive of the Debian package of kSTEP Desktop (Linux x86-64, ADR-0243)."
    dependsOn(checkDesktopDebHost)
    archiveFileName.set("$debRootName.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    duplicatesStrategy = DuplicatesStrategy.FAIL
    val linuxDir = layout.projectDirectory.dir("packaging/linux")
    val macLicences = layout.projectDirectory.dir("packaging/macos/licenses")
    into(debRootName) {
        // Always attached, so that the task is never skipped as NO-SOURCE on a host that the check refuses.
        from(rootProject.layout.projectDirectory.file("LICENSE"))
        from(rootProject.layout.projectDirectory.file("NOTICE"))
        if (packagingIsLinuxX64 && debEmbedOff) {
            from(linuxDir.file("kstep-desktop")) { into("bin") }
            from(linuxDir.file("app.args"))
            from(linuxDir.file("jar-licenses.tsv"))
            from(linuxDir.file("kstep-desktop.desktop")) { into("share/applications") }
            from(linuxDir.dir("icons")) { into("share/icons") }
            from(linuxDir.dir("licenses")) { into("licenses") }
            from(macLicences) {
                include("Apache-2.0.txt", "BSL-1.0.txt", "LGPL-2.1.txt", "MPL-2.0.txt", "eigen-BSD.txt")
                into("licenses")
            }
            from(desktopAppInput) { into("lib/app") }
            from(desktopWorkerLib) { into("lib/kstep-worker") }
            from(
                project(":kstep-geometry")
                    .layout.buildDirectory
                    .file("native/linux-x86-64/libkstep_occt_bridge.so"),
            ) { into("lib/native/linux-x86-64") }
            from(
                project(":kstep-constraints")
                    .layout.buildDirectory
                    .file("native/linux-x86-64/libkstep_planegcs_bridge.so"),
            ) { into("lib/native/linux-x86-64") }
        }
    }
    if (packagingIsLinuxX64 && debEmbedOff) {
        dependsOn(":kstep-geometry:compileOcctBridge", ":kstep-constraints:compilePlaneGcsBridge")
    }
    dirPermissions { unix("rwxr-xr-x") }
    eachFile {
        permissions { unix(if (path.endsWith("/bin/kstep-desktop")) "rwxr-xr-x" else "rw-r--r--") }
    }
}
