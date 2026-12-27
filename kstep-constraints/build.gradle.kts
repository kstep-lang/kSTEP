import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktlint)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.kotlin.logging.jvm)
    // kstep-constraints gets its own (small) test sourceset rather than living entirely in
    // kstep-tests, because the one thing it tests -- PlaneGcsNativeLibrary.resolveLibraryPath's
    // override-path validation -- is `internal`, not public. kstep-tests only ever depends on this
    // module's public API (implementation(project(":kstep-constraints"))), so it cannot see that
    // function; this module's own `test` sourceset can, via the Kotlin Gradle plugin's default
    // main/test associated compilation. See PlaneGcsNativeLibraryResolveLibraryPathTest -- exactly
    // the same reasoning as kstep-geometry/build.gradle.kts's identical comment for OcctNativeLibrary.
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    // The test classes load PlaneGcsNativeLibrary, whose file-level logger needs slf4j-api and a backend.
    testRuntimeOnly(libs.slf4j.simple)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// ---------------------------------------------------------------------------------------------
// PlaneGCS JNI bridge (Linux x86-64 and macOS arm64 -- see
// docs/adr/ADR-0006-planegcs-constraint-bridge.adoc for the full rationale and license findings,
// and docs/adr/ADR-0026-macos-native-bridges.adoc for the macOS arm64 extension; Intel Mac and
// Windows are unsupported).
// Windows x86-64 additionally has an MSVC branch that is an experimental CI probe, not supported
// (docs/adr/ADR-0217-windows-occt-probe.adoc): it runs only when BOTH -Pkstep.eigen.includeDir and
// -Pkstep.boost.includeDir are given, from a shell with the MSVC environment (vcvars64) set up.
// Unlike kstep-geometry's OCCT bridge, this does
// NOT link against a system-installed library: the PlaneGCS solver sources are vendored directly
// under src/main/cpp/third_party/planegcs/ (see that directory's PROVENANCE.adoc) and compiled
// straight into the shared object below, together with this module's own JNI shim
// (src/main/cpp/kstep_planegcs_bridge.cpp) -- a single, direct g++ invocation, no cmake, no
// pkg-config, exactly like kstep-geometry's compileOcctBridge. When the Eigen/Boost dev headers or
// g++ are absent (e.g. on a machine that hasn't run the apt-get install documented in README's
// "Building" section), compilePlaneGcsBridge is SKIPPED, not failed -- the rest of the module (and
// the whole repo build) stays green, and dev.kstep.constraints.PlaneGcsSolver reports
// PlaneGcsAvailability.Unavailable at runtime instead. See kstep-tests/build.gradle.kts's
// `kstep.planegcs.require` property for turning that into a hard build failure in environments that
// must guarantee the bridge is actually present.
// ---------------------------------------------------------------------------------------------

// The exact upstream PlaneGCS commit vendored under src/main/cpp/third_party/planegcs/ -- see that
// directory's PROVENANCE.adoc. Baked into the built library as KSTEP_PLANEGCS_COMMIT (see
// kstep_planegcs_bridge.cpp's nativePlaneGcsSourceCommit()) so a loaded .so can be checked against
// this documented provenance at runtime -- dev.kstep.tests.PlaneGcsBridgeSmokeTest does exactly
// that.
val planeGcsCommit = "ee9b156da9827a91a56a888a53520f63d5cffaa6"

/** Build-time description of a supported native platform. `null` platform means unsupported. */
data class NativePlatform(
    val id: String, // "linux-x86-64" | "macos-aarch64" | "windows-x86-64"; also the resource sub-directory
    val compiler: String, // "g++" | "clang++" | "cl.exe"
    val libExtension: String, // "so" | "dylib" | "dll"
    val jniOsInclude: String, // "linux" | "darwin" | "win32"
)

