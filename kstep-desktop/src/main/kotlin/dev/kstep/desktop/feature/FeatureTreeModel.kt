package dev.kstep.desktop.feature

import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind
import dev.kstep.geometry.feature.io.FeatureHistoryFormatException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.Path

/** A loaded history: what the panel shows and the sequence a later rebuild needs. [sequence] is `null` on failure. */
data class FeatureLoad(
    val state: FeatureTreeState,
    val sequence: FeatureSequence?,
)

/**
 * The pure logic of the Features panel (ADR-0118): reads a stored feature history (ADR-0117) and turns it into rows,
 * maps a rebuild outcome onto row statuses and words the footer. No Compose, no AWT, no native call.
 */
object FeatureTreeModel {
    /** A file larger than this is refused without reading it (4 characters of UTF-8 at most per character). */
    private const val MAX_FILE_BYTES: Long = FeatureHistoryFormat.MAX_DOCUMENT_CHARS.toLong() * 4

    private const val READ_ERROR = "Could not read the file."

    fun load(
        fileName: String,
        text: String,
    ): FeatureTreeState = loadWithSequence(fileName, text).state

    fun loadWithSequence(
        fileName: String,
        text: String,
    ): FeatureLoad {
        val name = FeatureText.clean(fileName, 120)
        val sequence =
            try {
                FeatureHistoryFormat.decode(text)
            } catch (e: FeatureHistoryFormatException) {
                return FeatureLoad(failure(name, e), null)
            }
        var structureError: String? = null
        try {
            FeatureRebuilder.validateStructure(sequence)
        } catch (e: IllegalArgumentException) {
            structureError = FeatureText.clean(e.message.orEmpty())
        }
        val rows =
            sequence.features.mapIndexed { index, feature ->
                val references = FeatureParameterText.references(feature)
                FeatureRow(
                    index = index,
                    ordinal = (index + 1).toString(),
                    kind = FeatureParameterText.kind(feature),
                    parameters =
                        FeatureParameterText.text(feature, full = false) + FeatureText.referenceSuffix(references),
                    references = references,
                    status = FeatureRowStatus.NOT_CHECKED,
                    message = null,
                    detail = FeatureParameterText.text(feature, full = true) + FeatureText.referenceSuffix(references),
                )
            }
        return FeatureLoad(
            FeatureTreeState.Loaded(name, rows, rebuilt = false, structureError = structureError),
            sequence,
        )
    }

    fun loadFile(path: Path): FeatureTreeState = loadFileWithSequence(path).state

    fun loadFileWithSequence(path: Path): FeatureLoad {
        val name = FeatureText.clean(path.fileName?.toString().orEmpty(), 120)
        val bytes =
            try {
                if (!Files.isRegularFile(path)) return readFailure(name, "not a regular file")
                if (Files.size(path) > MAX_FILE_BYTES) return FeatureLoad(tooLarge(name), null)
                Files.newInputStream(path).use { it.readNBytes(MAX_FILE_BYTES.toInt() + 1) }
            } catch (e: IOException) {
                return readFailure(name, e.message.orEmpty())
            } catch (e: SecurityException) {
                return readFailure(name, e.message.orEmpty())
            }
        if (bytes.size > MAX_FILE_BYTES) return FeatureLoad(tooLarge(name), null)
        val text =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (e: CharacterCodingException) {
                return readFailure(name, "the file is not UTF-8 text")
            }
        return loadWithSequence(name, text)
    }

    /** Maps an explicit rebuild onto the rows; [RebuildOutcome.Unavailable] leaves the rows alone. */
    fun withRebuild(
        state: FeatureTreeState,
        outcome: RebuildOutcome,
    ): FeatureTreeState {
        if (state !is FeatureTreeState.Loaded) return state
        return when (outcome) {
            RebuildOutcome.Success ->
                state.copy(
                    rows = state.rows.map { it.copy(status = FeatureRowStatus.OK, message = null) },
                    rebuilt = true,
                )
            is RebuildOutcome.Failed -> {
                if (state.rows.isEmpty()) return state
                val failedAt = outcome.featureIndex.coerceIn(0, state.rows.size - 1)
                val message = FeatureText.clean(outcome.message)
                state.copy(
                    rows =
                        state.rows.mapIndexed { i, row ->
                            when {
                                i < failedAt -> row.copy(status = FeatureRowStatus.OK, message = null)
                                i == failedAt -> row.copy(status = FeatureRowStatus.FAILED, message = message)
                                else -> row.copy(status = FeatureRowStatus.NOT_REACHED, message = null)
                            }
                        },
                    rebuilt = true,
                )
            }
            is RebuildOutcome.Unavailable -> state
        }
    }

    /** The footer line. "all ok" means the rebuild ran to the end; "failed at #k" names the first failing feature. */
    fun footer(state: FeatureTreeState.Loaded): String {
        val n = state.rows.size
        if (n == 0) return "No features"
        val count = if (n == 1) "1 feature" else "$n features"
        val failed = state.rows.firstOrNull { it.status == FeatureRowStatus.FAILED }
        return when {
            failed != null -> "$count · failed at #${failed.index + 1}"
            state.rebuilt -> "$count · all ok"
            else -> "$count · not rebuilt"
        }
    }

    /** The notice shown for an unavailable rebuild; the rows stay untouched. */
    fun unavailableNotice(outcome: RebuildOutcome.Unavailable): String =
        "Geometry kernel not available" +
            FeatureText.clean(outcome.reason).let { if (it.isEmpty()) "" else ": $it" }

    private fun tooLarge(name: String) =
        FeatureTreeState.LoadFailed(name, "The file is too large to open.", "kind=TOO_LARGE")

    private fun readFailure(
        name: String,
        detail: String,
    ): FeatureLoad = FeatureLoad(FeatureTreeState.LoadFailed(name, READ_ERROR, FeatureText.clean(detail, 200)), null)

    private fun failure(
        name: String,
        e: FeatureHistoryFormatException,
    ): FeatureTreeState.LoadFailed {
        val headline =
            when (e.kind) {
                FeatureHistoryFormatErrorKind.TOO_LARGE -> "The file is too large to open."
                FeatureHistoryFormatErrorKind.MALFORMED_JSON -> "The file is not valid JSON."
                FeatureHistoryFormatErrorKind.UNSUPPORTED_FORMAT -> "This is not a kSTEP feature history."
                FeatureHistoryFormatErrorKind.UNSUPPORTED_VERSION -> "This feature history version is not supported."
                FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL ->
                    "This history contains sketch or external features, which this version cannot show."
                else -> "The feature history is invalid."
            }
        val detail = "kind=${e.kind} path=${e.path}\n${FeatureText.clean(e.message.orEmpty())}"
        return FeatureTreeState.LoadFailed(name, headline, detail)
    }
}
