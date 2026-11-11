package moe.misakachan.chapssalddeok.domain.ai

enum class AiTask { TRANSCRIBE, FOLLOW_UP, QUESTION_GEN, EVALUATION }

enum class QuotaUnit { TOKENS, AUDIO_SECONDS, REQUESTS }

data class ChatMessage(val role: String, val content: String) {
    companion object {
        fun system(content: String) = ChatMessage("system", content)
        fun user(content: String) = ChatMessage("user", content)
    }
}

data class LlmResult(val text: String, val totalTokens: Int, val provider: String)

data class SttResult(val text: String, val provider: String)

/** 공급자 호출이 실패했다. 라우터는 다음 공급자로 넘어간다. */
open class ProviderException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class ProviderRateLimitedException(val retryAfterMs: Long?, message: String = "Rate limited") : ProviderException(message)

/** 모든 공급자가 한도·장애로 사용 불가일 때. 호출자는 저하 모드로 처리한다. */
class AiUnavailableException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

interface LlmProvider {
    val name: String
    suspend fun chat(messages: List<ChatMessage>, maxTokens: Int): LlmResult
}

interface SttProvider {
    val name: String

    /** [wav]는 WAV 컨테이너 바이트. [hint]는 말버릇(간투사)이 지워지지 않도록 주는 힌트 문장. */
    suspend fun transcribe(wav: ByteArray, hint: String?): SttResult
}

/** 공급자별 하루 사용 예산. 예약에 성공해야만 호출한다. */
interface QuotaGuard {
    suspend fun tryConsume(provider: String, unit: QuotaUnit, amount: Long): Boolean

    /** 예약한 양과 실제 사용량의 차이를 반영한다(음수면 환불). */
    suspend fun adjust(provider: String, unit: QuotaUnit, delta: Long)
}
