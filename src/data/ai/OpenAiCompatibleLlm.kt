package moe.misakachan.chapssalddeok.data.ai

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.domain.ai.ChatMessage
import moe.misakachan.chapssalddeok.domain.ai.LlmProvider
import moe.misakachan.chapssalddeok.domain.ai.LlmResult
import moe.misakachan.chapssalddeok.domain.ai.ProviderException

/** Groq와 EXAONE이 함께 쓰는 OpenAI 호환 `/chat/completions` 클라이언트. */
class OpenAiCompatibleLlm(
    override val name: String,
    private val client: HttpClient,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val limiter: ProviderRateLimiter = ProviderRateLimiter(),
    private val maxRetries: Int = 2,
) : LlmProvider {

    @Serializable
    private data class Message(val role: String, val content: String)

    @Serializable
    private data class Request(val model: String, val messages: List<Message>, val max_tokens: Int, val temperature: Double)

    @Serializable
    private data class Choice(val message: Message? = null)

    @Serializable
    private data class Usage(val total_tokens: Int = 0)

    @Serializable
    private data class Response(val choices: List<Choice> = emptyList(), val usage: Usage? = null)

    override suspend fun chat(messages: List<ChatMessage>, maxTokens: Int): LlmResult {
        val body = json.encodeToString(Request(model, messages.map { Message(it.role, it.content) }, maxTokens, 0.7))
        val text = callProvider(name, limiter, maxRetries) {
            client.post("${baseUrl.trimEnd('/')}/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $apiKey")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        val parsed = try {
            json.decodeFromString<Response>(text)
        } catch (e: Exception) {
            throw ProviderException("$name returned an unreadable response", e)
        }
        val content = parsed.choices.firstOrNull()?.message?.content?.let(::stripThinking)?.trim()
        if (content.isNullOrEmpty()) throw ProviderException("$name returned an empty answer")
        return LlmResult(content, parsed.usage?.total_tokens ?: 0, name)
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val thinking = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

        /** 추론 모델이 본문에 섞어 보내는 `<think>` 블록을 제거한다. */
        fun stripThinking(text: String) = text.replace(thinking, "")
    }
}
