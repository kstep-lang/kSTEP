package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.kstep.desktop.model.PartTable
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionResult
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.sectionScene
import dev.kstep.geometry.ColoredMesh
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val logger = KotlinLogging.logger {}

/** The section state of the open file: kept over re-runs, off again when another file is opened. Not saved. */
@Composable
internal fun rememberSectionState(openCount: Int): MutableState<SectionState> =
    remember(openCount) { mutableStateOf(SectionState.OFF) }

/** The computation behind [rememberSectionResult], replaceable in tests. */
internal typealias SectionComputation = (
    ColoredMesh,
    PartTable?,
    SectionFrame,
    SectionState,
    BooleanArray?,
    () -> Unit,
) -> SectionResult

internal val defaultSectionComputation: SectionComputation = ::sectionScene

/**
 * What the window shows of the section: [result] is the cut picture of the mesh [forMesh] (possibly still of older
 * settings while [computing]), or `null` while the uncut model is to be shown.
 */
internal class SectionRun(
    val result: SectionResult?,
    val computing: Boolean,
    val forMesh: ColoredMesh?,
    /** The cut of the current settings could not be computed; the picture is then not cut. */
    val failed: Boolean = false,
)

private class Key(
    val mesh: ColoredMesh,
    val parts: PartTable?,
    val state: SectionState,
    val hidden: BooleanArray?,
) {
    override fun equals(other: Any?): Boolean =
        other is Key &&
            mesh === other.mesh &&
            parts === other.parts &&
            state == other.state &&
            hidden.contentEquals(other.hidden)

    override fun hashCode(): Int = 31 * state.hashCode() + hidden.contentHashCode()
}

private class Done(
    val key: Key,
    val result: SectionResult?,
)

/**
 * Cuts [mesh] off the UI thread. A newer input cancels the older computation (newest wins) and nothing half done is
 * ever shown. While a new setting is computed the previous cut of the SAME mesh stays; a new mesh shows uncut.
 */
@Composable
internal fun rememberSectionResult(
    mesh: ColoredMesh?,
    parts: PartTable?,
    frame: SectionFrame?,
    state: SectionState,
    hidden: BooleanArray?,
    compute: SectionComputation = defaultSectionComputation,
): SectionRun {
    val computeNow by rememberUpdatedState(compute)
    var done by remember { mutableStateOf<Done?>(null) }
    val key = if (mesh != null && frame != null && state.active) Key(mesh, parts, state, hidden?.copyOf()) else null
    LaunchedEffect(key) {
        if (key == null) {
            done = null
            return@LaunchedEffect
        }
        if (done?.key == key) return@LaunchedEffect
        val result =
            withContext(Dispatchers.Default) {
                try {
                    computeNow(key.mesh, key.parts, frame!!, key.state, key.hidden) { ensureActive() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(e) { "section view failed" }
                    null
                }
            }
        done = Done(key, result)
    }
    if (key == null) return SectionRun(null, false, mesh)
    val last = done?.takeIf { it.key.mesh === key.mesh && it.key.parts === key.parts }
    val current = done?.key == key
    return SectionRun(last?.result, !current, key.mesh, current && done?.result == null)
}