val hostOsName: String = System.getProperty("os.name").orEmpty()
val hostOsArch: String = System.getProperty("os.arch").orEmpty()
val nativePlatform: NativePlatform? =
    when {
        hostOsName.contains("Linux", ignoreCase = true) && hostOsArch in setOf("amd64", "x86_64") ->
            NativePlatform("linux-x86-64", "g++", "so", "linux")
        hostOsName.contains("Mac", ignoreCase = true) && hostOsArch in setOf("aarch64", "arm64") ->
            NativePlatform("macos-aarch64", "clang++", "dylib", "darwin")
        // Experimental CI probe, not supported (ADR-0217). startsWith, not contains("win"): that would match "Darwin".
        hostOsName.startsWith("Windows", ignoreCase = true) && hostOsArch == "amd64" ->
            NativePlatform("windows-x86-64", "cl.exe", "dll", "win32")
        // Intel Mac, Windows arm64, other: unsupported, the task is skipped (never failed).
        else -> null
    }
val isMacos = nativePlatform?.id == "macos-aarch64"
val isWindows = nativePlatform?.id == "windows-x86-64"
val jniOsInclude = nativePlatform?.jniOsInclude ?: "linux"
// Homebrew prefix (macOS only); not discovered via `brew --prefix` at configuration time.
val brewPrefix =
    providers
        .gradleProperty("kstep.brew.prefix")
        .orElse(providers.environmentVariable("HOMEBREW_PREFIX"))
        .orElse("/opt/homebrew")
        .get()
// Windows has no system Eigen/Boost location. The placeholder is deliberately a path that does not exist, not an
// empty string: File("", "x") would point at the drive root.
val planeGcsNotConfigured: String =
    layout.buildDirectory
        .dir("planegcs-not-configured")
        .get()
        .asFile.absolutePath
val eigenIncludeDir =
    providers
        .gradleProperty("kstep.eigen.includeDir")
        .orElse(
            when {
                isWindows -> planeGcsNotConfigured
                isMacos -> "$brewPrefix/include/eigen3"
                else -> "/usr/include/eigen3"
            },
        )
val boostIncludeDir =
    providers
        .gradleProperty("kstep.boost.includeDir")
        .orElse(
            when {
                isWindows -> planeGcsNotConfigured
                isMacos -> "$brewPrefix/include"
                else -> "/usr/include"
            },
        )
// The Windows probe is opt-in (ADR-0217): without both properties a Windows build skips the bridge as before.
val headersExplicit =
    providers.gradleProperty("kstep.eigen.includeDir").isPresent &&
        providers.gradleProperty("kstep.boost.includeDir").isPresent
val nativeOutputDir = layout.buildDirectory.dir("native/${nativePlatform?.id ?: "unsupported"}")
val cppSourceDir = layout.projectDirectory.dir("src/main/cpp")
val thirdPartyDir = cppSourceDir.dir("third_party/planegcs")
val bridgeSource = cppSourceDir.file("kstep_planegcs_bridge.cpp")
// No "lib" prefix on Windows (PlaneGcsNativeLibrary.libraryFileName expects the same names).
val nativeLibraryFileName =
    if (isWindows) {
        "kstep_planegcs_bridge.dll"
    } else {
        "libkstep_planegcs_bridge.${nativePlatform?.libExtension ?: "so"}"
    }
// cl.exe's object files, import library and the generated commit header. NOT nativeOutputDir: processResources
// copies that whole directory into the jar.
val msvcTmpDir = layout.buildDirectory.dir("tmp/planegcs-msvc")
val msvcCommitHeaderName = "kstep_planegcs_commit.h"

// Plain, eagerly-evaluated configuration-time facts (Strings/Booleans only) -- same latent
// Configuration-Cache incompatibility as kstep-geometry's compileOcctBridge (see that build file's
// long comment on this point, added 2026-09-02): capturing only plain-typed values here does NOT by
// itself make the onlyIf/doFirst/CommandLineArgumentProvider lambdas below CC-safe, because they
// still close over this build script *instance* to reach these vals. Configuration Cache is not
// enabled in gradle.properties, so this is a known, pre-existing, non-blocking issue shared with
// kstep-geometry and kstep-express -- not fixed in this wave (the eventual fix pattern is
// `object : Action<Task>` with plain values captured outside the action).
val eigenPresent = File(eigenIncludeDir.get(), "Eigen/QR").isFile
val boostPresent = File(boostIncludeDir.get(), "boost/graph/adjacency_list.hpp").isFile
val compilerAvailable =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
        File(dir, nativePlatform?.compiler ?: "g++").let { it.isFile && it.canExecute() }
    }
