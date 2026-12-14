package dev.kstep.desktop.about

import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

/** The only two resources that are ever read; `processResources` copies them from the repository root. */
private const val LICENSE_RESOURCE = "dev/kstep/desktop/about/LICENSE"
private const val NOTICE_RESOURCE = "dev/kstep/desktop/about/NOTICE"

private const val MAX_LICENSE_BYTES = 256 * 1024
private const val MAX_LICENSE_ENTRIES = 64
private const val LICENSE_MANIFEST = "native-licenses.tsv"
private val LICENSE_FILE_NAME = Regex("^[A-Za-z0-9._-]+\\.txt$")

/** One third-party component of the bundled native libraries: its licence expression and the licence texts. */
internal data class ThirdPartyLicense(
    val component: String,
    val spdx: String,
    val text: String,
)

/**
 * The licences of the libraries bundled into the app (ADR-0154), from `<bundleDir>/../Resources/licenses`. Empty without
 * [bundleDir] (JVM-only build) and, with a warning, if anything is missing, too large, a link or has an odd name.
 */
internal fun loadThirdPartyLicenses(
    bundleDir: Path?,
    maxBytes: Int = MAX_LICENSE_BYTES,
): List<ThirdPartyLicense> {
    if (bundleDir == null) return emptyList()
    val dir = bundleDir.resolve("../Resources/licenses").normalize()

    fun read(name: String): String {
        require(LICENSE_FILE_NAME.matches(name) || name == LICENSE_MANIFEST) { "invalid file name" }
        val file = dir.resolve(name)
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { "$name is not a regular file" }
        val bytes = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(maxBytes + 1) }
        require(bytes.size <= maxBytes) { "$name is too large" }
        return bytes.toString(Charsets.UTF_8)
    }
    return try {
        val rows =
            read(LICENSE_MANIFEST)
                .lineSequence()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t') }
                .toList()
        require(rows.size <= MAX_LICENSE_ENTRIES && rows.all { it.size >= 4 }) { "unexpected manifest" }
        val components =
            rows.distinctBy { it[1] }.map { (_, component, spdx, files) ->
                ThirdPartyLicense(component, spdx, files.split(';').joinToString("\n\n") { read(it) })
            }
        components +
            ThirdPartyLicense(
                "Notices and source offer",
                "",
                read("THIRD-PARTY-NOTICES.txt") + "\n\n" + read("SOURCE-OFFER.txt"),
            )
    } catch (e: IOException) {
        logger.warn { "the third-party licences could not be read (${e::class.simpleName})" }
        emptyList()
    } catch (e: IllegalArgumentException) {
        logger.warn { "the third-party licences are not usable (${e.message})" }
        emptyList()
    }
}

/** LICENSE and NOTICE of the application, or null if one is missing, unreadable or larger than [maxBytes]. */
internal fun loadLicenseTexts(
    loader: ClassLoader = AboutResources::class.java.classLoader,
    maxBytes: Int = MAX_LICENSE_BYTES,
): String? = loadLicenseTexts(maxBytes) { loader.getResourceAsStream(it) }

/** As above with the streams from [open] (tests). */
internal fun loadLicenseTexts(
    maxBytes: Int = MAX_LICENSE_BYTES,
    open: (String) -> InputStream?,
): String? {
    fun read(name: String): String? {
        val bytes = open(name)?.use { it.readNBytes(maxBytes + 1) } ?: return null
        return if (bytes.size > maxBytes) null else bytes.toString(Charsets.UTF_8)
    }
    return try {
        val license = read(LICENSE_RESOURCE)
        val notice = read(NOTICE_RESOURCE)
        if (license == null || notice == null) null else license + "\n\n" + notice
    } catch (e: IOException) {
        logger.warn { "the license texts could not be read (${e::class.simpleName})" }
        null
    }
}

private object AboutResources
