package dev.kstep.desktop.about

import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.io.InputStream

private val logger = KotlinLogging.logger {}

/** The only two resources that are ever read; `processResources` copies them from the repository root. */
private const val LICENSE_RESOURCE = "dev/kstep/desktop/about/LICENSE"
private const val NOTICE_RESOURCE = "dev/kstep/desktop/about/NOTICE"

private const val MAX_LICENSE_BYTES = 256 * 1024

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
