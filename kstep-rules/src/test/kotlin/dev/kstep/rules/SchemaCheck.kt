package dev.kstep.rules

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal

/**
 * A small evaluator for exactly the keywords the schema uses (no schema library is a dependency). An unknown
 * keyword is a failure, so the schema cannot grow past what is tested.
 */
internal class SchemaCheck(
    private val root: JsonObject,
) {
    private val annotations = setOf("\$schema", "title", "description", "\$defs")

    fun errors(
        value: JsonElement,
        schema: JsonObject = root,
        at: String = "",
    ): List<String> {
        val out = ArrayList<String>()
        for ((keyword, rule) in schema) {
            when (keyword) {
                in annotations, "then", "else" -> Unit
                "\$ref" -> {
                    val name = rule.jsonPrimitive.content.removePrefix("#/\$defs/")
                    out +=
                        errors(
                            value,
                            root
                                .getValue("\$defs")
                                .jsonObject
                                .getValue(name)
                                .jsonObject,
                            at,
                        )
                }
                "type" -> if (!hasType(value, rule.jsonPrimitive.content)) out += "$at type"
                "properties" ->
                    if (value is JsonObject) {
                        for ((key, sub) in rule.jsonObject) {
                            value[key]?.let { out += errors(it, sub.jsonObject, "$at/$key") }
                        }
                    }
                "required" ->
                    if (value is JsonObject) {
                        rule.jsonArray.map { it.jsonPrimitive.content }.filter { it !in value }.forEach {
                            out += "$at required $it"
                        }
                    }
                "additionalProperties" ->
                    if (value is JsonObject) {
                        val known = schema["properties"]?.jsonObject?.keys.orEmpty()
                        for ((key, element) in value) {
                            if (key in known) continue
                            if (rule is JsonObject) {
                                out += errors(element, rule, "$at/$key")
                            } else if (rule.jsonPrimitive.content == "false") {
                                out += "$at additionalProperties $key"
                            }
                        }
                    }
                "items" ->
                    if (value is JsonArray) {
                        value.forEachIndexed { i, e -> out += errors(e, rule.jsonObject, "$at/$i") }
                    }
                "contains" ->
                    if (value is JsonArray && value.none { errors(it, rule.jsonObject, at).isEmpty() }) {
                        out += "$at contains"
                    }
                "enum" -> if (value !in rule.jsonArray) out += "$at enum"
                "const" -> if (value != rule) out += "$at const"
                "pattern" ->
                    if (isString(value) && !Regex(rule.jsonPrimitive.content).containsMatchIn(string(value))) {
                        out += "$at pattern"
                    }
                "minLength" -> if (isString(value) && length(value) < number(rule)) out += "$at minLength"
                "maxLength" -> if (isString(value) && length(value) > number(rule)) out += "$at maxLength"
                "minimum" ->
                    if (hasType(value, "number") &&
                        BigDecimal((value as JsonPrimitive).content) < BigDecimal(number(rule))
                    ) {
                        out += "$at minimum"
                    }
                "minItems" -> if (value is JsonArray && value.size < number(rule)) out += "$at minItems"
                "maxItems" -> if (value is JsonArray && value.size > number(rule)) out += "$at maxItems"
                "allOf" -> rule.jsonArray.forEach { out += errors(value, it.jsonObject, at) }
                "anyOf" -> if (rule.jsonArray.none { errors(value, it.jsonObject, at).isEmpty() }) out += "$at anyOf"
                "not" -> if (errors(value, rule.jsonObject, at).isEmpty()) out += "$at not"
                "if" -> {
                    val branch = if (errors(value, rule.jsonObject, at).isEmpty()) "then" else "else"
                    schema[branch]?.let { out += errors(value, it.jsonObject, at) }
                }
                else -> error("unknown schema keyword $keyword")
            }
        }
        return out
    }

    private fun isString(value: JsonElement) = value is JsonPrimitive && value !is JsonNull && value.isString

    private fun string(value: JsonElement) = (value as JsonPrimitive).content

    private fun length(value: JsonElement) = string(value).let { it.codePointCount(0, it.length) }

    private fun number(rule: JsonElement) = rule.jsonPrimitive.content.toInt()

    private fun hasType(
        value: JsonElement,
        type: String,
    ): Boolean {
        val literal =
            if (value is JsonPrimitive && value !is JsonNull && !value.isString) value.content else null
        return when (type) {
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> isString(value)
            "boolean" -> literal == "true" || literal == "false"
            "number" -> literal?.toBigDecimalOrNull() != null
            "integer" -> literal?.toBigDecimalOrNull()?.let { it.stripTrailingZeros().scale() <= 0 } == true
            else -> error("unknown type $type")
        }
    }
}
