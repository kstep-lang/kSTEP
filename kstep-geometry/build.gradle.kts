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
    // The feature-history codec (dev.kstep.geometry.feature.io, ADR-0117) uses the JSON tree API only, no
    // serialization plugin. `api`: JsonObject appears in the public ExternalFeatureCodec interface.
    api(libs.kotlinx.serialization.json)
    // kstep-geometry gets its own (small) test sourceset rather than living entirely in
    // kstep-tests, because the one thing it tests -- OcctNativeLibrary.resolveLibraryPath's
    // override-path validation -- is `internal`, not public. kstep-tests only ever depends on
    // this module's public API (implementation(project(":kstep-geometry"))), so it cannot see
    // that function; this module's own `test` sourceset can, via the Kotlin Gradle plugin's
    // default main/test associated compilation. See OcctNativeLibraryResolveLibraryPathTest.
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    // SelectorGuardArchitectureTest walks the sealed Feature / GenerationSource hierarchies (ADR-0189). Test only.
    testImplementation(libs.kotlin.reflect)
    // Without an SLF4J backend on the test runtime classpath, merely LOADING a class that
    // contains a top-level `KotlinLogging.logger {}` (e.g. OcctShape.kt, whose file-level
    // `decodeTriangles` this module's own MeshCompositionTest exercises directly, OCCT-free) hits
    // kotlin-logging's Slf4jLoggerFactory internals and fails with NoClassDefFoundError on
    // org.slf4j.LoggerFactory itself -- NOT merely "falls back to a NOP logger" (that milder
    // failure mode is what the project's Kotlin-logging convention (CONTRIBUTING.adoc) describes for a *missing
    // backend* with slf4j-api still present; this module was missing slf4j-api's own presence on
    // the classpath entirely, a strictly worse gap this dependency closes). Same
    // testRuntimeOnly(libs.slf4j.simple) kstep-viewer's build.gradle.kts already carries, added
    // here for the identical reason (see docs/adr/ADR-0018-smooth-vertex-normals.adoc).
    testRuntimeOnly(libs.slf4j.simple)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// ---------------------------------------------------------------------------------------------
// OCCT JNI bridge (Linux x86-64 and macOS arm64 -- see docs/adr/ADR-0005-occt-jni-bridge.adoc for
// the full rationale and license findings, and docs/adr/ADR-0026-macos-native-bridges.adoc for the
// macOS arm64 extension; Intel Mac and Windows are unsupported).
// Windows x86-64 additionally has an MSVC branch that is an experimental CI probe, not supported
// (docs/adr/ADR-0217-windows-occt-probe.adoc): it runs only when BOTH -Pkstep.occt.includeDir and
// -Pkstep.occt.libDir are given, from a shell with the MSVC environment (vcvars64) set up.
// Compiles src/main/cpp/kstep_occt_bridge.cpp against a *system-installed* OCCT (Ubuntu
// libocct-*-dev packages, or Homebrew's `opencascade` on macOS) with a single, direct
// g++ (Linux) / clang++ (macOS) invocation -- no cmake, no pkg-config
// (neither ships an OCCT integration on this distro, and a single translation unit doesn't need a
// build-system-within-a-build-system). When the OCCT dev headers are absent (e.g. on a machine
// that hasn't run the apt-get install documented in README's "Building" section),
// compileOcctBridge is SKIPPED, not failed -- the rest of the module (and the whole repo build)
// stays green, and dev.kstep.geometry.OcctKernel reports OcctAvailability.Unavailable at runtime
// instead. See kstep-tests/build.gradle.kts's `kstep.occt.require` property for turning that into
// a hard build failure in environments that must guarantee OCCT is actually present.
// ---------------------------------------------------------------------------------------------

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
// Homebrew prefix (macOS only). Deliberately NOT discovered via `brew --prefix` at configuration
// time (slow, brittle); override with -Pkstep.brew.prefix or HOMEBREW_PREFIX.
val brewPrefix =
    providers
        .gradleProperty("kstep.brew.prefix")
        .orElse(providers.environmentVariable("HOMEBREW_PREFIX"))
        .orElse("/opt/homebrew")
        .get()
// Windows has no system OCCT location. The placeholder is deliberately a path that does not exist, not an empty
// string: File("", "x") would point at the drive root.
val occtNotConfigured: String =
    layout.buildDirectory
        .dir("occt-not-configured")
        .get()
        .asFile.absolutePath
