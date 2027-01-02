package com.aether.app.engineeringlab.eval

import com.aether.app.core.ChatMessage
import com.aether.app.core.Role
import com.aether.app.data.ProviderRepository
import com.aether.app.llm.ProviderFactory
import com.aether.app.llm.RequestOptions
import com.aether.app.llm.StreamEvent
import com.aether.app.llm.effectiveApiKey
import kotlinx.coroutines.flow.first

/**
 * Calls a configured provider once per benchmark task, through the app's own provider stack.
 *
 * It reuses `ProviderFactory` and the saved credentials, so the lab measures the same connection the
 * chat uses: same base URL, same protocol, same key rotation, same proxy. Nothing about the API key
 * is logged or returned; a failure carries the provider's own error text, which the provider layer
 * already redacts.
 */
class ProviderModelCaller(private val providers: ProviderRepository) : ModelCaller {

    override suspend fun call(model: ModelTarget, prompt: String): CallOutcome {
        val config = providers.providers.first().firstOrNull { it.id == model.providerId }
            ?: return CallOutcome(ok = false, error = "Provider ${model.providerId} is not configured")
        val apiKey = config.effectiveApiKey(providers.apiKey(config.id))
        val started = System.currentTimeMillis()
        val text = StringBuilder()
        var inputTokens: Int? = null
        var outputTokens: Int? = null
        var failure: String? = null

        try {
            ProviderFactory.create(config).streamChat(
                config = config,
                apiKey = apiKey,
                systemPrompt = SYSTEM_PROMPT,
                messages = listOf(ChatMessage(role = Role.USER, text = prompt)),
                tools = emptyList(),
                options = RequestOptions(maxOutputTokens = MAX_OUTPUT_TOKENS),
            ).collect { event ->
                when (event) {
                    is StreamEvent.TextDelta -> text.append(event.text)
                    is StreamEvent.Usage -> {
                        inputTokens = event.inputTokens
                        outputTokens = event.outputTokens
                    }
                    is StreamEvent.Failure -> failure = event.message
                    else -> Unit
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Cancelling the page cancels the request: rethrow so the collector stops and the
            // provider's own callbackFlow cancels the HTTP call.
            throw cancelled
        } catch (error: Exception) {
            failure = error.message ?: error.javaClass.simpleName
        }

        return CallOutcome(
            ok = failure == null && text.isNotBlank(),
            text = text.toString(),
            latencyMs = System.currentTimeMillis() - started,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            error = failure ?: if (text.isBlank()) "The provider returned no text." else null,
        )
    }

    private companion object {
        const val SYSTEM_PROMPT =
            "You are being benchmarked. Answer with code only, no explanation, no markdown fences."
        const val MAX_OUTPUT_TOKENS = 1_500
    }
}
