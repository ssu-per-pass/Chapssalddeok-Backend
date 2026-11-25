package moe.misakachan.chapssalddeok.domain.interview

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.ChatMessage

/**
 * 서버 전체와 사용자별 동시 면접 수를 제한한다(저사양 VM과 무료 한도 보호). 단일 인스턴스 기준.
 * 한도는 면접(세션) 단위로 센다. 같은 면접에 다시 연결하는 것은 새 자리를 쓰지 않는다. 연결이 끊긴 것을
 * 서버가 늦게 알아채도 앱이 바로 재접속할 수 있어야 하기 때문이다.
 */
class InterviewSessionLimiter(private val maxTotal: Int = 2, private val maxPerUser: Int = 1) {
    /** 사용자 → (세션 → 그 세션에 붙어 있는 연결 수) */
    private val active = mutableMapOf<String, MutableMap<String, Int>>()

    @Synchronized
    fun tryAcquire(userId: String, sessionId: String): Boolean {
        val mine = active[userId]
        if (mine != null && sessionId in mine) {
            mine[sessionId] = mine.getValue(sessionId) + 1
            return true
        }
        if (active.values.sumOf { it.size } >= maxTotal || (mine?.size ?: 0) >= maxPerUser) return false
        active.getOrPut(userId) { mutableMapOf() }[sessionId] = 1
        return true
    }

    @Synchronized
    fun release(userId: String, sessionId: String) {
        val mine = active[userId] ?: return
        val left = (mine[sessionId] ?: return) - 1
        if (left <= 0) mine.remove(sessionId) else mine[sessionId] = left
        if (mine.isEmpty()) active.remove(userId)
    }
}

/** 다음에 물을 질문을 고르고, 답변을 보고 꼬리질문이 필요한지 판단한다. */
class InterviewFlow(
    private val router: AiRouter,
    private val maxDepth: Int = 2,
    private val maxFollowUpsPerSession: Int = 4,
) {
    @Serializable
    private data class Decision(val followUp: String? = null)

    /** 아직 답하지 않은 첫 질문. 없으면 면접이 끝난 것이다. seq 순서가 곧 출제 순서다. */
    fun nextQuestion(all: List<InterviewQuestion>): InterviewQuestion? = all.firstOrNull { !it.answered }

    /**
     * 꼬리질문 문장을 돌려준다. 필요 없으면 null. 공급자가 모두 막히면 [moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException].
     * 형식이 틀린 응답은 꼬리질문 없음으로 본다(면접을 멈추지 않는다).
     */
    suspend fun followUp(question: InterviewQuestion, transcript: String, jobRole: String?, followUpsSoFar: Int): String? {
        if (question.depth >= maxDepth || followUpsSoFar >= maxFollowUpsPerSession || transcript.trim().length < MIN_ANSWER_CHARS) return null
        val result = router.chat(AiTask.FOLLOW_UP, maxTokens = 800) {
            listOf(
                ChatMessage.system(
                    "당신은 신입·인턴 채용 면접관입니다. 지원자의 답변이 모호하거나 구체적인 근거(수치, 역할, 선택 이유)가 빠졌을 때만 " +
                        "이를 파고드는 꼬리질문을 한 문장의 존댓말로 만드세요. 충분히 구체적이면 질문하지 않습니다. " +
                        "출력은 {\"followUp\": \"질문\"} 또는 {\"followUp\": null} 형태의 JSON 한 개뿐입니다.",
                ),
                ChatMessage.user("지원 직무: ${QuestionGenerator.normalizeRole(jobRole)}\n면접 질문: ${question.text}\n지원자 답변: ${transcript.take(1500)}"),
            )
        }
        return parse(result.text)
    }

    companion object {
        const val MIN_ANSWER_CHARS = 8
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): String? {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            return try {
                json.decodeFromString<Decision>(text.substring(start, end + 1)).followUp?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                null
            }
        }
    }
}
