package dev.kstep.constraints.planegcs

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The native folder of Windows x64 (ADR-0245): the DLLs plus the manifest `kstep-natives.tsv` that
 * `scripts/release/bundle-windows-natives.py` writes. Only paths are computed and files checked here, nothing is loaded.
 *
 * The caller loads the returned files in order with `System.load` and their absolute paths. Windows binds a static
 * import to an already loaded module of the same base name, so no directory is searched for a bundled DLL.
 *
 * The sizes and hashes detect missing, changed and extra files. That is integrity, **not authenticity**: whoever can
 * write the folder can rewrite the manifest too. The hashes are deliberately not compiled into the jar, so that the
 * LGPL libraries stay replaceable. Protecting the folder with an access control list is not done yet.
 *
 * This file exists twice, identical except for the package line, in kstep-geometry and kstep-constraints: the modules
 * share no dependency. A test of the CI scripts compares the two copies.
 */
internal object WindowsNativeBundle {
    const val MANIFEST_NAME = "kstep-natives.tsv"
    const val HEADER = "# kstep-natives 1 windows-x86-64"

    /** The only names a `runtime` line may carry. They come from `<java.home>\bin`, never from the bundle. */
    private val RUNTIME_NAMES = setOf("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll")
    private val NAME = Regex("[A-Za-z0-9_.-]{1,80}\\.dll")
    private val HASH = Regex("[0-9a-f]{64}")
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_LIBRARY_BYTES = 1L shl 30
    private const val LIBRARY_CELLS = 6
    private const val BUFFER_BYTES = 64 * 1024

    data class Library(
        val name: String,
        val size: Long,
        val sha256: String,
        val needs: List<String>,
    )

    /** [runtime] and [libraries] are in load order. */
    data class Manifest(
        val runtime: List<String>,
        val libraries: List<Library>,
    )

    private fun reject(why: String): Nothing = throw IOException("kstep.native.bundle.dir is not usable: $why")

    fun parseManifest(text: String): Manifest {
        if (text.length > MAX_MANIFEST_BYTES) reject("$MANIFEST_NAME is larger than $MAX_MANIFEST_BYTES bytes")
        val lines = text.lineSequence().toList().dropLastWhile { it.isEmpty() }
        if (lines.firstOrNull() != HEADER) reject("$MANIFEST_NAME does not start with '$HEADER'")
        val runtime = mutableListOf<String>()
        val libraries = mutableListOf<Library>()
        val seen = mutableSetOf<String>()
        val earlier = mutableSetOf<String>()

        fun name(
            value: String,
            line: Int,
        ): String {
            if (!NAME.matches(value)) reject("$MANIFEST_NAME line $line: not a DLL name")
            if (!seen.add(value.lowercase())) reject("$MANIFEST_NAME line $line: $value is listed twice")
            return value
        }

        for ((index, content) in lines.withIndex().drop(1)) {
            val line = index + 1
            val cells = content.split('\t')
            when {
                cells.size == 2 && cells[0] == "runtime" && libraries.isEmpty() -> {
                    if (cells[1] !in RUNTIME_NAMES) reject("$MANIFEST_NAME line $line: not a Java runtime library")
                    runtime.add(name(cells[1], line))
                }

                cells.size == LIBRARY_CELLS && cells[0] == "library" -> {
                    val library = name(cells[1], line)
                    val size = cells[2].toLongOrNull()
                    if (size == null || size <= 0 || size > MAX_LIBRARY_BYTES) {
                        reject("$MANIFEST_NAME line $line: not a file size")
                    }
                    if (!HASH.matches(cells[3])) reject("$MANIFEST_NAME line $line: not a SHA-256")
                    val needs = if (cells[5] == "-") emptyList() else cells[5].split(';')
                    if (!earlier.containsAll(needs)) {
                        reject("$MANIFEST_NAME line $line: $library needs a library that is not listed above it")
                    }
                    earlier.add(library)
                    libraries.add(Library(library, size, cells[3], needs))
                }

                else -> reject("$MANIFEST_NAME line $line: unreadable")
            }
        }
        return Manifest(runtime, libraries)
    }

