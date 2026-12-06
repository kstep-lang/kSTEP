package dev.kstep.geometry.feature.io

import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.feature.ExternalRootFeature
import kotlinx.serialization.json.JsonObject

/**
 * Stores and restores features that live outside `kstep-geometry` (an [ExternalRootFeature] such as a constraint
 * sketch, and its [ExternalGenerationSource]s). The caller passes the codecs in; there is no global registry and no
 * service loader (ADR-0032, ADR-0117).
 *
 * The result of [encodeFeature] / [encodeSource] is wrapped as `{"kind": "<kind>", ...body}`; a body that itself
 * contains a `kind` key is rejected. [decodeFeature] / [decodeSource] receive the body WITHOUT the `kind` key and must
 * read it strictly through the [HistoryValueReader] (unknown fields, wrong types and non-finite numbers are errors).
 * A feature kind and a source kind may share the codec's [kind], because the position in the document says which one
 * is meant.
 */
interface ExternalFeatureCodec {
    /** The discriminator, `^[a-z][a-z0-9-]{0,31}$`; must differ from every built-in kind and from other codecs. */
    val kind: String

    /** The body of [feature], or `null` if this codec does not handle it. */
    fun encodeFeature(feature: ExternalRootFeature): JsonObject?

    /** Rebuilds a feature from [body]; failures are reported through [reader] or as `IllegalArgumentException`. */
    fun decodeFeature(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalRootFeature

    /** The body of [source], or `null` if this codec does not handle it. */
    fun encodeSource(source: ExternalGenerationSource): JsonObject? = null

    /** Rebuilds a source from [body]. */
    fun decodeSource(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalGenerationSource =
        throw FeatureHistoryFormatException(
            FeatureHistoryFormatErrorKind.UNKNOWN_KIND,
            reader.path,
            "codec '$kind' does not define generation sources",
        )
}