val occtIncludeDir =
    providers
        .gradleProperty("kstep.occt.includeDir")
        .orElse(
            when {
                isWindows -> occtNotConfigured
                isMacos -> "$brewPrefix/opt/opencascade/include/opencascade"
                else -> "/usr/include/opencascade"
            },
        )
val occtLibDir =
    providers
        .gradleProperty("kstep.occt.libDir")
        .orElse(
            when {
                isWindows -> occtNotConfigured
                isMacos -> "$brewPrefix/opt/opencascade/lib"
                else -> "/usr/lib/x86_64-linux-gnu"
            },
        )
// The Windows probe is opt-in (ADR-0217): without both properties a Windows build skips the bridge as before.
val occtExplicit =
    providers.gradleProperty("kstep.occt.includeDir").isPresent &&
        providers.gradleProperty("kstep.occt.libDir").isPresent
val jniOsInclude = nativePlatform?.jniOsInclude ?: "linux"
val nativeOutputDir = layout.buildDirectory.dir("native/${nativePlatform?.id ?: "unsupported"}")
val bridgeSource = layout.projectDirectory.file("src/main/cpp/kstep_occt_bridge.cpp")
// No "lib" prefix on Windows (OcctNativeLibrary.libraryFileName expects the same names).
val nativeLibraryFileName =
    if (isWindows) {
        "kstep_occt_bridge.dll"
    } else {
        "libkstep_occt_bridge.${nativePlatform?.libExtension ?: "so"}"
    }
// cl.exe's object and import-library files. NOT nativeOutputDir: processResources copies that whole directory
// into the jar.
val msvcTmpDir = layout.buildDirectory.dir("tmp/occt-msvc")

// Plain, eagerly-evaluated configuration-time facts (Strings/Booleans only).
//
// NOTE: despite only capturing plain values, `compileOcctBridge` below is NOT actually
// Configuration-Cache-safe -- verified 2026-09-02 with
// `./gradlew :kstep-geometry:jar --configuration-cache --no-build-cache --rerun-tasks`, which
// fails with "cannot serialize Gradle script object references" for this task's `onlyIf`/
// `doFirst`/`CommandLineArgumentProvider` lambdas. The `onlyIf`/`doFirst`/argument-provider
// lambdas each still close over the enclosing build script *instance* (to reach the vals below),
// not just their values, which is exactly what the CC serializer rejects -- capturing only
// plain-typed values does not by itself avoid that. This was previously (incorrectly) documented
// here as safe, citing kstep-express/build.gradle.kts as a working precedent; that module has the
// identical problem (`generateExpressKotlin`), so it is not actually a counter-example. Neither
// task has been converted to the `object : Action<Task>` pattern (or moved out of a custom task entirely, which the maintainer's working notes
// recommend for custom tasks that read external directories) because Configuration Cache is not enabled in gradle.properties -- so this is a
// latent, pre-existing issue affecting two modules, not a regression, and not yet blocking.
val occtHeadersPresent = File(occtIncludeDir.get(), "Standard_Version.hxx").isFile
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
if (nativeExclude && providers.gradleProperty("kstep.occt.require").orNull == "true") {
    throw GradleException("kstep.native.exclude=true contradicts kstep.occt.require=true")
}
val nativeBuildable =
    !nativeExclude &&
        nativePlatform != null &&
        occtHeadersPresent &&
        compilerAvailable &&
        jniMdPresent &&
        (!isWindows || occtExplicit)

if (!nativeBuildable) {
    logger.warn(
        "kstep-geometry: the OCCT native bridge will NOT be compiled this run " +
            "(nativeExclude=$nativeExclude, platform=${nativePlatform?.id}, jniMdPresent=$jniMdPresent, " +
            "occtHeadersPresent=$occtHeadersPresent " +
            "[looked in ${occtIncludeDir.get()}], compilerAvailable=$compilerAvailable). " +
            (
                if (isWindows) {
                    "Windows is not supported; there is only an experimental CI probe (ADR-0217) that needs " +
                        "-Pkstep.occt.includeDir, -Pkstep.occt.libDir and an MSVC environment. "
                } else {
                    ""
                }
            ) +
            "dev.kstep.geometry.OcctKernel will report OcctAvailability.Unavailable at runtime. " +
            "See README 'Building' for the apt-get (Linux) / brew (macOS arm64) command that installs " +
            "the required OCCT dev packages.",
    )
}

