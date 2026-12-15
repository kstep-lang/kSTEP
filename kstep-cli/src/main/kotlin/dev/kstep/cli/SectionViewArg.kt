package dev.kstep.cli

import dev.kstep.shape.ClipPlane
import dev.kstep.shape.SectionViewSpec
import dev.kstep.shape.ViewCamera
import java.util.Base64

/** One clipping plane of a [SectionViewRequest]: a point and the unit normal into the kept half space. */
data class SectionViewPlane(
    val ox: Double,
    val oy: Double,
    val oz: Double,
    val nx: Double,
    val ny: Double,
    val nz: Double,
)

/** The camera of a [SectionViewRequest]: eye, view direction (eye to target), up, view distance and window size. */
data class SectionViewCamera(
    val ex: Double,
    val ey: Double,
    val ez: Double,
    val dx: Double,
    val dy: Double,
    val dz: Double,
    val ux: Double,
    val uy: Double,
    val uz: Double,
    val distance: Double,
    val window: Double,
)

/** What the desktop asks its export worker to add to a STEP file as a saved view (ADR-0156): a name and numbers only. */
data class SectionViewRequest(
    val viewName: String,
    val planes: List<SectionViewPlane>,
    val camera: SectionViewCamera,
) {
    internal fun toSpec() =
        SectionViewSpec(
            viewName,
            planes.map { ClipPlane(doubleArrayOf(it.ox, it.oy, it.oz), doubleArrayOf(it.nx, it.ny, it.nz)) },
            with(camera) {
                ViewCamera(
                    doubleArrayOf(ex, ey, ez),
                    doubleArrayOf(dx, dy, dz),
                    doubleArrayOf(ux, uy, uz),
                    distance,
                    window,
                )
            },
        )
}

/**
 * The one `--section-view` argument of the export worker: `name=<url-safe base64>;p=ox,oy,oz,nx,ny,nz;…;cam=…` with 1
 * to 6 planes and 11 camera numbers, at most [MAX_LENGTH] characters. Strict and without regular expressions: anything
 * else is `null`.
 */
object SectionViewArg {
    const val FLAG = "--section-view"
    const val MAX_LENGTH = 2048

    private const val MAX_PLANES = 6
    private const val MAX_NAME = 64
    private const val PLANE_NUMBERS = 6
    private const val CAMERA_NUMBERS = 11
    private const val MAX_ABS = 1e9
    private const val NAME_KEY = "name="
    private const val PLANE_KEY = "p="
    private const val CAMERA_KEY = "cam="

    fun format(request: SectionViewRequest): String {
        val name =
            Base64.getUrlEncoder().withoutPadding().encodeToString(request.viewName.toByteArray(Charsets.US_ASCII))
        val planes =
            request.planes.joinToString("") { p ->
                ";$PLANE_KEY" + listOf(p.ox, p.oy, p.oz, p.nx, p.ny, p.nz).joinToString(",")
            }
        val c = request.camera
        val camera = listOf(c.ex, c.ey, c.ez, c.dx, c.dy, c.dz, c.ux, c.uy, c.uz, c.distance, c.window)
        return "$NAME_KEY$name$planes;$CAMERA_KEY${camera.joinToString(",")}"
    }

    fun parse(text: String): SectionViewRequest? {
        if (text.length > MAX_LENGTH || text.any { it.code < 0x21 || it.code > 0x7E }) return null
        val parts = text.split(';')
        if (parts.size < 3 || parts.size > MAX_PLANES + 2) return null
        val name = parseName(parts.first()) ?: return null
        val planes =
            parts.subList(1, parts.size - 1).map { part ->
                val n = numbers(part, PLANE_KEY, PLANE_NUMBERS) ?: return null
                SectionViewPlane(n[0], n[1], n[2], n[3], n[4], n[5])
            }
        val c = numbers(parts.last(), CAMERA_KEY, CAMERA_NUMBERS) ?: return null
        val camera = SectionViewCamera(c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], c[9], c[10])
        return SectionViewRequest(name, planes, camera)
    }

    private fun parseName(part: String): String? {
        if (!part.startsWith(NAME_KEY)) return null
        val bytes =
            try {
                Base64.getUrlDecoder().decode(part.substring(NAME_KEY.length))
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (bytes.isEmpty() || bytes.size > MAX_NAME) return null
        if (bytes.any { it < 0x20 || it > 0x7E || it == '\''.code.toByte() || it == '\\'.code.toByte() }) return null
        return String(bytes, Charsets.US_ASCII)
    }

    private fun numbers(
        part: String,
        key: String,
        count: Int,
    ): DoubleArray? {
        if (!part.startsWith(key)) return null
        val fields = part.substring(key.length).split(',')
        if (fields.size != count) return null
        return DoubleArray(count) { i ->
            val field = fields[i]
            // the character check keeps out the other forms `toDouble` accepts (NaN, Infinity, hex, `1d`)
            if (field.isEmpty() || field.any { it !in "0123456789.+-eE" }) return null
            val value = field.toDoubleOrNull()
            if (value == null || !value.isFinite() || value > MAX_ABS || value < -MAX_ABS) return null
            value
        }
    }
}
