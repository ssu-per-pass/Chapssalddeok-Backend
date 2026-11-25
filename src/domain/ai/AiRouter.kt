package moe.misakachan.chapssalddeok.domain.ai

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil

/**
 * 작업별로 정해진 순서대로 공급자를 시도한다. 한도 예약에 실패하거나 호출이 실패하면 다음 공급자로 넘어간다.
 */
class AiRouter(
    private val llmRoutes: Map<AiTask, List<LlmProvider>>,
    private val stt: SttProvider?,
    private val quota: QuotaGuard,
) {
    /** [messagesFor]는 공급자 이름을 받아 메시지를 만든다(공급자별 입력 길이 한도가 달라서). */
    suspend fun chat(task: AiTask, maxTokens: Int, messagesFor: (providerName: String) -> List<ChatMessage>): LlmResult {
        var last: Exception? = null
        for (provider in llmRoutes[task].orEmpty()) {
            val messages = messagesFor(provider.name)
            val estimate = estimateTokens(messages) + maxTokens.toLong()
            if (!quota.tryConsume(provider.name, QuotaUnit.TOKENS, estimate)) {
                last = ProviderException("Quota exhausted for ${provider.name}")
                continue
            }
            val startedAt = System.currentTimeMillis()
            try {
                val result = provider.chat(messages, maxTokens)
                val actual = if (result.totalTokens > 0) result.totalTokens.toLong() else estimate
                quota.adjust(provider.name, QuotaUnit.TOKENS, actual - estimate)
                log.info("AI {} {} ok {}ms tokens={}", task, provider.name, System.currentTimeMillis() - startedAt, result.totalTokens)
                return result
            } catch (e: ProviderException) {
                quota.adjust(provider.name, QuotaUnit.TOKENS, -estimate)
                log.warn("AI {} {} failed {}ms: {}", task, provider.name, System.currentTimeMillis() - startedAt, e.message)
                last = e
            } catch (e: CancellationException) {
                quota.adjust(provider.name, QuotaUnit.TOKENS, -estimate)
                throw e
            }
        }
        throw AiUnavailableException("No LLM provider available for $task", last)
    }

    suspend fun transcribe(wav: ByteArray, audioSeconds: Double, hint: String?): SttResult {
        val provider = stt ?: throw AiUnavailableException("No STT provider configured")
        val seconds = ceil(audioSeconds).toLong().coerceAtLeast(1)
        if (!quota.tryConsume(provider.name, QuotaUnit.AUDIO_SECONDS, seconds)) {
            throw AiUnavailableException("Audio quota exhausted for ${provider.name}")
        }
        try {
            return provider.transcribe(wav, hint)
        } catch (e: ProviderException) {
            quota.adjust(provider.name, QuotaUnit.AUDIO_SECONDS, -seconds)
            throw AiUnavailableException("STT failed", e)
        } catch (e: CancellationException) {
            quota.adjust(provider.name, QuotaUnit.AUDIO_SECONDS, -seconds)
            throw e
        }
    }

    companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(AiRouter::class.java)

        /** 한글 기준으로 보수적으로(글자당 1.5토큰) 추정한다. 실제 사용량은 응답으로 보정한다. */
        fun estimateTokens(messages: List<ChatMessage>): Long = messages.sumOf { ceil(it.content.length * 1.5).toLong() + 4 }
    }
}
