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

    /** 다음 질문 앞에 붙는 면접관의 짧은 반응([lead])과 꼬리질문([text], 없으면 다음 기본 질문으로 간다). */
    data class FollowUpPlan(val text: String?, val lead: String? = null)

    /**
     * 답변을 듣고 다음 행동을 정한다. 지원자가 모른다고 답하면 면접관이 그 말을 받아 주고,
     * 기본 질문에서는 더 쉽게 바꿔 한 번만 다시 묻고, 그 뒤에도 모른다고 하면 다음 질문으로 넘어간다.
     * 공급자가 모두 막히면 [moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException].
     */
    suspend fun plan(question: InterviewQuestion, transcript: String, jobRole: String?, followUpsSoFar: Int, phone: Boolean = false): FollowUpPlan {
        if (isDontKnow(transcript)) {
            if (question.depth >= 1 || followUpsSoFar >= maxFollowUpsPerSession) return FollowUpPlan(null, MOVE_ON_LEADS.random())
            val easier = ask(question, transcript, jobRole, phone, dontKnow = true)
            return if (easier != null) FollowUpPlan(easier, SIMPLER_LEADS.random()) else FollowUpPlan(null, MOVE_ON_LEADS.random())
        }
        return FollowUpPlan(followUp(question, transcript, jobRole, followUpsSoFar, phone))
    }

    /**
     * 꼬리질문 문장을 돌려준다. 필요 없으면 null. 공급자가 모두 막히면 [moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException].
     * 형식이 틀린 응답은 꼬리질문 없음으로 본다(면접을 멈추지 않는다).
     */
    suspend fun followUp(question: InterviewQuestion, transcript: String, jobRole: String?, followUpsSoFar: Int, phone: Boolean = false): String? {
        if (question.depth >= maxDepth || followUpsSoFar >= maxFollowUpsPerSession || transcript.trim().length < MIN_ANSWER_CHARS) return null
        return ask(question, transcript, jobRole, phone, dontKnow = false)
    }

    private suspend fun ask(question: InterviewQuestion, transcript: String, jobRole: String?, phone: Boolean, dontKnow: Boolean): String? {
        val style = if (phone) " 전화 면접이라 듣고 바로 말로 답할 수 있게 짧고 또렷하게 묻습니다." else ""
        val result = router.chat(AiTask.FOLLOW_UP, maxTokens = 800) {
            listOf(
                ChatMessage.system(
                    if (dontKnow) {
                        "당신은 신입·인턴 채용 면접관입니다. 지원자가 면접 질문에 잘 모르겠다고 답했습니다. 같은 질문을 되풀이하지 말고, " +
                            "아는 만큼 말하기 쉽도록 범위를 좁히거나 경험·생각을 묻는 더 쉬운 질문 하나를 한 문장의 존댓말로 만드세요.$style " +
                            "출력은 {\"followUp\": \"질문\"} 형태의 JSON 한 개뿐입니다."
                    } else {
                        "당신은 신입·인턴 채용 면접관입니다. 지원자의 답변이 모호하거나 구체적인 근거(수치, 역할, 선택 이유)가 빠졌을 때만 " +
                            "이를 파고드는 꼬리질문을 한 문장의 존댓말로 만드세요. 충분히 구체적이면 질문하지 않습니다.$style " +
                            "출력은 {\"followUp\": \"질문\"} 또는 {\"followUp\": null} 형태의 JSON 한 개뿐입니다."
                    },
                ),
                ChatMessage.user("지원 직무: ${QuestionGenerator.normalizeRole(jobRole)}\n면접 질문: ${question.text}\n지원자 답변: ${transcript.take(1500)}"),
            )
        }
        return parse(result.text)
    }

    companion object {
        const val MIN_ANSWER_CHARS = 8
        private val MOVE_ON_LEADS = listOf(
            "괜찮아요, 모르는 부분일 수 있죠. 다음 질문으로 넘어갈게요.",
            "네, 알겠습니다. 이 부분은 여기까지 하고 다음 질문으로 넘어가겠습니다.",
        )
        private val SIMPLER_LEADS = listOf(
            "괜찮아요, 조금 다르게 여쭤볼게요.",
            "네, 어려울 수 있죠. 범위를 좁혀서 다시 여쭤볼게요.",
        )
        private val DONT_KNOW = Regex("모르겠|모릅니다|모르는|모르고|모릅|잘 ?몰라|몰라요|기억이 ?(안|잘|나지)|생각이 ?(안|잘|나지)|해 ?본 ?적이 ?없|잘 ?모르|패스|넘어가")

        /** 짧은 답변이 모른다는 뜻인지. 긴 답변 속 "잘 모르지만 …" 같은 말은 모른다고 보지 않는다. */
        fun isDontKnow(transcript: String): Boolean {
            val text = transcript.trim()
            return text.length <= 40 && DONT_KNOW.containsMatchIn(text)
        }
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
