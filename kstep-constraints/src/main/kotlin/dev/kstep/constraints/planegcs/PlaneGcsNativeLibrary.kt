package dev.kstep.constraints.planegcs

import dev.kstep.constraints.PlaneGcsAvailability
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

private val logger = KotlinLogging.logger {}

/**
 * Resolves and loads the native `kstep_planegcs_bridge` library exactly once per JVM process, then
 * caches the outcome as a [PlaneGcsAvailability]. Structurally identical to
 * `dev.kstep.geometry.occt.OcctNativeLibrary` in kstep-geometry -- see that object's KDoc for the
 * full rationale, repeated here only where it differs.
 *
 * Deliberately does NOT use [System.loadLibrary] -- that consults `java.library.path`, which is
 * partially environment-controlled (e.g. a `-Djava.library.path=...` value the JVM launcher sets,
 * or a same-named library earlier on that path shadowing the intended one). Only [System.load]
 * with a fully resolved, canonicalized, absolute path is used, via exactly one of three resolution
 * strategies, in this order: [OVERRIDE_PROPERTY], then [BUNDLE_DIR_PROPERTY] (the packaged macOS app, ADR-0154,
 * see [resolveBundledLibrary]; on Windows the native folder of ADR-0245, see [resolveLoadPlan]), then the classpath
 * resource -- no further fallback chain:
 *
 * 1. [OVERRIDE_PROPERTY] system property, if set: must already be an absolute path; resolved with
 *    [Path.toRealPath] (which both canonicalizes symlinks and throws if the target does not exist)
 *    and must name a regular file. Logged at INFO so any override is visible in build/CI logs -- an
 *    unexpected override should never silently take effect unnoticed.
 * 2. Otherwise, without [BUNDLE_DIR_PROPERTY]: the bundled classpath resource at [resourcePath] (derived from a whitelisted platform id, never
 *    influenced by any runtime input) is extracted into a **freshly created**, owner-only-
 *    permission temp directory (never a predictable, shared path like a fixed name under `/tmp`),
 *    under a constant file name ([libraryFileName] -- again never derived from any input), and
 *    both the file and its containing directory are marked [java.io.File.deleteOnExit].
 *
 * **Windows (x86-64) is built by CI only, not supported and not shipped** (ADR-0244). Unlike the OCCT
 * bridge there are no third-party DLLs (Eigen and Boost are header-only); only the MSVC runtime is needed. With
 * [BUNDLE_DIR_PROPERTY] the bridge is checked against the manifest of the native folder and loaded after the runtime
 * libraries of the JDK (ADR-0245). Windows cannot delete a loaded DLL, so `deleteOnExit` fails there and one
 * `kstep-planegcs-*` temp directory per JVM stays behind.
 *
 * `internal`: nothing outside this module needs to resolve or load the library directly --
 * [dev.kstep.constraints.PlaneGcsSolver] is the only intended caller (indirectly, via
 * [PlaneGcsBridge]'s native methods only working once this object's [availability] has been
 * accessed at least once).
 */
internal object PlaneGcsNativeLibrary {
    /**
     * System property that, when set, names an absolute path to a `kstep_planegcs_bridge` shared
     * library to load instead of the one bundled as a classpath resource. Intended for local
     * development against a hand-built `.so` and for tests exercising the override path itself.
     * Only settable by whoever starts the JVM (`-D...` flag or trusted startup code calling
     * [System.setProperty] before this object is first touched) -- never derived from network
     * input, a config file parsed from untrusted data, or any per-request value.
     */
    const val OVERRIDE_PROPERTY: String = "kstep.planegcs.bridge.library"

    /**
     * System property naming the directory that holds the bridge and its dependencies: `Contents/Frameworks` of the
     * packaged macOS app (ADR-0154, set by its launcher, `$APPDIR/../Frameworks` in `kSTEP.cfg`), or on Windows the
     * native folder with its manifest (ADR-0245; nothing sets it there yet). Forwarded to the worker subprocesses. Same
     * name in both native modules. [OVERRIDE_PROPERTY] wins over it, and an unusable directory is an error: there is no
     * fallback to the classpath resource.
     */
    const val BUNDLE_DIR_PROPERTY: String = "kstep.native.bundle.dir"

