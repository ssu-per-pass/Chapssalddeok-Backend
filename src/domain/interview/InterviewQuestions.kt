package moe.misakachan.chapssalddeok.domain.interview

data class InterviewQuestion(val id: String, val seq: Int, val depth: Int, val text: String, val answered: Boolean)

/** 답변이 저장된 질문과 그 전사문. 리포트 계산의 입력이다. */
data class StoredAnswer(val questionId: String, val seq: Int, val depth: Int, val question: String, val transcript: String, val durationMs: Int?) {
    /** 화면에 보이는 기본 질문 번호. 꼬리질문은 부모와 같은 번호다. */
    val number: Int get() = (seq - depth) / 10
}

/**
 * 세션의 질문과 답변. 기본 질문의 seq는 10, 20, 30…이고 꼬리질문은 부모 seq + 1이라서
 * seq 순서가 곧 출제 순서가 된다(꼬리질문은 최대 2단계라 사이 공간이 충분하다).
 */
interface InterviewQuestionStore {
    suspend fun addBase(sessionId: String, texts: List<String>)

    suspend fun addFollowUp(sessionId: String, parent: InterviewQuestion, text: String): InterviewQuestion

    /** seq 순서. */
    suspend fun list(sessionId: String): List<InterviewQuestion>

    suspend fun saveAnswer(questionId: String, transcript: String, durationMs: Int?)

    suspend fun transcriptOf(questionId: String): String?

    /** 답변이 있는 질문만, seq 순서. */
    suspend fun answers(sessionId: String): List<StoredAnswer>
}

/** 이력서·직무 단위로 생성된 기본 질문 캐시. */
interface QuestionBankStore {
    suspend fun find(resumeId: String, jobRole: String): List<String>

    suspend fun save(resumeId: String, jobRole: String, questions: List<String>)
}