    /** [bridge] and everything it needs, in the order of the manifest, which puts the bridge last. */
    fun closure(
        manifest: Manifest,
        bridge: String,
    ): List<Library> {
        val byName = manifest.libraries.associateBy { it.name }
        if (bridge !in byName) reject("$bridge is not listed in $MANIFEST_NAME")
        val wanted = mutableSetOf<String>()
        val todo = ArrayDeque(listOf(bridge))
        while (todo.isNotEmpty()) {
            val next = todo.removeLast()
            if (wanted.add(next)) todo.addAll(byName.getValue(next).needs)
        }
        return manifest.libraries.filter { it.name in wanted }
    }

    /**
     * The absolute files to load for [bridge], in order: first the Java runtime libraries from [javaHome], then the
     * bundled ones. Checks the whole folder for unlisted entries, and size and hash of the returned files only.
     *
     * @throws IOException on every violation; there is no fallback.
     */
    fun loadPlan(
        bundleDirText: String,
        bridge: String,
        javaHome: String?,
    ): List<Path> {
        // Before any file access: looking at a UNC path already talks to another computer.
        if (bundleDirText.length >= 2 && bundleDirText.take(2).all { it == '\\' || it == '/' }) {
            reject("network and device paths are not allowed: $bundleDirText")
        }
        val given =
            try {
                Path.of(bundleDirText)
            } catch (e: InvalidPathException) {
                reject("not a path: ${e.reason}")
            }
        if (!given.isAbsolute) reject("not an absolute path: $bundleDirText")
        if (!Files.isDirectory(given)) reject("not a directory: $bundleDirText")
        val dir = given.toRealPath()
        val manifest = readManifest(dir)
        checkEntries(dir, manifest)
        val libraries = closure(manifest, bridge).map { verified(dir, it) }
        return runtimeFiles(manifest, javaHome) + libraries
    }

    private fun readManifest(dir: Path): Manifest {
        val file = dir.resolve(MANIFEST_NAME)
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) reject("missing $MANIFEST_NAME in $dir")
        val bytes = Files.newInputStream(file).use { it.readNBytes(MAX_MANIFEST_BYTES + 1) }
        if (bytes.size > MAX_MANIFEST_BYTES) reject("$MANIFEST_NAME is larger than $MAX_MANIFEST_BYTES bytes")
        if (bytes.any { it < 0 }) reject("$MANIFEST_NAME is not ASCII")
        return parseManifest(String(bytes, Charsets.US_ASCII))
    }

    private fun checkEntries(
        dir: Path,
        manifest: Manifest,
    ) {
        val listed = manifest.libraries.mapTo(mutableSetOf(MANIFEST_NAME)) { it.name }
        Files.newDirectoryStream(dir).use { entries ->
            for (entry in entries) {
                val name = entry.fileName.toString()
                if (name !in listed) reject("$name is not listed in $MANIFEST_NAME")
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) || entry.toRealPath().parent != dir) {
                    reject("$name is not a regular file of the directory")
                }
            }
        }
    }

    private fun verified(
        dir: Path,
        library: Library,
    ): Path {
        val file = dir.resolve(library.name)
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) reject("missing library ${library.name}")
        if (Files.size(file) != library.size ||
            sha256(file) != library.sha256
        ) {
            reject("altered library ${library.name}")
        }
        return file
    }

    private fun runtimeFiles(
        manifest: Manifest,
        javaHome: String?,
    ): List<Path> =
        manifest.runtime.map { name ->
            val file = javaHome?.let { Path.of(it, "bin", name) }
            if (file == null || !file.isAbsolute || !Files.isRegularFile(file)) {
                reject("Java runtime library $name missing in $javaHome\\bin")
            }
            file
        }

    private fun sha256(file: Path): String {
        // One instance per call: MessageDigest is not thread-safe.
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        Files.newInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
