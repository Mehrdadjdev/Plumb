package dev.plumb.app.platform.ai

import android.util.Log
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.MessageCreateParams
import dev.plumb.app.ui.plumb.ClaudeCommands
import dev.plumb.app.ui.plumb.Interpretation
import dev.plumb.app.ui.plumb.PlumbUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/** Turns free speech into app commands. */
interface CommandInterpreter {
    val available: Boolean
    suspend fun interpret(state: PlumbUiState, heard: String): Interpretation
}

object NoInterpreter : CommandInterpreter {
    override val available = false
    override suspend fun interpret(state: PlumbUiState, heard: String) = Interpretation(emptyList(), null, "not configured")
}

/**
 * Claude via the Anthropic Java SDK. One stateless request per utterance: the system prompt, a
 * short picture of the app, and one strict tool whose input is a list of allowed commands.
 * Server-side fallbacks are on so a refused request is retried on another model instead of
 * failing. Only the utterance and that summary are sent: no images, room geometry or location.
 */
class ClaudeInterpreter(apiKey: String, private val model: String) : CommandInterpreter {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofSeconds(TIMEOUT_S))
        .maxRetries(1)
        .build()

    override val available = true

    override suspend fun interpret(state: PlumbUiState, heard: String): Interpretation = withContext(Dispatchers.IO) {
        val tool = BetaTool.builder()
            .name(ClaudeCommands.TOOL_NAME)
            .description("Run Plumb commands for the user and give a short reply.")
            .inputSchema(
                BetaTool.InputSchema.builder()
                    .properties(JsonValue.from(ClaudeCommands.inputSchema(state)["properties"]))
                    .required(listOf("commands", "reply"))
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                    .build(),
            )
            .strict(true)
            .build()
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .system(ClaudeCommands.SYSTEM_PROMPT)
            .addTool(tool)
            // Short commands: low effort keeps the wait short.
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .fallbacksDefault()
            .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
            .addUserMessage(ClaudeCommands.context(state, heard))
            .build()
        try {
            val response = client.beta().messages().create(params)
            val stop = response.stopReason().orElse(null)
            val text = response.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString(" ").trim().ifBlank { null }
            when (stop) {
                BetaStopReason.TOOL_USE -> {
                    val use = response.content().firstNotNullOfOrNull { it.toolUse().orElse(null) }
                        ?.takeIf { it.name() == ClaudeCommands.TOOL_NAME }
                    val input = use?._input()?.convert(Map::class.java) as? Map<*, *>
                    val commands = (input?.get("commands") as? List<*>)?.mapNotNull { it as? String }.orEmpty()
                    val reply = (input?.get("reply") as? String)?.ifBlank { null } ?: text
                    Log.i(TAG, "claude: \"$heard\" -> $commands")
                    Interpretation(commands, reply)
                }
                BetaStopReason.REFUSAL -> Interpretation(emptyList(), "I can't help with that one.")
                // Schema check failed or no tool call: run nothing, show any text.
                else -> Interpretation(emptyList(), text)
            }
        } catch (e: AnthropicServiceException) {
            Log.w(TAG, "claude: service error ${e.statusCode()}", e)
            val why = when (e.statusCode()) {
                401, 403 -> "the API key was rejected"
                429 -> "too many requests, try again in a moment"
                529, 503 -> "Claude is busy, try again in a moment"
                else -> "service error ${e.statusCode()}"
            }
            Interpretation(emptyList(), null, why)
        } catch (e: Exception) {
            Log.w(TAG, "claude: ${e.javaClass.simpleName}", e)
            Interpretation(emptyList(), null, "no connection")
        }
    }

    companion object {
        private const val TAG = "Plumb"
        private const val MAX_TOKENS = 4000L
        private const val TIMEOUT_S = 30L
    }
}
