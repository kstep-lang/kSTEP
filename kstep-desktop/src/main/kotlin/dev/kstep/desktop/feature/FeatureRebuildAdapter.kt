package dev.kstep.desktop.feature

import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs an explicit rebuild of a stored history on a background dispatcher (ADR-0118). This is the first native OCCT
 * call of the desktop process and happens only on a click; the result is closed at once (`use`), only the verdict is
 * kept. A rebuild is all or nothing, so the rows before a failure are "consistent with" it, not checked one by one.
 */
suspend fun rebuildOutcome(sequence: FeatureSequence): RebuildOutcome {
    if (sequence.features.isEmpty()) return RebuildOutcome.Success
    return withContext(Dispatchers.Default) {
        try {
            FeatureRebuilder.rebuild(sequence).use { RebuildOutcome.Success }
        } catch (e: FeatureRebuildException) {
            RebuildOutcome.Failed(e.featureIndex, FeatureText.clean((e.cause?.message ?: e.message).orEmpty()))
        } catch (e: OcctUnavailableException) {
            RebuildOutcome.Unavailable(FeatureText.clean(e.message.orEmpty()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            RebuildOutcome.Failed(-1, FeatureText.clean(e.message.orEmpty()))
        } catch (e: LinkageError) {
            RebuildOutcome.Unavailable(FeatureText.clean(e.message.orEmpty()))
        } catch (e: RuntimeException) {
            RebuildOutcome.Failed(-1, FeatureText.clean(e.message ?: e::class.simpleName.orEmpty()))
        }
    }
}
