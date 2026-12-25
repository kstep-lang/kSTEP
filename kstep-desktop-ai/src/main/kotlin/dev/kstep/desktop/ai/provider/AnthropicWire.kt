package dev.kstep.desktop.ai.provider

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The part of the Anthropic Messages API that we send and read (ADR-0195). None of these is a data class, so that no
 * generated `toString` ever shows a prompt or an answer.
 */

@Serializable
internal class MessagesRequest(
    val model: String,
    @SerialName("max_tokens") val maxTokens: Int,
    @SerialName("stream") val stream: Boolean = false,
    @SerialName("system") val system: List<TextBlock>,
    @SerialName("messages") val messages: List<WireMessage>,
)

@Serializable
internal class WireMessage(
    @SerialName("role") val role: String,
    @SerialName("content") val content: List<TextBlock>,
)

@Serializable
internal class TextBlock(
    @SerialName("type") val type: String = "text",
    @SerialName("text") val text: String,
)

@Serializable
internal class MessagesResponse(
    @SerialName("type") val type: String,
    @SerialName("role") val role: String,
    @SerialName("content") val content: List<ContentBlock>,
    @SerialName("stop_reason") val stopReason: String? = null,
    @SerialName("usage") val usage: Usage? = null,
)

@Serializable
internal class ContentBlock(
    @SerialName("type") val type: String,
    @SerialName("text") val text: String? = null,
)

@Serializable
internal class Usage(
    @SerialName("output_tokens") val outputTokens: Int? = null,
)