// OCCT toolkits the bridge links against, for every compiler: "-l<name>" for g++/clang++, "<name>.lib" for MSVC.
val occtToolkits =
    listOf(
        // OCCT 7.8+ renamed the STEP data-exchange toolkits to TKDE*; the old
        // TKSTEP/TKSTEPBase/TKSTEPAttr names no longer exist as of 7.9.2 (Ubuntu's
        // packaged version) -- see docs/adr/ADR-0005-occt-jni-bridge.adoc.
        "TKernel",
        "TKMath",
        "TKG2d",
        "TKG3d",
        "TKGeomBase",
        "TKBRep",
        "TKGeomAlgo",
        "TKTopAlgo",
        "TKPrim",
        // BRepFilletAPI_MakeFillet lives in TKFillet -- verified with
        // `nm -D --defined-only /usr/lib/x86_64-linux-gnu/libTKFillet.so | grep BRepFilletAPI_MakeFillet`
        // (82 symbols; zero in TKPrim/TKTopAlgo/TKBRep/TKOffset). BRepPrimAPI_MakePrism is already
        // covered by TKPrim, BRepBuilderAPI_MakePolygon/MakeFace and BRepCheck_Analyzer by TKTopAlgo --
        // so TKFillet is the ONLY new toolkit Geometrie Welle 5a needs (see
        // docs/adr/ADR-0008-occt-feature-operations.adoc).
        "TKFillet",
        // ADR-0108: BRepOffsetAPI_MakePipe/ThruSections hold BRepFill_Pipe/BRepFill_Generator members,
        // whose symbols live in TKBool -- verified with `nm -gU libTKBool.dylib | grep BRepFill_` (macOS).
        // TKBool is already a runtime dependency of TKOffset, same package on Ubuntu.
        "TKBool",
        // Welle J: BRepAlgoAPI_Fuse/Cut/Common/BooleanOperation (incl. SimplifyResult) live
        // in TKBO -- verified with `nm -gU libTKBO.dylib | grep BRepAlgoAPI_Fuse` (macOS;
        // `nm -D --defined-only libTKBO.so` on Linux). BRepFilletAPI_MakeChamfer is in
        // TKFillet, BRepPrimAPI_MakeCylinder/MakeRevol in TKPrim and
        // BRepBuilderAPI_Transform in TKTopAlgo -- all already linked. TKBO is the ONLY
        // new toolkit (docs/adr/ADR-0029-geometry-operations.adoc); it ships in the same
        // package as TKFillet (libocct-modeling-algorithms-dev on Ubuntu).
        // `-Wl,--no-undefined` re-verifies at every build that no further toolkit is needed.
        "TKBO",
        // BRepMesh_IncrementalMesh lives in TKMesh -- verified with
        // `nm -D --defined-only /usr/lib/x86_64-linux-gnu/libTKMesh.so | grep BRepMesh_IncrementalMesh`
        // (19 symbols; zero in TKBRep/TKTopAlgo/TKPrim/TKMath/TKG3d). BRepTools::Clean and
        // BRep_Tool::Triangulation are already covered by TKBRep, BRepBndLib by TKTopAlgo,
        // Poly_Triangulation by TKMath -- TKMesh is the ONLY new toolkit Viewer-Welle 1
        // needs (see docs/adr/ADR-0010-occt-triangulation-and-viewer.adoc).
        // `-Wl,--no-undefined` below re-verifies this at every build.
        "TKMesh",
        "TKXSBase",
        "TKDESTEP",
        // Welle K (STEP import, docs/adr/ADR-0030-read-geometry.adoc): the XCAF reader
        // pulls in the OCAF/XDE toolkits. Verified with `nm -gU` on macOS (`nm -D
        // --defined-only` on Linux): STEPCAFControl_Reader in TKDESTEP,
        // XCAFApp_Application/XCAFDoc_ShapeTool/XCAFDoc_DocumentTool in TKXCAF,
        // TDocStd_Document/TDataStd_Name/TDF_Tool/TDF_Label in TKLCAF, TKCAF/TKCDF as
        // their transitive dependencies. These are runtime dependencies of libTKDESTEP
        // already, so nothing new has to be installed where the bridge loads today; the
        // -l flags only make the link explicit. `-Wl,--no-undefined` re-verifies the set
        // at every Linux build.
        "TKXCAF",
        "TKLCAF",
        "TKCAF",
        "TKCDF",
        "TKDE",
        // Welle L (ADR-0031) adds no toolkit. Verified with `nm -gU` on macOS: BRepAdaptor_Curve/
        // BRepAdaptor_Surface in TKBRep, GCPnts_AbscissaPoint and GC_MakeArcOfCircle in TKGeomBase,
        // BRepBuilderAPI_MakeEdge/MakeWire and BRepGProp in TKTopAlgo -- all already linked above --
        // verified by the unchanged link line linking cleanly (ld64 rejects undefined symbols;
        // `-Wl,--no-undefined` does the same on Linux).
        // Welle Q (ADR-0037) adds ONE toolkit: BRepOffsetAPI_MakeThickSolid (the shell) lives in
        // TKOffset -- verified with `nm -gU libTKOffset.dylib | grep MakeThickSolidByJoin` on macOS
        // (`nm -D --defined-only libTKOffset.so` on Linux). BRepExtrema_DistShapeShape (nearest) is in
        // TKTopAlgo and TopExp::MapShapesAndAncestors / BRepBuilderAPI_MakeVertex in TKTopAlgo/TKBRep, all
        // already linked. TKOffset ships with TKFillet (libocct-modeling-algorithms-dev on Ubuntu);
        // `-Wl,--no-undefined` re-verifies the set at every Linux build.
        "TKOffset",
        // ADR-0166 (wave 7a): HLRBRep_Algo / HLRBRep_HLRToShape / HLRAlgo_Projector live in TKHLR -- verify with
        // `nm -gU libTKHLR.dylib | grep HLRBRep_Algo` (macOS; `nm -D --defined-only libTKHLR.so` on Linux).
        // TKHLR ships in ModelingAlgorithms (libocct-modeling-algorithms-dev on Ubuntu, already installed by CI).
        // GCPnts_TangentialDeflection is in TKGeomAlgo, BRepLib::BuildCurves3d in TKTopAlgo -- already linked.
        "TKHLR",
    )

