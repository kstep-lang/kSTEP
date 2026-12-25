package dev.kstep.desktop.ai.provider

import dev.kstep.desktop.ai.keys.Secret
import dev.kstep.desktop.ai.llm.FailureKind
import dev.kstep.desktop.ai.llm.LlmClient
import dev.kstep.desktop.ai.llm.LlmMessage
import dev.kstep.desktop.ai.llm.LlmReply
import dev.kstep.desktop.ai.llm.LlmRequest
import dev.kstep.desktop.ai.repair.AiLimits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import java.time.Duration

/**
 * [LlmClient] for the Anthropic Messages API on our own guarded transport (ADR-0195, replaces the client of ADR-0056).
 * One call, no tools, no streaming. The answer is untrusted: only `text`, `thinking` and `redacted_thinking` blocks are
 * accepted and only the text blocks are used. Every exception becomes a [LlmReply.Failed] by kind; `e.message` and
 * `e.cause` are never used.
 */
class AnthropicMessagesClient(
    private val model: AiModel,
    private val key: Secret,
    private val transport: HttpTransport,
    private val limits: AiLimits,
) : LlmClient {
    override fun toString(): String = "AnthropicMessagesClient(${AiProvider.ANTHROPIC.host})"

    override suspend fun complete(request: LlmRequest): LlmReply =
        try {
            val body = JSON.encodeToString(MessagesRequest.serializer(), wireRequest(request))
            val uri = EndpointGuard.resolve(AiProvider.ANTHROPIC, PATH)
            val headers =
                mapOf(
                    "x-api-key" to key.reveal(),
                    "anthropic-version" to API_VERSION,
                    "content-type" to "application/json",
                )
            val timeout = Duration.ofMillis(limits.perCallMillis)
            val response =
                runInterruptible(Dispatchers.IO) {
                    transport.send(uri, headers, body, timeout, limits.maxResponseBytes)
                }
            reply(response)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiTransportException) {
            LlmReply.Failed(e.kind, e.httpStatus)
        } catch (_: Exception) {
            LlmReply.Failed(FailureKind.PROVIDER_ERROR)
        }

    private fun wireRequest(request: LlmRequest) =
        MessagesRequest(
            model = model.apiId,
            maxTokens = request.maxOutputTokens,
            system = listOf(TextBlock(text = request.system)),
            messages =
                request.messages.map {
                    val role =
                        when (it.role) {
                            LlmMessage.Role.USER -> "user"
                            LlmMessage.Role.ASSISTANT -> "assistant"
                        }
                    WireMessage(role, listOf(TextBlock(text = it.text)))
                },
        )

    private fun reply(response: TransportResponse): LlmReply {
        val status = response.status
        when (status) {
            in 200..299 -> Unit
            401, 403 -> return LlmReply.Failed(FailureKind.KEY_REJECTED, status)
            429 -> return LlmReply.Failed(FailureKind.RATE_LIMITED, status)
            else -> return LlmReply.Failed(FailureKind.PROVIDER_ERROR, status)
        }
        val malformed = LlmReply.Failed(FailureKind.MALFORMED, status)
        val message =
            try {
                val json = response.body.decodeToString(throwOnInvalidSequence = true)
                JSON.decodeFromString(MessagesResponse.serializer(), json)
            } catch (_: Exception) {
                return malformed
            }
        val accepted =
            message.type == "message" &&
                message.role == "assistant" &&
                message.stopReason != "tool_use" &&
                message.content.all { it.type in BLOCK_TYPES && (it.type != "text" || it.text != null) }
        if (!accepted) return malformed
        val text = message.content.filter { it.type == "text" }.joinToString("\n") { it.text.orEmpty() }
        if (text.isBlank()) return LlmReply.Failed(FailureKind.MALFORMED)
        return LlmReply.Text(text, message.usage?.outputTokens?.takeIf { it >= 0 })
    }

    internal companion object {
        const val API_VERSION = "2026-10-21"
        const val PATH = "v1/messages"
        private val BLOCK_TYPES = setOf("text", "thinking", "redacted_thinking")
        private val JSON =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = false
            }
    }
}
