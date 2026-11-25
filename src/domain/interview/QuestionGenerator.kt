package moe.misakachan.chapssalddeok.domain.interview

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import moe.misakachan.chapssalddeok.domain.ai.AiRouter
import moe.misakachan.chapssalddeok.domain.ai.AiTask
import moe.misakachan.chapssalddeok.domain.ai.AiUnavailableException
import moe.misakachan.chapssalddeok.domain.ai.ChatMessage

/**
 * 이력서와 직무로 기본 면접 질문을 만든다. 같은 이력서·직무 조합은 캐시를 재사용해 무료 한도를 아낀다.
 * 모델에는 항상 [MAX_COUNT]개를 요청해 캐시해 두고, 면접 길이에 따라 앞에서부터 잘라 쓴다.
 */
class QuestionGenerator(
    private val router: AiRouter,
    private val bank: QuestionBankStore,
    /** 긴 입력을 받을 수 있는 공급자(예: EXAONE). 그 밖의 공급자에는 이력서를 짧게 잘라 보낸다. */
    private val longContextProviders: Set<String> = setOf("exaone"),
) {
    suspend fun baseQuestions(resumeId: String, resumeText: String, jobRole: String?, count: Int = DEFAULT_COUNT): List<String> {
        require(count in MIN_COUNT..MAX_COUNT) { "count must be in $MIN_COUNT..$MAX_COUNT" }
        val role = normalizeRole(jobRole)
        bank.find(resumeId, role).takeIf { it.size >= count }?.let { return it.take(count) }
        // 모델이 형식을 어기는 경우가 있어 한 번만 다시 요청한다.
        repeat(2) {
            val result = router.chat(AiTask.QUESTION_GEN, maxTokens = 1500) { provider ->
                prompt(resumeText.take(if (provider in longContextProviders) 12_000 else 3_500), role)
            }
            // 모델이 요청보다 적게 주더라도 이번 면접에 필요한 만큼 있으면 받아 둔다.
            parseQuestions(result.text, count)?.let {
                val all = it.take(MAX_COUNT)
                bank.save(resumeId, role, all)
                return all.take(count)
            }
        }
        throw AiUnavailableException("Question generation returned invalid output")
    }

    private fun prompt(resume: String, role: String) = listOf(
        ChatMessage.system(
            "당신은 신입·인턴 채용 면접관입니다. 지원자의 이력서를 읽고 지원 직무에 맞는 면접 질문 ${MAX_COUNT}개를 만듭니다. " +
                "이력서에 적힌 프로젝트와 경험을 구체적으로 짚고, 질문 하나는 한 문장의 존댓말로 씁니다. " +
                "설명 없이 JSON 문자열 배열만 출력하세요.",
        ),
        ChatMessage.user("지원 직무: $role\n\n이력서:\n$resume"),
    )

    companion object {
        const val DEFAULT_ROLE = "일반"
        const val MIN_COUNT = 1
        const val DEFAULT_COUNT = 5
        const val MAX_COUNT = 7

        fun normalizeRole(role: String?): String = role?.trim()?.take(100)?.ifEmpty { null } ?: DEFAULT_ROLE

        /** 응답에서 JSON 배열을 찾아 질문 목록으로 바꾼다. [count]개보다 적거나 형식이 틀리면 null. 넘치는 것은 버리지 않는다. */
        fun parseQuestions(text: String, count: Int): List<String>? {
            val start = text.indexOf('[')
            val end = text.lastIndexOf(']')
            if (start < 0 || end <= start) return null
            val items = try {
                Json.decodeFromString(ListSerializer(String.serializer()), text.substring(start, end + 1))
            } catch (e: Exception) {
                return null
            }
            val questions = items.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            return if (questions.size >= count) questions else null
        }
    }
}