    /** Platform ids this bridge can be built for; the ONLY values [detectPlatform] ever returns. */
    internal const val PLATFORM_LINUX_X86_64: String = "linux-x86-64"
    internal const val PLATFORM_MACOS_AARCH64: String = "macos-aarch64"

    /** Built by CI only: not supported, not shipped (ADR-0244). */
    internal const val PLATFORM_WINDOWS_X86_64: String = "windows-x86-64"

    private const val BRIDGE_BASE_NAME: String = "libkstep_planegcs_bridge"
    private const val WINDOWS_LIBRARY_NAME: String = "kstep_planegcs_bridge.dll"
    private const val RESOURCE_DIR: String = "/dev/kstep/constraints/native"

    /**
     * Maps `os.name` / `os.arch` onto one of the whitelisted platform ids, or `null` for any
     * unsupported combination (Intel Mac, Windows arm64, Linux aarch64, ...). Windows x86-64 maps to the
     * CI build id (ADR-0244); that does not make it a supported platform. Pure function so the
     * mapping is unit-testable on every host. Never echoes its inputs into a resource path:
     * only the constants above can flow into [resourcePath].
     */
    internal fun detectPlatform(
        osName: String?,
        osArch: String?,
    ): String? {
        val name = osName.orEmpty()
        val arch = osArch.orEmpty()
        return when {
            name.contains("Linux", ignoreCase = true) && arch in setOf("amd64", "x86_64") -> PLATFORM_LINUX_X86_64
            name.contains("Mac", ignoreCase = true) && arch in setOf("aarch64", "arm64") -> PLATFORM_MACOS_AARCH64
            // startsWith, not contains("win"): that would also match "Darwin".
            name.startsWith("Windows", ignoreCase = true) && arch in setOf("amd64", "x86_64") -> PLATFORM_WINDOWS_X86_64
            else -> null
        }
    }

    /** File name of the bridge library on [platform] (`.so` on Linux, `.dylib` on macOS, `.dll` on Windows). */
    internal fun libraryFileName(platform: String): String =
        when (platform) {
            PLATFORM_LINUX_X86_64 -> "$BRIDGE_BASE_NAME.so"
            PLATFORM_MACOS_AARCH64 -> "$BRIDGE_BASE_NAME.dylib"
            PLATFORM_WINDOWS_X86_64 -> WINDOWS_LIBRARY_NAME
            else -> throw IllegalArgumentException("Unsupported platform id: $platform")
        }

    /** Classpath resource path of the bundled bridge for [platform]; a whitelist-derived constant. */
    internal fun resourcePath(platform: String): String = "$RESOURCE_DIR/$platform/${libraryFileName(platform)}"

    private const val SUPPORTED_PLATFORMS: String = "linux-x86-64, macos-aarch64"
    private const val TEMP_DIR_PREFIX: String = "kstep-planegcs-"

    private fun windowsNote(platform: String): String =
        if (platform == PLATFORM_WINDOWS_X86_64) {
            ". Windows is not supported; only an experimental source build exists (ADR-0244, ADR-0245)"
        } else {
            ""
        }

    /** Resolved and cached on first access; every later access returns the same instance. */
    val availability: PlaneGcsAvailability by lazy { load() }