private val javaToolchainService = project.extensions.getByType(JavaToolchainService::class.java)
private val jdkHomeProvider =
    javaToolchainService
        .compilerFor { languageVersion.set(JavaLanguageVersion.of(21)) }
        .map { it.metadata.installationPath.asFile.absolutePath }

// jni_md.h is platform-specific (include/linux vs include/darwin); verified against the toolchain JDK.
val jniMdPresent =
    nativePlatform != null &&
        File(jdkHomeProvider.get(), "include/${nativePlatform.jniOsInclude}/jni_md.h").isFile
// -Pkstep.native.exclude=true: the Maven Central publication must never carry a native library (ADR-0043).
val nativeExclude =
    providers
        .gradleProperty("kstep.native.exclude")
        .map { it == "true" }
        .orElse(false)
        .get()
if (nativeExclude && providers.gradleProperty("kstep.planegcs.require").orNull == "true") {
    throw GradleException("kstep.native.exclude=true contradicts kstep.planegcs.require=true")
}
val nativeBuildable =
    !nativeExclude &&
        nativePlatform != null &&
        eigenPresent &&
        boostPresent &&
        compilerAvailable &&
        jniMdPresent &&
        (!isWindows || headersExplicit)

if (!nativeBuildable) {
    logger.warn(
        "kstep-constraints: the PlaneGCS native bridge will NOT be compiled this run " +
            "(nativeExclude=$nativeExclude, platform=${nativePlatform?.id}, jniMdPresent=$jniMdPresent, " +
            "eigenPresent=$eigenPresent [looked in ${eigenIncludeDir.get()}], " +
            "boostPresent=$boostPresent [looked in ${boostIncludeDir.get()}], compilerAvailable=$compilerAvailable). " +
            (
                if (isWindows) {
                    "Windows is not supported; there is only an experimental CI probe (ADR-0217) that needs " +
                        "-Pkstep.eigen.includeDir, -Pkstep.boost.includeDir and an MSVC environment. "
                } else {
                    ""
                }
            ) +
            "dev.kstep.constraints.PlaneGcsSolver will report PlaneGcsAvailability.Unavailable at runtime. " +
            "See README 'Building' for the apt-get (Linux) / brew (macOS arm64) command that installs " +
            "the required Eigen/Boost dev packages.",
    )
}

// MSVC command line of the experimental Windows probe (ADR-0217). The include order matches the g++/clang++ one
// (this module's own Console.h must win). cl.exe runs inside msvcTmpDir, so the object files land there without a
// /Fo<dir>\ argument (argument quoting of a trailing backslash). The commit id comes from a generated header (/FI)
// because a quoted /D value would lose its quotes on the Windows command line. No counterpart to --no-undefined is
// needed (the MSVC linker fails on unresolved symbols). /D_DISABLE_CONSTEXPR_MUTEX_CONSTRUCTOR: an older
// msvcp140.dll (e.g. the JDK's) must cope with std::mutex. /DBOOST_ALL_NO_LIB: Boost is used header-only.
fun msvcArguments(jdkHome: String): List<String> {
    val tmp = msvcTmpDir.get().asFile
    return listOf(
        "/nologo",
        "/LD",
        "/MD",
        "/std:c++20",
        "/O2",
        "/W3",
        "/EHsc",
        "/bigobj",
        "/utf-8",
        "/permissive-",
        "/Zc:__cplusplus",
        "/DNOMINMAX",
        "/D_USE_MATH_DEFINES",
        "/D_DISABLE_CONSTEXPR_MUTEX_CONSTRUCTOR",
        "/DBOOST_ALL_NO_LIB",
        "/FI${File(tmp, msvcCommitHeaderName).absolutePath}",
        "/I$jdkHome/include",
        "/I$jdkHome/include/$jniOsInclude",
        "/I${cppSourceDir.asFile.absolutePath}",
        "/I${thirdPartyDir.asFile.absolutePath}",
        "/I${thirdPartyDir.dir("headers").asFile.absolutePath}",
        "/I${eigenIncludeDir.get()}",
        "/I${boostIncludeDir.get()}",
        thirdPartyDir.file("GCS.cpp").asFile.absolutePath,
        thirdPartyDir.file("Geo.cpp").asFile.absolutePath,
        thirdPartyDir.file("Constraints.cpp").asFile.absolutePath,
        thirdPartyDir.file("SubSystem.cpp").asFile.absolutePath,
        thirdPartyDir.file("qp_eq.cpp").asFile.absolutePath,
        bridgeSource.asFile.absolutePath,
        "/link",
        "/OUT:${nativeOutputDir.get().file(nativeLibraryFileName).asFile.absolutePath}",
        "/IMPLIB:${File(tmp, "kstep_planegcs_bridge.lib").absolutePath}",
    )
}

