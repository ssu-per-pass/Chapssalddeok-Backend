package moe.misakachan.chapssalddeok.data.ai

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.header
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.domain.ai.ProviderException
import moe.misakachan.chapssalddeok.domain.ai.SttProvider
import moe.misakachan.chapssalddeok.domain.ai.SttResult

/** Groq `/audio/transcriptions` (Whisper). 한국어 고정, 결정적 출력(temperature 0). */
class GroqWhisperStt(
    private val client: HttpClient,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String = "whisper-large-v3-turbo",
    private val limiter: ProviderRateLimiter = ProviderRateLimiter(),
    private val maxRetries: Int = 2,
) : SttProvider {
    override val name = "groq-stt"

    @Serializable
    private data class Response(val text: String = "")

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }

    override suspend fun transcribe(wav: ByteArray, hint: String?): SttResult {
        val text = callProvider(name, limiter, maxRetries) {
            client.submitFormWithBinaryData(
                url = "${baseUrl.trimEnd('/')}/audio/transcriptions",
                formData = formData {
                    append("model", model)
                    append("language", "ko")
                    append("response_format", "json")
                    append("temperature", "0")
                    // 힌트는 전사 문체를 유도한다. 길이 제한이 있어 앞부분만 보낸다.
                    hint?.takeIf { it.isNotBlank() }?.let { append("prompt", it.take(400)) }
                    append("file", wav, Headers.build {
                        append(HttpHeaders.ContentType, "audio/wav")
                        append(HttpHeaders.ContentDisposition, "filename=\"answer.wav\"")
                    })
                },
            ) { header(HttpHeaders.Authorization, "Bearer $apiKey") }
        }
        val parsed = try {
            json.decodeFromString<Response>(text)
        } catch (e: Exception) {
            throw ProviderException("$name returned an unreadable response", e)
        }
        return SttResult(parsed.text.trim(), name)
    }
}