    private fun load(): PlaneGcsAvailability =
        try {
            val plan = resolveLoadPlan()
            val librarySourceKind = librarySourceKind()
            // System.load stays in this object: it binds the library to the class loader of its caller.
            for (library in plan) {
                try {
                    System.load(library.toString())
                } catch (e: UnsatisfiedLinkError) {
                    throw UnsatisfiedLinkError("${library.fileName}: ${e.message}").initCause(e)
                }
            }
            // The bridge is the last entry of every plan.
            val path = plan.last()
            val commit = PlaneGcsBridge.nativePlaneGcsSourceCommit()
            val source =
                when (librarySourceKind) {
                    LibrarySource.Override -> "override property ($OVERRIDE_PROPERTY=$path)"
                    LibrarySource.AppBundle -> "app bundle ($path)"
                    LibrarySource.ClasspathResource -> "bundled classpath resource ($path)"
                }
            logger.info { "PlaneGCS JNI bridge loaded from $source, source commit $commit" }
            PlaneGcsAvailability.Available(librarySource = source, planeGcsCommit = commit)
        } catch (e: Throwable) {
            // Deliberately catches Throwable, not just Exception: UnsatisfiedLinkError and
            // LinkageError are Errors, not Exceptions, and are exactly the failure mode this
            // resolution is meant to degrade gracefully from (missing/incompatible native
            // library). Letting e.g. an OutOfMemoryError propagate uncaught out of this lazy
            // property initializer instead would not be handled any better by narrowing the catch.
            val reason = "PlaneGCS native bridge unavailable: ${e::class.qualifiedName}: ${e.message}"
            logger.info { reason }
            PlaneGcsAvailability.Unavailable(reason = reason, cause = e)
        }

    /**
     * The files to load, in order, the bridge last. On Windows with [BUNDLE_DIR_PROPERTY] (and no override) that is the
     * checked native folder of ADR-0245; everywhere else the one file of [resolveLibraryPath].
     */
    internal fun resolveLoadPlan(
        property: (String) -> String? = System::getProperty,
        isTrustedOwner: (Path) -> Boolean = ::defaultTrustedOwner,
    ): List<Path> {
        val bundleDir = property(BUNDLE_DIR_PROPERTY)
        if (property(OVERRIDE_PROPERTY) == null &&
            bundleDir != null &&
            detectPlatform(property("os.name"), property("os.arch")) == PLATFORM_WINDOWS_X86_64
        ) {
            return WindowsNativeBundle.loadPlan(
                bundleDir,
                libraryFileName(PLATFORM_WINDOWS_X86_64),
                property("java.home"),
            )
        }
        return listOf(resolveLibraryPath(property, isTrustedOwner))
    }

    // internal (not private): the only way this module's own test sourceset (which shares internal
    // visibility with `main` via the Kotlin Gradle plugin's default main/test associated
    // compilation) can exercise this validation directly, without ever touching [availability] --
    // see PlaneGcsNativeLibraryResolveLibraryPathTest.
    internal fun resolveLibraryPath(
        property: (String) -> String? = System::getProperty,
        isTrustedOwner: (Path) -> Boolean = ::defaultTrustedOwner,
    ): Path {
        val override = property(OVERRIDE_PROPERTY)
        if (override != null) {
            val overridePath = Path.of(override)
            require(overridePath.isAbsolute) {
                "$OVERRIDE_PROPERTY must be an absolute path, got: $override"
            }
            val real = overridePath.toRealPath()
            require(Files.isRegularFile(real)) {
                "$OVERRIDE_PROPERTY does not point at a regular file: $real"
            }
            return real
        }
        val bundleDir = property(BUNDLE_DIR_PROPERTY)
        if (bundleDir != null) {
            val osName = property("os.name")
            val osArch = property("os.arch")
            if (detectPlatform(osName, osArch) != PLATFORM_MACOS_AARCH64) {
                throw IOException(
                    "$BUNDLE_DIR_PROPERTY: bundle only on macos-aarch64 and windows-x86-64 (os=$osName arch=$osArch)",
                )
            }
            return resolveBundledLibrary(bundleDir, libraryFileName(PLATFORM_MACOS_AARCH64), isTrustedOwner)
        }
        return extractBundledLibrary()
    }

    private fun librarySourceKind(property: (String) -> String? = System::getProperty): LibrarySource =
        when {
            property(OVERRIDE_PROPERTY) != null -> LibrarySource.Override
            property(BUNDLE_DIR_PROPERTY) != null -> LibrarySource.AppBundle
            else -> LibrarySource.ClasspathResource
        }