val compilePlaneGcsBridge =
    tasks.register<Exec>("compilePlaneGcsBridge") {
        group = "native"
        description =
            "Compiles the vendored PlaneGCS sources plus this module's JNI shim into one shared object " +
            "(Linux x86-64 / macOS arm64; skipped when Eigen/Boost dev headers or the C++ compiler are absent). " +
            "Windows x86-64 is an experimental, opt-in CI probe, not supported."
        onlyIf { nativeBuildable }
        inputs.dir(cppSourceDir)
        inputs.property("eigenIncludeDir", eigenIncludeDir)
        inputs.property("boostIncludeDir", boostIncludeDir)
        inputs.property("planeGcsCommit", planeGcsCommit)
        inputs.property("nativePlatform", nativePlatform?.id ?: "unsupported")
        inputs.property("nativeCompiler", nativePlatform?.compiler ?: "g++")
        // Declared as a task input so a toolchain JDK change (a different `-I$jdkHome/include`)
        // correctly invalidates UP-TO-DATE-ness instead of leaving the existing .so compiled
        // against a stale jni.h -- read only inside the CommandLineArgumentProvider lambda below,
        // which Gradle does not otherwise treat as an input on its own. Mirrors
        // kstep-geometry/build.gradle.kts's compileOcctBridge exactly.
        inputs.property("jdkHome", jdkHomeProvider)
        outputs.dir(nativeOutputDir)
        doFirst {
            nativeOutputDir.get().asFile.mkdirs()
            if (isWindows) {
                val tmp = msvcTmpDir.get().asFile
                tmp.mkdirs()
                File(tmp, msvcCommitHeaderName).writeText("#define KSTEP_PLANEGCS_COMMIT \"$planeGcsCommit\"\n")
            }
        }
        if (isWindows) {
            workingDir = msvcTmpDir.get().asFile
        }
        executable = nativePlatform?.compiler ?: "g++"
        argumentProviders.add(
            CommandLineArgumentProvider {
                val jdkHome = jdkHomeProvider.get()
                if (isWindows) return@CommandLineArgumentProvider msvcArguments(jdkHome)
                listOf(
                    if (isMacos) "-dynamiclib" else "-shared",
                    "-fPIC",
                    // PlaneGCS uses <numbers> (third_party/planegcs/GCS.cpp's own includes) --
                    // requires C++20, unlike kstep-geometry's OCCT bridge (-std=c++17). Upstream's
                    // own CMakeLists.txt sets CMAKE_CXX_STANDARD 20 for the same reason.
                    "-std=c++20",
                    "-O2",
                    // No -Wall/-Wextra over the vendored third-party sources: kSTEP does not want
                    // upstream PlaneGCS's own compiler warnings to become this module's signal. If
                    // warnings for kSTEP's OWN shim code (kstep_planegcs_bridge.cpp, Console.h) are
                    // ever wanted, that would need a separate compile step per translation unit
                    // instead of this single-invocation build -- not needed for this wave.
                    "-Wno-deprecated",
                    // Fail the BUILD on an undefined symbol, instead of letting the .so link
                    // successfully and only surfacing UnsatisfiedLinkError much later, at first
                    // native call -- far harder to diagnose in a test run. Mirrors
                    // kstep-geometry/build.gradle.kts.
                    // macOS: ld64 already fails on undefined symbols by default (and the explicit
                    // `-undefined error` spelling is deprecated and warns), so nothing is passed.
                    *(if (isMacos) emptyArray<String>() else arrayOf("-Wl,--no-undefined")),
                    // KSTEP_PLANEGCS_COMMIT: see nativePlaneGcsSourceCommit() in
                    // kstep_planegcs_bridge.cpp and this file's planeGcsCommit val above.
                    "-DKSTEP_PLANEGCS_COMMIT=\"$planeGcsCommit\"",
                    "-I$jdkHome/include",
                    "-I$jdkHome/include/$jniOsInclude",
                    // This module's own src/main/cpp MUST come before third_party/planegcs's
                    // include path below: third_party/planegcs/GCS.cpp:99 does
                    // `#include <Console.h>` (angle brackets), and this ordering is what makes that
                    // resolve to kSTEP's own native (non-Emscripten) Console.h shim instead of
                    // failing to find one at all (headers/Console.h was deliberately not vendored --
                    // see third_party/planegcs/PROVENANCE.adoc and Console.h's own header comment).
                    "-I${cppSourceDir.asFile.absolutePath}",
                    "-I${thirdPartyDir.asFile.absolutePath}",
                    "-I${thirdPartyDir.dir("headers").asFile.absolutePath}",
                    "-I${eigenIncludeDir.get()}",
                    "-I${boostIncludeDir.get()}",
                    thirdPartyDir.file("GCS.cpp").asFile.absolutePath,
                    thirdPartyDir.file("Geo.cpp").asFile.absolutePath,
                    thirdPartyDir.file("Constraints.cpp").asFile.absolutePath,
                    thirdPartyDir.file("SubSystem.cpp").asFile.absolutePath,
                    thirdPartyDir.file("qp_eq.cpp").asFile.absolutePath,
                    bridgeSource.asFile.absolutePath,
                    // No -L/-l flags and no -rpath at all: Eigen and Boost are both used here in a
                    // strictly header-only capacity (verified against every #include across the
                    // vendored sources -- Eigen/Core, Eigen/Dense, Eigen/QR, Eigen/Sparse,
                    // Eigen/OrderingMethods; boost/graph/adjacency_list.hpp (vendored, angle-bracket
                    // include resolves via the third_party/planegcs/headers -I above),
                    // boost/graph/connected_components.hpp, boost/graph/graph_concepts.hpp,
                    // boost/math/constants/constants.hpp), so nothing is linked against an external
                    // shared library at all -- a genuine advantage over kstep-geometry's OCCT bridge,
                    // which needs -L/-lTK*/-Wl,-rpath for the OCCT toolkit .so files it links
                    // against.
                    //
                    // NEVER add -D_DEBUG_TO_FILE or -D_GCS_EXTRACT_SOLVER_SUBSYSTEM_ here: both
                    // macros make the vendored PlaneGCS source write a file (GCS_debug.txt /
                    // subsystemfile.txt respectively) into the process's current working directory
                    // -- verified at third_party/planegcs/GCS.cpp:283 and :2577. See
                    // docs/adr/ADR-0006-planegcs-constraint-bridge.adoc's Security section.
                    // macOS: install_name is informational (the dylib is extracted to a temp dir and
                    // System.load()ed by absolute path); no rpath since nothing external is linked.
                    *(
                        if (isMacos) {
                            arrayOf(
                                "-Wl,-install_name,@rpath/libkstep_planegcs_bridge.dylib",
                                // Room for install_name_tool in the app bundle (bundle-desktop-natives.sh, ADR-0154).
                                "-Wl,-headerpad_max_install_names",
                            )
                        } else {
                            emptyArray()
                        }
                    ),
                    "-o",
                    nativeOutputDir
                        .get()
                        .file(nativeLibraryFileName)
                        .asFile.absolutePath,
                )
            },
        )
    }

// -Pkstep.native.embedInJar=false (default true): still compiles the bridge but does NOT copy it into this
// module's jar as a resource. Used by :kstep-cli:nativeRuntimeZip (ADR-0050), which ships the bridge as a plain
// file under lib/native/<platform>/. Unlike kstep.native.exclude it leaves nativeBuildable untouched.
val embedNativeInJar =
    providers
        .gradleProperty("kstep.native.embedInJar")
        .map { it != "false" }
        .orElse(true)
        .get()

tasks.named<ProcessResources>("processResources") {
    if (!nativeExclude && embedNativeInJar) {
        dependsOn(compilePlaneGcsBridge)
        from(nativeOutputDir) {
            into("dev/kstep/constraints/native/${nativePlatform?.id ?: "unsupported"}")
        }
    }
}
