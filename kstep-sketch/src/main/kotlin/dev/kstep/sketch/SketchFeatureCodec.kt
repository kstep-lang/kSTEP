package dev.kstep.sketch

import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.feature.ExternalRootFeature
import dev.kstep.geometry.feature.io.ExternalFeatureCodec
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind
import dev.kstep.geometry.feature.io.FeatureHistoryFormatException
import dev.kstep.geometry.feature.io.HistoryValueReader
import dev.kstep.geometry.feature.io.HistoryValueWriter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Stores [SketchFeature]s in a feature-history document (`FeatureHistoryFormat`, ADR-0117), "definition by key": a
 * sketch definition is code (a lambda) and cannot be written to a file, so the document holds the key under which the
 * caller registered it, plus label, parameters, operation and `requireFullyConstrained`. On load the caller supplies the
 * SAME definitions under the same keys; the decoded feature then equals the original (the definition is compared by
 * identity), and its parameters stay editable. A document loaded without the right registry fails with
 * `UNREGISTERED_EXTERNAL`.
 *
 * @param definitions the registry, 1..64 printable ASCII characters per key, at most 256 entries; two keys must not
 *   point at the same definition (the key is found by identity).
 */
class SketchFeatureCodec(
    definitions: Map<String, SketchDefinition>,
) : ExternalFeatureCodec {
    private val registry: Map<String, SketchDefinition>

    init {
        require(definitions.size <= MAX_ENTRIES) { "at most $MAX_ENTRIES sketch definitions may be registered" }
        definitions.keys.forEach { key ->
            require(key.isNotEmpty() && key.length <= MAX_NAME && key.all { it.code in 0x20..0x7E }) {
                "a registry key must be 1..$MAX_NAME printable ASCII characters"
            }
        }
        val values = definitions.values.toList()
        require(values.indices.none { i -> values.indices.any { j -> j > i && values[i] === values[j] } }) {
            "two registry keys point at the same sketch definition"
        }
        registry = definitions.toMap()
    }

    override val kind: String = "sketch"

    override fun encodeFeature(feature: ExternalRootFeature): JsonObject? {
        if (feature !is SketchFeature) return null
        val key =
            registry.entries.firstOrNull { it.value === feature.definition }?.key
                ?: throw FeatureHistoryFormatException(
                    FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL,
                    "",
                    "the definition of sketch '${feature.label}' is not in the registry",
                )
        return buildJsonObject {
            put("definition", key)
            put("label", feature.label)
            put("requireFullyConstrained", feature.requireFullyConstrained)
            put(
                "parameters",
                buildJsonObject {
                    feature.parameters.toSortedMap().forEach { (name, value) ->
                        // JsonGuard rejects escapes in object keys, so a name needing one could be saved but never loaded.
                        if ('"' in name || '\\' in name) {
                            throw FeatureHistoryFormatException(
                                FeatureHistoryFormatErrorKind.INVALID_VALUE,
                                "/parameters",
                                "a parameter name must not contain '\"' or '\\' (it could not be loaded again)",
                            )
                        }
                        put(name, HistoryValueWriter.number(value))
                    }
                },
            )
            put("operation", encodeOperation(feature.operation))
        }
    }

    private fun encodeOperation(op: SketchOperation): JsonObject =
        when (op) {
            is SketchOperation.Extrude ->
                buildJsonObject {
                    put("kind", "extrude")
                    put("height", HistoryValueWriter.number(op.height))
                }
            is SketchOperation.Revolve ->
                buildJsonObject {
                    put("kind", "revolve")
                    put("angleDegrees", HistoryValueWriter.number(op.angleDegrees))
                    put("axis", HistoryValueWriter.revolveAxis(op.axis))
                }
            is SketchOperation.Sweep ->
                buildJsonObject {
                    put("kind", "sweep")
                    put("path", HistoryValueWriter.sweepPath(op.path))
                }
        }

    override fun decodeFeature(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalRootFeature {
        reader.requireOnlyKeys(body, "definition", "label", "requireFullyConstrained", "parameters", "operation")
        val key = reader.string(body, "definition")
        val definition =
            registry[key]
                ?: reader.fail(
                    FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL,
                    "no sketch definition is registered under the key '${key.filter { it.code in 0x20..0x7E }.take(
                        64,
                    )}'",
                    "definition",
                )
        val label = reader.string(body, "label")
        val constrained = reader.boolean(body, "requireFullyConstrained")
        val parametersObject = reader.obj(body, "parameters")
        val parametersReader = reader.at("parameters")
        val parameters = parametersObject.keys.associateWith { parametersReader.double(parametersObject, it) }
        val operation = decodeOperation(reader.obj(body, "operation"), reader.at("operation"))
        // SketchFeature's own checks (64 parameters, ASCII names and label) throw SketchException, an IllegalArgumentException.
        return SketchFeature(parameters, operation, constrained, label, definition)
    }

    private fun decodeOperation(
        o: JsonObject,
        r: HistoryValueReader,
    ): SketchOperation =
        when (val k = r.string(o, "kind")) {
            "extrude" -> {
                r.requireOnlyKeys(o, "height")
                SketchOperation.Extrude(r.double(o, "height"))
            }
            "revolve" -> {
                r.requireOnlyKeys(o, "angleDegrees", "axis")
                SketchOperation.Revolve(r.double(o, "angleDegrees"), r.revolveAxis(o, "axis"))
            }
            "sweep" -> {
                r.requireOnlyKeys(o, "path")
                SketchOperation.Sweep(r.sweepPath(o, "path"))
            }
            else ->
                r.fail(
                    FeatureHistoryFormatErrorKind.UNKNOWN_KIND,
                    "unknown sketch operation '${k.take(32)}'",
                    "kind",
                )
        }

    override fun encodeSource(source: ExternalGenerationSource): JsonObject? =
        when (source) {
            is SketchCorner ->
                buildJsonObject {
                    put("source", "corner")
                    put("pointName", checkedName(source.pointName))
                }
            is SketchEdgeOf ->
                buildJsonObject {
                    put("source", "edge-of")
                    put("fromName", checkedName(source.fromName))
                    put("toName", checkedName(source.toName))
                }
            else -> null
        }

    override fun decodeSource(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalGenerationSource =
        when (val s = reader.string(body, "source")) {
            "corner" -> {
                reader.requireOnlyKeys(body, "source", "pointName")
                SketchCorner(readName(body, reader, "pointName"))
            }
            "edge-of" -> {
                reader.requireOnlyKeys(body, "source", "fromName", "toName")
                SketchEdgeOf(readName(body, reader, "fromName"), readName(body, reader, "toName"))
            }
            else ->
                reader.fail(
                    FeatureHistoryFormatErrorKind.UNKNOWN_KIND,
                    "unknown sketch source '${s.take(32)}'",
                    "source",
                )
        }

    private fun readName(
        body: JsonObject,
        reader: HistoryValueReader,
        key: String,
    ): String {
        val name = reader.string(body, key)
        if (!validName(name)) {
            reader.fail(
                FeatureHistoryFormatErrorKind.INVALID_VALUE,
                "a point name must be 1..$MAX_NAME printable ASCII characters",
                key,
            )
        }
        return name
    }

    private fun checkedName(name: String): String {
        if (!validName(name)) {
            throw FeatureHistoryFormatException(
                FeatureHistoryFormatErrorKind.INVALID_VALUE,
                "",
                "a point name must be 1..$MAX_NAME printable ASCII characters",
            )
        }
        return name
    }

    private fun validName(name: String) =
        name.isNotEmpty() && name.length <= MAX_NAME && name.all { it.code in 0x20..0x7E }

    private companion object {
        const val MAX_NAME = 64
        const val MAX_ENTRIES = 256
    }
}