    /**
     * The bridge [fileName] inside the `Contents/Frameworks` directory [bundleDirText] of an app (ADR-0154). dyld loads
     * the dependencies of the bridge from the same directory (`@loader_path`), so the whole directory is checked, not
     * only the bridge: it must resolve to `<name>.app/Contents/Frameworks`, neither it nor any entry may be writable by
     * group or others, no entry may be a symbolic link, and directory and bridge must belong to the current user or
     * root. The owner check is skipped on a read-only file system (a mounted dmg that ignores ownership reports uid 99).
     *
     * @throws IOException on every violation; there is no fallback.
     */
    internal fun resolveBundledLibrary(
        bundleDirText: String,
        fileName: String,
        isTrustedOwner: (Path) -> Boolean,
    ): Path {
        fun reject(why: String): Nothing = throw IOException("$BUNDLE_DIR_PROPERTY is not usable: $why")

        val given = Path.of(bundleDirText)
        if (!given.isAbsolute) reject("not an absolute path: $bundleDirText")
        val dir = given.toRealPath()
        val contents = dir.parent
        val app = contents?.parent?.fileName?.toString()
        if (!dir.endsWith(Path.of("Contents", "Frameworks")) || app == null || !app.endsWith(".app")) {
            reject("not the Contents/Frameworks directory of an .app: $dir")
        }
        if (!Files.isDirectory(dir)) reject("not a directory: $dir")
        val library = dir.resolve(fileName)
        if (!Files.isRegularFile(library, LinkOption.NOFOLLOW_LINKS)) reject("no regular file $library")
        if (library.toRealPath().parent != dir) reject("the library leaves the directory: $library")

        fun requireNotWritableByOthers(path: Path) {
            val permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
            if (PosixFilePermission.GROUP_WRITE in permissions || PosixFilePermission.OTHERS_WRITE in permissions) {
                reject("writable by group or others: $path")
            }
        }
        requireNotWritableByOthers(dir)
        Files.newDirectoryStream(dir).use { entries ->
            for (entry in entries) {
                if (Files.isSymbolicLink(entry)) reject("symbolic link in the directory: $entry")
                requireNotWritableByOthers(entry)
            }
        }
        if (!Files.getFileStore(dir).isReadOnly) {
            for (path in listOf(dir, library)) {
                if (!isTrustedOwner(path)) reject("not owned by the current user or root: $path")
            }
        }
        return library
    }

    private fun defaultTrustedOwner(path: Path): Boolean {
        val owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name
        return owner == "root" || owner == System.getProperty("user.name")
    }

    private fun extractBundledLibrary(): Path {
        val osName = System.getProperty("os.name")
        val osArch = System.getProperty("os.arch")
        val platform =
            detectPlatform(osName, osArch)
                ?: throw IOException(
                    "unsupported platform os=$osName arch=$osArch (supported: $SUPPORTED_PLATFORMS)",
                )
        val resourcePath = resourcePath(platform)
        val resource =
            PlaneGcsNativeLibrary::class.java.getResourceAsStream(resourcePath)
                ?: throw IOException(
                    "Classpath resource not found: $resourcePath (this platform is not one of " +
                        "$SUPPORTED_PLATFORMS, or the bridge was not built -- see README 'Building')" +
                        windowsNote(platform),
                )
        resource.use { input ->
            val supportsPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
            val tempDir =
                if (supportsPosix) {
                    Files.createTempDirectory(
                        TEMP_DIR_PREFIX,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
                    )
                } else {
                    // Files.createTempDirectory's POSIX-permissions overload throws
                    // UnsupportedOperationException on a non-POSIX filesystem (e.g. Windows) --
                    // reached only by the unsupported Windows build (ADR-0244), never on the supported
                    // platforms (linux-x86-64, macos-aarch64).
                    Files.createTempDirectory(TEMP_DIR_PREFIX)
                }
            tempDir.toFile().deleteOnExit()
            val target = tempDir.resolve(libraryFileName(platform))
            Files.copy(input, target)
            target.toFile().deleteOnExit()
            return target.toRealPath()
        }
    }
}

/** Which of the three resolution strategies of [PlaneGcsNativeLibrary] a library came from. */
internal sealed interface LibrarySource {
    data object Override : LibrarySource

    data object AppBundle : LibrarySource

    data object ClasspathResource : LibrarySource
}
