package moe.misakachan.chapssalddeok.data.ai

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.engine.cio.CIO
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import moe.misakachan.chapssalddeok.domain.ai.ProviderException
import moe.misakachan.chapssalddeok.domain.ai.ProviderRateLimitedException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** 외부 AI 호출용 클라이언트. 무료 플랜 응답이 느릴 수 있어 타임아웃을 둔다. */
fun aiHttpClient(requestTimeoutMs: Long = 60_000): HttpClient = HttpClient(CIO) {
    install(HttpTimeout) {
        requestTimeoutMillis = requestTimeoutMs
        connectTimeoutMillis = 10_000
    }
}

/**
 * 공급자 호출 공통 처리. 429는 `retry-after`(초) 또는 `retry-after-ms`를 지켜 [maxRetries]번까지 다시 시도하고,
 * 그 밖의 실패는 [ProviderException]으로 바꾼다. 응답 본문은 오류 메시지에 넣지 않는다(프롬프트·전사 노출 방지).
 */
internal suspend fun callProvider(
    name: String,
    limiter: ProviderRateLimiter,
    maxRetries: Int = 2,
    defaultRetryMs: Long = 1_000,
    maxWaitMs: Long = 5_000,
    request: suspend () -> HttpResponse,
): String {
    var attempt = 0
    while (true) {
        val response = try {
            limiter.run { request() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ProviderException("$name request failed", e)
        } catch (e: io.ktor.client.plugins.HttpRequestTimeoutException) {
            throw ProviderException("$name timed out", e)
        }
        when {
            response.status == HttpStatusCode.OK -> return response.bodyAsText()
            response.status == HttpStatusCode.TooManyRequests -> {
                val retryAfter = retryAfterMs(response)
                if (attempt >= maxRetries) throw ProviderRateLimitedException(retryAfter, "$name rate limited")
                attempt++
                delay((retryAfter ?: defaultRetryMs).coerceIn(0, maxWaitMs))
            }
            else -> throw ProviderException("$name returned HTTP ${response.status.value}")
        }
    }
}

private fun retryAfterMs(response: HttpResponse): Long? {
    response.headers["retry-after-ms"]?.toDoubleOrNull()?.let { return it.toLong() }
    return response.headers["retry-after"]?.toDoubleOrNull()?.let { (it * 1000).toLong() }
}
