package dev.kstep.cli

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

// The files of a motion video (ADR-0228), shared by `kstep motion-video` and the MCP tool `motion_video` (ADR-0231).

internal const val VIDEO = "motion.mp4"
private const val WORK = "work"
private const val FTYP_END = 8

/** The name of picture [index], counted from 0. */
internal fun pictureName(index: Int): String = "frame-" + (index + 1).toString().padStart(4, '0') + ".png"

/** [folder] holds exactly the regular files [names], no link and nothing else. */
internal fun requireExactly(
    folder: Path,
    names: Set<String>,
) {
    val regular = names.all { Files.isRegularFile(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }
    if (entries(folder) != names || !regular) {
        throw MotionVideoException(MotionVideoCodes.OUTPUT, "unexpected files appeared in the output folder")
    }
}

/**
 * Makes [VIDEO] in [folder] from its pictures: [program] runs in an empty work folder below it, and only a proper MP4
 * that it left there alone is moved up.
 */
@Suppress("LongParameterList")
internal fun encodeVideo(
    ffmpeg: FfmpegRunner,
    program: Path,
    folder: Path,
    fps: Int,
    frames: Int,
    onStarted: (Process) -> Unit,
) {
    val work = Files.createDirectory(folder.resolve(WORK))
    ffmpeg.run(program, work, ffmpegArguments(fps, frames), onStarted)
    val video = work.resolve(VIDEO)
    // The exit code alone proves nothing: ffmpeg can leave a playable part of a file behind.
    val alone = entries(work) == setOf(VIDEO)
    if (!alone || !Files.isRegularFile(video, LinkOption.NOFOLLOW_LINKS) || !isMp4(video)) {
        throw MotionVideoException(MotionVideoCodes.FFMPEG_RUN, "ffmpeg ended without a proper $VIDEO")
    }
    Files.move(video, folder.resolve(VIDEO))
    Files.delete(work)
}

/** A non-empty file that starts with an `ftyp` box. */
private fun isMp4(file: Path): Boolean {
    val head = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(FTYP_END) }
    return head.size == FTYP_END && String(head, FTYP_END / 2, FTYP_END / 2, Charsets.US_ASCII) == "ftyp"
}

private fun entries(folder: Path): Set<String> =
    Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.toList().toSet() }
