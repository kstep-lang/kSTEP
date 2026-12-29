package dev.kstep.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path

/**
 * What the `motion_video` tool needs from the outside (ADR-0231): making the pictures (and optionally the video) of one
 * animation of a script file in a supervised subprocess. `kstep-cli` supplies the implementation and
 * `kstep mcp --allow-motion-video` hands it to [buildServer]. Without a runner the tool does not exist.
 */
interface MotionVideoRunner {
    /** `true` if the server was started with `--ffmpeg`: then every run also makes `motion.mp4`. */
    val makesVideo: Boolean

    suspend fun export(request: MotionVideoRunRequest): MotionVideoRunResponse
}

/** The animations of `kstep motion-video`; the ids are those of its `--animation` option. */
enum class MotionVideoAnimation(
    val id: String,
) {
    MOTION("motion"),
    EXPLOSION("explosion"),
    TURNTABLE("turntable"),
    SECTION("section"),
}

/**
 * The bounds of one run. Repeated from `kstep motion-video` (kstep-mcp does not depend on the preview module); a test
 * holds them equal.
 */
object MotionVideoLimits {
    const val MIN_FRAMES: Int = 2
    const val MAX_FRAMES: Int = 600
    const val MIN_SIDE: Int = 16
    const val MAX_SIDE: Int = 4096

    /** `width * height` of one picture. */
    const val MAX_PICTURE_PIXELS: Long = 8_000_000L

    /** `width * height * frames` of one run. */
    const val MAX_SEQUENCE_PIXELS: Long = 1_500_000_000L
    const val DEFAULT_FRAMES: Int = 150
    const val DEFAULT_WIDTH: Int = 1024
    const val DEFAULT_HEIGHT: Int = 768
    const val DEFAULT_FPS: Int = 30
    const val MAX_FPS: Int = 60
}

/**
 * One run, checked by the tool: [scriptPath] is a script inside the working folder, [outFolder] a folder that does not
 * exist yet, directly in an existing folder there. There is deliberately no field for a program.
 */
data class MotionVideoRunRequest(
    val scriptPath: Path,
    val outFolder: Path,
    val animation: MotionVideoAnimation,
    /** Only with [MotionVideoAnimation.MOTION]. */
    val joint: String?,
    /** `x`, `y` or `z`; only with [MotionVideoAnimation.SECTION]. */
    val axis: String?,
    val frames: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
)

/** What the pictures show, already checked against the request. */
sealed interface MotionVideoShown {
    class Travel(
        val joint: String,
        val unit: String,
        val from: Double,
        val to: Double,
        val held: List<String>,
    ) : MotionVideoShown

    class Explosion(
        val parts: Int,
        val moving: Int,
    ) : MotionVideoShown

    data object Turntable : MotionVideoShown

    class Section(
        val axis: String,
        val from: Double,
        val to: Double,
    ) : MotionVideoShown
}

/** How a run ended. */
sealed interface MotionVideoRunResponse {
    /** The folder was written. [videoBytes] is `null` without a video; [warnings] may hold script text. */
    class Written(
        val shown: MotionVideoShown,
        val pictureBytes: Long,
        val videoBytes: Long?,
        val warnings: List<String>,
    ) : MotionVideoRunResponse

    /** No folder was written. [message] may hold script text; the tool cleans it before it leaves. */
    class Failed(
        val kind: MotionVideoFailureKind,
        val message: String,
        val code: String? = null,
    ) : MotionVideoRunResponse
}

/** The `errorKind` of a run without a folder. */
enum class MotionVideoFailureKind(
    val id: String,
) {
    SCRIPT_FAILED("script_failed"),
    VIDEO_ERROR("video_error"),
    GEOMETRY_UNAVAILABLE("geometry_unavailable"),
    WITHHELD("withheld"),
    FFMPEG_FAILED("ffmpeg_failed"),
    IO_ERROR("io_error"),
    LIMIT_EXCEEDED("limit_exceeded"),
    TIMEOUT("timeout"),
    WORKER_FAILED("worker_failed"),
    INVALID_RESULT("invalid_result"),
}

/** Lets at most one video run at a time: each uses a large heap and much disk. */
internal class SerializingMotionVideoRunner(
    private val delegate: MotionVideoRunner,
) : MotionVideoRunner {
    private val lock = Mutex()

    override val makesVideo: Boolean get() = delegate.makesVideo

    override suspend fun export(request: MotionVideoRunRequest): MotionVideoRunResponse =
        lock.withLock { delegate.export(request) }
}
