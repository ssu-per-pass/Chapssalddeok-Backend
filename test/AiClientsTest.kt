package moe.misakachan.chapssalddeok

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import moe.misakachan.chapssalddeok.data.ai.GroqWhisperStt
import moe.misakachan.chapssalddeok.data.ai.OpenAiCompatibleLlm
import moe.misakachan.chapssalddeok.domain.ai.ChatMessage
import moe.misakachan.chapssalddeok.domain.ai.ProviderException
import moe.misakachan.chapssalddeok.domain.ai.ProviderRateLimitedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

private fun chatBody(content: String, tokens: Int = 42) =
    """{"choices":[{"message":{"role":"assistant","content":${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), content)}}}],"usage":{"total_tokens":$tokens}}"""

class AiClientsTest {
    private fun llm(engine: MockEngine, retries: Int = 2) =
        OpenAiCompatibleLlm("exaone", HttpClient(engine), "https://api.example.test/v1/", "secret-key", "k-model", maxRetries = retries)

    @Test
    fun `sends an OpenAI style request and parses text and usage`() = runBlocking<Unit> {
        var seen: HttpRequestData? = null
        var body = ""
        val engine = MockEngine { request ->
            seen = request
            body = request.body.toByteArray().decodeToString()
            respond(chatBody("안녕하세요"), HttpStatusCode.OK, jsonHeaders)
        }
        val result = llm(engine).chat(listOf(ChatMessage.system("sys"), ChatMessage.user("질문")), 200)
        assertEquals("안녕하세요", result.text)
        assertEquals(42, result.totalTokens)
        assertEquals("https://api.example.test/v1/chat/completions", seen!!.url.toString())
        assertEquals("Bearer secret-key", seen!!.headers[HttpHeaders.Authorization])
        assertTrue("\"model\":\"k-model\"" in body && "\"max_tokens\":200" in body && "\"role\":\"system\"" in body, body)
    }

    @Test
    fun `strips think blocks from reasoning models`() = runBlocking<Unit> {
        val engine = MockEngine { respond(chatBody("<think>생각 중\n...</think>\n최종 답"), HttpStatusCode.OK, jsonHeaders) }
        assertEquals("최종 답", llm(engine).chat(listOf(ChatMessage.user("q")), 10).text)
    }

    @Test
    fun `retries on 429 honoring retry-after then succeeds`() = runBlocking<Unit> {
        var calls = 0
        val engine = MockEngine {
            calls++
            if (calls == 1) respond("", HttpStatusCode.TooManyRequests, headersOf("retry-after", "0"))
            else respond(chatBody("ok"), HttpStatusCode.OK, jsonHeaders)
        }
        assertEquals("ok", llm(engine).chat(listOf(ChatMessage.user("q")), 10).text)
        assertEquals(2, calls)
    }

    @Test
    fun `gives up with a rate limit error after the retries`() = runBlocking<Unit> {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond("", HttpStatusCode.TooManyRequests, headersOf("retry-after-ms", "0"))
        }
        assertFailsWith<ProviderRateLimitedException> { llm(engine, retries = 2).chat(listOf(ChatMessage.user("q")), 10) }
        assertEquals(3, calls)
    }

    @Test
    fun `maps server errors and bad bodies without leaking the response`() = runBlocking<Unit> {
        val failure = assertFailsWith<ProviderException> {
            llm(MockEngine { respond("secret internal detail", HttpStatusCode.InternalServerError) }).chat(listOf(ChatMessage.user("q")), 10)
        }
        assertFalse("secret internal detail" in failure.message.orEmpty())
        assertFailsWith<ProviderException> {
            llm(MockEngine { respond("not json", HttpStatusCode.OK, jsonHeaders) }).chat(listOf(ChatMessage.user("q")), 10)
        }
        assertFailsWith<ProviderException> {
            llm(MockEngine { respond("""{"choices":[]}""", HttpStatusCode.OK, jsonHeaders) }).chat(listOf(ChatMessage.user("q")), 10)
        }
        assertFailsWith<ProviderException> {
            llm(MockEngine { respond("", HttpStatusCode.Unauthorized) }).chat(listOf(ChatMessage.user("q")), 10)
        }
    }

    @Test
    fun `whisper posts multipart audio with korean settings`() = runBlocking<Unit> {
        var seen: HttpRequestData? = null
        var body = ""
        val engine = MockEngine { request ->
            seen = request
            body = request.body.toByteArray().decodeToString(throwOnInvalidSequence = false)
            respond("""{"text":" 어 저는 개발자입니다 "}""", HttpStatusCode.OK, jsonHeaders)
        }
        val stt = GroqWhisperStt(HttpClient(engine), "https://api.example.test/openai/v1", "stt-key")
        val result = stt.transcribe(ByteArray(64) { 1 }, "어, 음, 그러니까")
        assertEquals("어 저는 개발자입니다", result.text)
        assertEquals("https://api.example.test/openai/v1/audio/transcriptions", seen!!.url.toString())
        assertEquals("Bearer stt-key", seen!!.headers[HttpHeaders.Authorization])
        assertTrue(seen!!.body.contentType.toString().startsWith("multipart/form-data"))
        assertTrue("whisper-large-v3-turbo" in body && "name=\"language\"" in body && "ko" in body && "filename=\"answer.wav\"" in body, body)
        assertTrue("name=\"prompt\"" in body)
    }

    @Test
    fun `whisper maps failures to provider errors`() = runBlocking<Unit> {
        val stt = GroqWhisperStt(HttpClient(MockEngine { respond("", HttpStatusCode.BadGateway) }), "https://x.test/v1", "k")
        assertFailsWith<ProviderException> { stt.transcribe(ByteArray(4), null) }
    }
}