// MSVC command line of the experimental Windows probe (ADR-0217). No counterpart to --no-undefined is needed
// (the MSVC linker fails on unresolved symbols) and there is no RPATH: the OCCT DLLs are found through PATH.
// /D_DISABLE_CONSTEXPR_MUTEX_CONSTRUCTOR: an older msvcp140.dll (e.g. the JDK's) must cope with std::mutex.
fun msvcArguments(jdkHome: String): List<String> {
    val tmp = msvcTmpDir.get().asFile
    return listOf(
        "/nologo",
        "/LD",
        "/MD",
        "/std:c++17",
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
        "/I$jdkHome/include",
        "/I$jdkHome/include/$jniOsInclude",
        "/I${occtIncludeDir.get()}",
        bridgeSource.asFile.absolutePath,
        // A full file name, never a trailing backslash (argument quoting).
        "/Fo${File(tmp, "kstep_occt_bridge.obj").absolutePath}",
        "/link",
        "/LIBPATH:${occtLibDir.get()}",
    ) + occtToolkits.map { "$it.lib" } +
        listOf(
            "/OUT:${nativeOutputDir.get().file(nativeLibraryFileName).asFile.absolutePath}",
            "/IMPLIB:${File(tmp, "kstep_occt_bridge.lib").absolutePath}",
        )
}

