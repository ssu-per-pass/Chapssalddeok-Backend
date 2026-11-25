package moe.misakachan.chapssalddeok.domain.interview

import kotlinx.serialization.Serializable

object InterviewStatus {
    const val CREATED = "created"
    const val IN_PROGRESS = "in_progress"
    const val FINISHED = "finished"
}

object InterviewMode {
    const val MOCK = "MOCK"
    const val PHONE = "PHONE"
    val all = setOf(MOCK, PHONE)
}

@Serializable
data class InterviewSession(
    val id: String,
    val status: String = InterviewStatus.CREATED,
    val resumeId: String? = null,
    val jobRole: String? = null,
    val mode: String = InterviewMode.MOCK,
    /** false면 답변 뒤 꼬리질문 없이 다음 기본 질문으로 넘어간다. */
    val followUp: Boolean = true,
)

interface InterviewSessionStore {
    suspend fun create(
        userId: String,
        resumeId: String? = null,
        jobRole: String? = null,
        mode: String = InterviewMode.MOCK,
        followUp: Boolean = true,
    ): InterviewSession

    /** 다른 사용자의 세션은 존재하지 않는 것으로 취급한다. */
    suspend fun find(userId: String, id: String): InterviewSession?

    suspend fun updateStatus(id: String, status: String)

    /** 만들다 만 세션을 치울 때 쓴다. 질문·답변은 함께 삭제된다. */
    suspend fun delete(userId: String, id: String): Boolean
}
