package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What the `render` tool needs from the outside: rendering a script to a PNG or SVG image in a supervised subprocess
 * (ADR-0188). `kstep-mcp` has no dependency on the script host or the geometry kernel (ADR-0024); `kstep-cli` supplies
 * the implementation and `kstep mcp --allow-render` hands it to [buildServer]. Without a runner the tool does not exist.
 */
fun interface RenderRunner {
    suspend fun render(request: RenderRunRequest): RenderRunResponse
}

/** One render. [scriptPath] was checked by the tool: a real path inside the working folder, no links. */
data class RenderRunRequest(
    val scriptPath: Path,
    val format: RenderImageFormat,
    val width: Int,
    val height: Int,
)

/** The image formats of the `render` tool. This module has no dependency on the preview module (ADR-0024). */
enum class RenderImageFormat(
    val id: String,
    val mime: String,
) {
    PNG("png", "image/png"),
    SVG("svg", "image/svg+xml"),
}

/**
 * The runner's normalised, still hostile answer: [json] is `{"status":"success"}` or `{"status":"error","errorKind",
 * "message"}` (optionally `"lines"` and, for `expectation_failed`, `"expectations"`); [document] holds the image bytes on
 * success only. `null` for both means there was no readable result.
 */
class RenderRunResponse(
    val json: JsonObject?,
    val document: ByteArray?,
)

/** Lets at most one render worker run at a time: each may use a large heap, so parallel renders are not allowed. */
internal class SerializingRenderRunner(
    private val delegate: RenderRunner,
) : RenderRunner {
    private val lock = Mutex()

    override suspend fun render(request: RenderRunRequest): RenderRunResponse =
        lock.withLock { delegate.render(request) }
}