val compileOcctBridge =
    tasks.register<Exec>("compileOcctBridge") {
        group = "native"
        description =
            "Compiles the OCCT JNI bridge (Linux x86-64 / macOS arm64; skipped when OCCT dev headers or the C++ " +
            "compiler are absent). Windows x86-64 is an experimental, opt-in CI probe, not supported."
        onlyIf { nativeBuildable }
        inputs.file(bridgeSource)
        inputs.property("occtIncludeDir", occtIncludeDir)
        inputs.property("occtLibDir", occtLibDir)
        inputs.property("nativePlatform", nativePlatform?.id ?: "unsupported")
        inputs.property("nativeCompiler", nativePlatform?.compiler ?: "g++")
        // Declared as a task input so a toolchain JDK change (a different `-I$jdkHome/include`)
        // correctly invalidates UP-TO-DATE-ness instead of leaving the existing .so compiled
        // against a stale jni.h -- read only inside the CommandLineArgumentProvider lambda below,
        // which Gradle does not otherwise treat as an input on its own.
        inputs.property("jdkHome", jdkHomeProvider)
        outputs.dir(nativeOutputDir)
        doFirst {
            nativeOutputDir.get().asFile.mkdirs()
            if (isWindows) {
                msvcTmpDir.get().asFile.mkdirs()
            }
        }
        executable = nativePlatform?.compiler ?: "g++"
        argumentProviders.add(
            CommandLineArgumentProvider {
                val jdkHome = jdkHomeProvider.get()
                if (isWindows) return@CommandLineArgumentProvider msvcArguments(jdkHome)
                listOf(
                    if (isMacos) "-dynamiclib" else "-shared",
                    "-fPIC",
                    "-std=c++17",
                    "-O2",
                    "-Wall",
                    "-Wextra",
                    // Fail the BUILD on an undefined symbol, instead of letting the .so link
                    // successfully and only surfacing UnsatisfiedLinkError much later, at first
                    // native call -- far harder to diagnose in a test run.
                    // macOS: ld64 already fails on undefined symbols by default (and the explicit
                    // `-undefined error` spelling is deprecated and warns), so nothing is passed.
                    *(if (isMacos) emptyArray<String>() else arrayOf("-Wl,--no-undefined")),
                    "-I$jdkHome/include",
                    "-I$jdkHome/include/$jniOsInclude",
                    "-I${occtIncludeDir.get()}",
                    bridgeSource.asFile.absolutePath,
                    "-L${occtLibDir.get()}",
                    *occtToolkits.map { "-l$it" }.toTypedArray(),
                    // Ubuntu's g++ defaults to --enable-new-dtags, which makes -Wl,-rpath below
                    // emit DT_RUNPATH instead of DT_RPATH. ld.so does NOT consult DT_RUNPATH when
                    // resolving a shared object's own *transitive* dependencies (only DT_NEEDED
                    // entries of the object that carries the tag) -- so with a non-default
                    // -Pkstep.occt.libDir, the resulting .so links fine (-L finds everything at
                    // link time) but fails to load at runtime with UnsatisfiedLinkError for
                    // transitively-needed OCCT toolkits (e.g. libTKG2d.so, libTKLCAF.so -- pulled
                    // in indirectly via TKGeomBase/TKDESTEP, never referenced by an -l flag here).
                    // --disable-new-dtags makes the linker emit DT_RPATH instead, which IS
                    // consulted for transitive resolution too -- based on documented ld.so
                    // DT_RPATH-vs-DT_RUNPATH semantics. Confirmed on 2026-09-02 (see
                    // docs/adr/ADR-0005-occt-jni-bridge.adoc's "Environment note") that this
                    // flag does make readelf report `(RPATH)` rather than `(RUNPATH)` on the
                    // built .so. What remains unverified is the actual *transitive-resolution
                    // advantage* claimed above for a non-default -Pkstep.occt.libDir: on every
                    // machine this has run on, OCCT's .so files live in the linker's own default
                    // search path (/usr/lib/x86_64-linux-gnu), so a build with DT_RUNPATH instead
                    // would have loaded transitive dependencies from there regardless -- the
                    // RPATH-vs-RUNPATH distinction this comment is actually about has not been
                    // exercised either way yet.
                    // The DT_RPATH discussion above is Linux-only; macOS has no such distinction.
                    *(
                        if (isMacos) {
                            // macOS: LC_RPATH entries are consulted for transitive dependencies too,
                            // so a plain -rpath suffices. install_name makes the dylib self-describing
                            // as @rpath-relative (it is extracted to a temp dir and System.load()ed by
                            // absolute path, so install_name is informational, not load-critical).
                            arrayOf(
                                "-Wl,-rpath,${occtLibDir.get()}",
                                // Room for install_name_tool: the app bundle rewrites every @rpath/... reference to
                                // the longer @loader_path/... (bundle-desktop-natives.sh, ADR-0154).
                                "-Wl,-headerpad_max_install_names",
                                "-Wl,-install_name,@rpath/libkstep_occt_bridge.dylib",
                            )
                        } else {
                            arrayOf(
                                "-Wl,--disable-new-dtags",
                                "-Wl,-rpath,${occtLibDir.get()}",
                            )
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
        dependsOn(compileOcctBridge)
        from(nativeOutputDir) {
            into("dev/kstep/geometry/native/${nativePlatform?.id ?: "unsupported"}")
        }
    }
}
